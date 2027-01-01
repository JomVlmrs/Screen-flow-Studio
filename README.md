# Screenflow

A completely offline, high-performance Android gaming and YouTube screen recorder built with Kotlin, Jetpack Compose, and Material 3. Designed for mobile gamers, creators, and streamers with one-tap **Studio Scenes**, anti-corrupt atomic saving, dual-stream synchronized internal + microphone audio, perceptual 0–100% mixer faders, buzz-free DSP filtering, Wi-Fi and wireless headphone non-interference, YouTube-grade AAC audio bitrate and keyframe controls, a floating gaming HUD widget with a live session timer, live self-monitoring (**Hear My Voice**), deduplicated microphone selection, and a dedicated **Microphone Filter** panel.

---

## Features

- **Built for Mobile Gaming & YouTube**
  - **One-Tap Studio Scenes**: Switch full video + audio rigs instantly between **YouTube 16:9** (`1080p60 · Both · Game 100% / Mic 40%`), **Shorts 9:16** (`Vertical 60 · Both · Mic 80% / Game 80%`), **Clean Game** (`1080p60 · Internal Only · 256k AAC`), and **Tutorial** (`1080p30 · Mic Only`).
  - **Capture Orientation**: Switch between **Landscape 16:9** (default for games), **Portrait 9:16** (vertical games & Shorts), and **Auto Detect** with guaranteed even H.264 encoder dimensions.
  - **Game Performance Profiles**: One-tap switching between **Eco 30** (720p · 30 FPS · 5 Mbps), **Balanced** (720p · 60 FPS · 8 Mbps), **Esports 60** (1080p · 60 FPS · 12 Mbps), and **Ultra HD** (1080p · 60 FPS · 16 Mbps).
  - **Live Recording Telemetry**: Live **MIC** and **GAME** mini-meters appear right inside the Record console while capturing, alongside free device storage with **estimated recording time remaining**, floating overlay HUD status, and the **Anti-Corrupt Save · Smooth FPS & A/V Sync Lock** badge.

- **Anti-Corrupt Save, Smooth FPS & A/V Sync Lock**
  - **Atomic Staging & MP4 Verification**: Records to a staging `.mp4.tmp` file first and atomically promotes to `.mp4` only after passing `MediaMetadataRetriever` and `MediaExtractor` container, track, and duration checks—preventing corrupt or unplayable videos from ever entering your Gallery. Active staging files are protected even if you open the Gallery mid-recording.
  - **No Mid-Session Cutoffs**: Holds a CPU `PARTIAL_WAKE_LOCK` during recording, uses `stopWithTask="false"` with Android 14+-compliant foreground service types (`MEDIA_PROJECTION`, adding `MICROPHONE` only when mic capture is active and permitted), runs storage monitoring off the main thread, uses `START_NOT_STICKY`, and safely auto-finalizes if free space drops below `35 MB` or a clip approaches `3.6 GB`.
  - **Smooth Zero-Drop FPS**: Configures hardware H.264 encoding at real-time priority (`KEY_OPERATING_RATE`, `KEY_PRIORITY = 0`, CBR with baseline fallback, zero B-frames, and idle frame repeat) paired with a high-priority video drain thread (`THREAD_PRIORITY_DISPLAY`).
  - **Clock-Locked Audio/Video Sync**: Matches your device's native output sample rate (`48 kHz` / `44.1 kHz`), runs dedicated `URGENT_AUDIO` blocking reader threads with enlarged `AudioRecord` and jitter buffers, uses smooth chunk waiting and bounded drift resync, applies smooth adaptive micro-resampling with clamped floor indexing, and locks video and mixed audio to a shared monotonic clock across start, pause, and resume.

- **Offline, Wi-Fi & Wireless Headphone Safe**
  - **Zero Network Interference**: Screenflow requests **no `INTERNET` permission** and performs zero background network activity, so recording never slows down Wi-Fi or interrupts online matches.
  - **Clean Wireless Headset Audio**: Keeps both Bluetooth SCO and Bluetooth LE headsets out of low-bitrate voice-call mode during **Internal & Microphone** capture so wireless headphones stay in clean stereo A2DP mode without buzzing or dropping quality.
  - **Least-Privilege Permissions**: Uses only strictly required permissions—unused broad storage permissions (`READ_MEDIA_VIDEO`, `READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`) have been removed.

