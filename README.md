# ScreenCast Recorder

An Android screen recorder built with Kotlin, Jetpack Compose, and Material 3. Designed for creators, gamers, and streamers with a floating control widget, a real-time audio mixer, live self-monitoring (**Hear My Voice**), deduplicated microphone detection, and a dedicated **Microphone Filter** panel.

---

## Features

- **Built for Mobile Gaming**
  - **Capture Orientation**: Switch between **Landscape 16:9** (default for games), **Portrait 9:16** (vertical games & shorts), and **Auto Detect** with guaranteed even H.264 encoder dimensions.
  - **Game Performance Profiles**: One-tap switching between **Eco 30** (720p · 30 FPS · 5 Mbps), **Balanced** (720p · 60 FPS · 8 Mbps), **Esports 60** (1080p · 60 FPS · 12 Mbps), and **Ultra HD** (1080p · 60 FPS · 16 Mbps).
  - **Match Readiness Strip**: Live free device storage readout and floating overlay HUD status right on the main screen.
- **Screen Recording with Floating Control Widget**
  - Automatically displays a draggable floating control pill when the app opens (requires the *Display over other apps* permission).
  - Quick controls right over any app or game: **START**, **PAUSE**, **RESUME**, **STOP**, close (**✕** when idle), and live **MIC ON / MUTED** toggle.
  - Ongoing notification with **Pause / Resume** and **Stop** actions.
- **Real-Time Audio Mixer**
  - Broadcast-style horizontal dBFS meters (`-60` to `0 dB`) with green, amber, and red zones, decaying peak-hold markers, and clipping (`CLIP`) alerts.
  - Live microphone level tracking powered by real `AudioRecord` PCM input (post-fader RMS and peak dBFS).
  - Smooth **0–100%** precision volume faders with mute toggles that preserve your saved level when unmuted.
  - **Hear My Voice** live self-monitoring with low-latency playback, acoustic echo cancellation (when supported by the device), and a headphones warning to prevent speaker feedback.
  - Internal audio channel tracks your device's real media volume and active playback state.
  - One-tap audio presets:
    - **YouTuber Mode**: Game 100% · Mic 40%
    - **Streamer Mode**: Mic 80% · Game 80%
    - **Custom Mode**: Manual mix and recording source selection
- **Smart Microphone Detection & Mute**
  - Automatically detects USB Type-C, 3.5mm wired headset, Bluetooth/BLE wireless, and built-in microphones.
  - Deduplicates repeated hardware entries (multi-capsule built-in arrays, paired USB entries, wired headset/headphone pairs, and Bluetooth profiles) into one clean entry per mic.
  - Updates automatically when mics are plugged in or disconnected.
  - Tap any detected mic to route recordings to it (Android 9+), and toggle mute/unmute directly on each row—synced live with the floating widget.
- **Microphone Filter**
  - Dedicated filter chain with **Noise Suppression** (RNNoise), **Noise Gate**, **Compressor**, **Limiter**, **3-Band Equalizer** (Bass / Treble), and **Gain**.
  - One-tap **Optimize** action to apply studio-calibrated filter defaults.
- **Device-Aware Settings**
  - Configure resolution, frame rate (FPS), bitrate, countdown timer, floating widget toggle, and shake-to-stop.
  - One-tap **Optimize** calibrates video settings based on your device brand, Android version, and display metrics.
- **Recordings Gallery & Built-In Player**
  - Browse saved recordings, watch them in the built-in dark video player, share via Android's share sheet, or delete clips with confirmation.

---

## How to Use

### 1. Grant Permissions on First Launch
When prompted by Android, allow:
- **Microphone** (`RECORD_AUDIO`) — required to record voice audio, track real-time dBFS levels, and use **Hear My Voice**.
- **Display over other apps** (`SYSTEM_ALERT_WINDOW`) — required to show the floating control widget over games and apps.
- **Notifications** (`POST_NOTIFICATIONS`) — required for recording status notifications on Android 13+.
- **Screen capture consent** — Android asks each time you start a recording.

