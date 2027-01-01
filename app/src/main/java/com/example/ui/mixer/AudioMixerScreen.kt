package com.example.ui.mixer

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Headset
import androidx.compose.material.icons.rounded.HeadsetMic
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.audio.LiveMicMonitor
import com.example.audio.METER_CEIL_DB
import com.example.audio.METER_FLOOR_DB
import com.example.audio.MicFilterParams
import com.example.audio.MonitorStatus
import com.example.audio.dbToMeterNorm
import com.example.audio.volumeSliderToGain
import com.example.data.AudioPreset
import com.example.data.AudioSourceMode
import com.example.data.MicCategory
import com.example.data.MicrophoneDetector
import com.example.data.RecorderSettings
import com.example.service.ScreenRecordService
import com.example.ui.components.IconBadge
import com.example.ui.components.SpecPill
import com.example.ui.components.StudioCard
import com.example.ui.components.StudioSectionHeader
import kotlinx.coroutines.delay
import kotlin.math.log10
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioMixerScreen(
    settings: RecorderSettings,
    onUpdateSettings: (RecorderSettings) -> RecorderSettings,
    onNavigateToMicFilters: () -> Unit,
    onBackClick: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onUpdateSettingsTransform: ((RecorderSettings) -> RecorderSettings) -> Unit = { transform ->
        onUpdateSettings(transform(settings))
    }
) {
    val context = LocalContext.current
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    var refreshKey by remember { mutableIntStateOf(0) }
    val isMicMuted by ScreenRecordService.isMicMutedFlow.collectAsState()

    // Automatically refresh microphone list when USB, 3.5mm, or Bluetooth mics are plugged/unplugged
    DisposableEffect(audioManager) {
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                refreshKey++
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                refreshKey++
            }
        }
        audioManager.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
        onDispose {
            audioManager.unregisterAudioDeviceCallback(callback)
        }
    }

    val detectedMics = remember(refreshKey) {
        MicrophoneDetector.getDeduplicatedMicrophones(audioManager)
    }

    val activeMic = remember(detectedMics, settings.selectedMicKey) {
        detectedMics.firstOrNull { it.canonicalKey == settings.selectedMicKey }
            ?: detectedMics.firstOrNull()
    }

    // Keep saved deviceId aligned if a previously chosen mic gets re-plugged with a new Android device ID
    LaunchedEffect(activeMic?.canonicalKey, activeMic?.deviceId) {
        val mic = activeMic ?: return@LaunchedEffect
        if (settings.selectedMicKey == mic.canonicalKey &&
            settings.selectedMicDeviceId != mic.deviceId
        ) {
            onUpdateSettingsTransform { current ->
                current.copy(selectedMicDeviceId = mic.deviceId)
            }
        }
    }

    val setMicMuted: (Boolean) -> Unit = { muted ->
        ScreenRecordService.setMicMuted(context, muted)
    }

    val safeMicVol = settings.micVolume.coerceIn(0f, 1f)
    val safeInternalVol = settings.internalAudioVolume.coerceIn(0f, 1f)

    // Real-time microphone level monitor (AudioRecord PCM -> RMS/Peak dBFS)
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val isRecording by ScreenRecordService.isRecordingFlow.collectAsState()
    val isPreparingRecording by ScreenRecordService.isPreparingRecordingFlow.collectAsState()
    val isCaptureBusy = isRecording || isPreparingRecording
    val micMonitor = remember { LiveMicMonitor(context.applicationContext) }
    val micMeter by micMonitor.meterState.collectAsState()
    var liveMonitorEnabled by remember { mutableStateOf(true) }
    var hearMyVoice by remember { mutableStateOf(false) }
    var pendingHearMyVoice by remember { mutableStateOf(false) }
    var isScreenResumed by remember { mutableStateOf(true) }
    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val hasHeadphonesConnected = remember(refreshKey) {
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { dev ->
            when (dev.type) {
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_USB_DEVICE,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_BLE_HEADSET -> true
                else -> false
            }
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
        if (granted) {
            liveMonitorEnabled = true
            if (pendingHearMyVoice) {
                hearMyVoice = true
                pendingHearMyVoice = false
            }
        } else {
            pendingHearMyVoice = false
            hearMyVoice = false
        }
    }

    // Independent internal audio & microphone mute states synced with ScreenRecordService dual-stream engine
    val isInternalMuted by ScreenRecordService.isInternalMutedFlow.collectAsState()
    val liveRecMicDb by ScreenRecordService.liveMicDbFlow.collectAsState()
    val liveRecInternalDb by ScreenRecordService.liveInternalDbFlow.collectAsState()
    var lastNonZeroMicVol by remember { mutableFloatStateOf(if (safeMicVol > 0.01f) safeMicVol else 0.4f) }
    var lastNonZeroInternalVol by remember { mutableFloatStateOf(if (safeInternalVol > 0.01f) safeInternalVol else 0.8f) }
    LaunchedEffect(safeMicVol) {
        if (safeMicVol > 0.01f) {
            lastNonZeroMicVol = safeMicVol
        }
    }
    LaunchedEffect(safeInternalVol) {
        if (safeInternalVol > 0.01f) {
            lastNonZeroInternalVol = safeInternalVol
        }
    }
    LaunchedEffect(safeMicVol) {
        ScreenRecordService.setMicVolume(context, safeMicVol)
    }
    LaunchedEffect(safeInternalVol) {
        ScreenRecordService.setInternalVolume(context, safeInternalVol)
    }

    // Real device STREAM_MUSIC volume + playback activity tracking
    var deviceMusicVol by remember {
        mutableIntStateOf(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))
    }
    val deviceMusicMax = remember {
        audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    }
    var isMusicPlaying by remember { mutableStateOf(audioManager.isMusicActive) }

    DisposableEffect(context, audioManager) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                deviceMusicVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                isMusicPlaying = audioManager.isMusicActive
            }
        }
        try {
            ContextCompat.registerReceiver(
                context,
                receiver,
                IntentFilter("android.media.VOLUME_CHANGED_ACTION"),
                ContextCompat.RECEIVER_EXPORTED
            )
        } catch (_: Exception) {
        }
        onDispose {
            try {
                context.unregisterReceiver(receiver)
            } catch (_: Exception) {
            }
        }
    }

    LaunchedEffect(audioManager, isScreenResumed) {
        if (!isScreenResumed) return@LaunchedEffect
        while (true) {
            deviceMusicVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            isMusicPlaying = audioManager.isMusicActive
            delay(350L)
        }
    }

    val micEnabledBySource = settings.audioSource == AudioSourceMode.MIC_ONLY ||
        settings.audioSource == AudioSourceMode.MIC_AND_INTERNAL
    val internalEnabledBySource = settings.audioSource == AudioSourceMode.INTERNAL_ONLY ||
        settings.audioSource == AudioSourceMode.MIC_AND_INTERNAL

    // Keep post-fader gain, mute, DSP filters, and Hear My Voice playback synced immediately
    SideEffect {
        micMonitor.gainMultiplier = safeMicVol
        micMonitor.isMuted = isMicMuted || !micEnabledBySource
        micMonitor.filterParams = MicFilterParams.fromSettings(settings)
        micMonitor.monitorAudioOutput = hearMyVoice && liveMonitorEnabled && micEnabledBySource && !isCaptureBusy
    }

    // Pause/resume real AudioRecord monitoring safely with Activity lifecycle
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    isScreenResumed = true
                    hasMicPermission = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.RECORD_AUDIO
                    ) == PackageManager.PERMISSION_GRANTED
                }
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    isScreenResumed = false
                    micMonitor.stop()
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            micMonitor.stop()
        }
    }

    LaunchedEffect(hasMicPermission, liveMonitorEnabled, micEnabledBySource, isScreenResumed, isCaptureBusy, activeMic?.deviceId) {
        when {
            !micEnabledBySource -> {
                hearMyVoice = false
                micMonitor.stop()
            }
            !hasMicPermission -> micMonitor.setStatus(MonitorStatus.PERMISSION_REQUIRED)
            isCaptureBusy -> micMonitor.setStatus(MonitorStatus.BUSY_RECORDING)
            !liveMonitorEnabled || !isScreenResumed -> micMonitor.stop()
            else -> micMonitor.start(scope, activeMic?.deviceId ?: -1)
        }
    }

    val deviceMusicRatio = (deviceMusicVol.toFloat() / deviceMusicMax.toFloat()).coerceIn(0f, 1f)
    val effectiveInternalGain = if (isInternalMuted) 0f else (volumeSliderToGain(safeInternalVol) * deviceMusicRatio).coerceIn(0f, 1f)
    val internalDb = if (effectiveInternalGain > 0.0005f) {
        (20.0 * log10(effectiveInternalGain.toDouble())).toFloat().coerceIn(METER_FLOOR_DB, METER_CEIL_DB)
    } else {
        METER_FLOOR_DB
    }
    val internalNorm = dbToMeterNorm(internalDb)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                ),
                title = {
                    Column {
                        Text(
                            text = "Audio Mixer",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = "${settings.audioSource.label} · 0–100% range",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { refreshKey++ },
                        modifier = Modifier.testTag("refresh_mics_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh Microphones",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(bottom = contentPadding.calculateBottomPadding())
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Standard Mobile Screen Recorder Audio Source Selector (2x2 Grid)
            StudioSectionHeader(
                title = "Audio Source",
                trailing = {
                    val activeAccent = when (settings.audioSource) {
                        AudioSourceMode.MUTED -> MaterialTheme.colorScheme.onSurfaceVariant
                        AudioSourceMode.INTERNAL_ONLY -> MaterialTheme.colorScheme.primary
                        AudioSourceMode.MIC_ONLY -> MaterialTheme.colorScheme.secondary
                        AudioSourceMode.MIC_AND_INTERNAL -> MaterialTheme.colorScheme.tertiary
                    }
                    SpecPill(
                        label = settings.audioSource.shortLabel,
                        leadingDotColor = activeAccent
                    )
                }
            )
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                AudioSourceMode.entries.chunked(2).forEach { rowModes ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        rowModes.forEach { mode ->
                            val selected = settings.audioSource == mode
                            val modeIcon = when (mode) {
                                AudioSourceMode.MUTED -> Icons.AutoMirrored.Rounded.VolumeOff
                                AudioSourceMode.INTERNAL_ONLY -> Icons.Rounded.Headset
                                AudioSourceMode.MIC_ONLY -> Icons.Rounded.Mic
                                AudioSourceMode.MIC_AND_INTERNAL -> Icons.Rounded.GraphicEq
                            }
                            val accent = when (mode) {
                                AudioSourceMode.MUTED -> MaterialTheme.colorScheme.error
                                AudioSourceMode.INTERNAL_ONLY -> MaterialTheme.colorScheme.primary
                                AudioSourceMode.MIC_ONLY -> MaterialTheme.colorScheme.secondary
                                AudioSourceMode.MIC_AND_INTERNAL -> MaterialTheme.colorScheme.tertiary
                            }
                            val cardTitle = when (mode) {
                                AudioSourceMode.MUTED -> "Mute"
                                AudioSourceMode.INTERNAL_ONLY -> "Internal Audio"
                                AudioSourceMode.MIC_ONLY -> "Microphone"
                                AudioSourceMode.MIC_AND_INTERNAL -> "Internal & Mic"
                            }
                            val shortDesc = when (mode) {
                                AudioSourceMode.MUTED -> "No audio recorded"
                                AudioSourceMode.INTERNAL_ONLY -> "Game & system sound"
                                AudioSourceMode.MIC_ONLY -> "Phone, wired, USB or BT"
                                AudioSourceMode.MIC_AND_INTERNAL -> "Game sound + voice"
                            }
                            AudioSourceGridCard(
                                title = cardTitle,
                                subtitle = shortDesc,
                                icon = modeIcon,
                                accentColor = accent,
                                selected = selected,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("mixer_audio_source_${mode.name.lowercase()}"),
                                onClick = {
                                    onUpdateSettingsTransform { current ->
                                        current.copy(audioSource = mode)
                                    }
                                }
                            )
                        }
                    }
                }
            }

            // Quick Audio Profiles
            StudioSectionHeader(title = "Audio Profiles")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ProfilePresetCard(
                    title = "YouTuber Mode",
                    mixSummary = "Game 100% · Mic 40%",
                    caption = "Crisp gameplay focus",
                    icon = Icons.Rounded.SportsEsports,
                    accentColor = MaterialTheme.colorScheme.tertiary,
                    selected = settings.audioPreset == AudioPreset.YOUTUBER,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("preset_youtuber"),
                    onClick = {
                        ScreenRecordService.setMixVolumes(context, 0.4f, 1.0f)
                        onUpdateSettingsTransform { current ->
                            current.copy(
                                audioPreset = AudioPreset.YOUTUBER,
                                micVolume = 0.4f,
                                internalAudioVolume = 1.0f,
                                audioSource = AudioSourceMode.MIC_AND_INTERNAL
                            )
                        }
                    }
                )
                ProfilePresetCard(
                    title = "Streamer Mode",
                    mixSummary = "Mic 80% · Game 80%",
                    caption = "Balanced live mix",
                    icon = Icons.Rounded.LiveTv,
                    accentColor = MaterialTheme.colorScheme.primary,
                    selected = settings.audioPreset == AudioPreset.STREAMER,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("preset_streamer"),
                    onClick = {
                        ScreenRecordService.setMixVolumes(context, 0.8f, 0.8f)
                        onUpdateSettingsTransform { current ->
                            current.copy(
                                audioPreset = AudioPreset.STREAMER,
                                micVolume = 0.8f,
                                internalAudioVolume = 0.8f,
                                audioSource = AudioSourceMode.MIC_AND_INTERNAL
                            )
                        }
                    }
                )
            }

            // Studio Real-Time Audio Mixer (capped strictly at 100%)
            StudioSectionHeader(
                title = "Live Audio Mixer",
                trailing = {
                    val liveActive = micEnabledBySource && micMeter.status == MonitorStatus.ACTIVE && liveMonitorEnabled
                    SpecPill(
                        label = if (liveActive) "LIVE · ${settings.audioBitrateKbps}k AAC" else "${settings.audioBitrateKbps}k AAC",
                        leadingDotColor = when {
                            !micEnabledBySource && !internalEnabledBySource -> MaterialTheme.colorScheme.onSurfaceVariant
                            micEnabledBySource && isMicMuted -> MaterialTheme.colorScheme.error
                            liveActive -> MaterialTheme.colorScheme.secondary
                            else -> null
                        }
                    )
                }
            )
            StudioCard {
                val micStatusLabel = when {
                    !micEnabledBySource -> "OFF"
                    isMicMuted || safeMicVol <= 0.001f -> "MUTED"
                    micMeter.isClipping -> "CLIP"
                    micMeter.status == MonitorStatus.ACTIVE && hearMyVoice -> "MON + LIVE"
                    micMeter.status == MonitorStatus.ACTIVE -> "LIVE"
                    micMeter.status == MonitorStatus.BUSY_RECORDING -> "REC"
                    micMeter.status == MonitorStatus.PERMISSION_REQUIRED -> "LOCKED"
                    micMeter.status == MonitorStatus.ERROR -> "UNAVAILABLE"
                    else -> "PAUSED"
                }
                val micStatusColor = when {
                    !micEnabledBySource -> MaterialTheme.colorScheme.onSurfaceVariant
                    isMicMuted || safeMicVol <= 0.001f || micMeter.isClipping -> MaterialTheme.colorScheme.error
                    micMeter.status == MonitorStatus.ACTIVE && hearMyVoice -> MaterialTheme.colorScheme.primary
                    micMeter.status == MonitorStatus.ACTIVE -> MaterialTheme.colorScheme.secondary
                    micMeter.status == MonitorStatus.BUSY_RECORDING -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                val micSubtitle = when {
                    !micEnabledBySource -> "Off — switch Audio Source to enable Mic"
                    isMicMuted -> "Muted · Unmute to hear & monitor voice"
                    micMeter.isClipping -> "Clipping! Lower volume below red zone"
                    micMeter.status == MonitorStatus.ACTIVE && hearMyVoice ->
                        "Monitoring live to ${if (hasHeadphonesConnected) "headphones" else "speaker"}"
                    micMeter.status == MonitorStatus.ACTIVE -> activeMic?.productName ?: "Live voice input"
                    micMeter.status == MonitorStatus.BUSY_RECORDING -> "Mic in use by active recording"
                    micMeter.status == MonitorStatus.PERMISSION_REQUIRED -> "Grant mic permission for live monitor"
                    micMeter.status == MonitorStatus.ERROR -> "Microphone unavailable"
                    else -> "Live meter paused"
                }

                val recMicActive = isRecording && micEnabledBySource
                val dispMicRmsNorm = if (!micEnabledBySource) 0f else if (recMicActive) dbToMeterNorm(liveRecMicDb.first) else micMeter.rmsNorm
                val dispMicPeakNorm = if (!micEnabledBySource) 0f else if (recMicActive) dbToMeterNorm(liveRecMicDb.second) else micMeter.peakNorm
                val dispMicPeakHoldNorm = if (!micEnabledBySource) 0f else if (recMicActive) dbToMeterNorm(liveRecMicDb.second) else micMeter.peakHoldNorm
                val dispMicPeakDb = if (!micEnabledBySource) METER_FLOOR_DB else if (recMicActive) liveRecMicDb.second else micMeter.peakDb
                val dispMicClipping = micEnabledBySource && if (recMicActive) liveRecMicDb.second >= -1.0f && !isMicMuted else micMeter.isClipping

                BroadcastMixerChannel(
                    title = "Microphone",
                    subtitle = micSubtitle,
                    volume = safeMicVol,
                    meterRmsNorm = dispMicRmsNorm,
                    meterPeakNorm = dispMicPeakNorm,
                    meterPeakHoldNorm = dispMicPeakHoldNorm,
                    meterPeakDb = dispMicPeakDb,
                    isMuted = isMicMuted,
                    isSourceOff = !micEnabledBySource,
                    isClipping = dispMicClipping,
                    statusLabel = micStatusLabel,
                    statusColor = micStatusColor,
                    accentColor = MaterialTheme.colorScheme.secondary,
                    activeIcon = Icons.Rounded.Mic,
                    mutedIcon = Icons.Rounded.MicOff,
                    sliderTag = "mic_volume_slider",
                    muteTag = "mic_fader_mute_button",
                    onToggleMute = {
                        if (!micEnabledBySource) {
                            onUpdateSettingsTransform { current ->
                                val hasInternal = current.audioSource == AudioSourceMode.INTERNAL_ONLY ||
                                    current.audioSource == AudioSourceMode.MIC_AND_INTERNAL
                                current.copy(
                                    audioSource = if (hasInternal) {
                                        AudioSourceMode.MIC_AND_INTERNAL
                                    } else {
                                        AudioSourceMode.MIC_ONLY
                                    }
                                )
                            }
                            setMicMuted(false)
                        } else if (isMicMuted || safeMicVol <= 0.001f) {
                            setMicMuted(false)
                            if (safeMicVol <= 0.001f) {
                                val restored = lastNonZeroMicVol.coerceIn(0.1f, 1f)
                                ScreenRecordService.setMicVolume(context, restored)
                                onUpdateSettingsTransform { current ->
                                    current.copy(
                                        micVolume = restored,
                                        audioPreset = AudioPreset.CUSTOM
                                    )
                                }
                            }
                        } else {
                            setMicMuted(true)
                        }
                    },
                    onVolumeChange = { nextVol ->
                        val clamped = nextVol.coerceIn(0f, 1f)
                        ScreenRecordService.setMicVolume(context, clamped)
                        if (clamped > 0.01f && isMicMuted) {
                            setMicMuted(false)
                        }
                        onUpdateSettingsTransform { current ->
                            current.copy(
                                micVolume = clamped,
                                audioPreset = AudioPreset.CUSTOM
                            )
                        }
                    },
                    footerContent = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            // Live "Hear My Voice" (Monitor & Output) control strip
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = if (hearMyVoice) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
                                },
                                border = BorderStroke(
                                    width = 1.dp,
                                    color = if (hearMyVoice) {
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                                    } else {
                                        MaterialTheme.colorScheme.outlineVariant
                                    }
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Headphones,
                                                contentDescription = null,
                                                tint = if (hearMyVoice) MaterialTheme.colorScheme.primary
                                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Column {
                                                Text(
                                                    text = "Hear My Voice",
                                                    style = MaterialTheme.typography.titleSmall,
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                                Text(
                                                    text = when {
                                                        isRecording -> "Unavailable while recording"
                                                        hearMyVoice && isMicMuted -> "On · Unmute mic to listen"
                                                        hearMyVoice -> "Monitor output active"
                                                        else -> "Play mic live to test your voice"
                                                    },
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = if (hearMyVoice) MaterialTheme.colorScheme.primary
                                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                        Switch(
                                            checked = hearMyVoice && !isCaptureBusy,
                                            enabled = !isCaptureBusy,
                                            onCheckedChange = { enabled ->
                                                if (enabled) {
                                                    if (!hasMicPermission) {
                                                        pendingHearMyVoice = true
                                                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                                    } else {
                                                        liveMonitorEnabled = true
                                                        hearMyVoice = true
                                                    }
                                                } else {
                                                    pendingHearMyVoice = false
                                                    hearMyVoice = false
                                                }
                                            },
                                            colors = SwitchDefaults.colors(
                                                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                                                checkedTrackColor = MaterialTheme.colorScheme.primary
                                            ),
                                            modifier = Modifier.testTag("hear_my_voice_toggle")
                                        )
                                    }

                                    if (hearMyVoice && !hasHeadphonesConnected && !isRecording) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.WarningAmber,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.tertiary,
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Text(
                                                text = "Headphones recommended to prevent speaker echo",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.tertiary
                                            )
                                        }
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = when (micMeter.status) {
                                        MonitorStatus.ACTIVE -> "Post-fader live dBFS · Peak hold enabled"
                                        MonitorStatus.PERMISSION_REQUIRED -> "Required to track & hear your voice"
                                        MonitorStatus.BUSY_RECORDING -> "Live monitor pauses while recording"
                                        else -> "Toggle live mic tracking"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f)
                                )
                                if (micMeter.status == MonitorStatus.PERMISSION_REQUIRED) {
                                    TextButton(
                                        onClick = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                                        modifier = Modifier.testTag("enable_live_mic_meter_button")
                                    ) {
                                        Text(
                                            text = "Enable Mic",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                } else if (!isCaptureBusy) {
                                    TextButton(
                                        onClick = {
                                            val next = !liveMonitorEnabled
                                            liveMonitorEnabled = next
                                            if (!next) hearMyVoice = false
                                        },
                                        modifier = Modifier.testTag("toggle_live_mic_monitor_button")
                                    ) {
                                        Text(
                                            text = if (liveMonitorEnabled) "Pause Meter" else "Start Meter",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = if (liveMonitorEnabled) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }
                    }
                )

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )

                val recInternalActive = isRecording && internalEnabledBySource
                val internalEffMuted = internalEnabledBySource && (isInternalMuted || safeInternalVol <= 0.001f || (!recInternalActive && deviceMusicVol == 0))
                val internalStatusLabel = when {
                    !internalEnabledBySource -> "OFF"
                    internalEffMuted -> "MUTED"
                    recInternalActive -> "LIVE REC"
                    isMusicPlaying -> "PLAYING"
                    else -> "READY"
                }
                val internalStatusColor = when {
                    !internalEnabledBySource -> MaterialTheme.colorScheme.onSurfaceVariant
                    internalEffMuted -> MaterialTheme.colorScheme.error
                    recInternalActive || isMusicPlaying -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                val deviceVolPct = (deviceMusicRatio * 100f).roundToInt().coerceIn(0, 100)
                val dispIntRmsNorm = if (!internalEnabledBySource) 0f else if (recInternalActive) dbToMeterNorm(liveRecInternalDb.first) else if (isMusicPlaying) internalNorm else internalNorm * 0.35f
                val dispIntPeakNorm = if (!internalEnabledBySource) 0f else if (recInternalActive) dbToMeterNorm(liveRecInternalDb.second) else internalNorm
                val dispIntPeakDb = if (!internalEnabledBySource) METER_FLOOR_DB else if (recInternalActive) liveRecInternalDb.second else internalDb

                BroadcastMixerChannel(
                    title = "Internal Audio",
                    subtitle = when {
                        !internalEnabledBySource -> "Off — switch Audio Source to enable Internal Audio"
                        isInternalMuted -> "Muted · Mic stays ON independently"
                        recInternalActive -> "Capturing separate game audio track"
                        deviceMusicVol == 0 -> "Device media volume is 0%"
                        isMusicPlaying -> "Media active · System vol $deviceVolPct%"
                        else -> "Game & system · System vol $deviceVolPct%"
                    },
                    volume = safeInternalVol,
                    meterRmsNorm = dispIntRmsNorm,
                    meterPeakNorm = dispIntPeakNorm,
                    meterPeakHoldNorm = dispIntPeakNorm,
                    meterPeakDb = dispIntPeakDb,
                    isMuted = isInternalMuted,
                    isSourceOff = !internalEnabledBySource,
                    isClipping = internalEnabledBySource && recInternalActive && liveRecInternalDb.second >= -1.0f && !isInternalMuted,
                    statusLabel = internalStatusLabel,
                    statusColor = internalStatusColor,
                    accentColor = MaterialTheme.colorScheme.primary,
                    activeIcon = Icons.AutoMirrored.Rounded.VolumeUp,
                    mutedIcon = Icons.AutoMirrored.Rounded.VolumeOff,
                    sliderTag = "internal_volume_slider",
                    muteTag = "internal_fader_mute_button",
                    onToggleMute = {
                        if (!internalEnabledBySource) {
                            onUpdateSettingsTransform { current ->
                                val hasMic = current.audioSource == AudioSourceMode.MIC_ONLY ||
                                    current.audioSource == AudioSourceMode.MIC_AND_INTERNAL
                                current.copy(
                                    audioSource = if (hasMic) {
                                        AudioSourceMode.MIC_AND_INTERNAL
                                    } else {
                                        AudioSourceMode.INTERNAL_ONLY
                                    }
                                )
                            }
                            ScreenRecordService.setInternalMuted(context, false)
                        } else if (isInternalMuted || safeInternalVol <= 0.001f) {
                            ScreenRecordService.setInternalMuted(context, false)
                            if (safeInternalVol <= 0.001f) {
                                val restored = lastNonZeroInternalVol.coerceIn(0.1f, 1f)
                                ScreenRecordService.setInternalVolume(context, restored)
                                onUpdateSettingsTransform { current ->
                                    current.copy(
                                        internalAudioVolume = restored,
                                        audioPreset = AudioPreset.CUSTOM
                                    )
                                }
                            }
                        } else {
                            ScreenRecordService.setInternalMuted(context, true)
                        }
                    },
                    onVolumeChange = { nextVol ->
                        val clamped = nextVol.coerceIn(0f, 1f)
                        ScreenRecordService.setInternalVolume(context, clamped)
                        if (clamped > 0.01f && isInternalMuted) {
                            ScreenRecordService.setInternalMuted(context, false)
                        }
                        onUpdateSettingsTransform { current ->
                            current.copy(
                                internalAudioVolume = clamped,
                                audioPreset = AudioPreset.CUSTOM
                            )
                        }
                    },
                    footerContent = {
                        Text(
                            text = "Separate from Microphone · Muting mic never mutes game audio (Android 10+)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                )
            }

            // Detected Microphones (Strictly Deduplicated, Selectable, Live Mute/Unmute)
            StudioSectionHeader(
                title = "Detected Microphones",
                trailing = {
                    SpecPill(
                        label = "${if (detectedMics.isEmpty()) 1 else detectedMics.size} UNIQUE",
                        leadingDotColor = if (isMicMuted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary
                    )
                }
            )
            StudioCard {
                if (detectedMics.isEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            IconBadge(
                                icon = Icons.Rounded.PhoneAndroid,
                                tint = if (isMicMuted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary,
                                containerColor = if (isMicMuted) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer
                            )
                            Column {
                                Text(
                                    text = "Built-in Microphone",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = if (isMicMuted) "Muted · Tap mic button to unmute" else "Active · Plug in USB, 3.5mm, or wireless mic",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isMicMuted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        IconButton(
                            onClick = { setMicMuted(!isMicMuted) },
                            modifier = Modifier.testTag("detected_mic_mute_default")
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(
                                        if (isMicMuted) MaterialTheme.colorScheme.errorContainer
                                        else MaterialTheme.colorScheme.secondaryContainer
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (isMicMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                                    contentDescription = if (isMicMuted) "Unmute Built-in Microphone" else "Mute Built-in Microphone",
                                    tint = if (isMicMuted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        detectedMics.forEachIndexed { idx, mic ->
                            val isSelected = activeMic?.canonicalKey == mic.canonicalKey
                            val micIcon = when (mic.category) {
                                MicCategory.USB -> Icons.Rounded.Usb
                                MicCategory.WIRED -> Icons.Rounded.HeadsetMic
                                MicCategory.WIRELESS -> Icons.Rounded.BluetoothAudio
                                MicCategory.BUILTIN -> Icons.Rounded.PhoneAndroid
                            }
                            val accentColor = when {
                                isSelected && isMicMuted -> MaterialTheme.colorScheme.error
                                isSelected -> MaterialTheme.colorScheme.primary
                                mic.isExternal -> MaterialTheme.colorScheme.secondary
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            val badgeContainer = when {
                                isSelected && isMicMuted -> MaterialTheme.colorScheme.errorContainer
                                isSelected -> MaterialTheme.colorScheme.primaryContainer
                                mic.isExternal -> MaterialTheme.colorScheme.secondaryContainer
                                else -> MaterialTheme.colorScheme.surfaceVariant
                            }

                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = if (isSelected) {
                                    if (isMicMuted) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.22f)
                                    else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
                                } else {
                                    Color.Transparent
                                },
                                border = if (isSelected) {
                                    BorderStroke(
                                        width = 1.dp,
                                        color = if (isMicMuted) MaterialTheme.colorScheme.error.copy(alpha = 0.6f)
                                        else MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
                                    )
                                } else null,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable {
                                        onUpdateSettingsTransform { current ->
                                            current.copy(
                                                selectedMicKey = mic.canonicalKey,
                                                selectedMicDeviceId = mic.deviceId
                                            )
                                        }
                                    }
                                    .testTag("detected_mic_item_$idx")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        RadioButton(
                                            selected = isSelected,
                                            onClick = {
                                                onUpdateSettingsTransform { current ->
                                                    current.copy(
                                                        selectedMicKey = mic.canonicalKey,
                                                        selectedMicDeviceId = mic.deviceId
                                                    )
                                                }
                                            },
                                            colors = RadioButtonDefaults.colors(
                                                selectedColor = if (isMicMuted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                                            ),
                                            modifier = Modifier.testTag("detected_mic_radio_$idx")
                                        )
                                        IconBadge(
                                            icon = micIcon,
                                            tint = accentColor,
                                            containerColor = badgeContainer
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Text(
                                                    text = mic.typeLabel,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                            }
                                            Text(
                                                text = buildString {
                                                    append(mic.productName)
                                                    if (isSelected) {
                                                        append(if (isMicMuted) " · Muted" else " · Selected")
                                                    }
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = when {
                                                    isSelected && isMicMuted -> MaterialTheme.colorScheme.error
                                                    isSelected -> MaterialTheme.colorScheme.primary
                                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                                }
                                            )
                                        }
                                    }

                                    IconButton(
                                        onClick = {
                                            if (!isSelected) {
                                                onUpdateSettingsTransform { current ->
                                                    current.copy(
                                                        selectedMicKey = mic.canonicalKey,
                                                        selectedMicDeviceId = mic.deviceId
                                                    )
                                                }
                                            }
                                            setMicMuted(!isMicMuted)
                                        },
                                        modifier = Modifier.testTag("detected_mic_mute_$idx")
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(38.dp)
                                                .clip(RoundedCornerShape(11.dp))
                                                .background(
                                                    when {
                                                        isSelected && isMicMuted -> MaterialTheme.colorScheme.errorContainer
                                                        isSelected -> MaterialTheme.colorScheme.secondaryContainer
                                                        isMicMuted -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
                                                        else -> MaterialTheme.colorScheme.surfaceVariant
                                                    }
                                                ),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = if (isMicMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                                                contentDescription = if (isMicMuted) "Unmute ${mic.typeLabel}" else "Mute ${mic.typeLabel}",
                                                tint = when {
                                                    isMicMuted -> MaterialTheme.colorScheme.error
                                                    isSelected -> MaterialTheme.colorScheme.secondary
                                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                                modifier = Modifier.size(19.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            if (idx < detectedMics.lastIndex) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                                )
                            }
                        }

                        HorizontalDivider(
                            modifier = Modifier.padding(top = 4.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isMicMuted) MaterialTheme.colorScheme.error
                                        else MaterialTheme.colorScheme.secondary
                                    )
                            )
                            Text(
                                text = if (isMicMuted) {
                                    "Microphone muted · Synced with floating widget"
                                } else {
                                    "Tap a mic to choose it · Mute icon synced with widget"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isMicMuted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Shortcut Banner to Microphone Filter
            StudioCard(
                onClick = onNavigateToMicFilters,
                containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.45f),
                borderColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.35f),
                modifier = Modifier.testTag("mixer_to_filter_banner")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        IconBadge(
                            icon = Icons.Rounded.Tune,
                            tint = MaterialTheme.colorScheme.tertiary,
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer
                        )
                        Column {
                            Text(
                                text = "Microphone Filter",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Noise Suppression, Gate, Compressor, Limiter & EQ",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = "Open Microphone Filter",
                        tint = MaterialTheme.colorScheme.tertiary
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun ProfilePresetCard(
    title: String,
    mixSummary: String,
    caption: String,
    icon: ImageVector,
    accentColor: Color,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        color = if (selected) accentColor.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) accentColor else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(if (selected) accentColor.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = title,
                        tint = if (selected) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
                if (selected) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "Selected",
                        tint = accentColor,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = mixSummary,
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) accentColor else MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = caption,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun AudioSourceGridCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    accentColor: Color,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = if (selected) accentColor.copy(alpha = 0.15f) else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) accentColor else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (selected) accentColor.copy(alpha = 0.22f)
                            else MaterialTheme.colorScheme.surfaceVariant
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = title,
                        tint = if (selected) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
                if (selected) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "Selected",
                        tint = accentColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f),
                    maxLines = 1
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}
