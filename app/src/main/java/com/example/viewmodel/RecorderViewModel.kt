package com.example.viewmodel

import android.app.Application
import android.os.Build
import android.util.DisplayMetrics
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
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

    private val _settings = MutableStateFlow(RecorderSettings())
    val settings: StateFlow<RecorderSettings> = _settings.asStateFlow()

    private val _recordings = MutableStateFlow<List<RecordingItem>>(emptyList())
    val recordings: StateFlow<List<RecordingItem>> = _recordings.asStateFlow()

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    init {
        loadRecordings()
    }

    fun loadRecordings() {
        viewModelScope.launch {
            _recordings.value = repository.getRecordings()
        }
    }

    fun deleteRecording(path: String) {
        viewModelScope.launch {
            repository.deleteRecording(path)
            loadRecordings()
        }
    }

    fun updateSettings(update: (RecorderSettings) -> RecorderSettings) {
        _settings.update(update)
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
            current.copy(
                resolutionWidth = w,
                resolutionHeight = h,
                frameRate = recommendedProfile.fps,
                bitrateMbps = if (isFlagship) 12 else if (isHighEnd) 10 else 5,
                gameProfile = recommendedProfile
            )
        }
    }
}