### 2. Record with the App or Floating Widget
1. Open the **Record** tab to see your live status, timer, and quick presets.
2. Tap **Start Recording** (or tap **START** on the floating widget pill).
3. Drag the floating widget anywhere on screen.
4. While recording, use **PAUSE**, **RESUME**, **STOP**, or tap **MIC ON / MUTED** at any time.
5. Recordings are saved automatically as MP4 files in the app's Movies directory and appear in the **Gallery** tab.

### 3. Mix Audio & Monitor Levels
1. Open the **Mixer** tab.
2. Pick a quick preset (**YouTuber Mode** or **Streamer Mode**) or drag the **Microphone** and **Internal Audio** sliders between **0% and 100%**.
3. Speak into your mic to watch the live dBFS meter move in real time:
   - **Green (`-60` to `-20 dB`)**: Quiet / normal ambient level
   - **Amber (`-20` to `-9 dB`)**: Ideal speaking range
   - **Red (`-9` to `0 dB`)**: Too loud — lower the slider if **CLIP** lights up
4. Tap **Enable Mic** if prompted for microphone permission, or use **Pause Meter / Start Meter** anytime.

### 4. Hear Your Own Voice Live
1. Connect wired, USB, or Bluetooth headphones (recommended to prevent echo/feedback).
2. In the **Mixer** tab under **Microphone**, toggle **Hear My Voice** on.
3. Adjust the **Microphone** volume slider to test how loud your voice sounds in real time.
4. Toggling **Mute** (from the fader, detected mic row, or floating widget) silences monitoring immediately.
5. **Hear My Voice** automatically pauses when you leave the Mixer tab or start a screen recording.

### 5. Choose & Mute Detected Microphones
1. Scroll to **Detected Microphones** in the **Mixer** tab.
2. Plug in a USB Type-C, 3.5mm, or Bluetooth mic—the list updates automatically with duplicates removed (or tap the **Refresh** icon in the top bar).
3. Tap a microphone row (or its radio button) to select it for recording.
4. Tap the mic icon button on a row to toggle live mute/unmute (synced with the floating widget).

### 6. Adjust Microphone Filters
1. Open the **Filter** tab (named **Microphone Filter**).
2. Tap **Optimize** to apply balanced studio filter defaults, or fine-tune each filter manually (**Noise Suppression**, **Noise Gate**, **Compressor**, **Limiter**, **EQ**, and **Gain**).

### 7. Optimize Video Settings
1. Tap the **Settings** gear icon in the top bar of the **Record** tab.
2. Tap **Optimize** to calibrate resolution, FPS, and bitrate for your device brand and Android version, or choose values manually.

### 8. Watch, Share, or Delete Recordings
1. Open the **Gallery** tab.
2. Tap any recording to play it in the built-in video player, or use the share/delete actions.

---

## Troubleshooting

- **Floating widget doesn't appear:** Make sure *Display over other apps* is enabled for ScreenCast in Android Settings, and check that **Floating Control Widget** is turned on in the app.
- **Speaker echo with "Hear My Voice":** Plug in headphones or a headset before turning **Hear My Voice** on.
- **Live meter says "REC" or pauses during recording:** Android gives exclusive microphone access to the active recording stream, so the Mixer's live preview meter automatically pauses while recording and resumes afterward.
- **Internal audio meter doesn't bounce like the mic:** Android restricts silent background capture of other apps' audio without an active capture session, so the Internal Audio strip reflects your device's real media volume and active playback state.
- **Selected USB/Bluetooth mic falls back to default:** Manual microphone routing via `MediaRecorder.setPreferredDevice` requires Android 9 (API 28) or newer and vendor driver support.

---

## Tech Stack

- **Language:** Kotlin
- **UI:** Jetpack Compose + Material 3 (Edge-to-Edge dark studio theme)
- **Audio & Media:** `MediaProjection`, `MediaRecorder`, `AudioRecord`, `AudioTrack`, `AcousticEchoCanceler`, `AudioManager`, `AudioDeviceCallback`
- **Architecture:** MVVM with `StateFlow` and Navigation Compose