- **Standard Mobile Audio Source & Dual-Stream Capture**
  - **4-Option Audio Source Selector** right on the **Record** screen and at the top of the **Audio Mixer**:
    - **Mute** — Video only, no audio recorded
    - **Internal Audio** — Game & system sound only (Android 10+)
    - **Microphone (External)** — Phone, wired, USB, or Bluetooth mic only
    - **Internal & Microphone (Both)** — Game sound and your voice recorded & mixed together
  - **Independent Streams**: Uses `AudioPlaybackCaptureConfiguration` for internal game audio and a separate `AudioRecord` stream for microphone audio (Android 10+). Muting or adjusting your microphone **never** mutes or lowers internal game audio, and inactive channels clearly show **`OFF`** in the mixer.

- **Floating Gaming HUD Control Widget**
  - Automatically displays a compact, translucent, draggable floating control pill when the app opens (requires the *Display over other apps* permission).
  - Shows a live recording session timer (`00:00` / `HH:MM:SS`) right on the floating pill while recording or paused.
  - Quick controls right over any app or game: **START**, **PAUSE**, **RESUME**, **STOP**, close (**✕** when idle), and live **MIC ON / MUTED** toggle synced with the Audio Mixer.
  - Ongoing foreground notification with **Pause / Resume** and **Stop** actions.

- **Real-Time Audio Mixer**
  - Broadcast-style horizontal dBFS meters (`-60` to `0 dB`) with green, amber, and red zones, decaying peak-hold markers, clipping (`CLIP`) alerts, and an active **AAC bitrate badge** (`96–256k AAC`) for both **Microphone** and **Internal Audio** (including live recording meters while capturing).
  - Live microphone level tracking powered by real `AudioRecord` PCM input (post-fader RMS and peak dBFS).
  - **Independent Perceptual 0–100% Faders**: Uses a smooth broadcast taper (`^1.75` curve with `5 ms` sample-by-sample gain ramping) so `100%`, `80%`, `50%`, and `25%` have clear, natural loudness separation with zero zipper noise or cross-channel interference. Sliders update the live capture engine directly in memory with atomic state updates, exact rounded percentages, and symmetric auto-unmute / saved-level restore on both channels.
  - **Hear My Voice** live self-monitoring matched 1:1 to the recorded perceptual gain curve, with acoustic echo cancellation (when supported by the device) and a headphones warning to prevent speaker feedback.
  - One-tap audio presets:
    - **YouTuber Mode**: Game 100% · Mic 40%
    - **Streamer Mode**: Mic 80% · Game 80%
    - **Custom Mode**: Manual audio mix

- **Smart Microphone Detection & Mute**
  - Automatically detects USB Type-C, 3.5mm wired headset, Bluetooth/BLE wireless, and built-in microphones.
  - Deduplicates repeated hardware entries (multi-capsule built-in arrays, paired USB entries, wired headset/headphone pairs, and Bluetooth profiles) into one clean entry per mic.
  - Updates automatically when mics are plugged in or disconnected.
  - Tap any detected mic to route recordings to it (Android 9+), and toggle mute/unmute directly on each row—synced live with the floating widget.

- **Microphone Filter (Buzz-Free DSP)**
  - Allocation-free real-time DSP engine synced live (including 80 Hz / 120 Hz mode switches) to both active recordings and **Hear My Voice** preview.
  - **Hum & Noise Suppression**: Real high-pass filtering with **Voice Clean (80 Hz)** and **Strong (120 Hz)** modes plus a 20 Hz DC blocker to remove electrical hum and low-end rumble.
  - **Click-Free Noise Gate**: Smooth millisecond-scale attack, release, and hold hysteresis prevents chattering and buzz around the threshold while enforcing safe open/close separation.
  - **2-Band EQ, Gain, Compressor & Limiter**: Flat default Bass / Treble tilt EQ (`0 dB`, adjustable `-6` to `+6 dB`), Gain (`-12` to `+12 dB`), soft compressor, soft-knee limiter, and NaN/denormal guards.
  - Smooth gap decay and 64-frame overflow fade-in eliminate crackling and pops during audio delivery spikes, with an encoder input buffer bounds check and safe configuration fallback.
  - One-tap **Optimize** action applies clean, buzz-free vocal defaults.

