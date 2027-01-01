package com.example.service

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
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
import com.example.audio.MicDspProcessor
import com.example.audio.MicFilterParams
import com.example.audio.volumeSliderToGain
import com.example.data.MicrophoneDetector
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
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
    private val audioBitrateBps: Int = AUDIO_BITRATE,
    private val keyframeIntervalSec: Int = 2,
    private val audioSourceMode: Int, // 0: Muted, 1: Mic, 2: Internal, 3: Both
    private val preferredMicDeviceId: Int,
    initialMicMuted: Boolean,
    initialInternalMuted: Boolean,
    initialMicVolume: Float,
    initialInternalVolume: Float,
    initialMicFilters: MicFilterParams = MicFilterParams(),
    private val onMicMeter: (rmsDb: Float, peakDb: Float) -> Unit = { _, _ -> },
    private val onInternalMeter: (rmsDb: Float, peakDb: Float) -> Unit = { _, _ -> },
    private val onWriteError: (String) -> Unit = {}
) {
    private val resolvedAudioBitrate = audioBitrateBps.coerceIn(96_000, 256_000)
    private val resolvedKeyframeSec = keyframeIntervalSec.coerceIn(1, 4)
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

    @Volatile
    var micFilters: MicFilterParams = initialMicFilters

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
    private var micCaptureSampleRate: Int = sampleRate
    private var micInputChannels: Int = 1
    private var scoRoutingActive: Boolean = false

    // ~500 ms bounded ring buffers absorb Bluetooth A2DP / wireless bursts without buzzing or drift
    private val internalRing = ShortRingBuffer(
        capacity = (sampleRate / 2) * OUTPUT_CHANNELS,
        maxQueuedSamples = (sampleRate * MAX_RING_LATENCY_MS / 1000) * OUTPUT_CHANNELS,
        trimToSamples = (sampleRate * TRIM_RING_LATENCY_MS / 1000) * OUTPUT_CHANNELS,
        frameSize = OUTPUT_CHANNELS
    )
    private val micRing = ShortRingBuffer(
        capacity = sampleRate / 2,
        maxQueuedSamples = sampleRate * MAX_RING_LATENCY_MS / 1000,
        trimToSamples = sampleRate * TRIM_RING_LATENCY_MS / 1000,
        frameSize = 1
    )

    @Volatile
    private var lastInternalDataNs: Long = 0L

    @Volatile
    private var lastMicDataNs: Long = 0L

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
            lastInternalDataNs = 0L
            lastMicDataNs = 0L
            internalRing.clear()
            micRing.clear()

            if (wantsAnyAudio) {
                audioEncoder?.start()
                internalRecorder?.startRecording()
                micRecorder?.startRecording()

                if (internalRecorder != null) {
                    internalReaderThread = Thread(
                        { runInternalReaderLoop(internalRecorder!!) },
                        "GamingInternalAudioReader"
                    ).apply { start() }
                }
                if (micRecorder != null) {
                    micReaderThread = Thread(
                        { runMicReaderLoop(micRecorder!!, micInputChannels, micCaptureSampleRate) },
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
        releaseBluetoothScoRoutingIfActive()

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
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, resolvedKeyframeSec)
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
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, resolvedKeyframeSec)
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
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, resolvedKeyframeSec)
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
            setInteger(MediaFormat.KEY_BIT_RATE, resolvedAudioBitrate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, FRAMES_PER_CHUNK * OUTPUT_CHANNELS * 2 * 2)
        }
        audioEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
            try {
                configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            } catch (e: Exception) {
                Log.w(TAG, "Retrying audio encoder config without KEY_MAX_INPUT_SIZE", e)
                val safeAudioFormat = MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_AAC,
                    sampleRate,
                    OUTPUT_CHANNELS
                ).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, resolvedAudioBitrate)
                }
                configure(safeAudioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
        }

        // 1. Separate INTERNAL GAME AUDIO stream via AudioPlaybackCaptureConfiguration
        if (wantsInternal) {
            try {
                val config = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .excludeUid(Process.myUid())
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
                    .setBufferSizeInBytes(max(minInternalBuf * 6, FRAMES_PER_CHUNK * OUTPUT_CHANNELS * 2 * 12))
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

        // 2. Separate MICROPHONE stream via AudioRecord (never steals Bluetooth A2DP or 2.4 GHz Wi-Fi!)
        if (wantsMic) {
            try {
                val audioManager =
                    context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val explicitMic = if (preferredMicDeviceId > 0) {
                    MicrophoneDetector.findDeviceById(audioManager, preferredMicDeviceId)
                } else {
                    null
                }
                // Keep Both (Internal + Mic) sessions off Classic BT SCO & BLE headset mic mode so
                // wireless headphones stay crisp A2DP stereo and 2.4 GHz Wi-Fi stays interference-free;
                // only allow wireless headset mics on explicit Mic-only voiceover.
                val isWirelessMicType = explicitMic != null && (
                    explicitMic.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        explicitMic.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                    )
                val chosenMic = when {
                    explicitMic == null -> MicrophoneDetector.findPreferredNonWirelessDevice(audioManager)
                    wantsInternal && isWirelessMicType -> {
                        MicrophoneDetector.findPreferredNonWirelessDevice(audioManager) ?: explicitMic
                    }
                    else -> explicitMic
                }
                val isBluetoothSco = !wantsInternal && chosenMic?.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                val isBleHeadset = !wantsInternal && chosenMic?.type == AudioDeviceInfo.TYPE_BLE_HEADSET

                if (isBluetoothSco && chosenMic != null) {
                    activateBluetoothScoRouting(audioManager, chosenMic)
                }

                val desiredRate = MicrophoneDetector.pickBestHardwareSampleRate(chosenMic, sampleRate)
                val desiredChannels = if (isBleHeadset && (chosenMic?.channelCounts?.any { it >= 2 } == true)) {
                    2
                } else {
                    1
                }
                val channelMask = if (desiredChannels == 2) {
                    AudioFormat.CHANNEL_IN_STEREO
                } else {
                    AudioFormat.CHANNEL_IN_MONO
                }

                var minMicBuf = AudioRecord.getMinBufferSize(
                    desiredRate,
                    channelMask,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                val resolvedRate: Int
                val resolvedChannels: Int
                val resolvedMask: Int
                if (minMicBuf > 0) {
                    resolvedRate = desiredRate
                    resolvedChannels = desiredChannels
                    resolvedMask = channelMask
                } else {
                    resolvedRate = sampleRate
                    resolvedChannels = 1
                    resolvedMask = AudioFormat.CHANNEL_IN_MONO
                    minMicBuf = AudioRecord.getMinBufferSize(
                        resolvedRate,
                        resolvedMask,
                        AudioFormat.ENCODING_PCM_16BIT
                    ).coerceAtLeast(FRAMES_PER_CHUNK * 2)
                }

                micCaptureSampleRate = resolvedRate
                micInputChannels = resolvedChannels

                val bufBytes = max(minMicBuf * 6, FRAMES_PER_CHUNK * resolvedChannels * 2 * 10)
                // VOICE_RECOGNITION disables aggressive vendor AGC gain-pumping that amplifies electrical/RF buzz
                val primarySource = if (isBluetoothSco) {
                    MediaRecorder.AudioSource.MIC
                } else {
                    MediaRecorder.AudioSource.VOICE_RECOGNITION
                }
                var recorder = AudioRecord(
                    primarySource,
                    resolvedRate,
                    resolvedMask,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufBytes
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED && primarySource != MediaRecorder.AudioSource.MIC) {
                    recorder.release()
                    recorder = AudioRecord(
                        MediaRecorder.AudioSource.MIC,
                        resolvedRate,
                        resolvedMask,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufBytes
                    )
                }
                if (recorder.state == AudioRecord.STATE_INITIALIZED) {
                    if (chosenMic != null) {
                        try {
                            recorder.setPreferredDevice(chosenMic)
                        } catch (e: Exception) {
                            Log.w(TAG, "Could not route preferred mic for recording", e)
                        }
                    }
                    micRecorder = recorder
                } else {
                    recorder.release()
                    releaseBluetoothScoRoutingIfActive()
                    Log.w(TAG, "Mic AudioRecord failed to initialize")
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "RECORD_AUDIO permission missing for mic capture", e)
            } catch (e: Exception) {
                releaseBluetoothScoRoutingIfActive()
                Log.w(TAG, "Microphone capture unavailable", e)
            }
        }
    }

    private fun activateBluetoothScoRouting(audioManager: AudioManager, scoDevice: AudioDeviceInfo) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val target = audioManager.availableCommunicationDevices
                    .firstOrNull { it.id == scoDevice.id || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                if (target != null && audioManager.setCommunicationDevice(target)) {
                    scoRoutingActive = true
                }
            } else {
                @Suppress("DEPRECATION")
                audioManager.startBluetoothSco()
                @Suppress("DEPRECATION")
                audioManager.isBluetoothScoOn = true
                scoRoutingActive = true
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not activate Bluetooth SCO routing", e)
        }
    }

    private fun releaseBluetoothScoRoutingIfActive() {
        if (!scoRoutingActive) return
        scoRoutingActive = false
        try {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                audioManager.isBluetoothScoOn = false
                @Suppress("DEPRECATION")
                audioManager.stopBluetoothSco()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not clear Bluetooth SCO routing", e)
        }
    }

    /**
     * Dedicated URGENT_AUDIO reader loop for internal game audio playback capture.
     * Enlarged ring buffer + burst timestamps prevent 25–47 Hz buzz over Bluetooth A2DP headphones.
     */
    private fun runInternalReaderLoop(recorder: AudioRecord) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        } catch (_: Exception) {
        }
        val readBuf = ShortArray(READ_CHUNK_FRAMES * OUTPUT_CHANNELS)
        while (running.get()) {
            val read = try {
                recorder.read(readBuf, 0, readBuf.size, AudioRecord.READ_BLOCKING)
            } catch (e: Exception) {
                Log.w(TAG, "Internal AudioRecord read stopped", e)
                break
            }
            if (read > 0) {
                lastInternalDataNs = System.nanoTime()
                if (muxerStarted && !paused.get()) {
                    internalRing.write(readBuf, read)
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

    /**
     * Dedicated AUDIO reader loop for microphone capture.
     * Downmixes stereo BLE mics cleanly to mono and performs phase-continuous linear
     * resampling if the mic hardware operates at 8/16/32 kHz instead of [sampleRate].
     */
    private fun runMicReaderLoop(
        recorder: AudioRecord,
        inputChannels: Int,
        sourceRate: Int
    ) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        } catch (_: Exception) {
        }
        val readBuf = ShortArray(READ_CHUNK_FRAMES * inputChannels)
        val monoBuf = ShortArray(READ_CHUNK_FRAMES)
        var resampledBuf = ShortArray(READ_CHUNK_FRAMES * 6)
        var resamplePhase = 0.0
        var prevSample = 0f
        val needsResample = sourceRate != sampleRate && sourceRate > 0

        while (running.get()) {
            val read = try {
                recorder.read(readBuf, 0, readBuf.size, AudioRecord.READ_BLOCKING)
            } catch (e: Exception) {
                Log.w(TAG, "Mic AudioRecord read stopped", e)
                break
            }
            if (read > 0) {
                lastMicDataNs = System.nanoTime()
                if (!muxerStarted || paused.get()) {
                    resamplePhase = 0.0
                    prevSample = 0f
                    continue
                }

                val inFrames = if (inputChannels == 2) read / 2 else read
                if (inFrames <= 0) continue

                if (inputChannels == 2) {
                    for (f in 0 until inFrames) {
                        monoBuf[f] = ((readBuf[f * 2].toInt() + readBuf[f * 2 + 1].toInt()) / 2).toShort()
                    }
                } else {
                    System.arraycopy(readBuf, 0, monoBuf, 0, inFrames)
                }

                if (!needsResample) {
                    micRing.write(monoBuf, inFrames)
                } else {
                    val ratio = sourceRate.toDouble() / sampleRate.toDouble()
                    val maxOut = ((inFrames / ratio).toInt() + 16).coerceAtLeast(inFrames)
                    if (resampledBuf.size < maxOut) {
                        resampledBuf = ShortArray(maxOut)
                    }
                    var outCount = 0
                    while (resamplePhase < inFrames.toDouble() - 1.0 && outCount < resampledBuf.size) {
                        // Use floor() so negative phase (-0.5) properly maps to prevSample instead of truncating to 0
                        val idx = floor(resamplePhase).toInt()
                        val frac = (resamplePhase - idx.toDouble()).toFloat()
                        val s0 = when {
                            idx < 0 -> prevSample
                            idx >= inFrames -> monoBuf[inFrames - 1].toFloat()
                            else -> monoBuf[idx].toFloat()
                        }
                        val nextIdx = idx + 1
                        val s1 = when {
                            nextIdx < 0 -> prevSample
                            nextIdx >= inFrames -> monoBuf[inFrames - 1].toFloat()
                            else -> monoBuf[nextIdx].toFloat()
                        }
                        resampledBuf[outCount++] = (s0 + (s1 - s0) * frac)
                            .toInt()
                            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                            .toShort()
                        resamplePhase += ratio
                    }
                    resamplePhase -= inFrames.toDouble()
                    prevSample = monoBuf[inFrames - 1].toFloat()
                    if (outCount > 0) {
                        micRing.write(resampledBuf, outCount)
                    }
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
            Process.setThreadPriority(Process.THREAD_PRIORITY_MORE_FAVORABLE)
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
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        } catch (_: Exception) {
        }
        val encoder = audioEncoder ?: return
        val bufferInfo = MediaCodec.BufferInfo()
        val internalShorts = ShortArray(FRAMES_PER_CHUNK * OUTPUT_CHANNELS)
        val micShorts = ShortArray(FRAMES_PER_CHUNK)
        val mixedBytes = ByteArray(FRAMES_PER_CHUNK * OUTPUT_CHANNELS * 2)
        val silenceBytes = ByteArray(FRAMES_PER_CHUNK * OUTPUT_CHANNELS * 2)

        val micDsp = MicDspProcessor(sampleRate)
        val gainRampCoeff = (1.0 - exp(-1.0 / (sampleRate * 0.005))).toFloat() // ~5 ms click-free ramp
        var smoothedIntGain = if (internalMuted) 0f else volumeSliderToGain(internalVolume)
        var smoothedMicGain = if (micMuted) 0f else volumeSliderToGain(micVolume)
        var warmupFramesSent = 0L
        var totalFramesEncoded = 0L
        var micWasStarved = false
        var intWasStarved = false
        var prevIntL = 0f
        var prevIntR = 0f
        var prevMicRaw = 0f

        while (running.get()) {
            // Step 1: Before MediaMuxer starts, feed silent warmup frames solely to trigger
            // INFO_OUTPUT_FORMAT_CHANGED on the AAC encoder. These frames use PTS < WARMUP_BASE_US
            // and are cleanly discarded in drainAudioEncoder() so zero stale audio enters the MP4.
            if (!muxerStarted) {
                drainAudioEncoder(encoder, bufferInfo)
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
                micDsp.reset()
                micWasStarved = false
                intWasStarved = false
                prevIntL = 0f
                prevIntR = 0f
                prevMicRaw = 0f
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
                micDsp.reset()
                micWasStarved = false
                intWasStarved = false
                prevIntL = 0f
                prevIntR = 0f
                prevMicRaw = 0f
            }

            // Step 3: Pace against recordingOriginNs PLUS a 100 ms jitter cushion so Bluetooth A2DP
            // packet bursts never starve the ring, while PTS stays at 0 ms relative to video!
            val elapsedUs = ((System.nanoTime() - recordingOriginNs - totalPausedNs) / 1000L)
                .coerceAtLeast(0L)
            val chunkEndUs = ((totalFramesEncoded + FRAMES_PER_CHUNK.toLong()) * 1_000_000L) / sampleRate.toLong()
            val encodeThresholdUs = AUDIO_JITTER_CUSHION_US + chunkEndUs
            val behindUs = elapsedUs - encodeThresholdUs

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

            // Wait smoothly for active streams to accumulate a FULL 1024-frame chunk so we
            // NEVER insert periodic 21.3 ms silence holes (which sound like 10–40 Hz buzzing)!
            val checkNowNs = System.nanoTime()
            val intRecentlyActive = internalRecorder != null && (checkNowNs - lastInternalDataNs) < 220_000_000L
            val micRecentlyActive = micRecorder != null && (checkNowNs - lastMicDataNs) < 220_000_000L
            val intHasFullChunk = !intRecentlyActive || internalRing.availableFrames() >= FRAMES_PER_CHUNK
            val micHasFullChunk = !micRecentlyActive || micRing.availableFrames() >= FRAMES_PER_CHUNK
            if ((!intHasFullChunk || !micHasFullChunk) && behindUs < MAX_AUDIO_DRIFT_US) {
                drainAudioEncoder(encoder, bufferInfo)
                try {
                    Thread.sleep(4L)
                } catch (_: InterruptedException) {
                    break
                }
                continue
            }

            val updatedNowNs = System.nanoTime()
            val updatedElapsedUs = ((updatedNowNs - recordingOriginNs - totalPausedNs) / 1000L)
                .coerceAtLeast(0L)
            if (updatedElapsedUs - encodeThresholdUs > MAX_AUDIO_DRIFT_US) {
                val targetFrames = ((updatedElapsedUs - AUDIO_JITTER_CUSHION_US).coerceAtLeast(0L) * sampleRate.toLong()) / 1_000_000L
                totalFramesEncoded = targetFrames
                internalRing.clear()
                micRing.clear()
                micDsp.reset()
                prevIntL = 0f
                prevIntR = 0f
                prevMicRaw = 0f
                micWasStarved = true
                intWasStarved = true
            }

            // Read ONLY full 1024-frame chunks while active; drain a partial tail ONLY if a stream
            // has genuinely gone silent (> 220 ms idle) so partial chunks never corrupt stream phase.
            val intRead = when {
                internalRecorder == null -> 0
                internalRing.availableFrames() >= FRAMES_PER_CHUNK ->
                    internalRing.read(internalShorts, FRAMES_PER_CHUNK * OUTPUT_CHANNELS)
                (updatedNowNs - lastInternalDataNs) > 220_000_000L ->
                    internalRing.readExactOrTail(internalShorts, FRAMES_PER_CHUNK)
                else -> 0
            }
            val micRead = when {
                micRecorder == null -> 0
                micRing.availableFrames() >= FRAMES_PER_CHUNK ->
                    micRing.read(micShorts, FRAMES_PER_CHUNK)
                (updatedNowNs - lastMicDataNs) > 220_000_000L ->
                    micRing.readExactOrTail(micShorts, FRAMES_PER_CHUNK)
                else -> 0
            }

            val intAvailableFrames = intRead / OUTPUT_CHANNELS
            val micAvailableFrames = micRead

            // Smooth cosine edge fades prevent clicks/buzz whenever a silent pause begins or ends
            if (intAvailableFrames in 1 until FRAMES_PER_CHUNK) {
                applyFadeOut(internalShorts, intAvailableFrames, OUTPUT_CHANNELS, min(128, intAvailableFrames))
                intWasStarved = true
            } else if (intAvailableFrames == 0) {
                intWasStarved = true
            } else if (intWasStarved) {
                applyFadeIn(internalShorts, OUTPUT_CHANNELS, 128)
                intWasStarved = false
            }

            if (micAvailableFrames in 1 until FRAMES_PER_CHUNK) {
                applyFadeOut(micShorts, micAvailableFrames, 1, min(128, micAvailableFrames))
                micWasStarved = true
            } else if (micAvailableFrames == 0) {
                micWasStarved = true
            } else if (micWasStarved) {
                applyFadeIn(micShorts, 1, 128)
                micWasStarved = false
            }

            val intMutedNow = internalMuted
            val micMutedNow = micMuted
            val targetIntGain = if (intMutedNow) 0f else volumeSliderToGain(internalVolume)
            val targetMicGain = if (micMutedNow) 0f else volumeSliderToGain(micVolume)
            val micActiveForChunk = micRecorder != null && (targetMicGain > 0.0005f || smoothedMicGain > 0.0005f)
            val intActiveForChunk = internalRecorder != null && (targetIntGain > 0.0005f || smoothedIntGain > 0.0005f)
            val activeFilters = micFilters
            val mixLimiterThreshold = if (activeFilters.limiterEnabled) {
                (MicDspProcessor.dbToLinear(activeFilters.limiterThresholdDb) * 32767f).coerceIn(10000f, 31500f)
            } else {
                32000f
            }

            var intSumSq = 0.0
            var intMaxAbs = 0
            var micSumSq = 0.0
            var micMaxAbs = 0

            var byteIdx = 0
            for (frame in 0 until FRAMES_PER_CHUNK) {
                // Smooth independent gain ramping prevents clicks/zipper noise while dragging sliders
                smoothedIntGain += (targetIntGain - smoothedIntGain) * gainRampCoeff
                if (abs(targetIntGain - smoothedIntGain) < 0.0001f) smoothedIntGain = targetIntGain
                smoothedMicGain += (targetMicGain - smoothedMicGain) * gainRampCoeff
                if (abs(targetMicGain - smoothedMicGain) < 0.0001f) smoothedMicGain = targetMicGain

                val leftIdx = frame * 2
                val rightIdx = leftIdx + 1

                // Exponentially decay from previous sample on buffer gaps instead of emitting harsh zero-step pops
                val rawIntL = if (leftIdx < intRead) {
                    internalShorts[leftIdx].toFloat().also { prevIntL = it }
                } else {
                    prevIntL *= 0.985f
                    if (abs(prevIntL) < 0.5f) prevIntL = 0f
                    prevIntL
                }
                val rawIntR = if (rightIdx < intRead) {
                    internalShorts[rightIdx].toFloat().also { prevIntR = it }
                } else {
                    prevIntR *= 0.985f
                    if (abs(prevIntR) < 0.5f) prevIntR = 0f
                    prevIntR
                }
                val rawMicSample = if (frame < micRead) {
                    micShorts[frame].toFloat().also { prevMicRaw = it }
                } else {
                    prevMicRaw *= 0.985f
                    if (abs(prevMicRaw) < 0.5f) prevMicRaw = 0f
                    prevMicRaw
                }

                // Smooth click-free mic DSP honoring live Microphone Filter settings (only when mic active)
                val filteredMic = if (micActiveForChunk) {
                    micDsp.processSample(rawMicSample, activeFilters)
                } else {
                    0f
                }

                // Independent software mute + perceptual gain for Internal Audio
                val intL = rawIntL * smoothedIntGain
                val intR = rawIntR * smoothedIntGain
                if (smoothedIntGain > 0.0005f) {
                    val aL = abs(intL.toInt())
                    val aR = abs(intR.toInt())
                    if (aL > intMaxAbs) intMaxAbs = aL
                    if (aR > intMaxAbs) intMaxAbs = aR
                    intSumSq += (intL * intL + intR * intR).toDouble()
                }

                // Independent software mute + perceptual gain for Microphone
                val mic = filteredMic * smoothedMicGain
                if (smoothedMicGain > 0.0005f) {
                    val aM = abs(mic.toInt())
                    if (aM > micMaxAbs) micMaxAbs = aM
                    micSumSq += (mic * mic).toDouble()
                }

                // Soft-knee limiter prevents harsh square-wave buzzing when game + voice peak together
                val mixL = MicDspProcessor.softLimitToShortInt(intL + mic, mixLimiterThreshold)
                val mixR = MicDspProcessor.softLimitToShortInt(intR + mic, mixLimiterThreshold)

                // Little-endian PCM 16-bit stereo
                mixedBytes[byteIdx++] = (mixL and 0xFF).toByte()
                mixedBytes[byteIdx++] = ((mixL ushr 8) and 0xFF).toByte()
                mixedBytes[byteIdx++] = (mixR and 0xFF).toByte()
                mixedBytes[byteIdx++] = ((mixR ushr 8) and 0xFF).toByte()
            }

            // Emit real live dBFS telemetry separately for Mic and Internal Audio
            val intRms = if (intActiveForChunk) sqrt(intSumSq / (FRAMES_PER_CHUNK * 2.0)) else 0.0
            val micRms = if (micActiveForChunk) sqrt(micSumSq / FRAMES_PER_CHUNK.toDouble()) else 0.0
            onInternalMeter(ampToDb(intRms), ampToDb(intMaxAbs.toDouble()))
            onMicMeter(ampToDb(micRms), ampToDb(micMaxAbs.toDouble()))

            // Pre-drain AAC outputs so input buffer never stalls and drops a chunk
            drainAudioEncoder(encoder, bufferInfo)
            var inputIndex = -1
            for (attempt in 0 until 5) {
                inputIndex = try {
                    encoder.dequeueInputBuffer(12_000L)
                } catch (_: Exception) {
                    -1
                }
                if (inputIndex >= 0 || !running.get()) break
                drainAudioEncoder(encoder, bufferInfo)
            }
            if (inputIndex >= 0) {
                val inputBuf = encoder.getInputBuffer(inputIndex)
                if (inputBuf != null) {
                    inputBuf.clear()
                    val bytesToWrite = min(mixedBytes.size, inputBuf.remaining())
                    if (bytesToWrite > 0) {
                        inputBuf.put(mixedBytes, 0, bytesToWrite)
                        val ptsUs = WARMUP_BASE_US + (totalFramesEncoded * 1_000_000L) / sampleRate.toLong()
                        encoder.queueInputBuffer(inputIndex, 0, bytesToWrite, ptsUs, 0)
                    } else {
                        encoder.queueInputBuffer(inputIndex, 0, 0, WARMUP_BASE_US + (totalFramesEncoded * 1_000_000L) / sampleRate.toLong(), 0)
                    }
                }
                totalFramesEncoded += FRAMES_PER_CHUNK.toLong()
            } else {
                // Keep timeline synchronized cleanly if encoder could not accept input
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

    private fun applyFadeOut(buf: ShortArray, frameCount: Int, channels: Int, fadeFrames: Int) {
        if (fadeFrames <= 1 || frameCount <= 0) return
        val startFrame = (frameCount - fadeFrames).coerceAtLeast(0)
        val span = (frameCount - startFrame).coerceAtLeast(1)
        for (f in startFrame until frameCount) {
            val t = (f - startFrame + 1).toDouble() / span.toDouble()
            val gain = (0.5 * (1.0 + cos(Math.PI * t))).toFloat()
            for (ch in 0 until channels) {
                val idx = f * channels + ch
                buf[idx] = (buf[idx] * gain).toInt().toShort()
            }
        }
    }

    private fun applyFadeIn(buf: ShortArray, channels: Int, fadeFrames: Int) {
        if (fadeFrames <= 1) return
        for (f in 0 until fadeFrames) {
            val t = (f + 1).toDouble() / fadeFrames.toDouble()
            val gain = (0.5 * (1.0 - cos(Math.PI * t))).toFloat()
            for (ch in 0 until channels) {
                val idx = f * channels + ch
                buf[idx] = (buf[idx] * gain).toInt().toShort()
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
        fun availableFrames(): Int = count / frameSize

        @Synchronized
        fun write(src: ShortArray, length: Int) {
            val alignedLen = length - (length % frameSize)
            if (alignedLen <= 0) return
            val len = min(alignedLen, capacity - (capacity % frameSize))
            val startOffset = alignedLen - len
            if (count + len > maxQueuedSamples) {
                var drop = (count + len - trimToSamples).coerceIn(0, count)
                drop -= (drop % frameSize)
                if (drop > 0) {
                    readPos = (readPos + drop) % capacity
                    count -= drop
                    // Soft 64-frame fade-in after overflow trim eliminates mid-waveform click/buzz
                    val fadeFrames = min(64, count / frameSize)
                    for (f in 0 until fadeFrames) {
                        val gain = (f + 1).toFloat() / (fadeFrames + 1).toFloat()
                        val baseIdx = (readPos + f * frameSize) % capacity
                        for (ch in 0 until frameSize) {
                            val idx = (baseIdx + ch) % capacity
                            data[idx] = (data[idx] * gain).toInt().toShort()
                        }
                    }
                }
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
         * Reads an exact [targetFrames]-frame chunk when available (no pitch-warping stretch),
         * or drains whatever tail remains if the stream paused/silenced.
         */
        @Synchronized
        fun readExactOrTail(dst: ShortArray, targetFrames: Int): Int {
            val availableFrames = count / frameSize
            if (availableFrames <= 0) return 0
            val framesToRead = min(availableFrames, targetFrames)
            return read(dst, framesToRead * frameSize)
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
        private const val AUDIO_BITRATE = 192_000
        private const val FRAMES_PER_CHUNK = 1024
        private const val READ_CHUNK_FRAMES = 512
        private const val AUDIO_JITTER_CUSHION_US = 120_000L
        private const val MAX_RING_LATENCY_MS = 420
        private const val TRIM_RING_LATENCY_MS = 160
        private const val MAX_AUDIO_DRIFT_US = 450_000L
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
