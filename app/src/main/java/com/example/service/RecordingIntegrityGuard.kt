package com.example.service

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.StatFs
import android.util.Log
import java.io.File

/**
 * Anti-corruption guard for Screenflow recordings.
 *
 * Ensures recordings are:
 *  - Guarded by pre-flight and live low-storage checks before disk exhaustion corrupts the MP4 header.
 *  - Written to a staging `.mp4.tmp` file and atomically promoted to `.mp4` only after passing
 *    container, track, and duration integrity checks via [MediaMetadataRetriever] and [MediaExtractor].
 *  - Safely discarded (and orphaned temp files cleaned up) if interrupted before valid frames exist,
 *    preventing corrupted/unplayable videos from ever appearing in the Gallery.
 */
object RecordingIntegrityGuard {
    private const val TAG = "RecordingIntegrityGuard"

    const val TEMP_SUFFIX = ".tmp"
    const val MIN_VALID_FILE_BYTES = 8L * 1024L // 8 KB minimum for a valid MP4 container
    const val MIN_VALID_DURATION_MS = 150L
    const val MIN_START_FREE_BYTES = 60L * 1024L * 1024L // 60 MB free required to start
    const val CRITICAL_LOW_FREE_BYTES = 35L * 1024L * 1024L // 35 MB triggers graceful auto-finalize
    const val MAX_SAFE_FILE_BYTES = 3_600L * 1024L * 1024L // 3.6 GB cap prevents 32-bit MP4 muxer overflow
    private const val ORPHAN_TEMP_AGE_MS = 30_000L

    data class ValidationResult(
        val isValid: Boolean,
        val durationMs: Long = 0L,
        val hasVideo: Boolean = false,
        val hasAudio: Boolean = false,
        val width: Int = 0,
        val height: Int = 0,
        val reason: String = ""
    )

    sealed class FinalizeOutcome {
        data class Saved(val file: File, val validation: ValidationResult) : FinalizeOutcome()
        data class Discarded(val reason: String) : FinalizeOutcome()
    }

    fun getAvailableBytes(dir: File?): Long {
        if (dir == null) return -1L
        return try {
            if (!dir.exists()) dir.mkdirs()
            val stat = StatFs(dir.absolutePath)
            stat.availableBlocksLong * stat.blockSizeLong
        } catch (e: Exception) {
            Log.w(TAG, "Unable to query free storage", e)
            -1L
        }
    }

    fun hasEnoughSpaceToStart(dir: File?): Boolean {
        val available = getAvailableBytes(dir)
        return available < 0L || available >= MIN_START_FREE_BYTES
    }

    fun isCriticallyLowSpace(dir: File?): Boolean {
        val available = getAvailableBytes(dir)
        return available in 0L until CRITICAL_LOW_FREE_BYTES
    }

    fun isFileApproachingMuxerLimit(file: File?): Boolean {
        return file != null && file.exists() && file.length() >= MAX_SAFE_FILE_BYTES
    }

    fun cleanupOrphanTempFiles(dir: File?, excludePath: String? = null) {
        if (dir == null || !dir.exists()) return
        val now = System.currentTimeMillis()
        try {
            dir.listFiles { file ->
                file.isFile &&
                    file.name.endsWith(".mp4$TEMP_SUFFIX", ignoreCase = true) &&
                    file.absolutePath != excludePath &&
                    (now - file.lastModified()) > ORPHAN_TEMP_AGE_MS
            }?.forEach { orphan ->
                val deleted = orphan.delete()
                Log.d(TAG, "Cleaned up orphaned temp file ${orphan.name} (deleted=$deleted)")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed cleaning orphaned temp files", e)
        }
    }

    fun validateMp4(file: File): ValidationResult {
        if (!file.exists() || !file.isFile) {
            return ValidationResult(isValid = false, reason = "File does not exist")
        }
        val size = file.length()
        if (size < MIN_VALID_FILE_BYTES) {
            return ValidationResult(isValid = false, reason = "File too small ($size bytes)")
        }

        var durationMs = 0L
        var width = 0
        var height = 0
        var hasVideo = false
        var hasAudio = false

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            durationMs = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            width = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            height = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0
            val videoFlag = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
            val audioFlag = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
            hasVideo = videoFlag.equals("yes", ignoreCase = true) || (width > 0 && height > 0)
            hasAudio = audioFlag.equals("yes", ignoreCase = true)
        } catch (e: Exception) {
            Log.w(TAG, "MediaMetadataRetriever failed for ${file.name}", e)
            return ValidationResult(isValid = false, reason = "Unreadable MP4 header")
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }

        if (!hasVideo || durationMs < MIN_VALID_DURATION_MS) {
            return ValidationResult(
                isValid = false,
                durationMs = durationMs,
                hasVideo = hasVideo,
                hasAudio = hasAudio,
                width = width,
                height = height,
                reason = if (!hasVideo) "Missing video track" else "Duration too short (${durationMs}ms)"
            )
        }

        // Cross-check container track integrity via MediaExtractor
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            var extractorHasVideo = false
            var extractorHasAudio = false
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) {
                    extractorHasVideo = true
                    if (width <= 0 && format.containsKey(MediaFormat.KEY_WIDTH)) {
                        width = format.getInteger(MediaFormat.KEY_WIDTH)
                    }
                    if (height <= 0 && format.containsKey(MediaFormat.KEY_HEIGHT)) {
                        height = format.getInteger(MediaFormat.KEY_HEIGHT)
                    }
                } else if (mime.startsWith("audio/")) {
                    extractorHasAudio = true
                }
            }
            if (!extractorHasVideo) {
                return ValidationResult(isValid = false, reason = "No playable video track found")
            }
            hasAudio = hasAudio || extractorHasAudio
        } catch (e: Exception) {
            Log.w(TAG, "MediaExtractor failed for ${file.name}", e)
            return ValidationResult(isValid = false, reason = "Corrupted MP4 index")
        } finally {
            try {
                extractor.release()
            } catch (_: Exception) {
            }
        }

        return ValidationResult(
            isValid = true,
            durationMs = durationMs,
            hasVideo = true,
            hasAudio = hasAudio,
            width = width,
            height = height,
            reason = "OK"
        )
    }

    fun finalizeRecording(tempFile: File, finalFile: File): FinalizeOutcome {
        val validation = validateMp4(tempFile)
        if (!validation.isValid) {
            try {
                if (tempFile.exists()) tempFile.delete()
            } catch (_: Exception) {
            }
            Log.w(TAG, "Discarded invalid recording ${tempFile.name}: ${validation.reason}")
            return FinalizeOutcome.Discarded(validation.reason)
        }

        val moved = try {
            if (finalFile.exists()) finalFile.delete()
            if (tempFile.renameTo(finalFile)) {
                true
            } else {
                tempFile.copyTo(finalFile, overwrite = true)
                tempFile.delete()
                true
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to promote validated recording to ${finalFile.name}", e)
            false
        }

        return if (moved && finalFile.exists() && finalFile.length() >= MIN_VALID_FILE_BYTES) {
            Log.d(
                TAG,
                "Saved verified MP4 ${finalFile.name} " +
                    "(${validation.width}x${validation.height}, ${validation.durationMs}ms, audio=${validation.hasAudio})"
            )
            FinalizeOutcome.Saved(finalFile, validation)
        } else {
            try {
                if (tempFile.exists()) tempFile.delete()
            } catch (_: Exception) {
            }
            FinalizeOutcome.Discarded("Could not save finalized file")
        }
    }
}