- **Device-Aware Settings & Recordings Gallery**
  - Configure resolution, frame rate (FPS), video bitrate (with **estimated MB/min** readout), YouTube-grade **AAC Audio Bitrate** (`96 / 128 / 192★ / 256 kbps`), **Keyframe Interval** (`1s Edit / 2s Balanced / 4s Compact`), countdown timer, capture orientation, floating widget toggle, and live accelerometer **Shake-to-Stop** (with 1.5s warm-up and two-hit threshold to prevent accidental stops), or tap **Optimize** to calibrate for your device hardware.
  - All settings persist automatically across app restarts via `SharedPreferences`.
  - Browse verified `Screenflow_*.mp4` recordings (with formatted clip durations) in the **Gallery** tab, watch them in the built-in dark video player (with loading indicator, anchored controls, error handling, and clean teardown), share safely via Android's share sheet, or delete clips with confirmation.

---

## How to Use

### 1. Grant Permissions on First Launch
When prompted by Android, allow:
- **Microphone** (`RECORD_AUDIO`) — required to record voice audio, track real-time dBFS levels, and use **Hear My Voice**.
- **Display over other apps** (`SYSTEM_ALERT_WINDOW`) — required to show the floating control widget over games and apps.
- **Notifications** (`POST_NOTIFICATIONS`) — required for foreground recording stability and status controls on Android 13+.
- **Screen capture consent** — Android asks each time you start a recording.

### 2. Pick a Studio Scene, Audio Source & Game Profile on the Record Tab
1. Tap a **Studio Scene** (**YouTube 16:9**, **Shorts 9:16**, **Clean Game**, or **Tutorial**) to set video + audio in one tap, or customize **Capture Orientation** and **Game Performance** profile (**Eco 30**, **Balanced**, **Esports 60**, or **Ultra HD**).
2. Under **Audio Source**, tap **Mute**, **Internal**, **Mic**, or **Both**.
3. Pick **YouTuber** (`Game 100% / Mic 40%`), **Streamer** (`Game 80% / Mic 80%`), or **Custom**.

### 3. Record with the App or Floating Widget
1. Tap **Start Recording** (or tap **START** on the floating widget pill).
2. Drag the floating widget anywhere on screen—it stays cleanly above your game even if Screenflow leaves Recents.
3. While recording, use **PAUSE**, **RESUME**, **STOP**, or tap **MIC ON / MUTED** at any time without affecting internal game sound.
4. Recordings are verified and saved automatically as `Screenflow_*.mp4` files in the app's Movies directory and appear in the **Gallery** tab.

### 4. Mix Audio & Monitor Levels
1. Open the **Mixer** tab.
2. Choose **Mute**, **Internal Audio**, **Microphone**, or **Internal & Mic** at the top (excluded channels cleanly display **`OFF`** while keeping your saved slider values).
3. Drag the **Microphone** and **Internal Audio** sliders between **0% and 100%** and watch the live dBFS meters:
   - **Green (`-60` to `-20 dB`)**: Quiet / normal ambient level
   - **Amber (`-20` to `-9 dB`)**: Ideal speaking / game mix range
   - **Red (`-9` to `0 dB`)**: Too loud — lower the slider if **CLIP** lights up
4. Toggle independent mutes on either channel at any time—muting Microphone never mutes Internal Audio, and vice versa.

