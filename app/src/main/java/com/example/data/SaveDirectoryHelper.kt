package com.example.data

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import com.example.service.RecordingIntegrityGuard
import java.io.File

/**
 * Zero-permission Storage Access Framework (SAF) helper for user-selected recording directories.
 *
 * Recordings are always captured and container-verified inside app-private storage first, then
 * streamed to the selected SAF tree URI so MediaMuxer never stalls on slow external/SD streams.
 */
object SaveDirectoryHelper {
    private const val TAG = "SaveDirectoryHelper"
    const val DEFAULT_FOLDER_LABEL = "App Movies (Default)"
    private const val COPY_BUFFER_BYTES = 64 * 1024

    fun formatDisplayLabel(treeUri: Uri): String {
        val rawDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
        if (rawDocId.isNullOrBlank()) return "Custom Folder"

        val parts = rawDocId.split(":", limit = 2)
        if (parts.size < 2) return rawDocId.ifBlank { "Custom Folder" }

        val volume = parts[0]
        val relPath = parts[1].trim('/')
        return when {
            volume.equals("primary", ignoreCase = true) -> {
                relPath.ifBlank { "Internal Storage" }
            }
            relPath.isBlank() -> "SD Card"
            else -> "SD/$relPath"
        }
    }

    fun hasPersistedReadPermission(context: Context, treeUri: Uri): Boolean {
        return try {
            context.contentResolver.persistedUriPermissions.any { perm ->
                perm.uri == treeUri && perm.isReadPermission
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to inspect persisted read permissions", e)
            false
        }
    }

    fun hasPersistedWritePermission(context: Context, treeUri: Uri): Boolean {
        return try {
            context.contentResolver.persistedUriPermissions.any { perm ->
                perm.uri == treeUri && perm.isReadPermission && perm.isWritePermission
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to inspect persisted write permissions", e)
            false
        }
    }

    fun releasePersistedPermissionSafely(context: Context, uriString: String) {
        if (uriString.isBlank()) return
        try {
            val uri = Uri.parse(uriString)
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.releasePersistableUriPermission(uri, flags)
        } catch (_: Exception) {
        }
    }

    /**
     * Copies a verified MP4 file into the user-selected SAF tree directory.
     * Deletes any partial destination document and returns null if the export fails so the caller
     * can safely fall back to the default App Movies directory without losing the recording.
     */
    fun exportMp4ToTree(
        context: Context,
        sourceTempFile: File,
        displayName: String,
        treeUri: Uri
    ): Uri? {
        if (!sourceTempFile.exists() || !sourceTempFile.isFile) return null
        if (!hasPersistedWritePermission(context, treeUri)) {
            Log.w(TAG, "Missing persisted write permission for $treeUri")
            return null
        }

        val resolver = context.contentResolver
        val expectedBytes = sourceTempFile.length()
        if (expectedBytes < RecordingIntegrityGuard.MIN_VALID_FILE_BYTES) return null

        val parentDocUri = try {
            val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
            DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
        } catch (e: Exception) {
            Log.w(TAG, "Invalid SAF tree URI: $treeUri", e)
            return null
        }

        val targetUri = try {
            DocumentsContract.createDocument(resolver, parentDocUri, "video/mp4", displayName)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to create document $displayName in $treeUri", e)
            return null
        } ?: return null

        var totalWritten = 0L
        return try {
            resolver.openOutputStream(targetUri, "w")?.use { output ->
                sourceTempFile.inputStream().use { input ->
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        totalWritten += read
                    }
                }
                output.flush()
            } ?: throw IllegalStateException("openOutputStream returned null for $targetUri")

            if (totalWritten < expectedBytes || totalWritten < RecordingIntegrityGuard.MIN_VALID_FILE_BYTES) {
                throw IllegalStateException("Incomplete SAF copy: wrote $totalWritten of $expectedBytes bytes")
            }
            targetUri
        } catch (e: Exception) {
            Log.e(TAG, "Failed exporting MP4 to custom folder $treeUri", e)
            try {
                DocumentsContract.deleteDocument(resolver, targetUri)
            } catch (_: Exception) {
            }
            null
        }
    }

    /**
     * Lists verified MP4 recordings stored directly inside the user-selected SAF tree directory.
     */
    fun listMp4Documents(context: Context, treeUri: Uri): List<RecordingItem> {
        if (!hasPersistedReadPermission(context, treeUri)) {
            return emptyList()
        }

        val resolver = context.contentResolver
        val treeDocId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (_: Exception) {
            return emptyList()
        }
        val childrenUri = try {
            DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId)
        } catch (_: Exception) {
            return emptyList()
        }

        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )

        val results = mutableListOf<RecordingItem>()
        try {
            resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

                while (cursor.moveToNext()) {
                    try {
                        val docId = if (idIdx >= 0) cursor.getString(idIdx) else continue
                        val name = if (nameIdx >= 0) cursor.getString(nameIdx) else continue
                        val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx).orEmpty() else ""
                        val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                        val lastModified = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else 0L

                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                        val isMp4 = mime.equals("video/mp4", ignoreCase = true) ||
                            name.endsWith(".mp4", ignoreCase = true)
                        if (!isMp4 || name.endsWith(RecordingIntegrityGuard.TEMP_SUFFIX, ignoreCase = true)) {
                            continue
                        }
                        if (size < RecordingIntegrityGuard.MIN_VALID_FILE_BYTES) continue

                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        val durationMs = readValidVideoDurationMs(context, docUri) ?: continue

                        results.add(
                            RecordingItem(
                                id = docUri.toString().hashCode().toLong(),
                                title = name,
                                uri = docUri,
                                path = docUri.toString(),
                                durationMs = durationMs,
                                sizeBytes = size,
                                timestamp = if (lastModified > 0L) lastModified else System.currentTimeMillis()
                            )
                        )
                    } catch (e: Exception) {
                        Log.w(TAG, "Skipping unreadable SAF document row", e)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to query SAF directory $treeUri", e)
        }
        return results
    }

    private fun readValidVideoDurationMs(context: Context, docUri: Uri): Long? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, docUri)
            val durationMs = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            val width = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            val height = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0
            val hasVideo = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
                .equals("yes", ignoreCase = true) || (width > 0 && height > 0)
            if (hasVideo && durationMs >= RecordingIntegrityGuard.MIN_VALID_DURATION_MS) {
                durationMs
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    fun deleteDocumentIfSaf(context: Context, pathOrUri: String): Boolean? {
        if (!pathOrUri.startsWith("content://")) return null
        return try {
            DocumentsContract.deleteDocument(context.contentResolver, Uri.parse(pathOrUri))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to delete SAF document $pathOrUri", e)
            false
        }
    }
}
