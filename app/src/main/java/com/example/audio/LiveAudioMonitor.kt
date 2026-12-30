package com.example.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.util.Log
import com.example.data.MicrophoneDetector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

const val METER_FLOOR_DB = -60f
const val METER_CEIL_DB = 0f

enum class MonitorStatus {
    IDLE,
    ACTIVE,
    PERMISSION_REQUIRED,
    BUSY_RECORDING,
    ERROR
}

data class AudioMeterState(
    val rmsDb: Float = METER_FLOOR_DB,
    val peakDb: Float = METER_FLOOR_DB,
    val peakHoldDb: Float = METER_FLOOR_DB,
    val rmsNorm: Float = 0f,
    val peakNorm: Float = 0f,
    val peakHoldNorm: Float = 0f,
    val isClipping: Boolean = false,
    val status: MonitorStatus = MonitorStatus.IDLE
)

fun dbToMeterNorm(db: Float): Float {
    return ((db - METER_FLOOR_DB) / (METER_CEIL_DB - METER_FLOOR_DB)).coerceIn(0f, 1f)
}

fun formatDbReadout(db: Float, isMuted: Boolean = false): String {
    if (isMuted || db <= METER_FLOOR_DB + 0.5f) return "-∞ dB"
    return String.format("%.1f dB", db.coerceIn(METER_FLOOR_DB, METER_CEIL_DB))
}

/**
 * Real-time microphone level monitor backed by Android [AudioRecord].
 * Computes post-fader RMS dBFS, Peak dBFS, and decaying Peak Hold markers
 * from live PCM samples with zero simulated values.
 */
class LiveMicMonitor(private val context: Context) {

    private val _meterState = MutableStateFlow(AudioMeterState())
    val meterState: StateFlow<AudioMeterState> = _meterState.asStateFlow()

    @Volatile
    var gainMultiplier: Float = 1f

    @Volatile
    var isMuted: Boolean = false

    @Volatile
    var monitorAudioOutput: Boolean = false

    private var captureJob: Job? = null
    private var activeDeviceId: Int = -1
    @Volatile
    private var activeAudioRecord: AudioRecord? = null
    @Volatile
    private var activeAudioTrack: AudioTrack? = null

