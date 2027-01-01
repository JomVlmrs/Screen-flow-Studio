package com.example.viewmodel

import android.app.Application
import android.content.Context
import android.os.Build
import android.util.DisplayMetrics
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AudioPreset
import com.example.data.AudioSourceMode
import com.example.data.CaptureOrientation
import com.example.data.GameProfile
import com.example.data.RecorderSettings
import com.example.data.RecordingItem
import com.example.data.RecordingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class RecorderViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = RecordingsRepository(application)
    private val prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(loadSavedSettings())
    val settings: StateFlow<RecorderSettings> = _settings.asStateFlow()

    private val _recordings = MutableStateFlow<List<RecordingItem>>(emptyList())
    val recordings: StateFlow<List<RecordingItem>> = _recordings.asStateFlow()

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    init {
        loadRecordings()
    }

    fun loadRecordings() {
        val treeUri = _settings.value.saveDirectoryUri
        viewModelScope.launch {
            _recordings.value = repository.getRecordings(treeUri)
        }
    }

    fun deleteRecording(path: String) {
        viewModelScope.launch {
            repository.deleteRecording(path)
            loadRecordings()
        }
    }

    fun updateSaveDirectory(uri: String, label: String) {
        updateSettings { current ->
            current.copy(
                saveDirectoryUri = uri,
                saveDirectoryLabel = label
            )
        }
        loadRecordings()
    }

    fun updateSettings(update: (RecorderSettings) -> RecorderSettings) {
        _settings.update { current ->
            val next = update(current)
            saveSettings(next)
            next
        }
    }

    fun setRecordingState(recording: Boolean) {
        _isRecording.value = recording
        if (!recording) {
            loadRecordings()
        }
    }

    fun optimizeForDevice(displayMetrics: DisplayMetrics) {
        val longEdgePx = maxOf(displayMetrics.heightPixels, displayMetrics.widthPixels)
        val shortEdgePx = minOf(displayMetrics.heightPixels, displayMetrics.widthPixels)
        val sdkInt = Build.VERSION.SDK_INT
        val manufacturer = Build.MANUFACTURER.lowercase()

        // Intelligent gaming optimization based on Android version, device brand, and display
        val isFlagship = sdkInt >= 31 && (
            manufacturer.contains("samsung") ||
                manufacturer.contains("google") ||
                manufacturer.contains("oneplus") ||
                manufacturer.contains("xiaomi") ||
                manufacturer.contains("asus") ||
                manufacturer.contains("redmagic")
            )
        val isHighEnd = longEdgePx >= 1920 && shortEdgePx >= 1080
        val recommendedProfile = when {
            isFlagship -> GameProfile.ESPORTS
            isHighEnd -> GameProfile.BALANCED
            else -> GameProfile.ECO
        }

        _settings.update { current ->
            val useLandscape = when (current.captureOrientation) {
                CaptureOrientation.LANDSCAPE -> true
                CaptureOrientation.PORTRAIT -> false
                CaptureOrientation.AUTO -> displayMetrics.widthPixels >= displayMetrics.heightPixels
            }
            val w = if (useLandscape) recommendedProfile.longEdge else recommendedProfile.shortEdge
            val h = if (useLandscape) recommendedProfile.shortEdge else recommendedProfile.longEdge
            val next = current.copy(
                resolutionWidth = w,
                resolutionHeight = h,
                frameRate = recommendedProfile.fps,
                bitrateMbps = if (isFlagship) 12 else if (isHighEnd) 10 else 5,
                gameProfile = recommendedProfile
            )
            saveSettings(next)
            next
        }
    }

    private fun loadSavedSettings(): RecorderSettings {
        val defaults = RecorderSettings()
        val orientation = runCatching {
            CaptureOrientation.valueOf(prefs.getString(KEY_ORIENTATION, defaults.captureOrientation.name)!!)
        }.getOrDefault(defaults.captureOrientation)
        val profile = runCatching {
            GameProfile.valueOf(prefs.getString(KEY_PROFILE, defaults.gameProfile.name)!!)
        }.getOrDefault(defaults.gameProfile)
        val audioSource = runCatching {
            AudioSourceMode.valueOf(prefs.getString(KEY_AUDIO_SOURCE, defaults.audioSource.name)!!)
        }.getOrDefault(defaults.audioSource)
        val preset = runCatching {
            AudioPreset.valueOf(prefs.getString(KEY_AUDIO_PRESET, defaults.audioPreset.name)!!)
        }.getOrDefault(defaults.audioPreset)

        return RecorderSettings(
            resolutionWidth = prefs.getInt(KEY_WIDTH, defaults.resolutionWidth),
            resolutionHeight = prefs.getInt(KEY_HEIGHT, defaults.resolutionHeight),
            frameRate = prefs.getInt(KEY_FPS, defaults.frameRate),
            bitrateMbps = prefs.getInt(KEY_BITRATE, defaults.bitrateMbps),
            audioBitrateKbps = prefs.getInt(KEY_AUDIO_BITRATE, defaults.audioBitrateKbps).coerceIn(96, 256),
            keyframeIntervalSec = prefs.getInt(KEY_KEYFRAME_SEC, defaults.keyframeIntervalSec).coerceIn(1, 4),
            countdownSeconds = prefs.getInt(KEY_COUNTDOWN, defaults.countdownSeconds),
            captureOrientation = orientation,
            gameProfile = profile,
            audioSource = audioSource,
            micVolume = prefs.getFloat(KEY_MIC_VOL, defaults.micVolume).coerceIn(0f, 1f),
            internalAudioVolume = prefs.getFloat(KEY_INTERNAL_VOL, defaults.internalAudioVolume).coerceIn(0f, 1f),
            showFloatingWidget = prefs.getBoolean(KEY_SHOW_WIDGET, defaults.showFloatingWidget),
            shakeToStop = prefs.getBoolean(KEY_SHAKE_STOP, defaults.shakeToStop),
            audioPreset = preset,
            selectedMicKey = prefs.getString(KEY_MIC_KEY, defaults.selectedMicKey).orEmpty(),
            selectedMicDeviceId = prefs.getInt(KEY_MIC_DEVICE_ID, defaults.selectedMicDeviceId),
            saveDirectoryUri = prefs.getString(KEY_SAVE_DIR_URI, defaults.saveDirectoryUri).orEmpty(),
            saveDirectoryLabel = prefs.getString(KEY_SAVE_DIR_LABEL, defaults.saveDirectoryLabel).orEmpty(),
            noiseSuppressionEnabled = prefs.getBoolean(KEY_NS_ENABLED, defaults.noiseSuppressionEnabled),
            noiseSuppressionMethod = prefs.getString(KEY_NS_METHOD, defaults.noiseSuppressionMethod) ?: defaults.noiseSuppressionMethod,
            noiseGateEnabled = prefs.getBoolean(KEY_GATE_ENABLED, defaults.noiseGateEnabled),
            noiseGateOpenThreshold = prefs.getFloat(KEY_GATE_OPEN, defaults.noiseGateOpenThreshold),
            noiseGateCloseThreshold = prefs.getFloat(KEY_GATE_CLOSE, defaults.noiseGateCloseThreshold),
            compressorEnabled = prefs.getBoolean(KEY_COMP_ENABLED, defaults.compressorEnabled),
            compressorRatio = prefs.getFloat(KEY_COMP_RATIO, defaults.compressorRatio),
            compressorThreshold = prefs.getFloat(KEY_COMP_THRESHOLD, defaults.compressorThreshold),
            limiterEnabled = prefs.getBoolean(KEY_LIMITER_ENABLED, defaults.limiterEnabled),
            limiterThreshold = prefs.getFloat(KEY_LIMITER_THRESHOLD, defaults.limiterThreshold),
            equalizerBassBoost = prefs.getFloat(KEY_EQ_BASS, defaults.equalizerBassBoost).coerceIn(-6f, 6f),
            equalizerTrebleBoost = prefs.getFloat(KEY_EQ_TREBLE, defaults.equalizerTrebleBoost).coerceIn(-6f, 6f),
            gainDb = prefs.getFloat(KEY_GAIN_DB, defaults.gainDb).coerceIn(-12f, 12f)
        )
    }

    private fun saveSettings(s: RecorderSettings) {
        prefs.edit()
            .putInt(KEY_WIDTH, s.resolutionWidth)
            .putInt(KEY_HEIGHT, s.resolutionHeight)
            .putInt(KEY_FPS, s.frameRate)
            .putInt(KEY_BITRATE, s.bitrateMbps)
            .putInt(KEY_AUDIO_BITRATE, s.audioBitrateKbps.coerceIn(96, 256))
            .putInt(KEY_KEYFRAME_SEC, s.keyframeIntervalSec.coerceIn(1, 4))
            .putInt(KEY_COUNTDOWN, s.countdownSeconds)
            .putString(KEY_ORIENTATION, s.captureOrientation.name)
            .putString(KEY_PROFILE, s.gameProfile.name)
            .putString(KEY_AUDIO_SOURCE, s.audioSource.name)
            .putFloat(KEY_MIC_VOL, s.micVolume.coerceIn(0f, 1f))
            .putFloat(KEY_INTERNAL_VOL, s.internalAudioVolume.coerceIn(0f, 1f))
            .putBoolean(KEY_SHOW_WIDGET, s.showFloatingWidget)
            .putBoolean(KEY_SHAKE_STOP, s.shakeToStop)
            .putString(KEY_AUDIO_PRESET, s.audioPreset.name)
            .putString(KEY_MIC_KEY, s.selectedMicKey)
            .putInt(KEY_MIC_DEVICE_ID, s.selectedMicDeviceId)
            .putString(KEY_SAVE_DIR_URI, s.saveDirectoryUri)
            .putString(KEY_SAVE_DIR_LABEL, s.saveDirectoryLabel)
            .putBoolean(KEY_NS_ENABLED, s.noiseSuppressionEnabled)
            .putString(KEY_NS_METHOD, s.noiseSuppressionMethod)
            .putBoolean(KEY_GATE_ENABLED, s.noiseGateEnabled)
            .putFloat(KEY_GATE_OPEN, s.noiseGateOpenThreshold)
            .putFloat(KEY_GATE_CLOSE, s.noiseGateCloseThreshold)
            .putBoolean(KEY_COMP_ENABLED, s.compressorEnabled)
            .putFloat(KEY_COMP_RATIO, s.compressorRatio)
            .putFloat(KEY_COMP_THRESHOLD, s.compressorThreshold)
            .putBoolean(KEY_LIMITER_ENABLED, s.limiterEnabled)
            .putFloat(KEY_LIMITER_THRESHOLD, s.limiterThreshold)
            .putFloat(KEY_EQ_BASS, s.equalizerBassBoost.coerceIn(-6f, 6f))
            .putFloat(KEY_EQ_TREBLE, s.equalizerTrebleBoost.coerceIn(-6f, 6f))
            .putFloat(KEY_GAIN_DB, s.gainDb.coerceIn(-12f, 12f))
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "screenflow_prefs"
        private const val KEY_WIDTH = "width"
        private const val KEY_HEIGHT = "height"
        private const val KEY_FPS = "fps"
        private const val KEY_BITRATE = "bitrate"
        private const val KEY_AUDIO_BITRATE = "audio_bitrate_kbps"
        private const val KEY_KEYFRAME_SEC = "keyframe_interval_sec"
        private const val KEY_COUNTDOWN = "countdown"
        private const val KEY_ORIENTATION = "orientation"
        private const val KEY_PROFILE = "profile"
        private const val KEY_AUDIO_SOURCE = "audio_source"
        private const val KEY_MIC_VOL = "mic_vol"
        private const val KEY_INTERNAL_VOL = "internal_vol"
        private const val KEY_SHOW_WIDGET = "show_widget"
        private const val KEY_SHAKE_STOP = "shake_stop"
        private const val KEY_AUDIO_PRESET = "audio_preset"
        private const val KEY_MIC_KEY = "mic_key"
        private const val KEY_MIC_DEVICE_ID = "mic_device_id"
        private const val KEY_SAVE_DIR_URI = "save_dir_uri"
        private const val KEY_SAVE_DIR_LABEL = "save_dir_label"
        private const val KEY_NS_ENABLED = "ns_enabled"
        private const val KEY_NS_METHOD = "ns_method"
        private const val KEY_GATE_ENABLED = "gate_enabled"
        private const val KEY_GATE_OPEN = "gate_open"
        private const val KEY_GATE_CLOSE = "gate_close"
        private const val KEY_COMP_ENABLED = "comp_enabled"
        private const val KEY_COMP_RATIO = "comp_ratio"
        private const val KEY_COMP_THRESHOLD = "comp_threshold"
        private const val KEY_LIMITER_ENABLED = "limiter_enabled"
        private const val KEY_LIMITER_THRESHOLD = "limiter_threshold"
        private const val KEY_EQ_BASS = "eq_bass"
        private const val KEY_EQ_TREBLE = "eq_treble"
        private const val KEY_GAIN_DB = "gain_db"
    }
}
