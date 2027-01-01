package com.example.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioManager
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.audio.MicFilterParams
import com.example.data.MicrophoneDetector
import com.example.data.SaveDirectoryHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.sqrt

class ScreenRecordService : Service() {

    private val binder = LocalBinder()
    private var mediaProjection: MediaProjection? = null
    private var gamingEngine: GamingCaptureEngine? = null
    private var mediaRecorder: MediaRecorder? = null
    private var virtualDisplay: VirtualDisplay? = null

    private var isRecording = false
    private var isPaused = false
    private var isMicMuted = false
    private var isStoppingRecording = false
    private var recordingFile: File? = null
    private var activeTempFile: File? = null
    private var activeFinalFile: File? = null
    private var recordingStartElapsedMs = 0L
    private var accumulatedRecordingMs = 0L
    private var activeSegmentStartMs = 0L
    private var recordingWakeLock: PowerManager.WakeLock? = null

    private val watchdogExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val timerTicker = object : Runnable {
        override fun run() {
            if (!isRecording || isPaused) return
            val elapsedMs = accumulatedRecordingMs +
                (SystemClock.elapsedRealtime() - activeSegmentStartMs).coerceAtLeast(0L)
            val secs = elapsedMs / 1000L
            if (_elapsedSecondsFlow.value != secs) {
                _elapsedSecondsFlow.value = secs
                timerTextView?.text = formatElapsedTime(secs)
            }
            val nextTickMs = (1000L - (elapsedMs % 1000L)).coerceIn(250L, 1000L)
            mainHandler.postDelayed(this, nextTickMs)
        }
    }
    private val storageWatchdog = object : Runnable {
        override fun run() {
            if (!isRecording) return
            val storageDir = getExternalFilesDir(Environment.DIRECTORY_MOVIES)
            val tempFileSnapshot = activeTempFile
            val self = this
            try {
                watchdogExecutor.execute {
                    val lowSpace = RecordingIntegrityGuard.isCriticallyLowSpace(storageDir)
                    val approachingCap = RecordingIntegrityGuard.isFileApproachingMuxerLimit(tempFileSnapshot)
                    mainHandler.post {
                        if (!isRecording) return@post
                        when {
                            lowSpace -> {
                                Log.w("ScreenRecordService", "Low storage detected — finalizing MP4 safely")
                                stopRecordingAndMaybeKeepWidget("Stopped early to prevent corrupt video (low storage)")
                            }
                            approachingCap -> {
                                Log.w("ScreenRecordService", "Approaching 3.6 GB MP4 cap — finalizing safely")
                                stopRecordingAndMaybeKeepWidget("Saved clip cleanly before max MP4 size limit")
                            }
                            else -> mainHandler.postDelayed(self, 5_000L)
                        }
                    }
                }
            } catch (_: Exception) {
                if (isRecording) {
                    mainHandler.postDelayed(self, 5_000L)
                }
            }
        }
    }

