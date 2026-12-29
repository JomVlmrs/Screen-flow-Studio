package com.example.viewmodel

import android.app.Application
import android.os.Build
import android.util.DisplayMetrics
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AudioSourceMode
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
        val height = displayMetrics.heightPixels
        val width = displayMetrics.widthPixels
        val sdkInt = Build.VERSION.SDK_INT
        val manufacturer = Build.MANUFACTURER.lowercase()

        // Intelligent optimization based on Android version and device brand/manufacturer
        val isFlagship = sdkInt >= 31 && (manufacturer.contains("samsung") || manufacturer.contains("google") || manufacturer.contains("oneplus") || manufacturer.contains("xiaomi"))
        val isHighEnd = height >= 1920 && width >= 1080

        _settings.update { current ->
            current.copy(
                resolutionWidth = if (isHighEnd) 1080 else 720,
                resolutionHeight = if (isHighEnd) 1920 else 1280,
                frameRate = if (isFlagship || isHighEnd) 60 else 30,
                bitrateMbps = if (isFlagship) 12 else if (isHighEnd) 10 else 6
            )
        }
    }
}
