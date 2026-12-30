package com.example.data

data class RecorderSettings(
    val resolutionWidth: Int = 1920,
    val resolutionHeight: Int = 1080,
    val frameRate: Int = 60,
    val bitrateMbps: Int = 12,
    val countdownSeconds: Int = 3,
    val captureOrientation: CaptureOrientation = CaptureOrientation.LANDSCAPE,
    val gameProfile: GameProfile = GameProfile.ESPORTS,
    val audioSource: AudioSourceMode = AudioSourceMode.MIC_AND_INTERNAL,
    val micVolume: Float = 0.4f, // 0.0 to 1.0 (100% max)
    val internalAudioVolume: Float = 1.0f, // 0.0 to 1.0 (100% max)
    val showFloatingWidget: Boolean = true,
    val shakeToStop: Boolean = false,
    val audioPreset: AudioPreset = AudioPreset.YOUTUBER,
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

enum class CaptureOrientation(val label: String, val shortLabel: String) {
    LANDSCAPE("Landscape 16:9", "16:9"),
    PORTRAIT("Portrait 9:16", "9:16"),
    AUTO("Auto Detect", "Auto")
}

enum class GameProfile(
    val label: String,
    val shortLabel: String,
    val longEdge: Int,
    val shortEdge: Int,
    val fps: Int,
    val bitrateMbps: Int,
    val subtitle: String
) {
    ECO("Eco 30", "Eco", 1280, 720, 30, 5, "720p · 30 FPS\nCool & long"),
    BALANCED("Balanced", "Balanced", 1280, 720, 60, 8, "720p · 60 FPS\nLow lag"),
    ESPORTS("Esports 60", "Esports", 1920, 1080, 60, 12, "1080p · 60 FPS\nRanked crisp"),
    ULTRA("Ultra HD", "Ultra", 1920, 1080, 60, 16, "1080p · 60 FPS\nMax detail")
}

enum class AudioSourceMode(
    val label: String,
    val shortLabel: String,
    val subtitle: String
) {
    MUTED("Mute", "Mute", "No audio recorded"),
    INTERNAL_ONLY("Internal Audio", "Internal", "Game & system sound only (Android 10+)"),
    MIC_ONLY("Microphone (External)", "Mic", "Phone, wired, USB, or Bluetooth mic only"),
    MIC_AND_INTERNAL("Internal & Microphone", "Both", "Record game sound and your voice together")
}

enum class AudioPreset(val label: String, val shortLabel: String, val description: String) {
    YOUTUBER("YouTuber Mode", "YouTuber", "Game 100% · Mic 40%"),
    STREAMER("Streamer Mode", "Streamer", "Mic 80% · Game 80%"),
    CUSTOM("Custom Mode", "Custom", "Manual audio mix")
}