### 5. Hear Your Own Voice Live
1. Connect wired, USB, or Bluetooth headphones (recommended to prevent echo/feedback).
2. In the **Mixer** tab under **Microphone**, toggle **Hear My Voice** on.
3. Adjust the **Microphone** volume slider to test your voice balance in real time.
4. Toggling **Mute** (from the fader, detected mic row, or floating widget) silences monitoring immediately.
5. **Hear My Voice** automatically pauses when you leave the Mixer tab or start a screen recording.

### 6. Choose & Mute Detected Microphones
1. Scroll to **Detected Microphones** in the **Mixer** tab.
2. Plug in a USB Type-C, 3.5mm, or Bluetooth mic—the list updates automatically with duplicates removed (or tap the **Refresh** icon in the top bar).
3. Tap a microphone row (or its radio button) to select it for recording.
4. Tap the mic icon button on a row to toggle live mute/unmute (synced with the floating widget).

### 7. Adjust Microphone Filters & YouTube Export Settings
1. Open the **Filter** tab (**Microphone Filter**) and tap **Optimize** or fine-tune **Noise Suppression** (`80 Hz` / `120 Hz`), **Noise Gate**, **Compressor**, **Limiter**, **2-Band EQ**, and **Gain**.
2. Tap the **Settings** gear icon on the **Record** tab to calibrate resolution, FPS, video bitrate, **AAC Audio Bitrate** (`192 kbps` recommended for YouTube), **Keyframe Interval** (`1s–2s` for smooth editing), orientation, or countdown timer.

---

## Troubleshooting

- **Hearing buzz or hiss on mic or wireless headphones:** Leave EQ at its flat `0 dB` default, try **Strong (120 Hz)** hum cut in the **Filter** tab, and use **Internal & Microphone** mode (which keeps Bluetooth LE/SCO headsets in clean stereo mode). Plug in headphones before enabling **Hear My Voice**.
- **Floating widget doesn't appear:** Make sure *Display over other apps* is enabled for Screenflow in Android Settings (you can also tap the Overlay HUD card on the Record screen), and check that **Floating Control Widget** is turned on in the app.
- **No microphone permission granted:** Screenflow still lets you record **Mute** or **Internal Audio** without mic permission, and prompts cleanly if you switch to a mic-enabled source.
- **Some games don't allow internal audio recording:** Android's `AudioPlaybackCaptureConfiguration` requires Android 10+ and respects apps that explicitly opt out of audio capture (`ALLOW_CAPTURE_BY_NONE`).
- **Short clip wasn't saved:** Recordings shorter than ~150 ms or stopped before valid video frames are written are automatically discarded by the anti-corruption guard so broken MP4 files never appear in your Gallery.
- **Recording stopped automatically during a very long match:** If free storage drops below `35 MB` or a single MP4 reaches `3.6 GB`, Screenflow cleanly finalizes and saves the video early to avoid corrupting the file.
- **Selected USB/Bluetooth mic falls back to default:** Manual microphone routing via `setPreferredDevice` requires Android 9 (API 28) or newer and vendor driver support.

---

## Tech Stack

- **Language:** Kotlin
- **UI:** Jetpack Compose + Material 3 (Edge-to-Edge dark gaming studio theme)
- **Video & Integrity:** `MediaProjection`, `VirtualDisplay`, `MediaCodec` (H.264), `MediaMuxer`, `MediaMetadataRetriever`, `MediaExtractor`, `MediaRecorder` (API ≤ 28 fallback), `PowerManager.WakeLock`
- **Audio Engine & DSP:** `AudioPlaybackCaptureConfiguration`, `AudioRecord`, `AudioTrack`, `AcousticEchoCanceler`, `AudioManager`, `AudioDeviceCallback`, custom `MicDspProcessor` (DC blocker, 80/120 Hz HPF, hysteresis gate, tilt EQ, compressor, soft-knee limiter)
- **Sensors & Storage:** `SensorManager` (accelerometer Shake-to-Stop), `SharedPreferences` (settings persistence), `StatFs` (background storage watchdog), `FileProvider`
- **Architecture:** MVVM with `StateFlow` and Navigation Compose (100% offline, zero `INTERNET` permission)