    private var sensorManager: SensorManager? = null
    private var shakeRegistered = false
    private var shakeHits = 0
    private var lastShakeHitMs = 0L
    private val shakeListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (!isRecording || !shakeToStopEnabled) return
            val nowMs = SystemClock.elapsedRealtime()
            // Ignore first 1.5s after start so tapping Stop/Play doesn't falsely trigger
            if (nowMs - recordingStartElapsedMs < 1_500L) return
            val gx = event.values[0] / SensorManager.GRAVITY_EARTH
            val gy = event.values[1] / SensorManager.GRAVITY_EARTH
            val gz = event.values[2] / SensorManager.GRAVITY_EARTH
            val gForce = sqrt(gx * gx + gy * gy + gz * gz)
            if (gForce > 2.75f) {
                if (nowMs - lastShakeHitMs > 1_200L) {
                    shakeHits = 0
                }
                if (nowMs - lastShakeHitMs > 280L) {
                    lastShakeHitMs = nowMs
                    shakeHits++
                    if (shakeHits >= 2) {
                        shakeHits = 0
                        mainHandler.post {
                            if (isRecording) {
                                stopRecordingAndMaybeKeepWidget("Recording stopped by shake gesture")
                            }
                        }
                    }
                }
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val mediaProjectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.d("ScreenRecordService", "MediaProjection stopped")
            stopRecordingAndMaybeKeepWidget()
        }
    }

    private var windowManager: WindowManager? = null
    private var floatingView: View? = null
    private var floatingParams: WindowManager.LayoutParams? = null
    private var isFloatingWidgetVisible = false

    // Floating widget tool buttons (updated in place for Timer, Start, Pause, Resume, Stop + Mic toggle)
    private var micToggleView: TextView? = null
    private var statusDotView: View? = null
    private var timerTextView: TextView? = null
    private var startBtnView: TextView? = null
    private var pauseResumeBtnView: TextView? = null
    private var stopCloseBtnView: TextView? = null

    private var screenWidth = 1080
    private var screenHeight = 1920
    private var screenDensity = 1
    private var bitrate = 12 * 1000 * 1000
    private var audioBitrateBps = 192 * 1000
    private var keyframeIntervalSec = 2
    private var frameRate = 60
    private var audioSourceMode = 1 // 0: Muted, 1: Mic, 2: Internal, 3: Both
    private var showWidget = true
    private var preferredMicDeviceId = -1
    private var shakeToStopEnabled = false
    private var saveDirectoryUri = ""

    inner class LocalBinder : Binder() {
        fun getService(): ScreenRecordService = this@ScreenRecordService
    }

    override fun onBind(intent: Intent): IBinder = binder

    companion object {
        const val CHANNEL_ID = "ScreenRecordServiceChannel"
        const val NOTIFICATION_ID = 1001

        const val ACTION_START = "ACTION_START"
        const val ACTION_PAUSE = "ACTION_PAUSE"
        const val ACTION_RESUME = "ACTION_RESUME"
        const val ACTION_STOP = "ACTION_STOP"
        const val ACTION_SHOW_WIDGET = "ACTION_SHOW_WIDGET"
        const val ACTION_HIDE_WIDGET = "ACTION_HIDE_WIDGET"
        const val ACTION_SET_MIC_MUTED = "ACTION_SET_MIC_MUTED"
        const val ACTION_SET_INTERNAL_MUTED = "ACTION_SET_INTERNAL_MUTED"
        const val ACTION_UPDATE_VOLUMES = "ACTION_UPDATE_VOLUMES"
        const val ACTION_UPDATE_MIC_FILTERS = "ACTION_UPDATE_MIC_FILTERS"
        const val ACTION_UPDATE_SHAKE_TO_STOP = "ACTION_UPDATE_SHAKE_TO_STOP"
        const val ACTION_UPDATE_SAVE_DIRECTORY = "ACTION_UPDATE_SAVE_DIRECTORY"

        const val EXTRA_RESULT_CODE = "resultCode"
        const val EXTRA_RESULT_DATA = "resultData"
        const val EXTRA_WIDTH = "width"
        const val EXTRA_HEIGHT = "height"
        const val EXTRA_DENSITY = "density"
        const val EXTRA_BITRATE = "bitrate"
        const val EXTRA_AUDIO_BITRATE_KBPS = "audioBitrateKbps"
        const val EXTRA_KEYFRAME_INTERVAL_SEC = "keyframeIntervalSec"
        const val EXTRA_FRAMERATE = "framerate"
        const val EXTRA_AUDIO_MODE = "audioMode"
        const val EXTRA_SHOW_WIDGET = "showWidget"
        const val EXTRA_SHAKE_TO_STOP = "shakeToStop"
        const val EXTRA_PREFERRED_MIC_ID = "preferredMicId"
        const val EXTRA_MIC_MUTED = "micMuted"
        const val EXTRA_INTERNAL_MUTED = "internalMuted"
        const val EXTRA_MIC_VOLUME = "micVolume"
        const val EXTRA_INTERNAL_VOLUME = "internalVolume"
        const val EXTRA_AUTO_START_RECORDING = "autoStartRecording"
        const val EXTRA_SAVE_DIRECTORY_URI = "saveDirectoryUri"

        private val _isRecordingFlow = MutableStateFlow(false)
        val isRecordingFlow: StateFlow<Boolean> = _isRecordingFlow.asStateFlow()

        private val _isPreparingRecordingFlow = MutableStateFlow(false)
        val isPreparingRecordingFlow: StateFlow<Boolean> = _isPreparingRecordingFlow.asStateFlow()

        fun setPreparingRecording(preparing: Boolean) {
            _isPreparingRecordingFlow.value = preparing
        }

        private val _isPausedFlow = MutableStateFlow(false)
        val isPausedFlow: StateFlow<Boolean> = _isPausedFlow.asStateFlow()

        private val _elapsedSecondsFlow = MutableStateFlow(0L)
        val elapsedSecondsFlow: StateFlow<Long> = _elapsedSecondsFlow.asStateFlow()

        private val _isMicMutedFlow = MutableStateFlow(false)
        val isMicMutedFlow: StateFlow<Boolean> = _isMicMutedFlow.asStateFlow()

        private val _isInternalMutedFlow = MutableStateFlow(false)
        val isInternalMutedFlow: StateFlow<Boolean> = _isInternalMutedFlow.asStateFlow()

        private val _micVolumeFlow = MutableStateFlow(0.4f)
        val micVolumeFlow: StateFlow<Float> = _micVolumeFlow.asStateFlow()

        private val _internalVolumeFlow = MutableStateFlow(1.0f)
        val internalVolumeFlow: StateFlow<Float> = _internalVolumeFlow.asStateFlow()

        private val _micFiltersFlow = MutableStateFlow(MicFilterParams())
        val micFiltersFlow: StateFlow<MicFilterParams> = _micFiltersFlow.asStateFlow()

        private val _liveMicDbFlow = MutableStateFlow(-60f to -60f)
        val liveMicDbFlow: StateFlow<Pair<Float, Float>> = _liveMicDbFlow.asStateFlow()

        private val _liveInternalDbFlow = MutableStateFlow(-60f to -60f)
        val liveInternalDbFlow: StateFlow<Pair<Float, Float>> = _liveInternalDbFlow.asStateFlow()

        private val _isWidgetVisibleFlow = MutableStateFlow(false)
        val isWidgetVisibleFlow: StateFlow<Boolean> = _isWidgetVisibleFlow.asStateFlow()

        private val _saveDirectoryUriFlow = MutableStateFlow("")
        val saveDirectoryUriFlow: StateFlow<String> = _saveDirectoryUriFlow.asStateFlow()

        private val _isSavingFlow = MutableStateFlow(false)
        val isSavingFlow: StateFlow<Boolean> = _isSavingFlow.asStateFlow()

        private val _lastSavedTimestampFlow = MutableStateFlow(0L)
        val lastSavedTimestampFlow: StateFlow<Long> = _lastSavedTimestampFlow.asStateFlow()

        private val pendingExports = AtomicInteger(0)
        private val exportExecutor = Executors.newSingleThreadExecutor()

        var isServiceRunning = false
            private set

        @Volatile
        private var activeInstance: ScreenRecordService? = null

        @Volatile
        var activeTempFilePath: String? = null
            private set

        /**
         * Single source of truth for microphone mute across Mixer, Home preview,
         * LiveMicMonitor, GamingCaptureEngine, and the floating gaming HUD widget.
         * On Android 10+ dual-stream capture, muting is applied strictly to the
         * microphone stream in software so internal game audio is NEVER muted.
         */
        fun setMicMuted(context: Context, muted: Boolean) {
            _isMicMutedFlow.value = muted
            val instance = activeInstance
            if (instance != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                instance.gamingEngine?.micMuted = muted
            }
            if (isWidgetVisibleFlow.value || isServiceRunning) {
                try {
                    val intent = Intent(context, ScreenRecordService::class.java).apply {
                        action = ACTION_SET_MIC_MUTED
                        putExtra(EXTRA_MIC_MUTED, muted)
                    }
                    context.startService(intent)
                } catch (e: Exception) {
                    Log.w("ScreenRecordService", "Could not dispatch mic mute update", e)
                }
            }
        }

        /**
         * Independent mute control for internal game audio (never mutes microphone).
         */
        fun setInternalMuted(context: Context, muted: Boolean) {
            _isInternalMutedFlow.value = muted
            val instance = activeInstance
            if (instance != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                instance.gamingEngine?.internalMuted = muted
            }
            if (isServiceRunning) {
                try {
                    val intent = Intent(context, ScreenRecordService::class.java).apply {
                        action = ACTION_SET_INTERNAL_MUTED
                        putExtra(EXTRA_INTERNAL_MUTED, muted)
                    }
                    context.startService(intent)
                } catch (e: Exception) {
                    Log.w("ScreenRecordService", "Could not dispatch internal mute update", e)
                }
            }
        }

        /**
         * Updates ONLY the microphone mixing gain (0f..1f) immediately without touching internal audio.
         */
        fun setMicVolume(context: Context, micVol: Float) {
            val safeMic = micVol.coerceIn(0f, 1f)
            _micVolumeFlow.value = safeMic
            val instance = activeInstance
            if (instance != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                instance.gamingEngine?.micVolume = safeMic
            } else if (isServiceRunning) {
                try {
                    val intent = Intent(context, ScreenRecordService::class.java).apply {
                        action = ACTION_UPDATE_VOLUMES
                        putExtra(EXTRA_MIC_VOLUME, safeMic)
                    }
                    context.startService(intent)
                } catch (e: Exception) {
                    Log.w("ScreenRecordService", "Could not dispatch mic volume update", e)
                }
            }
        }

        /**
         * Updates ONLY the internal game audio mixing gain (0f..1f) immediately without touching mic.
         */
        fun setInternalVolume(context: Context, internalVol: Float) {
            val safeInternal = internalVol.coerceIn(0f, 1f)
            _internalVolumeFlow.value = safeInternal
            val instance = activeInstance
            if (instance != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                instance.gamingEngine?.internalVolume = safeInternal
            } else if (isServiceRunning) {
                try {
                    val intent = Intent(context, ScreenRecordService::class.java).apply {
                        action = ACTION_UPDATE_VOLUMES
                        putExtra(EXTRA_INTERNAL_VOLUME, safeInternal)
                    }
                    context.startService(intent)
                } catch (e: Exception) {
                    Log.w("ScreenRecordService", "Could not dispatch internal volume update", e)
                }
            }
        }

        /**
         * Updates both live mixing gains (0f..1f) immediately during recording (e.g., presets).
         */
        fun setMixVolumes(context: Context, micVol: Float, internalVol: Float) {
            val safeMic = micVol.coerceIn(0f, 1f)
            val safeInternal = internalVol.coerceIn(0f, 1f)
            _micVolumeFlow.value = safeMic
            _internalVolumeFlow.value = safeInternal
            val instance = activeInstance
            if (instance != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                instance.gamingEngine?.micVolume = safeMic
                instance.gamingEngine?.internalVolume = safeInternal
            } else if (isServiceRunning) {
                try {
                    val intent = Intent(context, ScreenRecordService::class.java).apply {
                        action = ACTION_UPDATE_VOLUMES
                        putExtra(EXTRA_MIC_VOLUME, safeMic)
                        putExtra(EXTRA_INTERNAL_VOLUME, safeInternal)
                    }
                    context.startService(intent)
                } catch (e: Exception) {
                    Log.w("ScreenRecordService", "Could not dispatch volume update", e)
                }
            }
        }

        /**
         * Updates live microphone DSP filter parameters immediately before and during recording.
         */
        fun setMicFilters(context: Context, params: MicFilterParams) {
            _micFiltersFlow.value = params
            val instance = activeInstance
            if (instance != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                instance.gamingEngine?.micFilters = params
            } else if (isServiceRunning) {
                try {
                    val intent = Intent(context, ScreenRecordService::class.java).apply {
                        action = ACTION_UPDATE_MIC_FILTERS
                    }
                    context.startService(intent)
                } catch (e: Exception) {
                    Log.w("ScreenRecordService", "Could not dispatch mic filter update", e)
                }
            }
        }

        /**
         * Updates Shake-to-Stop gesture preference live, including during active recordings.
         */
        fun setShakeToStop(context: Context, enabled: Boolean) {
            if (isServiceRunning) {
                try {
                    val intent = Intent(context, ScreenRecordService::class.java).apply {
                        action = ACTION_UPDATE_SHAKE_TO_STOP
                        putExtra(EXTRA_SHAKE_TO_STOP, enabled)
                    }
                    context.startService(intent)
                } catch (e: Exception) {
                    Log.w("ScreenRecordService", "Could not dispatch shake-to-stop update", e)
                }
            }
        }

        /**
         * Updates the custom SAF save directory URI live so finalized recordings export there.
         */
        fun setSaveDirectoryUri(context: Context, uriString: String) {
            _saveDirectoryUriFlow.value = uriString
            activeInstance?.saveDirectoryUri = uriString
            if (isServiceRunning) {
                try {
                    val intent = Intent(context, ScreenRecordService::class.java).apply {
                        action = ACTION_UPDATE_SAVE_DIRECTORY
                        putExtra(EXTRA_SAVE_DIRECTORY_URI, uriString)
                    }
                    context.startService(intent)
                } catch (e: Exception) {
                    Log.w("ScreenRecordService", "Could not dispatch save directory update", e)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        isMicMuted = _isMicMutedFlow.value
        createNotificationChannel()
        RecordingIntegrityGuard.cleanupOrphanTempFiles(
            getExternalFilesDir(Environment.DIRECTORY_MOVIES)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) return START_NOT_STICKY

        when (intent.action) {
            ACTION_SHOW_WIDGET -> {
                showWidget = true
                if (canShowOverlay()) {
                    showOrUpdateFloatingWidget()
                }
            }
            ACTION_HIDE_WIDGET -> {
                showWidget = false
                removeFloatingWidget()
                if (!isRecording) {
                    stopSelf()
                }
            }
            ACTION_SET_MIC_MUTED -> {
                val muted = intent.getBooleanExtra(EXTRA_MIC_MUTED, false)
                applyMicMute(muted)
            }
            ACTION_SET_INTERNAL_MUTED -> {
                val muted = intent.getBooleanExtra(EXTRA_INTERNAL_MUTED, false)
                _isInternalMutedFlow.value = muted
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    gamingEngine?.internalMuted = muted
                }
            }
            ACTION_UPDATE_VOLUMES -> {
                if (intent.hasExtra(EXTRA_MIC_VOLUME)) {
                    val micVol = intent.getFloatExtra(EXTRA_MIC_VOLUME, _micVolumeFlow.value).coerceIn(0f, 1f)
                    _micVolumeFlow.value = micVol
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        gamingEngine?.micVolume = micVol
                    }
                }
                if (intent.hasExtra(EXTRA_INTERNAL_VOLUME)) {
                    val internalVol = intent.getFloatExtra(EXTRA_INTERNAL_VOLUME, _internalVolumeFlow.value).coerceIn(0f, 1f)
                    _internalVolumeFlow.value = internalVol
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        gamingEngine?.internalVolume = internalVol
                    }
                }
            }
            ACTION_UPDATE_MIC_FILTERS -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    gamingEngine?.micFilters = _micFiltersFlow.value
                }
            }
            ACTION_UPDATE_SHAKE_TO_STOP -> {
                shakeToStopEnabled = intent.getBooleanExtra(EXTRA_SHAKE_TO_STOP, false)
                if (shakeToStopEnabled && isRecording) {
                    registerShakeListenerIfEnabled()
                } else {
                    unregisterShakeListener()
                }
            }
            ACTION_UPDATE_SAVE_DIRECTORY -> {
                val uriStr = intent.getStringExtra(EXTRA_SAVE_DIRECTORY_URI).orEmpty()
                saveDirectoryUri = uriStr
                _saveDirectoryUriFlow.value = uriStr
            }
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                @Suppress("DEPRECATION")
                val resultData = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
                screenWidth = intent.getIntExtra(EXTRA_WIDTH, 1920)
                screenHeight = intent.getIntExtra(EXTRA_HEIGHT, 1080)
                screenDensity = intent.getIntExtra(EXTRA_DENSITY, 1)
                bitrate = intent.getIntExtra(EXTRA_BITRATE, 12 * 1000 * 1000)
                audioBitrateBps = intent.getIntExtra(EXTRA_AUDIO_BITRATE_KBPS, 192).coerceIn(96, 256) * 1000
                keyframeIntervalSec = intent.getIntExtra(EXTRA_KEYFRAME_INTERVAL_SEC, 2).coerceIn(1, 4)
                frameRate = intent.getIntExtra(EXTRA_FRAMERATE, 60)
                audioSourceMode = intent.getIntExtra(EXTRA_AUDIO_MODE, 3)
                showWidget = intent.getBooleanExtra(EXTRA_SHOW_WIDGET, true)
                shakeToStopEnabled = intent.getBooleanExtra(EXTRA_SHAKE_TO_STOP, false)
                preferredMicDeviceId = intent.getIntExtra(EXTRA_PREFERRED_MIC_ID, -1)
                if (intent.hasExtra(EXTRA_SAVE_DIRECTORY_URI)) {
                    val uriStr = intent.getStringExtra(EXTRA_SAVE_DIRECTORY_URI).orEmpty()
                    saveDirectoryUri = uriStr
                    _saveDirectoryUriFlow.value = uriStr
                }
                if (intent.hasExtra(EXTRA_MIC_VOLUME)) {
                    _micVolumeFlow.value = intent.getFloatExtra(EXTRA_MIC_VOLUME, 0.4f).coerceIn(0f, 1f)
                }
                if (intent.hasExtra(EXTRA_INTERNAL_VOLUME)) {
                    _internalVolumeFlow.value = intent.getFloatExtra(EXTRA_INTERNAL_VOLUME, 1.0f).coerceIn(0f, 1f)
                }

                if (resultCode != Activity.RESULT_CANCELED && resultData != null) {
                    isStoppingRecording = false
                    val wantsMicForFg = audioSourceMode == 1 || audioSourceMode == 3
                    val hasMicPerm = ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.RECORD_AUDIO
                    ) == PackageManager.PERMISSION_GRANTED
                    val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                        if (wantsMicForFg && hasMicPerm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                        }
                        type
                    } else {
                        0
                    }
                    try {
                        ServiceCompat.startForeground(
                            this,
                            NOTIFICATION_ID,
                            createNotification("Recording screen..."),
                            fgType
                        )
                    } catch (e: Exception) {
                        Log.e("ScreenRecordService", "startForeground failed", e)
                        showToast("Could not start recording service")
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    isServiceRunning = true
                    val started = startRecording(resultCode, resultData)
                    if (started) {
                        if (showWidget && canShowOverlay()) {
                            showOrUpdateFloatingWidget()
                        } else if (!showWidget) {
                            removeFloatingWidget()
                        }
                    } else {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        isServiceRunning = false
                        if (!showWidget || !canShowOverlay()) {
                            stopSelf()
                        }
                    }
                }
            }
            ACTION_PAUSE -> {
                pauseRecording()
            }
            ACTION_RESUME -> {
                resumeRecording()
            }
            ACTION_STOP -> {
                stopRecordingAndMaybeKeepWidget()
            }
        }

        return START_NOT_STICKY
    }

    private fun canShowOverlay(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val serviceChannel = NotificationChannel(
                CHANNEL_ID,
                "Screen Recorder Service Channel",
                NotificationManager.IMPORTANCE_DEFAULT
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(serviceChannel)
        }
    }

    private fun createNotification(content: String): Notification {
        val notificationIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, notificationIntent, PendingIntent.FLAG_IMMUTABLE
        )

        val toggleIntent = Intent(this, ScreenRecordService::class.java).apply {
            action = if (isPaused) ACTION_RESUME else ACTION_PAUSE
        }
        val togglePendingIntent = PendingIntent.getService(
            this, 2, toggleIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = Intent(this, ScreenRecordService::class.java).apply { action = ACTION_STOP }
        val stopPendingIntent = PendingIntent.getService(
            this, 1, stopIntent, PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Screenflow")
            .setContentText(content)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentIntent(pendingIntent)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(
                if (isPaused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause,
                if (isPaused) "Resume" else "Pause",
                togglePendingIntent
            )
            .addAction(android.R.drawable.ic_delete, "Stop", stopPendingIntent)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification() {
        if (!isRecording) return
        val manager = getSystemService(NotificationManager::class.java)
        val label = if (isPaused) "Recording paused" else "Recording screen..."
        manager?.notify(NOTIFICATION_ID, createNotification(label))
    }

    private fun startRecording(resultCode: Int, resultData: Intent): Boolean {
        return try {
            val storageDir = getExternalFilesDir(Environment.DIRECTORY_MOVIES)
            if (storageDir != null && !storageDir.exists()) {
                storageDir.mkdirs()
            }
            if (!isSavingFlow.value) {
                RecordingIntegrityGuard.cleanupOrphanTempFiles(storageDir)
            }

            if (!RecordingIntegrityGuard.hasEnoughSpaceToStart(storageDir)) {
                showToast("Not enough free storage (need at least 60 MB) to record safely")
                return false
            }

            val mediaProjectionManager =
                getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = mediaProjectionManager.getMediaProjection(resultCode, resultData)
                ?: throw IllegalStateException("MediaProjection returned null")
            mediaProjection = projection
            projection.registerCallback(mediaProjectionCallback, mainHandler)

            val dateFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault())
            val baseName = "Screenflow_${dateFormat.format(Date())}"
            var finalFile = File(storageDir, "$baseName.mp4")
            var suffix = 1
            while (finalFile.exists() && suffix < 100) {
                finalFile = File(storageDir, "${baseName}_$suffix.mp4")
                suffix++
            }
            val tempFile = File(storageDir, "${finalFile.name}${RecordingIntegrityGuard.TEMP_SUFFIX}")
            activeFinalFile = finalFile
            activeTempFile = tempFile
            activeTempFilePath = tempFile.absolutePath
            recordingFile = finalFile
            recordingStartElapsedMs = SystemClock.elapsedRealtime()

            // Prefer dual-stream GamingCaptureEngine on Android 10+ so Internal Game Audio
            // and Microphone Audio are captured, synced, & muted completely independently!
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val engine = GamingCaptureEngine(
                    context = this,
                    mediaProjection = projection,
                    outputFile = tempFile,
                    width = screenWidth,
                    height = screenHeight,
                    densityDpi = screenDensity,
                    videoBitrate = bitrate,
                    frameRate = frameRate,
                    audioBitrateBps = audioBitrateBps,
                    keyframeIntervalSec = keyframeIntervalSec,
                    audioSourceMode = audioSourceMode,
                    preferredMicDeviceId = preferredMicDeviceId,
                    initialMicMuted = _isMicMutedFlow.value,
                    initialInternalMuted = _isInternalMutedFlow.value,
                    initialMicVolume = _micVolumeFlow.value,
                    initialInternalVolume = _internalVolumeFlow.value,
                    initialMicFilters = _micFiltersFlow.value,
                    onMicMeter = { rmsDb, peakDb -> _liveMicDbFlow.value = rmsDb to peakDb },
                    onInternalMeter = { rmsDb, peakDb -> _liveInternalDbFlow.value = rmsDb to peakDb },
                    onWriteError = { msg ->
                        mainHandler.post {
                            if (isRecording) {
                                stopRecordingAndMaybeKeepWidget(msg)
                            }
                        }
                    }
                )
                if (engine.start()) {
                    gamingEngine = engine
                    // Ensure global OS mic mute is OFF so internal audio & game voice stay unaffected
                    try {
                        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                        if (audioManager.isMicrophoneMute) {
                            audioManager.isMicrophoneMute = false
                        }
                    } catch (_: Exception) {
                    }
                    isRecording = true
                    isPaused = false
                    accumulatedRecordingMs = 0L
                    activeSegmentStartMs = SystemClock.elapsedRealtime()
                    _elapsedSecondsFlow.value = 0L
                    _isPreparingRecordingFlow.value = false
                    _isRecordingFlow.value = true
                    _isPausedFlow.value = false
                    acquireRecordingWakeLock()
                    registerShakeListenerIfEnabled()
                    mainHandler.removeCallbacks(timerTicker)
                    mainHandler.postDelayed(timerTicker, 250L)
                    mainHandler.removeCallbacks(storageWatchdog)
                    mainHandler.postDelayed(storageWatchdog, 3_000L)
                    updateNotification()
                    updateFloatingWidgetAppearance()
                    Log.d("ScreenRecordService", "Synced anti-corrupt recording started: ${tempFile.name}")
                    return true
                } else {
                    try {
                        if (tempFile.exists()) tempFile.delete()
                    } catch (_: Exception) {
                    }
                }
            }

            // Fallback for Android 9 and older (or devices where MediaCodec init failed)
            val fallbackTemp = File(storageDir, "${finalFile.name}${RecordingIntegrityGuard.TEMP_SUFFIX}")
            activeTempFile = fallbackTemp
            mediaRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }.apply {
                if (audioSourceMode == 1 || audioSourceMode == 3) {
                    setAudioSource(MediaRecorder.AudioSource.MIC)
                }
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                if (audioSourceMode == 1 || audioSourceMode == 3) {
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    setAudioSamplingRate(48000)
                    setAudioChannels(2)
                    setAudioEncodingBitRate(audioBitrateBps)
                }
                setVideoEncodingBitRate(bitrate)
                setVideoFrameRate(frameRate)
                setVideoSize(screenWidth, screenHeight)
                setOutputFile(fallbackTemp.absolutePath)
                setOnErrorListener { _, what, extra ->
                    Log.e("ScreenRecordService", "MediaRecorder error what=$what extra=$extra")
                    mainHandler.post {
                        if (isRecording) {
                            stopRecordingAndMaybeKeepWidget("Stopped safely after recorder error")
                        }
                    }
                }
                if ((audioSourceMode == 1 || audioSourceMode == 3) &&
                    preferredMicDeviceId > 0 &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                ) {
                    try {
                        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                        val chosenMic = MicrophoneDetector.findDeviceById(audioManager, preferredMicDeviceId)
                        if (chosenMic != null) {
                            setPreferredDevice(chosenMic)
                        }
                    } catch (e: Exception) {
                        Log.w("ScreenRecordService", "Could not route preferred mic", e)
                    }
                }
                prepare()
            }

            virtualDisplay = projection.createVirtualDisplay(
                "ScreenRecordService",
                screenWidth,
                screenHeight,
                screenDensity,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                mediaRecorder?.surface,
                null,
                null
            )

            mediaRecorder?.start()
            recordingStartElapsedMs = SystemClock.elapsedRealtime()
            accumulatedRecordingMs = 0L
            activeSegmentStartMs = SystemClock.elapsedRealtime()
            _elapsedSecondsFlow.value = 0L
            isRecording = true
            isPaused = false
            _isPreparingRecordingFlow.value = false
            _isRecordingFlow.value = true
            _isPausedFlow.value = false
            acquireRecordingWakeLock()
            registerShakeListenerIfEnabled()
            mainHandler.removeCallbacks(timerTicker)
            mainHandler.postDelayed(timerTicker, 250L)
            mainHandler.removeCallbacks(storageWatchdog)
            mainHandler.postDelayed(storageWatchdog, 3_000L)
            applyMicMute(_isMicMutedFlow.value)
            updateNotification()
            updateFloatingWidgetAppearance()
            Log.d("ScreenRecordService", "Fallback recording started: ${fallbackTemp.name}")
            true
        } catch (e: Exception) {
            Log.e("ScreenRecordService", "Failed to start recording", e)
            stopRecordingAndMaybeKeepWidget()
            false
        }
    }

    private fun pauseRecording() {
        if (!isRecording || isPaused) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && gamingEngine != null) {
                gamingEngine?.pause()
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                mediaRecorder?.pause()
            }
            accumulatedRecordingMs += (SystemClock.elapsedRealtime() - activeSegmentStartMs).coerceAtLeast(0L)
            mainHandler.removeCallbacks(timerTicker)
            _elapsedSecondsFlow.value = accumulatedRecordingMs / 1000L
            isPaused = true
            _isPausedFlow.value = true
            updateNotification()
            updateFloatingWidgetAppearance()
            Log.d("ScreenRecordService", "Recording paused")
        } catch (e: Exception) {
            Log.e("ScreenRecordService", "Failed to pause recording", e)
        }
    }

    private fun resumeRecording() {
        if (!isRecording || !isPaused) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && gamingEngine != null) {
                gamingEngine?.resume()
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                mediaRecorder?.resume()
            }
            activeSegmentStartMs = SystemClock.elapsedRealtime()
            isPaused = false
            _isPausedFlow.value = false
            mainHandler.removeCallbacks(timerTicker)
            mainHandler.postDelayed(timerTicker, 250L)
            applyMicMute(_isMicMutedFlow.value)
            updateNotification()
            updateFloatingWidgetAppearance()
            Log.d("ScreenRecordService", "Recording resumed")
        } catch (e: Exception) {
            Log.e("ScreenRecordService", "Failed to resume recording", e)
        }
    }

    private fun stopRecordingAndMaybeKeepWidget(reasonMessage: String? = null) {
        releaseRecordingResources(reasonMessage)
        stopForeground(STOP_FOREGROUND_REMOVE)
        isServiceRunning = false

        if (showWidget && canShowOverlay()) {
            showOrUpdateFloatingWidget()
        } else {
            removeFloatingWidget()
            stopSelf()
        }
    }

    private fun releaseRecordingResources(reasonMessage: String? = null) {
        if (isStoppingRecording) return
        isStoppingRecording = true
        mainHandler.removeCallbacks(timerTicker)
        mainHandler.removeCallbacks(storageWatchdog)

        val tempToFinalize = activeTempFile
        val finalTarget = activeFinalFile
        val elapsedSinceStartMs = if (recordingStartElapsedMs > 0L) {
            SystemClock.elapsedRealtime() - recordingStartElapsedMs
        } else {
            0L
        }
        val wasRecordingActive = isRecording
        var encoderCleanStop = true

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && gamingEngine != null) {
                encoderCleanStop = gamingEngine?.stopAndRelease() ?: false
                gamingEngine = null
            }

            if (mediaRecorder != null) {
                if (wasRecordingActive && elapsedSinceStartMs >= 800L) {
                    try {
                        mediaRecorder?.stop()
                    } catch (e: Exception) {
                        encoderCleanStop = false
                        Log.e("ScreenRecordService", "Error stopping MediaRecorder", e)
                    }
                } else if (wasRecordingActive) {
                    encoderCleanStop = false
                    Log.w("ScreenRecordService", "Recording shorter than 800ms — skipping corrupt fallback stop")
                }
                try {
                    mediaRecorder?.reset()
                } catch (_: Exception) {
                }
                try {
                    mediaRecorder?.release()
                } catch (_: Exception) {
                }
                mediaRecorder = null
            }

            virtualDisplay?.release()
            virtualDisplay = null

            mediaProjection?.let { projection ->
                try {
                    projection.unregisterCallback(mediaProjectionCallback)
                } catch (e: Exception) {
                    Log.w("ScreenRecordService", "Error unregistering MediaProjection callback", e)
                }
                projection.stop()
            }
            mediaProjection = null

            // Atomically verify MP4 container, tracks, and duration before exposing in Gallery.
            // If a custom SAF folder is selected, stream off the main thread and fall back to App Movies on failure.
            if (wasRecordingActive && tempToFinalize != null && finalTarget != null) {
                if (encoderCleanStop && tempToFinalize.exists()) {
                    val targetTreeUriStr = _saveDirectoryUriFlow.value.ifBlank { saveDirectoryUri }
                    if (targetTreeUriStr.isNotBlank()) {
                        val appCtx = applicationContext
                        val treeUri = runCatching { Uri.parse(targetTreeUriStr) }.getOrNull()
                        if (treeUri != null) {
                            pendingExports.incrementAndGet()
                            _isSavingFlow.value = true
                            showToast("Saving recording to selected folder...")
                            exportExecutor.execute {
                                try {
                                    val validation = RecordingIntegrityGuard.validateMp4(tempToFinalize)
                                    if (!validation.isValid) {
                                        try {
                                            if (tempToFinalize.exists()) tempToFinalize.delete()
                                        } catch (_: Exception) {
                                        }
                                        showToast(reasonMessage ?: "Stopped too early — prevented corrupt video")
                                        return@execute
                                    }

                                    val exportedUri = SaveDirectoryHelper.exportMp4ToTree(
                                        context = appCtx,
                                        sourceTempFile = tempToFinalize,
                                        displayName = finalTarget.name,
                                        treeUri = treeUri
                                    )
                                    if (exportedUri != null) {
                                        try {
                                            tempToFinalize.delete()
                                        } catch (_: Exception) {
                                        }
                                        val folderLabel = SaveDirectoryHelper.formatDisplayLabel(treeUri)
                                        showToast(reasonMessage ?: "Saved to $folderLabel")
                                    } else {
                                        when (RecordingIntegrityGuard.finalizeRecording(tempToFinalize, finalTarget)) {
                                            is RecordingIntegrityGuard.FinalizeOutcome.Saved -> {
                                                showToast("Folder unavailable — saved to App Movies instead")
                                            }
                                            is RecordingIntegrityGuard.FinalizeOutcome.Discarded -> {
                                                showToast(reasonMessage ?: "Could not save recording")
                                            }
                                        }
                                    }
                                    _lastSavedTimestampFlow.value = System.currentTimeMillis()
                                } finally {
                                    if (pendingExports.decrementAndGet() <= 0) {
                                        pendingExports.set(0)
                                        _isSavingFlow.value = false
                                    }
                                }
                            }
                        } else {
                            finalizeToAppMovies(tempToFinalize, finalTarget, reasonMessage)
                        }
                    } else {
                        finalizeToAppMovies(tempToFinalize, finalTarget, reasonMessage)
                    }
                } else {
                    try {
                        if (tempToFinalize.exists()) tempToFinalize.delete()
                    } catch (_: Exception) {
                    }
                    if (reasonMessage != null) {
                        showToast(reasonMessage)
                    } else if (wasRecordingActive) {
                        showToast("Recording too short — prevented corrupt video")
                    }
                }
            } else if (tempToFinalize != null && tempToFinalize.exists()) {
                try {
                    tempToFinalize.delete()
                } catch (_: Exception) {
                }
            }
        } catch (e: Exception) {
            Log.e("ScreenRecordService", "Error stopping recording", e)
        } finally {
            unregisterShakeListener()
            releaseRecordingWakeLock()
            activeTempFile = null
            activeTempFilePath = null
            activeFinalFile = null
            recordingStartElapsedMs = 0L
            accumulatedRecordingMs = 0L
            activeSegmentStartMs = 0L
            isRecording = false
            isPaused = false
            _elapsedSecondsFlow.value = 0L
            _isPreparingRecordingFlow.value = false
            _isRecordingFlow.value = false
            _isPausedFlow.value = false
            _liveMicDbFlow.value = -60f to -60f
            _liveInternalDbFlow.value = -60f to -60f
            isStoppingRecording = false
            updateFloatingWidgetAppearance()
        }
    }

    private fun finalizeToAppMovies(tempToFinalize: File, finalTarget: File, reasonMessage: String?) {
        when (RecordingIntegrityGuard.finalizeRecording(tempToFinalize, finalTarget)) {
            is RecordingIntegrityGuard.FinalizeOutcome.Saved -> {
                _lastSavedTimestampFlow.value = System.currentTimeMillis()
                showToast(reasonMessage ?: "Recording saved & verified")
            }
            is RecordingIntegrityGuard.FinalizeOutcome.Discarded -> {
                showToast(reasonMessage ?: "Stopped too early — prevented corrupt video")
            }
        }
    }

    private fun acquireRecordingWakeLock() {
        try {
            if (recordingWakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                recordingWakeLock = pm?.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "Screenflow::RecordingWakeLock"
                )?.apply {
                    setReferenceCounted(false)
                }
            }
            if (recordingWakeLock?.isHeld == false) {
                recordingWakeLock?.acquire(6 * 60 * 60 * 1000L)
            }
        } catch (e: Exception) {
            Log.w("ScreenRecordService", "Could not acquire recording wake lock", e)
        }
    }

    private fun releaseRecordingWakeLock() {
        try {
            if (recordingWakeLock?.isHeld == true) {
                recordingWakeLock?.release()
            }
        } catch (e: Exception) {
            Log.w("ScreenRecordService", "Could not release recording wake lock", e)
        }
    }

    private fun registerShakeListenerIfEnabled() {
        if (!shakeToStopEnabled || shakeRegistered) return
        try {
            val accel = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
            shakeHits = 0
            lastShakeHitMs = 0L
            shakeRegistered = sensorManager?.registerListener(
                shakeListener,
                accel,
                SensorManager.SENSOR_DELAY_UI
            ) == true
        } catch (e: Exception) {
            Log.w("ScreenRecordService", "Could not register shake sensor", e)
        }
    }

    private fun unregisterShakeListener() {
        if (!shakeRegistered) return
        try {
            sensorManager?.unregisterListener(shakeListener)
        } catch (_: Exception) {
        }
        shakeRegistered = false
        shakeHits = 0
    }

    private fun showToast(message: String) {
        mainHandler.post {
            try {
                Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
            }
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    private fun pillDrawable(fillColor: Int, strokeColor: Int = Color.TRANSPARENT, strokeDp: Int = 1): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(999).toFloat()
            setColor(fillColor)
            if (strokeColor != Color.TRANSPARENT) {
                setStroke(dp(strokeDp), strokeColor)
            }
        }
    }

    private fun spacerMargin(startDp: Int = 6): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = dp(startDp)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showOrUpdateFloatingWidget() {
        if (isFloatingWidgetVisible && floatingView != null) {
            updateFloatingWidgetAppearance()
            return
        }
        try {
            val layoutParamsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                layoutParamsType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = dp(12)
                y = dp(140)
            }
            floatingParams = params

            val container = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = pillDrawable(0xF0131720.toInt(), 0xFF2A3142.toInt(), 1)
                setPadding(dp(7), dp(6), dp(7), dp(6))
                elevation = dp(12).toFloat()
            }

            // 1. Live Mic Toggle Pill (MIC ON / MUTED)
            val micToggle = TextView(this).apply {
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                setOnClickListener {
                    applyMicMute(!_isMicMutedFlow.value)
                }
            }
            micToggleView = micToggle

            // 2. Live Status Dot
            val statusDot = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                    marginStart = dp(8)
                    marginEnd = dp(4)
                }
            }
            statusDotView = statusDot

            // 2b. Live Session Timer (00:00 / HH:MM:SS) visible during recording & pause
            val timerText = TextView(this).apply {
                text = formatElapsedTime(_elapsedSecondsFlow.value)
                setTextColor(0xFFF8FAFC.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                setPadding(dp(8), dp(6), dp(8), dp(6))
                layoutParams = spacerMargin(2)
            }
            timerTextView = timerText

            // 3. START tool button (visible when idle)
            val startBtn = TextView(this).apply {
                text = "START"
                setTextColor(0xFF062030.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                background = pillDrawable(0xFF38BDF8.toInt())
                setPadding(dp(11), dp(8), dp(11), dp(8))
                layoutParams = spacerMargin(4)
                setOnClickListener {
                    if (!isRecording) {
                        try {
                            val launchIntent = Intent(this@ScreenRecordService, MainActivity::class.java).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                                putExtra(EXTRA_AUTO_START_RECORDING, true)
                            }
                            startActivity(launchIntent)
                        } catch (e: Exception) {
                            Log.w("ScreenRecordService", "Could not launch app from floating widget", e)
                        }
                    }
                }
            }
            startBtnView = startBtn

            // 4. PAUSE / RESUME tool button (visible while recording)
            val pauseResumeBtn = TextView(this).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                setPadding(dp(11), dp(8), dp(11), dp(8))
                layoutParams = spacerMargin(6)
                setOnClickListener {
                    if (isRecording) {
                        if (isPaused) {
                            resumeRecording()
                        } else {
                            pauseRecording()
                        }
                    }
                }
            }
            pauseResumeBtnView = pauseResumeBtn

            // 5. STOP tool button (while recording) / ✕ close button (when idle)
            val stopCloseBtn = TextView(this).apply {
                setTextColor(0xFFF1F5F9.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                setPadding(dp(11), dp(8), dp(11), dp(8))
                layoutParams = spacerMargin(6)
                setOnClickListener {
                    if (isRecording) {
                        stopRecordingAndMaybeKeepWidget()
                    } else {
                        showWidget = false
                        removeFloatingWidget()
                        stopSelf()
                    }
                }
            }
            stopCloseBtnView = stopCloseBtn

            container.addView(micToggle)
            container.addView(statusDot)
            container.addView(timerText)
            container.addView(startBtn)
            container.addView(pauseResumeBtn)
            container.addView(stopCloseBtn)

            // Drag support so users can reposition the widget anywhere on screen
            var initialX = 0
            var initialY = 0
            var initialTouchX = 0f
            var initialTouchY = 0f
            var isDragging = false

            container.setOnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        isDragging = false
                        false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - initialTouchX
                        val dy = event.rawY - initialTouchY
                        if (abs(dx) > dp(6) || abs(dy) > dp(6)) {
                            isDragging = true
                            val dm = resources.displayMetrics
                            val maxX = (dm.widthPixels - container.width).coerceAtLeast(0)
                            val maxY = (dm.heightPixels - container.height).coerceAtLeast(0)
                            params.x = (initialX + dx.toInt()).coerceIn(0, maxX)
                            params.y = (initialY + dy.toInt()).coerceIn(0, maxY)
                            try {
                                windowManager?.updateViewLayout(container, params)
                            } catch (e: Exception) {
                                Log.w("ScreenRecordService", "Skipped widget layout update mid-drag", e)
                            }
                        }
                        isDragging
                    }
                    MotionEvent.ACTION_UP -> isDragging
                    else -> false
                }
            }

            floatingView = container
            windowManager?.addView(floatingView, params)
            isFloatingWidgetVisible = true
            _isWidgetVisibleFlow.value = true
            isMicMuted = _isMicMutedFlow.value
            updateFloatingWidgetAppearance()
        } catch (e: Exception) {
            Log.e("ScreenRecordService", "Failed to show floating widget", e)
        }
    }

    private fun applyMicMute(muted: Boolean) {
        isMicMuted = muted
        _isMicMutedFlow.value = muted
        // On Android 10+ dual-stream capture, mute ONLY the microphone stream in software
        // so internal game audio (AudioPlaybackCapture) is NEVER silenced!
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && gamingEngine != null) {
            gamingEngine?.micMuted = muted
            try {
                val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                if (audioManager.isMicrophoneMute) {
                    audioManager.isMicrophoneMute = false
                }
            } catch (_: Exception) {
            }
        } else if (isRecording && mediaRecorder != null && (audioSourceMode == 1 || audioSourceMode == 3)) {
            // Legacy Android 9 fallback only
            try {
                val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                audioManager.isMicrophoneMute = muted
            } catch (e: Exception) {
                Log.e("ScreenRecordService", "Failed to update legacy microphone mute state", e)
            }
        }
        updateFloatingWidgetAppearance()
    }

    private fun formatElapsedTime(seconds: Long): String {
        val hrs = seconds / 3600L
        val mins = (seconds % 3600L) / 60L
        val secs = seconds % 60L
        return if (hrs > 0L) {
            String.format(Locale.US, "%02d:%02d:%02d", hrs, mins, secs)
        } else {
            String.format(Locale.US, "%02d:%02d", mins, secs)
        }
    }

    private fun updateFloatingWidgetAppearance() {
        val micToggle = micToggleView ?: return
        val statusDot = statusDotView ?: return
        val timerText = timerTextView ?: return
        val startBtn = startBtnView ?: return
        val pauseResumeBtn = pauseResumeBtnView ?: return
        val stopCloseBtn = stopCloseBtnView ?: return
        val muted = _isMicMutedFlow.value
        isMicMuted = muted

        // Sleek translucent gaming HUD frame color adapts to recording state
        floatingView?.background = when {
            !isRecording -> pillDrawable(0xD90B0E14.toInt(), 0x5538BDF8.toInt(), 1)
            isPaused -> pillDrawable(0xE6131720.toInt(), 0x77F59E0B.toInt(), 1)
            else -> pillDrawable(0xE6131720.toInt(), 0x77EF4444.toInt(), 1)
        }

        // Mic button state
        if (muted) {
            micToggle.text = "MUTED"
            micToggle.background = pillDrawable(0xFFDC2626.toInt())
        } else {
            micToggle.text = "MIC ON"
            micToggle.background = pillDrawable(0xFF16A34A.toInt())
        }

        // Timer + Start / Pause / Resume / Stop states
        if (!isRecording) {
            statusDot.background = pillDrawable(0xFF38BDF8.toInt())
            timerText.visibility = View.GONE
            startBtn.visibility = View.VISIBLE
            pauseResumeBtn.visibility = View.GONE
            stopCloseBtn.text = "✕"
            stopCloseBtn.setTextColor(0xFF94A3B8.toInt())
            stopCloseBtn.background = pillDrawable(0xFF232938.toInt(), 0xFF3A4358.toInt(), 1)
        } else if (isPaused) {
            statusDot.background = pillDrawable(0xFFF59E0B.toInt())
            timerText.visibility = View.VISIBLE
            timerText.text = formatElapsedTime(_elapsedSecondsFlow.value)
            timerText.setTextColor(0xFFFBBF24.toInt())
            timerText.background = pillDrawable(0xFF29200C.toInt(), 0x66F59E0B.toInt(), 1)
            startBtn.visibility = View.GONE
            pauseResumeBtn.visibility = View.VISIBLE
            pauseResumeBtn.text = "RESUME"
            pauseResumeBtn.setTextColor(0xFF052414.toInt())
            pauseResumeBtn.background = pillDrawable(0xFF22C55E.toInt())
            stopCloseBtn.text = "STOP"
            stopCloseBtn.setTextColor(0xFFFECACA.toInt())
            stopCloseBtn.background = pillDrawable(0xFF3B1218.toInt(), 0xFFEF4444.toInt(), 1)
        } else {
            statusDot.background = pillDrawable(0xFFEF4444.toInt())
            timerText.visibility = View.VISIBLE
            timerText.text = formatElapsedTime(_elapsedSecondsFlow.value)
            timerText.setTextColor(0xFFF8FAFC.toInt())
            timerText.background = pillDrawable(0xFF2B1218.toInt(), 0x66EF4444.toInt(), 1)
            startBtn.visibility = View.GONE
            pauseResumeBtn.visibility = View.VISIBLE
            pauseResumeBtn.text = "PAUSE"
            pauseResumeBtn.setTextColor(0xFF2B1A02.toInt())
            pauseResumeBtn.background = pillDrawable(0xFFF59E0B.toInt())
            stopCloseBtn.text = "STOP"
            stopCloseBtn.setTextColor(0xFFFECACA.toInt())
            stopCloseBtn.background = pillDrawable(0xFF3B1218.toInt(), 0xFFEF4444.toInt(), 1)
        }
    }

    private fun removeFloatingWidget() {
        if (isFloatingWidgetVisible && floatingView != null) {
            try {
                windowManager?.removeView(floatingView)
            } catch (e: Exception) {
                Log.e("ScreenRecordService", "Error removing floating widget", e)
            }
        }
        floatingView = null
        floatingParams = null
        micToggleView = null
        statusDotView = null
        timerTextView = null
        startBtnView = null
        pauseResumeBtnView = null
        stopCloseBtnView = null
        isFloatingWidgetVisible = false
        _isWidgetVisibleFlow.value = false
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep active foreground recording alive if the app UI is swiped away mid-game!
        if (isRecording) {
            Log.d("ScreenRecordService", "App UI removed from recents — foreground recording stays active")
            super.onTaskRemoved(rootIntent)
            return
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(timerTicker)
        mainHandler.removeCallbacks(storageWatchdog)
        unregisterShakeListener()
        releaseRecordingResources()
        releaseRecordingWakeLock()
        removeFloatingWidget()
        watchdogExecutor.shutdownNow()
        if (activeInstance === this) {
            activeInstance = null
        }
        isServiceRunning = false
        super.onDestroy()
    }
}
