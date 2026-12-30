package com.example

import android.Manifest
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FiberManualRecord
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.data.AudioSourceMode
import com.example.data.CaptureOrientation
import com.example.data.RecorderSettings
import com.example.service.ScreenRecordService
import com.example.ui.filters.MicFiltersScreen
import com.example.ui.home.HomeScreen
import com.example.ui.mixer.AudioMixerScreen
import com.example.ui.player.VideoPlayerScreen
import com.example.ui.recordings.RecordingsScreen
import com.example.ui.settings.SettingsScreen
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.MyApplicationTheme
import com.example.viewmodel.RecorderViewModel
import kotlinx.coroutines.delay

private data class BottomNavItem(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

class MainActivity : ComponentActivity() {

    private val autoStartTrigger = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (intent?.getBooleanExtra(ScreenRecordService.EXTRA_AUTO_START_RECORDING, false) == true) {
            autoStartTrigger.value = true
        }
        setContent {
            MyApplicationTheme(darkTheme = true) {
                MainApp()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(ScreenRecordService.EXTRA_AUTO_START_RECORDING, false)) {
            autoStartTrigger.value = true
        }
    }

    override fun onResume() {
        super.onResume()
        // Re-show widget automatically when returning to the app if overlay permission was just granted
        if (Settings.canDrawOverlays(this)) {
            val showIntent = Intent(this, ScreenRecordService::class.java).apply {
                action = ScreenRecordService.ACTION_SHOW_WIDGET
            }
            // Only send if widget isn't already explicitly hidden by the user this session
            if (!widgetDismissedByUser && currentShowFloatingPref) {
                startService(showIntent)
            }
        }
    }

    private var currentShowFloatingPref = true
    private var widgetDismissedByUser = false
    private var requestedOverlayOnce = false

    private fun sendFloatingWidgetAction(show: Boolean) {
        val serviceIntent = Intent(this, ScreenRecordService::class.java).apply {
            action = if (show) ScreenRecordService.ACTION_SHOW_WIDGET else ScreenRecordService.ACTION_HIDE_WIDGET
        }
        startService(serviceIntent)
    }

    private fun startScreenRecordService(
        resultCode: Int,
        resultData: Intent,
        settings: RecorderSettings,
        viewModel: RecorderViewModel
    ) {
        val metrics = resources.displayMetrics
        val shortEdge = minOf(settings.resolutionWidth, settings.resolutionHeight).let {
            if (it % 2 == 0) it else it - 1
        }
        val longEdge = maxOf(settings.resolutionWidth, settings.resolutionHeight).let {
            if (it % 2 == 0) it else it - 1
        }
        val useLandscape = when (settings.captureOrientation) {
            CaptureOrientation.LANDSCAPE -> true
            CaptureOrientation.PORTRAIT -> false
            CaptureOrientation.AUTO -> metrics.widthPixels >= metrics.heightPixels
        }
        val outWidth = if (useLandscape) longEdge else shortEdge
        val outHeight = if (useLandscape) shortEdge else longEdge
        val serviceIntent = Intent(this, ScreenRecordService::class.java).apply {
            action = ScreenRecordService.ACTION_START
            putExtra(ScreenRecordService.EXTRA_RESULT_CODE, resultCode)
            putExtra(ScreenRecordService.EXTRA_RESULT_DATA, resultData)
            putExtra(ScreenRecordService.EXTRA_WIDTH, outWidth)
            putExtra(ScreenRecordService.EXTRA_HEIGHT, outHeight)
            putExtra(ScreenRecordService.EXTRA_DENSITY, metrics.densityDpi)
            putExtra(ScreenRecordService.EXTRA_BITRATE, settings.bitrateMbps * 1000 * 1000)
            putExtra(ScreenRecordService.EXTRA_FRAMERATE, settings.frameRate)
            putExtra(ScreenRecordService.EXTRA_SHOW_WIDGET, settings.showFloatingWidget)
            putExtra(ScreenRecordService.EXTRA_PREFERRED_MIC_ID, settings.selectedMicDeviceId)
            putExtra(ScreenRecordService.EXTRA_MIC_VOLUME, settings.micVolume.coerceIn(0f, 1f))
            putExtra(ScreenRecordService.EXTRA_INTERNAL_VOLUME, settings.internalAudioVolume.coerceIn(0f, 1f))
            putExtra(
                ScreenRecordService.EXTRA_AUDIO_MODE,
                when (settings.audioSource) {
                    AudioSourceMode.MUTED -> 0
                    AudioSourceMode.MIC_ONLY -> 1
                    AudioSourceMode.INTERNAL_ONLY -> 2
                    AudioSourceMode.MIC_AND_INTERNAL -> 3
                }
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }
        viewModel.setRecordingState(true)
    }

    @Composable
    fun MainApp() {
        val context = LocalContext.current
        val viewModel: RecorderViewModel = viewModel()
        val settings by viewModel.settings.collectAsState()
        val recordings by viewModel.recordings.collectAsState()
        val serviceIsRecording by ScreenRecordService.isRecordingFlow.collectAsState()
        val serviceIsPaused by ScreenRecordService.isPausedFlow.collectAsState()
        val isRecording = serviceIsRecording

        // Keep ViewModel recordings list fresh whenever recording stops from widget or notification
        LaunchedEffect(serviceIsRecording) {
            viewModel.setRecordingState(serviceIsRecording)
        }

        val navController = rememberNavController()
        val navBackStackEntry by navController.currentBackStackEntryAsState()
        val currentRoute = navBackStackEntry?.destination?.route ?: "home"

        val bottomNavItems = remember {
            listOf(
                BottomNavItem(
                    route = "home",
                    label = "Record",
                    selectedIcon = Icons.Rounded.FiberManualRecord,
                    unselectedIcon = Icons.Outlined.FiberManualRecord,
                    testTag = "nav_record"
                ),
                BottomNavItem(
                    route = "mixer",
                    label = "Mixer",
                    selectedIcon = Icons.Rounded.GraphicEq,
                    unselectedIcon = Icons.Outlined.GraphicEq,
                    testTag = "nav_mixer"
                ),
                BottomNavItem(
                    route = "mic_filters",
                    label = "Filter",
                    selectedIcon = Icons.Rounded.Tune,
                    unselectedIcon = Icons.Outlined.Tune,
                    testTag = "nav_filter"
                ),
                BottomNavItem(
                    route = "recordings",
                    label = "Gallery",
                    selectedIcon = Icons.Rounded.VideoLibrary,
                    unselectedIcon = Icons.Outlined.VideoLibrary,
                    testTag = "nav_gallery"
                )
            )
        }

        val showBottomBar = currentRoute in bottomNavItems.map { it.route }

        var showCountdown by remember { mutableStateOf(false) }
        var countdownValue by remember { mutableIntStateOf(3) }
        var pendingResultCode by remember { mutableIntStateOf(0) }
        var pendingResultData by remember { mutableStateOf<Intent?>(null) }

        val overlayPermissionLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult()
        ) {
            if (settings.showFloatingWidget && Settings.canDrawOverlays(context)) {
                widgetDismissedByUser = false
                sendFloatingWidgetAction(true)
            }
        }

        val mediaProjectionLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult()
        ) { result ->
            if (result.resultCode == RESULT_OK && result.data != null) {
                pendingResultCode = result.resultCode
                pendingResultData = result.data

                if (settings.countdownSeconds > 0) {
                    countdownValue = settings.countdownSeconds
                    showCountdown = true
                } else {
                    startScreenRecordService(pendingResultCode, pendingResultData!!, settings, viewModel)
                }
            }
        }

        val permissionLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestMultiplePermissions()
        ) { permissions ->
            val micGranted = permissions[Manifest.permission.RECORD_AUDIO] ?: true
            if (micGranted) {
                val projectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                mediaProjectionLauncher.launch(projectionManager.createScreenCaptureIntent())
            }
        }

        val triggerStartRecording: () -> Unit = {
            if (settings.showFloatingWidget && !Settings.canDrawOverlays(context)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                overlayPermissionLauncher.launch(intent)
            }

            val permissions = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                permissions.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            permissionLauncher.launch(permissions.toTypedArray())
        }

        // Automatically show the floating widget when the app opens (or when toggled ON)
        LaunchedEffect(settings.showFloatingWidget) {
            currentShowFloatingPref = settings.showFloatingWidget
            if (settings.showFloatingWidget) {
                widgetDismissedByUser = false
                if (Settings.canDrawOverlays(context)) {
                    sendFloatingWidgetAction(true)
                } else if (!requestedOverlayOnce) {
                    requestedOverlayOnce = true
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    overlayPermissionLauncher.launch(intent)
                }
            } else {
                widgetDismissedByUser = true
                sendFloatingWidgetAction(false)
            }
        }

        // Auto-start recording when user taps REC on the floating widget
        val shouldAutoStart by autoStartTrigger
        LaunchedEffect(shouldAutoStart) {
            if (shouldAutoStart) {
                autoStartTrigger.value = false
                if (!isRecording) {
                    triggerStartRecording()
                }
            }
        }

        val navigateTopLevel: (String) -> Unit = { route ->
            navController.navigate(route) {
                popUpTo(navController.graph.findStartDestination().id) {
                    saveState = true
                }
                launchSingleTop = true
                restoreState = true
            }
        }

        val handleSettingsUpdate: (RecorderSettings) -> RecorderSettings = { newSettings ->
            val toggledWidgetOn = !settings.showFloatingWidget && newSettings.showFloatingWidget
            viewModel.updateSettings { newSettings }
            if (toggledWidgetOn && !Settings.canDrawOverlays(context)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                overlayPermissionLauncher.launch(intent)
            }
            newSettings
        }

        Box(modifier = Modifier.fillMaxSize()) {
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                bottomBar = {
                    if (showBottomBar) {
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surface,
                            tonalElevation = 4.dp,
                            windowInsets = WindowInsets.navigationBars
                        ) {
                            bottomNavItems.forEach { item ->
                                val selected = currentRoute == item.route
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { navigateTopLevel(item.route) },
                                    modifier = Modifier.testTag(item.testTag),
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                            contentDescription = item.label
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = item.label,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                            maxLines = 1
                                        )
                                    },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = if (item.route == "home" && isRecording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                        selectedTextColor = if (item.route == "home" && isRecording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                        indicatorColor = if (item.route == "home" && isRecording) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                NavHost(
                    navController = navController,
                    startDestination = "home",
                    enterTransition = { fadeIn(animationSpec = tween(180)) },
                    exitTransition = { fadeOut(animationSpec = tween(140)) },
                    popEnterTransition = { fadeIn(animationSpec = tween(180)) },
                    popExitTransition = { fadeOut(animationSpec = tween(140)) }
                ) {
                    composable("home") {
                        HomeScreen(
                            settings = settings,
                            isRecording = isRecording,
                            isPaused = serviceIsPaused,
                            recordingCount = recordings.size,
                            contentPadding = innerPadding,
                            onStartRecordingClick = triggerStartRecording,
                            onPauseRecordingClick = {
                                val pauseIntent = Intent(context, ScreenRecordService::class.java).apply {
                                    action = ScreenRecordService.ACTION_PAUSE
                                }
                                context.startService(pauseIntent)
                            },
                            onResumeRecordingClick = {
                                val resumeIntent = Intent(context, ScreenRecordService::class.java).apply {
                                    action = ScreenRecordService.ACTION_RESUME
                                }
                                context.startService(resumeIntent)
                            },
                            onStopRecordingClick = {
                                val stopIntent = Intent(context, ScreenRecordService::class.java).apply {
                                    action = ScreenRecordService.ACTION_STOP
                                }
                                context.startService(stopIntent)
                                viewModel.setRecordingState(false)
                            },
                            onUpdateSettings = handleSettingsUpdate,
                            onNavigateToMixer = { navigateTopLevel("mixer") },
                            onNavigateToMicFilters = { navigateTopLevel("mic_filters") },
                            onNavigateToRecordings = { navigateTopLevel("recordings") },
                            onNavigateToSettings = { navController.navigate("settings") }
                        )
                    }
                    composable("mixer") {
                        AudioMixerScreen(
                            settings = settings,
                            contentPadding = innerPadding,
                            onUpdateSettings = handleSettingsUpdate,
                            onNavigateToMicFilters = { navigateTopLevel("mic_filters") },
                            onBackClick = { navigateTopLevel("home") }
                        )
                    }
                    composable("mic_filters") {
                        MicFiltersScreen(
                            settings = settings,
                            contentPadding = innerPadding,
                            onUpdateSettings = handleSettingsUpdate,
                            onBackClick = { navigateTopLevel("home") }
                        )
                    }
                    composable("recordings") {
                        RecordingsScreen(
                            recordings = recordings,
                            contentPadding = innerPadding,
                            onDeleteRecording = { path -> viewModel.deleteRecording(path) },
                            onBackClick = { navigateTopLevel("home") },
                            onStartRecording = { navigateTopLevel("home") },
                            onPlayRecording = { item ->
                                val encodedUri = Uri.encode(item.uri.toString())
                                val encodedTitle = Uri.encode(item.title)
                                navController.navigate("player?uri=$encodedUri&title=$encodedTitle")
                            }
                        )
                    }
                    composable(
                        route = "settings",
                        enterTransition = {
                            slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(220))
                        },
                        popExitTransition = {
                            slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(220))
                        }
                    ) {
                        SettingsScreen(
                            settings = settings,
                            onUpdateSettings = handleSettingsUpdate,
                            onOptimizeDevice = { metrics ->
                                viewModel.optimizeForDevice(metrics)
                            },
                            onBackClick = { navController.popBackStack() }
                        )
                    }
                    composable(
                        route = "player?uri={uri}&title={title}",
                        arguments = listOf(
                            navArgument("uri") { type = NavType.StringType },
                            navArgument("title") { type = NavType.StringType }
                        )
                    ) { backStackEntry ->
                        val uriStr = backStackEntry.arguments?.getString("uri") ?: ""
                        val title = backStackEntry.arguments?.getString("title") ?: "Recording"
                        VideoPlayerScreen(
                            videoUri = Uri.parse(uriStr),
                            videoTitle = title,
                            onBackClick = { navController.popBackStack() }
                        )
                    }
                }
            }

            // Styled full-screen countdown overlay
            if (showCountdown) {
                LaunchedEffect(countdownValue) {
                    if (countdownValue > 0) {
                        delay(1000L)
                        countdownValue--
                    } else {
                        showCountdown = false
                        startScreenRecordService(pendingResultCode, pendingResultData!!, settings, viewModel)
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background.copy(alpha = 0.92f)),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(20.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(148.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "$countdownValue",
                                fontFamily = MonoFontFamily,
                                fontSize = 72.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Text(
                            text = "Recording starts in…",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
