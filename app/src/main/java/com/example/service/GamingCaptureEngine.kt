package com.example.service

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import com.example.data.MicrophoneDetector
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Dual-stream gaming screen recorder engine (Android 10+ / API 29+).
 *
 * Captures H.264 video from [MediaProjection] and mixes TWO completely independent
 * audio streams in real time into a single stereo AAC track:
 *  1. Internal Game Audio via [AudioPlaybackCaptureConfiguration] (USAGE_GAME, USAGE_MEDIA, USAGE_UNKNOWN)
 *  2. Microphone Audio via [AudioRecord] (routed to the user's selected mic)
 *
 * Muting or adjusting volume for the microphone NEVER affects internal game audio,
 * and muting internal game audio NEVER affects the microphone.
 */
@RequiresApi(Build.VERSION_CODES.Q)
class GamingCaptureEngine(
    private val context: Context,
    private val mediaProjection: MediaProjection,
    private val outputFile: File,
    width: Int,
    height: Int,
    private val densityDpi: Int,
    private val videoBitrate: Int,
    private val frameRate: Int,
    private val audioSourceMode: Int, // 0: Muted, 1: Mic, 2: Internal, 3: Both
    private val preferredMicDeviceId: Int,
    initialMicMuted: Boolean,
    initialInternalMuted: Boolean,
    initialMicVolume: Float,
    initialInternalVolume: Float,
    private val onMicMeter: (rmsDb: Float, peakDb: Float) -> Unit = { _, _ -> },
    private val onInternalMeter: (rmsDb: Float, peakDb: Float) -> Unit = { _, _ -> }
) {
    private val evenWidth = (width.coerceAtLeast(320) and 1.inv())
    private val evenHeight = (height.coerceAtLeast(320) and 1.inv())

    @Volatile
    var micMuted: Boolean = initialMicMuted

    @Volatile
    var internalMuted: Boolean = initialInternalMuted

    @Volatile
    var micVolume: Float = initialMicVolume.coerceIn(0f, 1f)

    @Volatile
    var internalVolume: Float = initialInternalVolume.coerceIn(0f, 1f)

    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)

    private val wantsMic = audioSourceMode == 1 || audioSourceMode == 3
    private val wantsInternal = audioSourceMode == 2 || audioSourceMode == 3
    private val wantsAnyAudio = wantsMic || wantsInternal

    private var videoEncoder: MediaCodec? = null
    private var audioEncoder: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var virtualDisplay: VirtualDisplay? = null

    private var internalRecorder: AudioRecord? = null
    private var micRecorder: AudioRecord? = null

    private val muxerLock = Object()
    private var muxerStarted = false
    private var videoTrackIndex = -1
    private var audioTrackIndex = -1

    private var videoThread: Thread? = null
    private var audioThread: Thread? = null

    @Volatile
    private var pauseStartNs = 0L

    @Volatile
    private var totalPausedNs = 0L

    @Volatile
    private var firstVideoPtsUs = -1L

    fun start(): Boolean {
        return try {
            setupVideoEncoder()
            if (wantsAnyAudio) {
                setupAudioEncoderAndRecorders()
            }

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            val inputSurface = videoEncoder!!.createInputSurface()
            videoEncoder!!.start()

            virtualDisplay = mediaProjection.createVirtualDisplay(
                "GamingCaptureEngine",
                evenWidth,
                evenHeight,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                inputSurface,
                null,
                null
            )

            running.set(true)
            paused.set(false)
            pauseStartNs = 0L
            totalPausedNs = 0L
            firstVideoPtsUs = -1L

            if (wantsAnyAudio) {
                audioEncoder?.start()
                internalRecorder?.startRecording()
                micRecorder?.startRecording()
                audioThread = Thread({ runAudioMixerLoop() }, "GamingAudioMixer").apply { start() }
            }

            videoThread = Thread({ runVideoDrainLoop() }, "GamingVideoDrain").apply { start() }
            Log.d(
                TAG,
                "Started dual-stream capture ${evenWidth}x${evenHeight}@${frameRate}fps " +
                    "(internal=${internalRecorder != null}, mic=${micRecorder != null})"
            )
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start GamingCaptureEngine", e)
            stopAndRelease()
            false
        }
    }

    fun pause() {
        if (running.get() && paused.compareAndSet(false, true)) {
            pauseStartNs = System.nanoTime()
            Log.d(TAG, "Paused capture")
        }
    }

    fun resume() {
        if (running.get() && paused.compareAndSet(true, false)) {
            if (pauseStartNs > 0L) {
                totalPausedNs += (System.nanoTime() - pauseStartNs).coerceAtLeast(0L)
                pauseStartNs = 0L
            }
            Log.d(TAG, "Resumed capture")
        }
    }

    fun stopAndRelease() {
        val wasRunning = running.getAndSet(false)
        paused.set(false)

        if (wasRunning) {
            try {
                videoEncoder?.signalEndOfInputStream()
            } catch (_: Exception) {
            }
        }

        try {
            audioThread?.join(1500L)
        } catch (_: InterruptedException) {
        }
        try {
            videoThread?.join(2000L)
        } catch (_: InterruptedException) {
        }
        audioThread = null
        videoThread = null

        try {
            if (internalRecorder?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                internalRecorder?.stop()
            }
        } catch (_: Exception) {
        }
        try {
            internalRecorder?.release()
        } catch (_: Exception) {
        }
        internalRecorder = null

        try {
            if (micRecorder?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                micRecorder?.stop()
            }
        } catch (_: Exception) {
        }
        try {
            micRecorder?.release()
        } catch (_: Exception) {
        }
        micRecorder = null

        try {
            virtualDisplay?.release()
        } catch (_: Exception) {
        }
        virtualDisplay = null

        try {
            videoEncoder?.stop()
        } catch (_: Exception) {
        }
        try {
            videoEncoder?.release()
        } catch (_: Exception) {
        }
        videoEncoder = null

        try {
            audioEncoder?.stop()
        } catch (_: Exception) {
        }
        try {
            audioEncoder?.release()
        } catch (_: Exception) {
        }
        audioEncoder = null

        synchronized(muxerLock) {
            if (muxerStarted) {
                try {
                    muxer?.stop()
                } catch (e: Exception) {
                    Log.w(TAG, "Muxer stop warning", e)
                }
            }
            try {
                muxer?.release()
            } catch (_: Exception) {
            }
            muxer = null
            muxerStarted = false
            videoTrackIndex = -1
            audioTrackIndex = -1
        }
    }

    private fun setupVideoEncoder() {
        val format = MediaFormat.createVideoFormat(
            MediaFormat.MIMETYPE_VIDEO_AVC,
            evenWidth,
            evenHeight
        ).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
            )
            setInteger(MediaFormat.KEY_BIT_RATE, videoBitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        videoEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
            configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
    }

    @SuppressLint("MissingPermission")
    private fun setupAudioEncoderAndRecorders() {
        val audioFormat = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            SAMPLE_RATE,
            OUTPUT_CHANNELS
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, FRAMES_PER_CHUNK * OUTPUT_CHANNELS * 2 * 2)
        }
        audioEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
            configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }

        // 1. Separate INTERNAL GAME AUDIO stream via AudioPlaybackCaptureConfiguration
        if (wantsInternal) {
            try {
                val config = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()

                val minInternalBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                val recFormat = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    .build()

                val recorder = AudioRecord.Builder()
                    .setAudioPlaybackCaptureConfig(config)
                    .setAudioFormat(recFormat)
                    .setBufferSizeInBytes(max(minInternalBuf, FRAMES_PER_CHUNK * OUTPUT_CHANNELS * 2 * 4))
                    .build()

                if (recorder.state == AudioRecord.STATE_INITIALIZED) {
                    internalRecorder = recorder
                } else {
                    recorder.release()
                    Log.w(TAG, "Internal AudioRecord failed to initialize")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Internal audio capture unavailable on this device", e)
            }
        }

        // 2. Separate MICROPHONE stream via AudioRecord (never tied to internal audio!)
        if (wantsMic) {
            try {
                val minMicBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                val recorder = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    max(minMicBuf, FRAMES_PER_CHUNK * 2 * 4)
                )
                if (recorder.state == AudioRecord.STATE_INITIALIZED) {
                    if (preferredMicDeviceId > 0) {
                        try {
                            val audioManager =
                                context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                            val chosenMic = MicrophoneDetector.findDeviceById(
                                audioManager,
                                preferredMicDeviceId
                            )
                            if (chosenMic != null) {
                                recorder.setPreferredDevice(chosenMic)
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "Could not route preferred mic for recording", e)
                        }
                    }
                    micRecorder = recorder
                } else {
                    recorder.release()
                    Log.w(TAG, "Mic AudioRecord failed to initialize")
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "RECORD_AUDIO permission missing for mic capture", e)
            } catch (e: Exception) {
                Log.w(TAG, "Microphone capture unavailable", e)
            }
        }
    }

    private fun runVideoDrainLoop() {
        val encoder = videoEncoder ?: return
        val bufferInfo = MediaCodec.BufferInfo()

        while (true) {
            val outputIndex = try {
                encoder.dequeueOutputBuffer(bufferInfo, 10_000L)
            } catch (e: Exception) {
                Log.e(TAG, "Video dequeue error", e)
                break
            }

            when {
                outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!running.get()) break
                }
                outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    synchronized(muxerLock) {
                        if (videoTrackIndex == -1) {
                            videoTrackIndex = muxer?.addTrack(encoder.outputFormat) ?: -1
                            maybeStartMuxerLocked()
                        }
                    }
                }
                outputIndex >= 0 -> {
                    val encodedData = encoder.getOutputBuffer(outputIndex)
                    if (encodedData != null && bufferInfo.size > 0 &&
                        (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                        !paused.get()
                    ) {
                        val rawPtsUs = bufferInfo.presentationTimeUs
                        if (firstVideoPtsUs < 0L) {
                            firstVideoPtsUs = rawPtsUs
                        }
                        val adjustedPtsUs = (rawPtsUs - firstVideoPtsUs - (totalPausedNs / 1000L))
                            .coerceAtLeast(0L)
                        bufferInfo.presentationTimeUs = adjustedPtsUs

                        synchronized(muxerLock) {
                            if (muxerStarted && videoTrackIndex >= 0) {
                                encodedData.position(bufferInfo.offset)
                                encodedData.limit(bufferInfo.offset + bufferInfo.size)
                                try {
                                    muxer?.writeSampleData(videoTrackIndex, encodedData, bufferInfo)
                                } catch (e: Exception) {
                                    Log.w(TAG, "Video writeSampleData warning", e)
                                }
                            }
                        }
                    }
                    encoder.releaseOutputBuffer(outputIndex, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        break
                    }
                }
            }
        }
    }

    private fun runAudioMixerLoop() {
        val encoder = audioEncoder ?: return
        val bufferInfo = MediaCodec.BufferInfo()
        val internalShorts = ShortArray(FRAMES_PER_CHUNK * OUTPUT_CHANNELS)
        val micShorts = ShortArray(FRAMES_PER_CHUNK)
        val mixedBytes = ByteArray(FRAMES_PER_CHUNK * OUTPUT_CHANNELS * 2)

        val chunkDurationNs = (FRAMES_PER_CHUNK.toLong() * 1_000_000_000L) / SAMPLE_RATE.toLong()
        var nextFrameNs = System.nanoTime()
        var totalFramesEncoded = 0L

        while (running.get()) {
            // Pace strictly to real audio sample clock (~23.2 ms per 1024-frame stereo chunk)
            val nowNs = System.nanoTime()
            val sleepMs = (nextFrameNs - nowNs) / 1_000_000L
            if (sleepMs > 1L) {
                try {
                    Thread.sleep(sleepMs)
                } catch (_: InterruptedException) {
                    break
                }
            }
            nextFrameNs += chunkDurationNs
            if (System.nanoTime() - nextFrameNs > chunkDurationNs * 6L) {
                nextFrameNs = System.nanoTime() + chunkDurationNs
            }

            // Always drain both AudioRecords so buffers stay fresh and never lag on unmute/resume
            val internalRead = internalRecorder?.read(
                internalShorts,
                0,
                internalShorts.size,
                AudioRecord.READ_NON_BLOCKING
            ) ?: 0
            val micRead = micRecorder?.read(
                micShorts,
                0,
                micShorts.size,
                AudioRecord.READ_NON_BLOCKING
            ) ?: 0

            if (paused.get()) {
                onMicMeter(-60f, -60f)
                onInternalMeter(-60f, -60f)
                drainAudioEncoder(encoder, bufferInfo)
                continue
            }

            val intMutedNow = internalMuted
            val micMutedNow = micMuted
            val intGain = if (intMutedNow) 0f else internalVolume.coerceIn(0f, 1f)
            val micGain = if (micMutedNow) 0f else micVolume.coerceIn(0f, 1f)

            var intSumSq = 0.0
            var intMaxAbs = 0
            var micSumSq = 0.0
            var micMaxAbs = 0

            var byteIdx = 0
            for (frame in 0 until FRAMES_PER_CHUNK) {
                val leftIdx = frame * 2
                val rightIdx = leftIdx + 1

                val rawIntL = if (leftIdx < internalRead) internalShorts[leftIdx].toInt() else 0
                val rawIntR = if (rightIdx < internalRead) internalShorts[rightIdx].toInt() else 0
                val rawMic = if (frame < micRead) micShorts[frame].toInt() else 0

                // Independent software mute + gain for Internal Audio
                val intL = rawIntL * intGain
                val intR = rawIntR * intGain
                if (intGain > 0.001f) {
                    val aL = abs(intL.toInt())
                    val aR = abs(intR.toInt())
                    if (aL > intMaxAbs) intMaxAbs = aL
                    if (aR > intMaxAbs) intMaxAbs = aR
                    intSumSq += intL * intL + intR * intR
                }

                // Independent software mute + gain for Microphone (centered across stereo L/R)
                val mic = rawMic * micGain
                if (micGain > 0.001f) {
                    val aM = abs(mic.toInt())
                    if (aM > micMaxAbs) micMaxAbs = aM
                    micSumSq += mic * mic
                }

                val mixL = (intL + mic).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                val mixR = (intR + mic).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()

                // Little-endian PCM 16-bit stereo
                mixedBytes[byteIdx++] = (mixL.toInt() and 0xFF).toByte()
                mixedBytes[byteIdx++] = ((mixL.toInt() ushr 8) and 0xFF).toByte()
                mixedBytes[byteIdx++] = (mixR.toInt() and 0xFF).toByte()
                mixedBytes[byteIdx++] = ((mixR.toInt() ushr 8) and 0xFF).toByte()
            }

            // Emit real live dBFS telemetry separately for Mic and Internal Audio
            val intRms = if (intGain > 0.001f) sqrt(intSumSq / (FRAMES_PER_CHUNK * 2.0)) else 0.0
            val micRms = if (micGain > 0.001f) sqrt(micSumSq / FRAMES_PER_CHUNK.toDouble()) else 0.0
            onInternalMeter(ampToDb(intRms), ampToDb(intMaxAbs.toDouble()))
            onMicMeter(ampToDb(micRms), ampToDb(micMaxAbs.toDouble()))

            val inputIndex = try {
                encoder.dequeueInputBuffer(10_000L)
            } catch (_: Exception) {
                -1
            }
            if (inputIndex >= 0) {
                val inputBuf = encoder.getInputBuffer(inputIndex)
                inputBuf?.clear()
                inputBuf?.put(mixedBytes)
                val ptsUs = (totalFramesEncoded * 1_000_000L) / SAMPLE_RATE.toLong()
                encoder.queueInputBuffer(inputIndex, 0, mixedBytes.size, ptsUs, 0)
                totalFramesEncoded += FRAMES_PER_CHUNK.toLong()
            }

            drainAudioEncoder(encoder, bufferInfo)
        }

        // Send EOS cleanly so muxer flushes the last AAC frames
        try {
            val eosIndex = encoder.dequeueInputBuffer(10_000L)
            if (eosIndex >= 0) {
                val ptsUs = (totalFramesEncoded * 1_000_000L) / SAMPLE_RATE.toLong()
                encoder.queueInputBuffer(eosIndex, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
        } catch (_: Exception) {
        }
        repeat(10) {
            drainAudioEncoder(encoder, bufferInfo)
        }
        onMicMeter(-60f, -60f)
        onInternalMeter(-60f, -60f)
    }

    private fun drainAudioEncoder(encoder: MediaCodec, bufferInfo: MediaCodec.BufferInfo) {
        while (true) {
            val outIndex = try {
                encoder.dequeueOutputBuffer(bufferInfo, 0L)
            } catch (_: Exception) {
                break
            }
            when {
                outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    synchronized(muxerLock) {
                        if (audioTrackIndex == -1) {
                            audioTrackIndex = muxer?.addTrack(encoder.outputFormat) ?: -1
                            maybeStartMuxerLocked()
                        }
                    }
                }
                outIndex >= 0 -> {
                    val encodedData = encoder.getOutputBuffer(outIndex)
                    if (encodedData != null && bufferInfo.size > 0 &&
                        (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                    ) {
                        synchronized(muxerLock) {
                            if (muxerStarted && audioTrackIndex >= 0) {
                                encodedData.position(bufferInfo.offset)
                                encodedData.limit(bufferInfo.offset + bufferInfo.size)
                                try {
                                    muxer?.writeSampleData(audioTrackIndex, encodedData, bufferInfo)
                                } catch (e: Exception) {
                                    Log.w(TAG, "Audio writeSampleData warning", e)
                                }
                            }
                        }
                    }
                    encoder.releaseOutputBuffer(outIndex, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        break
                    }
                }
            }
        }
    }

    private fun maybeStartMuxerLocked() {
        if (muxerStarted) return
        val videoReady = videoTrackIndex >= 0
        val audioReady = !wantsAnyAudio || audioTrackIndex >= 0
        if (videoReady && audioReady) {
            try {
                muxer?.start()
                muxerStarted = true
                Log.d(TAG, "MediaMuxer started (video=$videoTrackIndex, audio=$audioTrackIndex)")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start MediaMuxer", e)
            }
        }
    }

    private fun ampToDb(amplitude: Double): Float {
        if (amplitude <= 1.0) return -60f
        return (20.0 * log10(amplitude / 32768.0)).toFloat().coerceIn(-60f, 0f)
    }

    companion object {
        private const val TAG = "GamingCaptureEngine"
        private const val SAMPLE_RATE = 44100
        private const val OUTPUT_CHANNELS = 2
        private const val AUDIO_BITRATE = 128_000
        private const val FRAMES_PER_CHUNK = 1024
    }
}