    @SuppressLint("MissingPermission")
    fun start(scope: CoroutineScope, preferredDeviceId: Int) {
        if (captureJob?.isActive == true && activeDeviceId == preferredDeviceId) {
            return
        }
        stop()
        activeDeviceId = preferredDeviceId

        captureJob = scope.launch(Dispatchers.IO) {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            val nativeRate = audioManager
                ?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
                ?.toIntOrNull() ?: 48000
            val preferredRate = if (nativeRate == 48000 || nativeRate == 44100) nativeRate else 48000
            val channelConfig = AudioFormat.CHANNEL_IN_MONO
            val audioFormat = AudioFormat.ENCODING_PCM_16BIT
            val preferredMin = AudioRecord.getMinBufferSize(preferredRate, channelConfig, audioFormat)
            val sampleRate = if (preferredMin > 0) preferredRate else 44100
            val minBuffer = if (preferredMin > 0) preferredMin else AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)
            if (minBuffer <= 0) {
                _meterState.value = AudioMeterState(status = MonitorStatus.ERROR)
                return@launch
            }

            val bufferSizeBytes = max(minBuffer * 4, 4096 * 2)
            var audioRecord: AudioRecord? = null
            var audioTrack: AudioTrack? = null
            var echoCanceler: AcousticEchoCanceler? = null
            var noiseSuppressor: NoiseSuppressor? = null

            val isBluetoothOutputActive = audioManager
                ?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                ?.any {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                } == true

            fun createMonitorTrack(): AudioTrack? {
                return try {
                    val minOut = AudioTrack.getMinBufferSize(
                        sampleRate,
                        AudioFormat.CHANNEL_OUT_MONO,
                        audioFormat
                    )
                    if (minOut <= 0) return null
                    val outBytes = max(minOut * 4, 4096 * 2)
                    val attrBuilder = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        attrBuilder.setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
                    }
                    val builder = AudioTrack.Builder()
                        .setAudioAttributes(attrBuilder.build())
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setEncoding(audioFormat)
                                .setSampleRate(sampleRate)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .build()
                        )
                        .setBufferSizeInBytes(outBytes)
                        .setTransferMode(AudioTrack.MODE_STREAM)
                    // Avoid ultra-low-latency AudioTrack over Bluetooth A2DP/BLE as it triggers crackle/buzz
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !isBluetoothOutputActive) {
                        builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    }
                    builder.build().also { track ->
                        if (track.state != AudioTrack.STATE_INITIALIZED) {
                            track.release()
                            return null
                        }
                        track.play()
                        activeAudioTrack = track
                    }
                } catch (e: Exception) {
                    Log.w("LiveMicMonitor", "Could not start live AudioTrack monitor", e)
                    null
                }
            }

            fun releaseTrack() {
                try {
                    audioTrack?.pause()
                    audioTrack?.flush()
                    audioTrack?.release()
                } catch (_: Exception) {
                }
                audioTrack = null
                activeAudioTrack = null
            }

            try {
                audioRecord = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sampleRate,
                    channelConfig,
                    audioFormat,
                    bufferSizeBytes
                )

                if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                    _meterState.value = AudioMeterState(status = MonitorStatus.ERROR)
                    return@launch
                }
                activeAudioRecord = audioRecord

                if (preferredDeviceId > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && audioManager != null) {
                    try {
                        val chosenMic =
                            MicrophoneDetector.findDeviceById(audioManager, preferredDeviceId)
                        // Avoid switching wireless headphones into noisy 8/16 kHz HFP SCO mode just for mixer preview
                        if (chosenMic != null &&
                            chosenMic.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                        ) {
                            audioRecord.setPreferredDevice(chosenMic)
                        }
                    } catch (e: Exception) {
                        Log.w("LiveMicMonitor", "Could not route preferred mic for meter", e)
                    }
                }

                if (NoiseSuppressor.isAvailable()) {
                    try {
                        noiseSuppressor = NoiseSuppressor.create(audioRecord.audioSessionId)?.apply {
                            enabled = true
                        }
                    } catch (e: Exception) {
                        Log.w("LiveMicMonitor", "NoiseSuppressor unavailable", e)
                    }
                }

                audioRecord.startRecording()
                if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    _meterState.value = AudioMeterState(status = MonitorStatus.BUSY_RECORDING)
                    return@launch
                }

                _meterState.value = AudioMeterState(status = MonitorStatus.ACTIVE)

                val samples = ShortArray(1024)
                val outSamples = ShortArray(1024)
                var hpfX1 = 0f
                var hpfY1 = 0f
                var smoothRmsDb = METER_FLOOR_DB
                var smoothPeakDb = METER_FLOOR_DB
                var peakHoldDb = METER_FLOOR_DB
                var peakHoldUntilMs = 0L
                var clipUntilMs = 0L
                var lastUpdateMs = System.currentTimeMillis()

                while (currentCoroutineContext().isActive) {
                    val read = audioRecord.read(samples, 0, samples.size)
                    if (read < 0) {
                        _meterState.value = AudioMeterState(status = MonitorStatus.ERROR)
                        break
                    }
                    if (read == 0) continue

                    // 75 Hz high-pass filter removes DC offset & 50/60 Hz ground buzz
                    for (i in 0 until read) {
                        val x = samples[i].toFloat()
                        val y = 0.990f * (hpfY1 + x - hpfX1)
                        hpfX1 = x
                        hpfY1 = y
                        samples[i] = y.toInt()
                            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                            .toShort()
                    }

                    val now = System.currentTimeMillis()
                    val dtSec = ((now - lastUpdateMs).coerceIn(1L, 250L)) / 1000f
                    lastUpdateMs = now

                    val mutedNow = isMuted
                    val gain = gainMultiplier.coerceIn(0f, 1f)
                    val shouldOutputAudio = monitorAudioOutput && !mutedNow && gain > 0.001f

                    // Dynamically create/release AudioTrack & AcousticEchoCanceler as user toggles "Hear My Voice"
                    if (shouldOutputAudio && audioTrack == null) {
                        audioTrack = createMonitorTrack()
                        if (echoCanceler == null && AcousticEchoCanceler.isAvailable()) {
                            try {
                                echoCanceler = AcousticEchoCanceler.create(audioRecord.audioSessionId)?.apply {
                                    enabled = true
                                }
                            } catch (e: Exception) {
                                Log.w("LiveMicMonitor", "AcousticEchoCanceler unavailable", e)
                            }
                        }
                    } else if (!shouldOutputAudio && audioTrack != null) {
                        releaseTrack()
                    }

                    // Stream post-fader mic audio directly to output for live self-monitoring
                    if (shouldOutputAudio && audioTrack != null) {
                        for (i in 0 until read) {
                            val scaled = (samples[i] * gain).toInt()
                                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                            outSamples[i] = scaled.toShort()
                        }
                        try {
                            audioTrack?.write(outSamples, 0, read, AudioTrack.WRITE_BLOCKING)
                        } catch (_: Exception) {
                        }
                    }

                    val rawRmsDb: Float
                    val rawPeakDb: Float
                    if (mutedNow || gain <= 0.001f) {
                        rawRmsDb = METER_FLOOR_DB
                        rawPeakDb = METER_FLOOR_DB
                    } else {
                        var sumSq = 0.0
                        var maxAbs = 0
                        for (i in 0 until read) {
                            val s = samples[i].toInt()
                            val a = abs(s)
                            if (a > maxAbs) maxAbs = a
                            sumSq += (s.toDouble() * s.toDouble())
                        }
                        val rmsAmp = sqrt(sumSq / read.toDouble()) * gain
                        val peakAmp = maxAbs.toDouble() * gain

                        rawRmsDb = if (rmsAmp > 1.0) {
                            (20.0 * log10(rmsAmp / 32768.0)).toFloat()
                                .coerceIn(METER_FLOOR_DB, METER_CEIL_DB)
                        } else {
                            METER_FLOOR_DB
                        }
                        rawPeakDb = if (peakAmp > 1.0) {
                            (20.0 * log10(peakAmp / 32768.0)).toFloat()
                                .coerceIn(METER_FLOOR_DB, METER_CEIL_DB)
                        } else {
                            METER_FLOOR_DB
                        }
                    }

                    // Fast attack, smooth broadcast release (~28 dB/s falloff)
                    val decayDb = 30f * dtSec
                    smoothRmsDb = if (rawRmsDb >= smoothRmsDb) {
                        rawRmsDb
                    } else {
                        max(rawRmsDb, smoothRmsDb - decayDb)
                    }
                    smoothPeakDb = if (rawPeakDb >= smoothPeakDb) {
                        rawPeakDb
                    } else {
                        max(rawPeakDb, smoothPeakDb - decayDb * 1.1f)
                    }

                    // Peak hold bar stays pinned for 1.2s, then decays smoothly
                    if (rawPeakDb >= peakHoldDb) {
                        peakHoldDb = rawPeakDb
                        peakHoldUntilMs = now + 1200L
                    } else if (now > peakHoldUntilMs) {
                        peakHoldDb = max(smoothPeakDb, peakHoldDb - (18f * dtSec))
                    }

                    if (rawPeakDb >= -1.0f && !mutedNow) {
                        clipUntilMs = now + 900L
                    }

                    _meterState.value = AudioMeterState(
                        rmsDb = smoothRmsDb,
                        peakDb = smoothPeakDb,
                        peakHoldDb = peakHoldDb,
                        rmsNorm = dbToMeterNorm(smoothRmsDb),
                        peakNorm = dbToMeterNorm(smoothPeakDb),
                        peakHoldNorm = dbToMeterNorm(peakHoldDb),
                        isClipping = now < clipUntilMs && !mutedNow,
                        status = MonitorStatus.ACTIVE
                    )
                }
            } catch (_: CancellationException) {
                // Normal shutdown
            } catch (e: SecurityException) {
                Log.w("LiveMicMonitor", "Microphone permission denied for live meter", e)
                _meterState.value = AudioMeterState(status = MonitorStatus.PERMISSION_REQUIRED)
            } catch (e: Exception) {
                Log.e("LiveMicMonitor", "Live mic monitor error", e)
                _meterState.value = AudioMeterState(status = MonitorStatus.ERROR)
            } finally {
                releaseTrack()
                try {
                    echoCanceler?.release()
                } catch (_: Exception) {
                }
                echoCanceler = null
                try {
                    noiseSuppressor?.release()
                } catch (_: Exception) {
                }
                noiseSuppressor = null
                try {
                    if (audioRecord?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        audioRecord.stop()
                    }
                } catch (_: Exception) {
                }
                try {
                    audioRecord?.release()
                } catch (_: Exception) {
                }
                activeAudioRecord = null
                activeAudioTrack = null
                if (captureJob?.isActive != true) {
                    _meterState.value = _meterState.value.let { current ->
                        if (current.status == MonitorStatus.ACTIVE) {
                            AudioMeterState(status = MonitorStatus.IDLE)
                        } else {
                            current
                        }
                    }
                }
            }
        }
    }

    fun setStatus(status: MonitorStatus) {
        stop()
        _meterState.value = AudioMeterState(status = status)
    }

    fun stop() {
        val job = captureJob
        captureJob = null
        activeDeviceId = -1
        try {
            activeAudioTrack?.pause()
        } catch (_: Exception) {
        }
        try {
            if (activeAudioRecord?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                activeAudioRecord?.stop()
            }
        } catch (_: Exception) {
        }
        job?.cancel()
        _meterState.value = AudioMeterState(status = MonitorStatus.IDLE)
    }
}
