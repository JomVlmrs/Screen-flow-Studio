package com.example.ui.home

import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headset
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.StayCurrentLandscape
import androidx.compose.material.icons.rounded.StayCurrentPortrait
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.audio.dbToMeterNorm
import com.example.data.AudioPreset
import com.example.data.AudioSourceMode
import com.example.data.CaptureOrientation
import com.example.data.GameProfile
import com.example.data.RecorderSettings
import com.example.data.StudioScene
import com.example.service.ScreenRecordService
import com.example.ui.components.FloatingWidgetPreviewPill
import com.example.ui.components.IconBadge
import com.example.ui.components.SpecPill
import com.example.ui.components.StudioCard
import com.example.ui.components.StudioLevelMeter
import com.example.ui.components.StudioSectionHeader
import com.example.ui.theme.MonoFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    settings: RecorderSettings,
    isRecording: Boolean,
    isPaused: Boolean = false,
    recordingCount: Int,
    onStartRecordingClick: () -> Unit,
    onPauseRecordingClick: () -> Unit = {},
    onResumeRecordingClick: () -> Unit = {},
    onStopRecordingClick: () -> Unit,
    onRequestOverlayPermission: () -> Unit = {},
    onUpdateSettings: (RecorderSettings) -> RecorderSettings,
    onNavigateToMixer: () -> Unit,
    onNavigateToMicFilters: () -> Unit,
    onNavigateToRecordings: () -> Unit,
    onNavigateToSettings: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(0.dp)
) {
    val elapsedSeconds by ScreenRecordService.elapsedSecondsFlow.collectAsState()
    val isMicMuted by ScreenRecordService.isMicMutedFlow.collectAsState()
    val liveMicDb by ScreenRecordService.liveMicDbFlow.collectAsState()
    val liveInternalDb by ScreenRecordService.liveInternalDbFlow.collectAsState()

    val pulseTransition = rememberInfiniteTransition(label = "rec_pulse")
    val ringScale by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = if (isRecording) 1.24f else 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(if (isRecording) 950 else 2200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "ring_scale"
    )
    val ringAlpha by pulseTransition.animateFloat(
        initialValue = if (isRecording) 0.42f else 0.2f,
        targetValue = 0.04f,
        animationSpec = infiniteRepeatable(
            animation = tween(if (isRecording) 950 else 2200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "ring_alpha"
    )

    val heroAccent by animateColorAsState(
        targetValue = if (isRecording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
        animationSpec = tween(250),
        label = "hero_accent"
    )

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var freeStorageGb by remember { mutableDoubleStateOf(-1.0) }
    LaunchedEffect(recordingCount) {
        freeStorageGb = withContext(Dispatchers.IO) {
            try {
                val dir = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir
                val stat = StatFs(dir.path)
                stat.availableBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
            } catch (_: Exception) {
                -1.0
            }
        }
    }
    var overlayReady by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                overlayReady = Settings.canDrawOverlays(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }
    LaunchedEffect(settings.showFloatingWidget, isRecording) {
        overlayReady = Settings.canDrawOverlays(context)
    }

    val resolutionLabel = when (minOf(settings.resolutionWidth, settings.resolutionHeight)) {
        1080 -> "1080p"
        720 -> "720p"
        else -> "480p"
    }

    val activeFilterCount = listOf(
        settings.noiseSuppressionEnabled,
        settings.noiseGateEnabled,
        settings.compressorEnabled,
        settings.limiterEnabled
    ).count { it }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                ),
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    Brush.linearGradient(
                                        listOf(
                                            MaterialTheme.colorScheme.primary,
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
                                        )
                                    )
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SportsEsports,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column {
                            Text(
                                text = "Screenflow",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Text(
                                text = if (isRecording) "Recording gameplay" else "Game capture ready",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isRecording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                actions = {
                    SpecPill(
                        label = if (isRecording) "LIVE" else "READY",
                        containerColor = if (isRecording) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = if (isRecording) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
                        leadingDotColor = if (isRecording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    IconButton(
                        onClick = onNavigateToSettings,
                        modifier = Modifier.testTag("open_settings_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = "Settings",
                            tint = MaterialTheme.colorScheme.onSurface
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
            // Hero Studio Recording Console
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    width = 1.dp,
                    color = heroAccent.copy(alpha = if (isRecording) 0.55f else 0.25f)
                )
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.radialGradient(
                                colors = listOf(
                                    heroAccent.copy(alpha = if (isRecording) 0.22f else 0.14f),
                                    Color.Transparent
                                ),
                                radius = 560f
                            )
                        )
                        .padding(horizontal = 20.dp, vertical = 24.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        // Top spec pills row
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SpecPill(label = resolutionLabel)
                            SpecPill(label = "${settings.frameRate} FPS")
                            SpecPill(label = "${settings.bitrateMbps} Mbps")
                            SpecPill(label = settings.captureOrientation.shortLabel)
                        }

                        // Pulsing tactile record button
                        Box(
                            modifier = Modifier.size(144.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(124.dp)
                                    .scale(ringScale)
                                    .clip(CircleShape)
                                    .background(heroAccent.copy(alpha = ringAlpha))
                            )
                            Box(
                                modifier = Modifier
                                    .size(110.dp)
                                    .clip(CircleShape)
                                    .border(
                                        width = 2.dp,
                                        color = heroAccent.copy(alpha = 0.5f),
                                        shape = CircleShape
                                    )
                            )
                            Surface(
                                onClick = {
                                    if (isRecording) onStopRecordingClick() else onStartRecordingClick()
                                },
                                modifier = Modifier
                                    .size(92.dp)
                                    .testTag("hero_record_button"),
                                shape = CircleShape,
                                color = heroAccent,
                                shadowElevation = 10.dp
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    if (isRecording) {
                                        Icon(
                                            imageVector = Icons.Rounded.Stop,
                                            contentDescription = "Stop Recording",
                                            tint = Color.White,
                                            modifier = Modifier.size(40.dp)
                                        )
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .clip(CircleShape)
                                                .background(Color.White)
                                        )
                                    }
                                }
                            }
                        }

                        // Status headline + live timer
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = if (isRecording) formatElapsed(elapsedSeconds) else "Tap to Record",
                                style = if (isRecording) {
                                    MaterialTheme.typography.headlineLarge.copy(fontFamily = MonoFontFamily)
                                } else {
                                    MaterialTheme.typography.headlineMedium
                                },
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (isRecording) {
                                    if (isPaused) "Paused · Tap resume or stop"
                                    else "Capturing screen & audio · Tap pause or stop"
                                } else {
                                    "${settings.audioPreset.label} · ${
                                        if (settings.countdownSeconds == 0) "Instant start" else "${settings.countdownSeconds}s countdown"
                                    }"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (isPaused) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        // Live Broadcast Audio Mini-Meters during active recording
                        if (isRecording) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = if (isMicMuted) "MIC · MUTED" else "MIC · LIVE",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = MonoFontFamily,
                                            fontSize = 9.sp
                                        ),
                                        color = if (isMicMuted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary
                                    )
                                    StudioLevelMeter(
                                        level = if (isMicMuted) 0f else dbToMeterNorm(liveMicDb.second),
                                        accentColor = MaterialTheme.colorScheme.secondary,
                                        segments = 14
                                    )
                                }
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "GAME · LIVE",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = MonoFontFamily,
                                            fontSize = 9.sp
                                        ),
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    StudioLevelMeter(
                                        level = dbToMeterNorm(liveInternalDb.second),
                                        accentColor = MaterialTheme.colorScheme.primary,
                                        segments = 14
                                    )
                                }
                            }
                        }

                        // Primary CTA Row (Start when idle, Pause/Resume + Stop while recording)
                        if (isRecording) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Button(
                                    onClick = {
                                        if (isPaused) onResumeRecordingClick() else onPauseRecordingClick()
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(50.dp)
                                        .testTag("pause_resume_cta"),
                                    shape = RoundedCornerShape(16.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (isPaused) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.tertiary,
                                        contentColor = if (isPaused) MaterialTheme.colorScheme.onSecondary else MaterialTheme.colorScheme.onTertiary
                                    )
                                ) {
                                    Icon(
                                        imageVector = if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = if (isPaused) "Resume" else "Pause",
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                }
                                Button(
                                    onClick = onStopRecordingClick,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(50.dp)
                                        .testTag("primary_record_cta"),
                                    shape = RoundedCornerShape(16.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.error,
                                        contentColor = Color.White
                                    )
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Stop,
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Stop",
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                }
                            }
                        } else {
                            Button(
                                onClick = onStartRecordingClick,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp)
                                    .testTag("primary_record_cta"),
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                )
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Start Game Recording",
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        }

                        // Compact Orientation Toggle inside Hero Console
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(
                                Triple(CaptureOrientation.LANDSCAPE, "16:9 Game", Icons.Rounded.StayCurrentLandscape),
                                Triple(CaptureOrientation.PORTRAIT, "9:16 Vertical", Icons.Rounded.StayCurrentPortrait),
                                Triple(CaptureOrientation.AUTO, "Auto", Icons.Rounded.ScreenRotation)
                            ).forEach { (orientation, label, icon) ->
                                val selected = settings.captureOrientation == orientation
                                Surface(
                                    onClick = {
                                        val longEdge = maxOf(settings.resolutionWidth, settings.resolutionHeight)
                                        val shortEdge = minOf(settings.resolutionWidth, settings.resolutionHeight)
                                        val nextW = if (orientation == CaptureOrientation.PORTRAIT) shortEdge else longEdge
                                        val nextH = if (orientation == CaptureOrientation.PORTRAIT) longEdge else shortEdge
                                        onUpdateSettings(
                                            settings.copy(
                                                captureOrientation = orientation,
                                                resolutionWidth = nextW,
                                                resolutionHeight = nextH
                                            )
                                        )
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("orientation_${orientation.name.lowercase()}"),
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                                    },
                                    border = BorderStroke(
                                        width = 1.dp,
                                        color = if (selected) {
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
                                        } else {
                                            MaterialTheme.colorScheme.outlineVariant
                                        }
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier.padding(vertical = 8.dp, horizontal = 6.dp),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = icon,
                                            contentDescription = label,
                                            tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Match Readiness live hardware strip (real free storage & overlay state)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val lowStorage = freeStorageGb in 0.0..2.0
                Surface(
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(
                        1.dp,
                        if (lowStorage) MaterialTheme.colorScheme.error.copy(alpha = 0.55f)
                        else MaterialTheme.colorScheme.outlineVariant
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Storage,
                            contentDescription = null,
                            tint = if (lowStorage) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(18.dp)
                        )
                        Column {
                            val totalBytesPerSec = ((settings.bitrateMbps * 1_000_000.0) + (settings.audioBitrateKbps * 1_000.0)) / 8.0
                            val estMinutesLeft = if (freeStorageGb > 0.0 && totalBytesPerSec > 0.0) {
                                ((freeStorageGb * 1024.0 * 1024.0 * 1024.0) / totalBytesPerSec / 60.0).toInt().coerceAtLeast(0)
                            } else -1
                            Text(
                                text = if (estMinutesLeft >= 0) "Free · ~${formatDurationMinutes(estMinutesLeft)}" else "Free Storage",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                            Text(
                                text = if (freeStorageGb >= 0.0) {
                                    String.format(Locale.US, "%.1f GB", freeStorageGb)
                                } else {
                                    "Ready"
                                },
                                style = MaterialTheme.typography.titleSmall.copy(fontFamily = MonoFontFamily),
                                color = if (lowStorage) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
                Surface(
                    onClick = {
                        if (settings.showFloatingWidget && !overlayReady) {
                            onRequestOverlayPermission()
                        } else {
                            onUpdateSettings(settings.copy(showFloatingWidget = !settings.showFloatingWidget))
                        }
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Widgets,
                            contentDescription = null,
                            tint = if (overlayReady && settings.showFloatingWidget) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(18.dp)
                        )
                        Column {
                            Text(
                                text = "Overlay HUD",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = when {
                                    !settings.showFloatingWidget -> "Hidden"
                                    overlayReady -> "Ready"
                                    else -> "Allow"
                                },
                                style = MaterialTheme.typography.titleSmall.copy(fontFamily = MonoFontFamily),
                                color = when {
                                    !settings.showFloatingWidget -> MaterialTheme.colorScheme.onSurfaceVariant
                                    overlayReady -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.tertiary
                                }
                            )
                        }
                    }
                }
            }

            // Anti-Corrupt & A/V Sync Lock Indicator
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("sync_safe_save_badge"),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.35f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.VerifiedUser,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Anti-Corrupt Save · Smooth FPS & A/V Sync Lock",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            // One-Tap Studio Scenes (Gaming & YouTube presets)
            StudioSectionHeader(
                title = "Studio Scenes",
                trailing = {
                    val activeScene = StudioScene.entries.firstOrNull { it.matches(settings) }
                    SpecPill(label = activeScene?.label ?: "Custom")
                }
            )
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                StudioScene.entries.chunked(2).forEach { rowScenes ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        rowScenes.forEach { scene ->
                            val selected = scene.matches(settings)
                            val sceneIcon = when (scene) {
                                StudioScene.YOUTUBE_GAMEPLAY -> Icons.Rounded.LiveTv
                                StudioScene.SHORTS_VERTICAL -> Icons.Rounded.StayCurrentPortrait
                                StudioScene.CLEAN_GAMEPLAY -> Icons.Rounded.SportsEsports
                                StudioScene.VOICEOVER -> Icons.Rounded.RecordVoiceOver
                            }
                            val sceneAccent = when (scene) {
                                StudioScene.YOUTUBE_GAMEPLAY -> MaterialTheme.colorScheme.error
                                StudioScene.SHORTS_VERTICAL -> MaterialTheme.colorScheme.tertiary
                                StudioScene.CLEAN_GAMEPLAY -> MaterialTheme.colorScheme.primary
                                StudioScene.VOICEOVER -> MaterialTheme.colorScheme.secondary
                            }
                            Surface(
                                onClick = {
                                    ScreenRecordService.setMixVolumes(context, scene.micVolume, scene.internalVolume)
                                    onUpdateSettings(scene.applyTo(settings))
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("studio_scene_${scene.name.lowercase()}"),
                                shape = RoundedCornerShape(16.dp),
                                color = if (selected) sceneAccent.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surface,
                                border = BorderStroke(
                                    width = if (selected) 1.5.dp else 1.dp,
                                    color = if (selected) sceneAccent else MaterialTheme.colorScheme.outlineVariant
                                )
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(
                                                if (selected) sceneAccent.copy(alpha = 0.22f)
                                                else MaterialTheme.colorScheme.surfaceVariant
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = sceneIcon,
                                            contentDescription = scene.label,
                                            tint = if (selected) sceneAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    Column {
                                        Text(
                                            text = scene.label,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f),
                                            maxLines = 1
                                        )
                                        Text(
                                            text = scene.specLabel,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = MonoFontFamily,
                                                fontSize = 10.sp
                                            ),
                                            color = if (selected) sceneAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Game Performance Profiles
            StudioSectionHeader(
                title = "Game Performance",
                trailing = {
                    SpecPill(label = settings.gameProfile.label)
                }
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GameProfile.entries.forEach { profile ->
                    val selected = settings.gameProfile == profile
                    val accentColor = when (profile) {
                        GameProfile.ECO -> MaterialTheme.colorScheme.secondary
                        GameProfile.BALANCED -> MaterialTheme.colorScheme.primary
                        GameProfile.ESPORTS -> MaterialTheme.colorScheme.tertiary
                        GameProfile.ULTRA -> MaterialTheme.colorScheme.error
                    }
                    Surface(
                        onClick = {
                            val isPortrait = settings.captureOrientation == CaptureOrientation.PORTRAIT
                            onUpdateSettings(
                                settings.copy(
                                    gameProfile = profile,
                                    resolutionWidth = if (isPortrait) profile.shortEdge else profile.longEdge,
                                    resolutionHeight = if (isPortrait) profile.longEdge else profile.shortEdge,
                                    frameRate = profile.fps,
                                    bitrateMbps = profile.bitrateMbps
                                )
                            )
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("game_profile_${profile.name.lowercase()}"),
                        shape = RoundedCornerShape(16.dp),
                        color = if (selected) accentColor.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surface,
                        border = BorderStroke(
                            width = if (selected) 1.5.dp else 1.dp,
                            color = if (selected) accentColor else MaterialTheme.colorScheme.outlineVariant
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = profile.shortLabel,
                                style = MaterialTheme.typography.titleSmall,
                                color = if (selected) accentColor else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1
                            )
                            Text(
                                text = "${profile.shortEdge}p",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                            Text(
                                text = "${profile.fps}fps",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = MonoFontFamily,
                                    fontSize = 10.sp
                                ),
                                color = if (selected) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            // Floating Control Widget Card with Live Preview
            StudioCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        IconBadge(
                            icon = Icons.Rounded.Widgets,
                            tint = MaterialTheme.colorScheme.primary,
                            containerColor = MaterialTheme.colorScheme.primaryContainer
                        )
                        Column {
                            Text(
                                text = "Floating Control Widget",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (settings.showFloatingWidget) "Draggable overlay with live mic toggle" else "Hidden during recording",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Switch(
                        checked = settings.showFloatingWidget,
                        onCheckedChange = { onUpdateSettings(settings.copy(showFloatingWidget = it)) },
                        modifier = Modifier.testTag("floating_widget_switch"),
                        colors = SwitchDefaults.colors(
                            checkedTrackColor = MaterialTheme.colorScheme.primary,
                            checkedThumbColor = MaterialTheme.colorScheme.onPrimary
                        )
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.background.copy(alpha = 0.7f))
                        .padding(vertical = 12.dp, horizontal = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FloatingWidgetPreviewPill(
                            isMicMuted = isMicMuted,
                            isRecording = isRecording,
                            isPaused = isPaused,
                            elapsedSeconds = elapsedSeconds,
                            onToggleMic = { ScreenRecordService.setMicMuted(context, !isMicMuted) },
                            enabled = settings.showFloatingWidget
                        )
                        Text(
                            text = if (settings.showFloatingWidget) "Tools: Timer, Start, Pause, Resume, Stop & Mic" else "Enable switch above to show widget",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Standard Screen Recorder Audio Source Selector (Mute / Internal / Mic / Both)
            StudioSectionHeader(
                title = "Audio Source",
                trailing = {
                    val sourceAccent = when (settings.audioSource) {
                        AudioSourceMode.MUTED -> MaterialTheme.colorScheme.onSurfaceVariant
                        AudioSourceMode.INTERNAL_ONLY -> MaterialTheme.colorScheme.primary
                        AudioSourceMode.MIC_ONLY -> MaterialTheme.colorScheme.secondary
                        AudioSourceMode.MIC_AND_INTERNAL -> MaterialTheme.colorScheme.tertiary
                    }
                    SpecPill(
                        label = settings.audioSource.shortLabel,
                        leadingDotColor = sourceAccent
                    )
                }
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AudioSourceMode.entries.forEach { mode ->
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
                    AudioSourceTile(
                        label = mode.shortLabel,
                        icon = modeIcon,
                        selected = selected,
                        accentColor = accent,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 56.dp)
                            .testTag("home_audio_source_${mode.name.lowercase()}"),
                        onClick = {
                            onUpdateSettings(
                                settings.copy(audioSource = mode)
                            )
                        }
                    )
                }
            }

            // Quick Audio Mode Switcher
            StudioSectionHeader(title = "Quick Audio Mode")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                QuickModeTile(
                    title = "YouTuber",
                    subtitle = "Game 100%\nMic 40%",
                    icon = Icons.Rounded.SportsEsports,
                    selected = settings.audioPreset == AudioPreset.YOUTUBER,
                    accentColor = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("quick_mode_youtuber"),
                    onClick = {
                        ScreenRecordService.setMixVolumes(context, 0.4f, 1.0f)
                        onUpdateSettings(
                            settings.copy(
                                audioPreset = AudioPreset.YOUTUBER,
                                micVolume = 0.4f,
                                internalAudioVolume = 1.0f,
                                audioSource = AudioSourceMode.MIC_AND_INTERNAL
                            )
                        )
                    }
                )
                QuickModeTile(
                    title = "Streamer",
                    subtitle = "Game 80%\nMic 80%",
                    icon = Icons.Rounded.LiveTv,
                    selected = settings.audioPreset == AudioPreset.STREAMER,
                    accentColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("quick_mode_streamer"),
                    onClick = {
                        ScreenRecordService.setMixVolumes(context, 0.8f, 0.8f)
                        onUpdateSettings(
                            settings.copy(
                                audioPreset = AudioPreset.STREAMER,
                                micVolume = 0.8f,
                                internalAudioVolume = 0.8f,
                                audioSource = AudioSourceMode.MIC_AND_INTERNAL
                            )
                        )
                    }
                )
                QuickModeTile(
                    title = "Custom",
                    subtitle = "Game ${(settings.internalAudioVolume * 100f).roundToInt()}%\nMic ${(settings.micVolume * 100f).roundToInt()}%",
                    icon = Icons.Rounded.Tune,
                    selected = settings.audioPreset == AudioPreset.CUSTOM,
                    accentColor = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("quick_mode_custom"),
                    onClick = onNavigateToMixer
                )
            }

            // Studio Tools Shortcuts
            StudioSectionHeader(title = "Studio Tools")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                StudioCard(
                    onClick = onNavigateToMixer,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("shortcut_mixer")
                ) {
                    IconBadge(
                        icon = Icons.Rounded.GraphicEq,
                        tint = MaterialTheme.colorScheme.primary,
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Audio Mixer",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Mic ${(settings.micVolume * 100f).roundToInt()}% · Game ${(settings.internalAudioVolume * 100f).roundToInt()}%",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                StudioCard(
                    onClick = onNavigateToMicFilters,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("shortcut_mic_filter")
                ) {
                    IconBadge(
                        icon = Icons.Rounded.Tune,
                        tint = MaterialTheme.colorScheme.tertiary,
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Microphone Filter",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "$activeFilterCount filters active · EQ",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Compact Gallery summary card
            StudioCard(
                onClick = onNavigateToRecordings,
                modifier = Modifier.testTag("shortcut_gallery")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconBadge(
                            icon = Icons.Rounded.Videocam,
                            tint = MaterialTheme.colorScheme.secondary,
                            containerColor = MaterialTheme.colorScheme.secondaryContainer
                        )
                        Column {
                            Text(
                                text = "Saved Recordings",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = when (recordingCount) {
                                    0 -> "No captures yet — start your first video"
                                    1 -> "1 recording ready to watch & share"
                                    else -> "$recordingCount recordings ready to watch & share"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    SpecPill(
                        label = "$recordingCount",
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun QuickModeTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    selected: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = if (selected) accentColor.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) accentColor else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (selected) accentColor.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = if (selected) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                maxLines = 1
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    lineHeight = 14.sp
                ),
                color = if (selected) accentColor else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun AudioSourceTile(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = if (selected) accentColor.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) accentColor else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (selected) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

private fun formatElapsed(seconds: Long): String {
    val hrs = seconds / 3600
    val mins = (seconds % 3600) / 60
    val secs = seconds % 60
    return if (hrs > 0) {
        String.format(Locale.US, "%02d:%02d:%02d", hrs, mins, secs)
    } else {
        String.format(Locale.US, "%02d:%02d", mins, secs)
    }
}

private fun formatDurationMinutes(totalMinutes: Int): String {
    val hrs = totalMinutes / 60
    val mins = totalMinutes % 60
    return when {
        hrs >= 10 -> "${hrs}h left"
        hrs > 0 -> "${hrs}h ${mins}m left"
        else -> "${mins}m left"
    }
}
