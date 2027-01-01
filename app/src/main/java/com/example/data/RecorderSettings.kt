package com.example.data

data class RecorderSettings(
    val resolutionWidth: Int = 1920,
    val resolutionHeight: Int = 1080,
    val frameRate: Int = 60,
    val bitrateMbps: Int = 12,
    val audioBitrateKbps: Int = 192,
    val keyframeIntervalSec: Int = 2,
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
    val saveDirectoryUri: String = "",
    val saveDirectoryLabel: String = "",

    // Professional Microphone Filters
    val noiseSuppressionEnabled: Boolean = true,
    val noiseSuppressionMethod: String = "Voice Clean (80 Hz)",
    val noiseGateEnabled: Boolean = false,
    val noiseGateOpenThreshold: Float = -34f,
    val noiseGateCloseThreshold: Float = -42f,
    val compressorEnabled: Boolean = false,
    val compressorRatio: Float = 3.0f,
    val compressorThreshold: Float = -18f,
    val limiterEnabled: Boolean = true,
    val limiterThreshold: Float = -2.0f,
    val equalizerBassBoost: Float = 0.0f,
    val equalizerTrebleBoost: Float = 0.0f,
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

/**
 * One-tap studio capture scenes for gaming sessions, YouTube videos, Shorts, and tutorials.
 */
enum class StudioScene(
    val label: String,
    val specLabel: String,
    val orientation: CaptureOrientation,
    val profile: GameProfile,
    val audioSource: AudioSourceMode,
    val micVolume: Float,
    val internalVolume: Float,
    val audioPreset: AudioPreset,
    val audioBitrateKbps: Int,
    val keyframeIntervalSec: Int
) {
    YOUTUBE_GAMEPLAY(
        label = "YouTube 16:9",
        specLabel = "1080p60 · Both",
        orientation = CaptureOrientation.LANDSCAPE,
        profile = GameProfile.ESPORTS,
        audioSource = AudioSourceMode.MIC_AND_INTERNAL,
        micVolume = 0.4f,
        internalVolume = 1.0f,
        audioPreset = AudioPreset.YOUTUBER,
        audioBitrateKbps = 192,
        keyframeIntervalSec = 2
    ),
    SHORTS_VERTICAL(
        label = "Shorts 9:16",
        specLabel = "Vertical 60 · Both",
        orientation = CaptureOrientation.PORTRAIT,
        profile = GameProfile.ESPORTS,
        audioSource = AudioSourceMode.MIC_AND_INTERNAL,
        micVolume = 0.8f,
        internalVolume = 0.8f,
        audioPreset = AudioPreset.STREAMER,
        audioBitrateKbps = 192,
        keyframeIntervalSec = 1
    ),
    CLEAN_GAMEPLAY(
        label = "Clean Game",
        specLabel = "1080p60 · No Mic",
        orientation = CaptureOrientation.LANDSCAPE,
        profile = GameProfile.ULTRA,
        audioSource = AudioSourceMode.INTERNAL_ONLY,
        micVolume = 0.0f,
        internalVolume = 1.0f,
        audioPreset = AudioPreset.CUSTOM,
        audioBitrateKbps = 256,
        keyframeIntervalSec = 2
    ),
    VOICEOVER(
        label = "Tutorial",
        specLabel = "1080p30 · Mic",
        orientation = CaptureOrientation.LANDSCAPE,
        profile = GameProfile.BALANCED,
        audioSource = AudioSourceMode.MIC_ONLY,
        micVolume = 1.0f,
        internalVolume = 0.0f,
        audioPreset = AudioPreset.CUSTOM,
        audioBitrateKbps = 192,
        keyframeIntervalSec = 2
    );

    fun matches(settings: RecorderSettings): Boolean {
        val expectedFps = if (this == VOICEOVER) 30 else profile.fps
        val expectedW = if (orientation == CaptureOrientation.PORTRAIT) profile.shortEdge else profile.longEdge
        val expectedH = if (orientation == CaptureOrientation.PORTRAIT) profile.longEdge else profile.shortEdge
        return settings.captureOrientation == orientation &&
            settings.resolutionWidth == expectedW &&
            settings.resolutionHeight == expectedH &&
            settings.frameRate == expectedFps &&
            settings.audioSource == audioSource
    }

    fun applyTo(current: RecorderSettings): RecorderSettings {
        val isPortrait = orientation == CaptureOrientation.PORTRAIT
        val targetFps = if (this == VOICEOVER) 30 else profile.fps
        val targetBitrate = if (this == VOICEOVER) 8 else profile.bitrateMbps
        return current.copy(
            captureOrientation = orientation,
            gameProfile = profile,
            resolutionWidth = if (isPortrait) profile.shortEdge else profile.longEdge,
            resolutionHeight = if (isPortrait) profile.longEdge else profile.shortEdge,
            frameRate = targetFps,
            bitrateMbps = targetBitrate,
            audioBitrateKbps = audioBitrateKbps,
            keyframeIntervalSec = keyframeIntervalSec,
            audioSource = audioSource,
            micVolume = micVolume,
            internalAudioVolume = internalVolume,
            audioPreset = audioPreset
        )
    }
}

