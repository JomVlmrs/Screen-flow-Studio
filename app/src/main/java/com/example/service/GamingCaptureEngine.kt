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
import android.os.Process
import android.util.Log
import androidx.annotation.RequiresApi
import com.example.data.MicrophoneDetector
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Synchronized dual-stream gaming screen recorder engine (Android 10+ / API 29+).
 *
 * Captures H.264 video from [MediaProjection] and mixes TWO completely independent
 * audio streams in real time into a single stereo AAC track:
 *  1. Internal Game Audio via [AudioPlaybackCaptureConfiguration] (USAGE_GAME, USAGE_MEDIA, USAGE_UNKNOWN)
 *  2. Microphone Audio via [AudioRecord] (routed to the user's selected mic)
 *
 * Synchronization guarantees:
 *  - Uses the device's native output sample rate (48 kHz preferred, 44.1 kHz fallback)
 *    so AudioPlaybackCapture and Microphone run without OS resampling skew.
 *  - Dedicated URGENT_AUDIO blocking reader threads continuously feed bounded ring buffers,
 *    preventing READ_NON_BLOCKING zero-padding gaps, stutter, and progressive drift.
 *  - Shared monotonic recording origin clock aligns the first video frame, first mixed
 *    AAC audio frame, and all pause/resume cycles to 0 ms relative offset.
 *  - Muting or adjusting volume for the microphone NEVER affects internal game audio,
 *    and muting internal game audio NEVER affects the microphone.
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
    private val onInternalMeter: (rmsDb: Float, peakDb: Float) -> Unit = { _, _ -> },
    private val onWriteError: (String) -> Unit = {}
) {
    private val evenWidth = (width.coerceAtLeast(320) and 1.inv())
    private val evenHeight = (height.coerceAtLeast(320) and 1.inv())
    private val sampleRate = selectOptimalSampleRate(context)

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
    private val resetAudioAfterMuxerStart = AtomicBoolean(false)
    private val clearRingsAfterResume = AtomicBoolean(false)
    private val resyncVideoOnResume = AtomicBoolean(false)
    private val writeErrorOccurred = AtomicBoolean(false)

    @Volatile
    private var writtenVideoSamples = 0L

    @Volatile
    private var writtenAudioSamples = 0L

    private val wantsMic = audioSourceMode == 1 || audioSourceMode == 3
    private val wantsInternal = audioSourceMode == 2 || audioSourceMode == 3
    private val wantsAnyAudio = wantsMic || wantsInternal

    private var videoEncoder: MediaCodec? = null
    private var audioEncoder: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var virtualDisplay: VirtualDisplay? = null

    private var internalRecorder: AudioRecord? = null
    private var micRecorder: AudioRecord? = null

    // ~250 ms bounded ring buffers with max ~140 ms queued-latency trimming
    private val internalRing = ShortRingBuffer(
        capacity = (sampleRate / 4) * OUTPUT_CHANNELS,
        maxQueuedSamples = (sampleRate * MAX_RING_LATENCY_MS / 1000) * OUTPUT_CHANNELS,
        trimToSamples = (sampleRate * TRIM_RING_LATENCY_MS / 1000) * OUTPUT_CHANNELS,
        frameSize = OUTPUT_CHANNELS
    )
    private val micRing = ShortRingBuffer(
        capacity = sampleRate / 4,
        maxQueuedSamples = sampleRate * MAX_RING_LATENCY_MS / 1000,
        trimToSamples = sampleRate * TRIM_RING_LATENCY_MS / 1000,
        frameSize = 1
    )

    private val muxerLock = Object()
    @Volatile
    private var muxerStarted = false
    private var videoTrackIndex = -1
    private var audioTrackIndex = -1

    private var videoThread: Thread? = null
    private var audioThread: Thread? = null
    private var internalReaderThread: Thread? = null
    private var micReaderThread: Thread? = null

    // Shared monotonic timeline anchored when MediaMuxer actually starts writing
    @Volatile
    private var recordingOriginNs = 0L

    @Volatile
    private var pauseStartNs = 0L

    @Volatile
    private var totalPausedNs = 0L

    // Video anchor relative to the exact same recordingOriginNs clock
    private var firstVideoRawPtsUs = -1L
    private var firstVideoElapsedUs = 0L
    private var pausedAtFirstVideoNs = 0L
    private var lastVideoPtsUs = -1L
    private var lastAudioPtsUs = -1L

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
            resetAudioAfterMuxerStart.set(false)
            clearRingsAfterResume.set(false)
            resyncVideoOnResume.set(false)
            writeErrorOccurred.set(false)
            writtenVideoSamples = 0L
            writtenAudioSamples = 0L
            recordingOriginNs = 0L
            pauseStartNs = 0L
            totalPausedNs = 0L
            firstVideoRawPtsUs = -1L
            firstVideoElapsedUs = 0L
            pausedAtFirstVideoNs = 0L
            lastVideoPtsUs = -1L
            lastAudioPtsUs = -1L
            internalRing.clear()
            micRing.clear()

            if (wantsAnyAudio) {
                audioEncoder?.start()
                internalRecorder?.startRecording()
                micRecorder?.startRecording()

                if (internalRecorder != null) {
                    internalReaderThread = Thread(
                        { runBlockingReaderLoop(internalRecorder!!, internalRing, "Internal") },
                        "GamingInternalAudioReader"
                    ).apply { start() }
                }
                if (micRecorder != null) {
                    micReaderThread = Thread(
                        { runBlockingReaderLoop(micRecorder!!, micRing, "Mic") },
                        "GamingMicAudioReader"
                    ).apply { start() }
                }

                audioThread = Thread({ runAudioMixerLoop() }, "GamingAudioMixer").apply { start() }
            }

            videoThread = Thread({ runVideoDrainLoop() }, "GamingVideoDrain").apply { start() }
            Log.d(
                TAG,
                "Started synced dual-stream capture ${evenWidth}x${evenHeight}@${frameRate}fps " +
                    "${sampleRate}Hz (internal=${internalRecorder != null}, mic=${micRecorder != null})"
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
            resyncVideoOnResume.set(true)
            clearRingsAfterResume.set(true)
            Log.d(TAG, "Resumed capture")
        }
    }

    fun stopAndRelease(): Boolean {
        val wasRunning = running.getAndSet(false)
        paused.set(false)

        if (wasRunning) {
            try {
                videoEncoder?.signalEndOfInputStream()
            } catch (_: Exception) {
            }
        }

        // Stop AudioRecords first so blocking reader threads exit immediately
        try {
            if (internalRecorder?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                internalRecorder?.stop()
            }
        } catch (_: Exception) {
        }
        try {
            if (micRecorder?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                micRecorder?.stop()
            }
        } catch (_: Exception) {
        }

        try {
            internalReaderThread?.join(1000L)
        } catch (_: InterruptedException) {
        }
        try {
            micReaderThread?.join(1000L)
        } catch (_: InterruptedException) {
        }
        try {
            audioThread?.join(1500L)
        } catch (_: InterruptedException) {
        }
        try {
            videoThread?.join(2000L)
        } catch (_: InterruptedException) {
        }
        internalReaderThread = null
        micReaderThread = null
        audioThread = null
        videoThread = null

        try {
            internalRecorder?.release()
        } catch (_: Exception) {
        }
        internalRecorder = null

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

        var muxerCleanStop = false
        synchronized(muxerLock) {
            if (muxerStarted && writtenVideoSamples > 0L && !writeErrorOccurred.get()) {
                try {
                    muxer?.stop()
                    muxerCleanStop = true
                } catch (e: Exception) {
                    Log.w(TAG, "Muxer stop warning", e)
                    muxerCleanStop = false
                }
            } else if (muxerStarted) {
                Log.w(
                    TAG,
                    "Skipped muxer.stop() (videoSamples=$writtenVideoSamples, writeError=${writeErrorOccurred.get()})"
                )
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
        return muxerCleanStop && writtenVideoSamples > 0L
    }

    private fun setupVideoEncoder() {
        val primaryFormat = MediaFormat.createVideoFormat(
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
            setInteger(
                MediaFormat.KEY_BITRATE_MODE,
                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
            )
            setInteger(MediaFormat.KEY_OPERATING_RATE, frameRate)
            setInteger(MediaFormat.KEY_PRIORITY, 0) // Real-time encoder priority for smooth game FPS
            // Repeat last frame during static screens/menus so MediaMuxer starts immediately
            // and video track duration matches audio continuously without drift.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)
            // Disable B-frames so decode order equals presentation order (zero reordering skew)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            }
        }
        videoEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
            try {
                configure(primaryFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            } catch (e: Exception) {
                Log.w(TAG, "Retrying video encoder config with safe gaming defaults", e)
                val safeFormat = MediaFormat.createVideoFormat(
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
                    setInteger(MediaFormat.KEY_OPERATING_RATE, frameRate)
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                    setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)
                }
                try {
                    configure(safeFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                } catch (e2: Exception) {
                    Log.w(TAG, "Retrying video encoder config with baseline parameters", e2)
                    val baselineFormat = MediaFormat.createVideoFormat(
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
                    configure(baselineFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun setupAudioEncoderAndRecorders() {
        val audioFormat = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            sampleRate,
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
                    sampleRate,
                    AudioFormat.CHANNEL_IN_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(FRAMES_PER_CHUNK * OUTPUT_CHANNELS * 2)

                val recFormat = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    .build()

                val recorder = AudioRecord.Builder()
                    .setAudioPlaybackCaptureConfig(config)
                    .setAudioFormat(recFormat)
                    .setBufferSizeInBytes(max(minInternalBuf * 4, FRAMES_PER_CHUNK * OUTPUT_CHANNELS * 2 * 8))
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
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(FRAMES_PER_CHUNK * 2)

                val recorder = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    max(minMicBuf * 4, FRAMES_PER_CHUNK * 2 * 8)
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

    /**
     * Dedicated real-time blocking reader loop for a single AudioRecord stream.
     * Prevents partial non-blocking reads from inserting zero-padding gaps or drift.
     */
    private fun runBlockingReaderLoop(
        recorder: AudioRecord,
        ring: ShortRingBuffer,
        label: String
    ) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        } catch (_: Exception) {
        }
        val readBuf = ShortArray(READ_CHUNK_SAMPLES)
        while (running.get()) {
            val read = try {
                recorder.read(readBuf, 0, readBuf.size, AudioRecord.READ_BLOCKING)
            } catch (e: Exception) {
                Log.w(TAG, "$label AudioRecord read stopped", e)
                break
            }
            if (read > 0) {
                if (muxerStarted && !paused.get()) {
                    ring.write(readBuf, read)
                }
            } else if (read < 0) {
                if (!running.get()) break
                try {
                    Thread.sleep(5L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun runVideoDrainLoop() {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
        } catch (_: Exception) {
        }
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
                        synchronized(muxerLock) {
                            if (muxerStarted && videoTrackIndex >= 0 && recordingOriginNs > 0L) {
                                val rawPtsUs = bufferInfo.presentationTimeUs
                                val currentPausedNs = totalPausedNs
                                val currentElapsedUs =
                                    ((System.nanoTime() - recordingOriginNs - currentPausedNs) / 1000L)
                                        .coerceAtLeast(0L)

                                if (firstVideoRawPtsUs < 0L || resyncVideoOnResume.compareAndSet(true, false)) {
                                    firstVideoRawPtsUs = rawPtsUs
                                    firstVideoElapsedUs = max(currentElapsedUs, lastVideoPtsUs + 1L)
                                    pausedAtFirstVideoNs = currentPausedNs
                                }

                                val deltaVideoUs = (rawPtsUs - firstVideoRawPtsUs) -
                                    ((currentPausedNs - pausedAtFirstVideoNs) / 1000L)
                                var adjustedPtsUs = (firstVideoElapsedUs + deltaVideoUs)
                                    .coerceAtLeast(0L)

                                if (adjustedPtsUs <= lastVideoPtsUs) {
                                    adjustedPtsUs = lastVideoPtsUs + 1L
                                }
                                lastVideoPtsUs = adjustedPtsUs
                                bufferInfo.presentationTimeUs = adjustedPtsUs

                                encodedData.position(bufferInfo.offset)
                                encodedData.limit(bufferInfo.offset + bufferInfo.size)
                                try {
                                    muxer?.writeSampleData(videoTrackIndex, encodedData, bufferInfo)
                                    writtenVideoSamples++
                                } catch (e: Exception) {
                                    Log.e(TAG, "Video writeSampleData failed", e)
                                    if (writeErrorOccurred.compareAndSet(false, true)) {
                                        onWriteError("Video write error — stopping safely")
                                    }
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
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        } catch (_: Exception) {
        }
        val encoder = audioEncoder ?: return
        val bufferInfo = MediaCodec.BufferInfo()
        val internalShorts = ShortArray(FRAMES_PER_CHUNK * OUTPUT_CHANNELS)
        val micShorts = ShortArray(FRAMES_PER_CHUNK)
        val mixedBytes = ByteArray(FRAMES_PER_CHUNK * OUTPUT_CHANNELS * 2)
        val silenceBytes = ByteArray(FRAMES_PER_CHUNK * OUTPUT_CHANNELS * 2)

        var warmupFramesSent = 0L
        var totalFramesEncoded = 0L

        while (running.get()) {
            // Step 1: Before MediaMuxer starts, feed silent warmup frames solely to trigger
            // INFO_OUTPUT_FORMAT_CHANGED on the AAC encoder. These frames use PTS < WARMUP_BASE_US
            // and are cleanly discarded in drainAudioEncoder() so zero stale audio enters the MP4.
            if (!muxerStarted) {
                val inputIndex = try {
                    encoder.dequeueInputBuffer(10_000L)
                } catch (_: Exception) {
                    -1
                }
                if (inputIndex >= 0 && warmupFramesSent < 8L) {
                    val inputBuf = encoder.getInputBuffer(inputIndex)
                    inputBuf?.clear()
                    inputBuf?.put(silenceBytes)
                    val warmupPtsUs = (warmupFramesSent * 1_000_000L) / sampleRate.toLong()
                    encoder.queueInputBuffer(inputIndex, 0, silenceBytes.size, warmupPtsUs, 0)
                    warmupFramesSent += FRAMES_PER_CHUNK.toLong()
                }
                drainAudioEncoder(encoder, bufferInfo)
                try {
                    Thread.sleep(10L)
                } catch (_: InterruptedException) {
                    break
                }
                continue
            }

            // Step 2: Reset timeline cleanly the exact moment MediaMuxer starts
            if (resetAudioAfterMuxerStart.compareAndSet(true, false)) {
                internalRing.clear()
                micRing.clear()
                totalFramesEncoded = 0L
                lastAudioPtsUs = -1L
            }

            if (paused.get()) {
                onMicMeter(-60f, -60f)
                onInternalMeter(-60f, -60f)
                drainAudioEncoder(encoder, bufferInfo)
                try {
                    Thread.sleep(15L)
                } catch (_: InterruptedException) {
                    break
                }
                continue
            }

            if (clearRingsAfterResume.compareAndSet(true, false)) {
                internalRing.clear()
                micRing.clear()
            }

            // Step 3: Pace strictly against the shared monotonic recordingOriginNs clock.
            // Wait until a full chunk duration has elapsed so both blocking readers have
            // filled a complete 1024-frame chunk before encoding each AAC frame.
            val elapsedUs = ((System.nanoTime() - recordingOriginNs - totalPausedNs) / 1000L)
                .coerceAtLeast(0L)
            val nextChunkEndUs = ((totalFramesEncoded + FRAMES_PER_CHUNK.toLong()) * 1_000_000L) / sampleRate.toLong()
            val behindUs = elapsedUs - nextChunkEndUs

            if (behindUs < 0L) {
                val sleepMs = ((-behindUs) / 1000L).coerceIn(1L, 12L)
                drainAudioEncoder(encoder, bufferInfo)
                try {
                    Thread.sleep(sleepMs)
                } catch (_: InterruptedException) {
                    break
                }
                continue
            }

            // If severely behind (> 250 ms, e.g., extreme CPU stall), realign timeline
            // to the video/wall clock so audio never stays permanently out of sync
            if (behindUs > MAX_AUDIO_DRIFT_US) {
                val targetFrames = (elapsedUs * sampleRate.toLong()) / 1_000_000L
                totalFramesEncoded = targetFrames
                internalRing.clear()
                micRing.clear()
            }

            val intRead = if (internalRecorder != null) {
                internalRing.readAlignedChunk(internalShorts, FRAMES_PER_CHUNK)
            } else {
                0
            }
            val micRead = if (micRecorder != null) {
                micRing.readAlignedChunk(micShorts, FRAMES_PER_CHUNK)
            } else {
                0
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

                val rawIntL = if (leftIdx < intRead) internalShorts[leftIdx].toInt() else 0
                val rawIntR = if (rightIdx < intRead) internalShorts[rightIdx].toInt() else 0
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

                val mixL = (intL + mic).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                val mixR = (intR + mic).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()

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
                val ptsUs = WARMUP_BASE_US + (totalFramesEncoded * 1_000_000L) / sampleRate.toLong()
                encoder.queueInputBuffer(inputIndex, 0, mixedBytes.size, ptsUs, 0)
                totalFramesEncoded += FRAMES_PER_CHUNK.toLong()
            }

            drainAudioEncoder(encoder, bufferInfo)
        }

        // Send EOS cleanly so muxer flushes the last AAC frames
        try {
            val eosIndex = encoder.dequeueInputBuffer(10_000L)
            if (eosIndex >= 0) {
                val ptsUs = WARMUP_BASE_US + (totalFramesEncoded * 1_000_000L) / sampleRate.toLong()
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
                    val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    val rawPtsUs = bufferInfo.presentationTimeUs
                    if (encodedData != null && bufferInfo.size > 0 && !isConfig &&
                        rawPtsUs >= WARMUP_BASE_US
                    ) {
                        synchronized(muxerLock) {
                            if (muxerStarted && audioTrackIndex >= 0) {
                                var adjustedPtsUs = (rawPtsUs - WARMUP_BASE_US).coerceAtLeast(0L)
                                if (adjustedPtsUs <= lastAudioPtsUs) {
                                    adjustedPtsUs = lastAudioPtsUs + 1L
                                }
                                lastAudioPtsUs = adjustedPtsUs
                                bufferInfo.presentationTimeUs = adjustedPtsUs

                                encodedData.position(bufferInfo.offset)
                                encodedData.limit(bufferInfo.offset + bufferInfo.size)
                                try {
                                    muxer?.writeSampleData(audioTrackIndex, encodedData, bufferInfo)
                                    writtenAudioSamples++
                                } catch (e: Exception) {
                                    Log.e(TAG, "Audio writeSampleData failed", e)
                                    if (writeErrorOccurred.compareAndSet(false, true)) {
                                        onWriteError("Audio write error — stopping safely")
                                    }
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
                recordingOriginNs = System.nanoTime()
                totalPausedNs = 0L
                pauseStartNs = 0L
                firstVideoRawPtsUs = -1L
                firstVideoElapsedUs = 0L
                pausedAtFirstVideoNs = 0L
                lastVideoPtsUs = -1L
                lastAudioPtsUs = -1L
                resetAudioAfterMuxerStart.set(true)
                muxerStarted = true
                Log.d(TAG, "MediaMuxer started & clocks synced (video=$videoTrackIndex, audio=$audioTrackIndex)")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start MediaMuxer", e)
            }
        }
    }

    private fun ampToDb(amplitude: Double): Float {
        if (amplitude <= 1.0) return -60f
        return (20.0 * log10(amplitude / 32768.0)).toFloat().coerceIn(-60f, 0f)
    }

    /**
     * Thread-safe bounded PCM short ring buffer with overflow trimming
     * so mic and internal audio stay tightly locked with bounded latency.
     */
    private class ShortRingBuffer(
        private val capacity: Int,
        private val maxQueuedSamples: Int,
        private val trimToSamples: Int,
        private val frameSize: Int = 1
    ) {
        private val data = ShortArray(capacity)
        private var readPos = 0
        private var writePos = 0
        private var count = 0

        @Synchronized
        fun write(src: ShortArray, length: Int) {
            val alignedLen = length - (length % frameSize)
            if (alignedLen <= 0) return
            val len = min(alignedLen, capacity - (capacity % frameSize))
            val startOffset = alignedLen - len
            if (count + len > maxQueuedSamples) {
                var drop = (count + len - trimToSamples).coerceIn(0, count)
                drop -= (drop % frameSize)
                readPos = (readPos + drop) % capacity
                count -= drop
            }
            for (i in 0 until len) {
                data[writePos] = src[startOffset + i]
                writePos = (writePos + 1) % capacity
                if (count < capacity) {
                    count++
                } else {
                    readPos = (readPos + 1) % capacity
                }
            }
        }

        @Synchronized
        fun read(dst: ShortArray, requested: Int): Int {
            var toRead = min(min(requested, dst.size), count)
            toRead -= (toRead % frameSize)
            for (i in 0 until toRead) {
                dst[i] = data[readPos]
                readPos = (readPos + 1) % capacity
            }
            count -= toRead
            return toRead
        }

        /**
         * Reads [targetFrames] full frames into [dst], smoothly compensating for small
         * hardware clock crystal skew (+/- a few samples) via linear frame interpolation
         * instead of zero-padding clicks or dropping large audio chunks.
         */
        @Synchronized
        fun readAlignedChunk(dst: ShortArray, targetFrames: Int): Int {
            val availableFrames = count / frameSize
            if (availableFrames <= 0) return 0

            val targetQueueFrames = targetFrames * 2
            val consumeFrames = when {
                // Fast hardware clock building up extra queue: gently absorb 1..4 extra frames
                availableFrames > targetFrames + targetQueueFrames -> {
                    val excess = availableFrames - (targetFrames + targetQueueFrames)
                    (targetFrames + min(8, max(1, excess / 4))).coerceAtMost(availableFrames)
                }
                // Exact nominal chunk ready
                availableFrames >= targetFrames -> targetFrames
                // Slight clock lag: smoothly stretch >=75% chunk without clicks or dropouts
                availableFrames >= (targetFrames * 3) / 4 -> availableFrames
                // Genuine brief stream startup/silence gap: deliver raw frames
                else -> availableFrames
            }

            if (consumeFrames == targetFrames) {
                return read(dst, targetFrames * frameSize)
            }

            // Copy consumeFrames directly from ring into scratch tail, or resample in-place
            val temp = ShortArray(consumeFrames * frameSize)
            for (i in 0 until consumeFrames * frameSize) {
                temp[i] = data[readPos]
                readPos = (readPos + 1) % capacity
            }
            count -= consumeFrames * frameSize

            if (consumeFrames < (targetFrames * 3) / 4) {
                System.arraycopy(temp, 0, dst, 0, temp.size)
                return temp.size
            }

            // Smooth linear interpolation from consumeFrames -> targetFrames per channel
            val srcMax = (consumeFrames - 1).coerceAtLeast(1)
            val dstMax = (targetFrames - 1).coerceAtLeast(1)
            for (f in 0 until targetFrames) {
                val srcPos = (f.toFloat() * srcMax) / dstMax
                val idx0 = srcPos.toInt().coerceIn(0, srcMax)
                val idx1 = (idx0 + 1).coerceAtMost(srcMax)
                val frac = srcPos - idx0
                for (ch in 0 until frameSize) {
                    val s0 = temp[idx0 * frameSize + ch].toFloat()
                    val s1 = temp[idx1 * frameSize + ch].toFloat()
                    dst[f * frameSize + ch] = (s0 + (s1 - s0) * frac)
                        .toInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                        .toShort()
                }
            }
            return targetFrames * frameSize
        }

        @Synchronized
        fun clear() {
            readPos = 0
            writePos = 0
            count = 0
        }
    }

    companion object {
        private const val TAG = "GamingCaptureEngine"
        private const val OUTPUT_CHANNELS = 2
        private const val AUDIO_BITRATE = 128_000
        private const val FRAMES_PER_CHUNK = 1024
        private const val READ_CHUNK_SAMPLES = 512
        private const val MAX_RING_LATENCY_MS = 110
        private const val TRIM_RING_LATENCY_MS = 50
        private const val MAX_AUDIO_DRIFT_US = 120_000L
        private const val WARMUP_BASE_US = 10_000_000L

        private fun selectOptimalSampleRate(context: Context): Int {
            return try {
                val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                val nativeRate = audioManager
                    ?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
                    ?.toIntOrNull() ?: 48000
                val preferred = if (nativeRate == 48000 || nativeRate == 44100) nativeRate else 48000
                val minBuf = AudioRecord.getMinBufferSize(
                    preferred,
                    AudioFormat.CHANNEL_IN_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                if (minBuf > 0) preferred else 44100
            } catch (_: Exception) {
                44100
            }
        }
    }
}
