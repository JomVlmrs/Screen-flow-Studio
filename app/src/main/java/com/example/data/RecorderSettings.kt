package com.example.data

data class RecorderSettings(
    val resolutionWidth: Int = 1080,
    val resolutionHeight: Int = 1920,
    val frameRate: Int = 60,
    val bitrateMbps: Int = 8,
    val countdownSeconds: Int = 3,
    val audioSource: AudioSourceMode = AudioSourceMode.MIC_AND_INTERNAL,
    val micVolume: Float = 1.0f, // 0.0 to 1.0 (100% max)
    val internalAudioVolume: Float = 1.0f, // 0.0 to 1.0 (100% max)
    val showFloatingWidget: Boolean = true,
    val shakeToStop: Boolean = false,
    val audioPreset: AudioPreset = AudioPreset.CUSTOM,
    val selectedMicKey: String = "",
    val selectedMicDeviceId: Int = -1,

    // Professional Microphone Filters
    val noiseSuppressionEnabled: Boolean = true,
    val noiseSuppressionMethod: String = "RNNoise (High Quality)",
    val noiseGateEnabled: Boolean = false,
    val noiseGateOpenThreshold: Float = -32f,
    val noiseGateCloseThreshold: Float = -40f,
    val compressorEnabled: Boolean = false,
    val compressorRatio: Float = 4.0f,
    val compressorThreshold: Float = -18f,
    val limiterEnabled: Boolean = true,
    val limiterThreshold: Float = -2.0f,
    val equalizerBassBoost: Float = 2.0f,
    val equalizerTrebleBoost: Float = 3.0f,
    val gainDb: Float = 0.0f
)

enum class AudioSourceMode(val label: String, val subtitle: String) {
    MUTED("Muted", "Record screen video without audio"),
    MIC_ONLY("Microphone Only", "Voiceover, tutorials, and external mics"),
    INTERNAL_ONLY("Internal Audio", "Game and app audio only (Android 10+)"),
    MIC_AND_INTERNAL("Mic + Internal Audio", "Record voice and game sound together")
}

enum class AudioPreset(val label: String, val shortLabel: String, val description: String) {
    YOUTUBER("YouTuber Mode", "YouTuber", "Game 100% · Mic 40%"),
    STREAMER("Streamer Mode", "Streamer", "Mic 80% · Game 80%"),
    CUSTOM("Custom Mode", "Custom", "Manual audio mix")
}
