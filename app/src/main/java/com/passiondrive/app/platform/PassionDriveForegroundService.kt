package com.passiondrive.app.platform

import android.app.Activity
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.passiondrive.app.R
import com.passiondrive.app.core.ServiceLocator
import com.passiondrive.app.core.model.AgentMode
import com.passiondrive.app.core.model.SessionState
import com.passiondrive.app.core.model.SessionUiState
import com.passiondrive.app.widget.PassionDriveWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Android 14/15 compliant foreground service hosting active Passion Drive sessions.
 *
 * Supports starting in microphone/local mode (`FOREGROUND_SERVICE_TYPE_MICROPHONE`) and
 * seamlessly upgrading to `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION | FOREGROUND_SERVICE_TYPE_MICROPHONE`
 * BEFORE invoking [android.media.projection.MediaProjectionManager.getMediaProjection].
 *
 * Displays an ongoing notification with instant **STOP** (`ACTION_EMERGENCY_STOP`) and
 * **Pause / Resume** controls, and releases all capture, audio, and overlay resources on teardown.
 */
class PassionDriveForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateObserverJob: Job? = null
    private var hasObservedActiveSession = false
    private var isProjectionForegroundActive = false

    override fun onCreate() {
        super.onCreate()
        ServiceLocator.init(applicationContext)
        ensureNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START_LOCAL
        Log.i(TAG, "onStartCommand action=$action")

        when (action) {
            ACTION_START_PROJECTION -> handleStartProjection(intent)
            ACTION_START_LOCAL -> handleStartLocal(intent)
            ACTION_TOGGLE_PAUSE -> {
                ServiceLocator.sessionOrchestrator?.toggleScreenPause()
                refreshNotificationFromCurrentState()
            }
            ACTION_TOGGLE_MUTE -> {
                ServiceLocator.sessionOrchestrator?.toggleMute()
                refreshNotificationFromCurrentState()
            }
            ACTION_EMERGENCY_STOP -> {
                Log.w(TAG, "Emergency stop triggered from notification/service")
                ServiceLocator.sessionOrchestrator?.emergencyStop()
                cleanupAndStopSelf()
            }
            ACTION_STOP -> {
                Log.i(TAG, "Stop requested via foreground service")
                ServiceLocator.sessionOrchestrator?.stopSession("Stopped by user")
                cleanupAndStopSelf()
            }
            ACTION_PAYMENT_SAFE_SLEEP -> {
                Log.i(TAG, "Payment-Safe Sleep requested from notification")
                ServiceLocator.sessionOrchestrator?.stopSession("Payment-Safe Mode enabled")
                PassionAccessibilityService.requestDisableService()
                cleanupAndStopSelf()
            }
            else -> {
                Log.w(TAG, "Unknown service action: $action")
                if (!_isRunning.value) {
                    cleanupAndStopSelf()
                }
            }
        }

        return START_NOT_STICKY
    }

    private fun handleStartLocal(intent: Intent?) {
        val modeOverride = extractModeOverride(intent)
        if (!promoteToForeground(includeMediaProjection = false)) {
            Log.e(TAG, "Unable to promote foreground service in local/microphone mode")
            cleanupAndStopSelf()
            return
        }

        _isRunning.value = true
        startObservingSessionState()
        syncExternalSurfaces()

        val orchestrator = ServiceLocator.sessionOrchestrator
        if (orchestrator != null) {
            val currentState = orchestrator.uiState.value.sessionState
            if (currentState == SessionState.IDLE || currentState == SessionState.ERROR) {
                orchestrator.startSession(modeOverride)
            }
            val afterStart = orchestrator.uiState.value.sessionState
            if (afterStart == SessionState.IDLE || afterStart == SessionState.ERROR) {
                Log.w(TAG, "Session did not enter active state ($afterStart); stopping foreground service")
                cleanupAndStopSelf()
            }
        }
    }

    private fun handleStartProjection(intent: Intent?) {
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val projectionData = intent?.let {
            IntentCompat.getParcelableExtra(it, EXTRA_PROJECTION_DATA, Intent::class.java)
        }
        val modeOverride = extractModeOverride(intent)

        if (resultCode != Activity.RESULT_OK || projectionData == null) {
            Log.e(TAG, "Missing valid MediaProjection resultCode/data in ACTION_START_PROJECTION")
            notifyProjectionDenied()
            if (!_isRunning.value) {
                cleanupAndStopSelf()
            }
            return
        }

        // CRITICAL Android 14/15 order: startForeground with MEDIA_PROJECTION type
        // MUST execute BEFORE calling MediaProjectionManager.getMediaProjection().
        if (!promoteToForeground(includeMediaProjection = true)) {
            Log.e(TAG, "Unable to promote foreground service with MediaProjection type")
            cleanupAndStopSelf()
            return
        }
        isProjectionForegroundActive = true

        val captureSource = ServiceLocator.screenCaptureSource
        val configuredFps = runCatching {
            ServiceLocator.settingsStore.settingsFlow.value.screenFps
        }.getOrDefault(1.0f)

        if (captureSource is ScreenCaptureManager) {
            captureSource.onProjectionStopped = {
                serviceScope.launch {
                    Log.w(TAG, "Screen capture revoked externally; stopping session")
                    ServiceLocator.sessionOrchestrator?.stopSession("Screen capture stopped")
                    cleanupAndStopSelf()
                }
            }
        }
        captureSource?.startCapture(resultCode, projectionData, configuredFps)

        _isRunning.value = true
        startObservingSessionState()
        syncExternalSurfaces()

        val orchestrator = ServiceLocator.sessionOrchestrator
        if (orchestrator != null) {
            val currentState = orchestrator.uiState.value.sessionState
            if (currentState == SessionState.IDLE || currentState == SessionState.ERROR) {
                orchestrator.startSession(modeOverride)
            }
            val afterStart = orchestrator.uiState.value.sessionState
            if (afterStart == SessionState.IDLE || afterStart == SessionState.ERROR) {
                Log.w(TAG, "Projection session did not enter active state ($afterStart); stopping foreground service")
                cleanupAndStopSelf()
            }
        }
    }

    private fun promoteToForeground(includeMediaProjection: Boolean): Boolean {
        val uiState = ServiceLocator.sessionOrchestrator?.uiState?.value ?: SessionUiState()
        val notification = buildNotification(uiState)
        val fgsType = resolveForegroundServiceType(includeMediaProjection)

        val primaryFailure: Throwable = try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
            return true
        } catch (se: SecurityException) {
            Log.e(TAG, "SecurityException starting foreground service (type=$fgsType)", se)
            se
        } catch (t: Throwable) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                t is ForegroundServiceStartNotAllowedException
            ) {
                Log.e(TAG, "ForegroundServiceStartNotAllowedException starting FGS (type=$fgsType)", t)
            } else {
                Log.e(TAG, "Failed to start foreground service (type=$fgsType)", t)
            }
            t
        }

        // Android 15/16 retry: if MEDIA_PROJECTION | MICROPHONE failed with SecurityException
        // (e.g. active phone call or mic FGS restriction), retry with MEDIA_PROJECTION only.
        val wantsProjection = includeMediaProjection || isProjectionForegroundActive
        val hadMicrophoneFlag = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            (fgsType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) != 0
        if (primaryFailure is SecurityException && wantsProjection && hadMicrophoneFlag) {
            Log.w(
                TAG,
                "startForeground with MEDIA_PROJECTION|MICROPHONE rejected; retrying with MEDIA_PROJECTION only"
            )
            val projectionOnlyType = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            val retryResult = runCatching {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, projectionOnlyType)
            }
            if (retryResult.isSuccess) {
                return true
            }
            Log.e(
                TAG,
                "MEDIA_PROJECTION-only startForeground retry also failed",
                retryResult.exceptionOrNull()
            )
        }

        // Last-resort minimal startForeground attempt before caller invokes cleanupAndStopSelf(),
        // preventing ForegroundServiceDidNotStartInTimeException from killing the process and
        // causing Android to auto-disable PassionAccessibilityService.
        runCatching {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, 0)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.onFailure { fallbackError ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                fallbackError is ForegroundServiceStartNotAllowedException
            ) {
                Log.w(TAG, "Minimal startForeground fallback blocked by system", fallbackError)
            } else {
                Log.w(TAG, "Minimal startForeground fallback failed", fallbackError)
            }
        }

        return false
    }

    private fun resolveForegroundServiceType(includeMediaProjection: Boolean): Int {
        val hasMic = PermissionChecker.isMicrophonePermissionGranted(this)
        val wantsProjection = includeMediaProjection || isProjectionForegroundActive

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            var type = 0
            if (wantsProjection) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            }
            if (hasMic) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            type
        } else {
            // API 29 (Android 10): FOREGROUND_SERVICE_TYPE_MICROPHONE did not exist yet.
            if (wantsProjection) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                0
            }
        }
    }

    private fun startObservingSessionState() {
        if (stateObserverJob?.isActive == true) return
        val orchestrator = ServiceLocator.sessionOrchestrator ?: return

        stateObserverJob = serviceScope.launch {
            orchestrator.uiState.collect { uiState ->
                val state = uiState.sessionState
                if (state != SessionState.IDLE && state != SessionState.ERROR) {
                    hasObservedActiveSession = true
                }

                updateNotification(uiState)
                syncExternalSurfaces()

                if ((hasObservedActiveSession && state == SessionState.IDLE) ||
                    (hasObservedActiveSession && state == SessionState.ERROR)
                ) {
                    Log.i(TAG, "Session ended ($state); shutting down foreground service")
                    cleanupAndStopSelf()
                }
            }
        }
    }

    private fun refreshNotificationFromCurrentState() {
        val uiState = ServiceLocator.sessionOrchestrator?.uiState?.value ?: SessionUiState()
        updateNotification(uiState)
    }

    private fun updateNotification(uiState: SessionUiState) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching {
            nm.notify(NOTIFICATION_ID, buildNotification(uiState))
        }
    }

    private fun buildNotification(uiState: SessionUiState): Notification {
        val statusText = when (uiState.sessionState) {
            SessionState.CONNECTING -> "Connecting live agent..."
            SessionState.LIVE -> "Live · Watching & listening"
            SessionState.LISTENING -> if (uiState.isMicMuted) "Live · Mic muted" else "Listening..."
            SessionState.THINKING -> "Thinking..."
            SessionState.ACTING -> "Executing screen action..."
            SessionState.AWAITING_CONFIRMATION -> "Confirmation required"
            SessionState.PAUSED_PRIVACY -> uiState.privacyPauseReason ?: "Paused for privacy"
            SessionState.ERROR -> uiState.errorMessage ?: "Session error"
            SessionState.IDLE -> "Passion Drive active"
        }

        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val contentPendingIntent = launchIntent?.let {
            PendingIntent.getActivity(
                this,
                REQ_OPEN_APP,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val stopIntent = Intent(this, PassionDriveForegroundService::class.java).apply {
            action = ACTION_EMERGENCY_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            REQ_EMERGENCY_STOP,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pauseIntent = Intent(this, PassionDriveForegroundService::class.java).apply {
            action = ACTION_TOGGLE_PAUSE
        }
        val pausePendingIntent = PendingIntent.getService(
            this,
            REQ_TOGGLE_PAUSE,
            pauseIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pauseActionLabel = if (uiState.isScreenPaused || uiState.sessionState == SessionState.PAUSED_PRIVACY) {
            "Resume"
        } else {
            "Pause"
        }

        val paymentSafeIntent = Intent(this, PassionDriveForegroundService::class.java).apply {
            action = ACTION_PAYMENT_SAFE_SLEEP
        }
        val paymentSafePendingIntent = PendingIntent.getService(
            this,
            REQ_PAYMENT_SAFE_SLEEP,
            paymentSafeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_passion)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, "STOP", stopPendingIntent)
            .addAction(0, pauseActionLabel, pausePendingIntent)
            .addAction(0, "Pay-Safe", paymentSafePendingIntent)

        if (contentPendingIntent != null) {
            builder.setContentIntent(contentPendingIntent)
        }

        return builder.build()
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val existing = nm.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Persistent status and emergency stop controls for active Passion Drive sessions."
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(channel)
    }

    private fun extractModeOverride(intent: Intent?): AgentMode? {
        val raw = intent?.getStringExtra(EXTRA_MODE_OVERRIDE) ?: return null
        return runCatching { AgentMode.valueOf(raw) }.getOrNull()
    }

    private fun cleanupAndStopSelf() {
        releaseRuntimeResources()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun releaseRuntimeResources() {
        stateObserverJob?.cancel()
        stateObserverJob = null
        hasObservedActiveSession = false
        isProjectionForegroundActive = false

        val capture = ServiceLocator.screenCaptureSource
        if (capture is ScreenCaptureManager) {
            capture.onProjectionStopped = null
        }
        runCatching { capture?.stopCapture() }
        runCatching { ServiceLocator.audioIO?.stopInput() }
        runCatching { ServiceLocator.audioIO?.stopPlayback() }
        runCatching { ServiceLocator.overlayController?.clearAnnotations() }
        runCatching { ServiceLocator.overlayController?.dismissConfirmation() }
        runCatching { ServiceLocator.overlayController?.hideControlBar() }

        _isRunning.value = false
        syncExternalSurfaces()
    }

    private fun syncExternalSurfaces() {
        PassionQuickSettingsTile.requestTileUpdate(applicationContext)
        runCatching { PassionDriveWidgetProvider.updateAllWidgets(applicationContext) }
    }

    override fun onDestroy() {
        Log.i(TAG, "PassionDriveForegroundService destroyed")
        releaseRuntimeResources()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "PassionForegroundSvc"
        private const val CHANNEL_ID = "passion_drive_live_session"
        private const val CHANNEL_NAME = "Passion Drive Live Session"
        private const val NOTIFICATION_ID = 4201

        private const val REQ_OPEN_APP = 100
        private const val REQ_EMERGENCY_STOP = 101
        private const val REQ_TOGGLE_PAUSE = 102
        private const val REQ_PAYMENT_SAFE_SLEEP = 103

        const val ACTION_START_LOCAL = "com.passiondrive.app.action.START_LOCAL"
        const val ACTION_START_PROJECTION = "com.passiondrive.app.action.START_PROJECTION"
        const val ACTION_STOP = "com.passiondrive.app.action.STOP"
        const val ACTION_EMERGENCY_STOP = "com.passiondrive.app.action.EMERGENCY_STOP"
        const val ACTION_PAYMENT_SAFE_SLEEP = "com.passiondrive.app.action.PAYMENT_SAFE_SLEEP"
        const val ACTION_TOGGLE_PAUSE = "com.passiondrive.app.action.TOGGLE_PAUSE"
        const val ACTION_TOGGLE_MUTE = "com.passiondrive.app.action.TOGGLE_MUTE"

        const val EXTRA_RESULT_CODE = "com.passiondrive.app.extra.RESULT_CODE"
        const val EXTRA_PROJECTION_DATA = "com.passiondrive.app.extra.PROJECTION_DATA"
        const val EXTRA_MODE_OVERRIDE = "com.passiondrive.app.extra.MODE_OVERRIDE"

        private val _isRunning = MutableStateFlow(false)
        val isRunningFlow: StateFlow<Boolean> = _isRunning.asStateFlow()

        val isRunning: Boolean
            get() = _isRunning.value

        private val _projectionDeniedEvents = MutableSharedFlow<Unit>(
            replay = 0,
            extraBufferCapacity = 4,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
        val projectionDeniedEvents: SharedFlow<Unit> = _projectionDeniedEvents.asSharedFlow()

        fun notifyProjectionDenied() {
            _projectionDeniedEvents.tryEmit(Unit)
        }

        fun startLocal(context: Context, modeOverride: AgentMode? = null) {
            val intent = Intent(context, PassionDriveForegroundService::class.java).apply {
                action = ACTION_START_LOCAL
                if (modeOverride != null) {
                    putExtra(EXTRA_MODE_OVERRIDE, modeOverride.name)
                }
            }
            startForegroundServiceSafely(context, intent, "ACTION_START_LOCAL")
        }

        /**
         * Starts a local/offline session safely across Android 10–16.
         *
         * On Android 14+ (API 34+), promoting with `FOREGROUND_SERVICE_TYPE_MICROPHONE` requires
         * `RECORD_AUDIO` to be granted. If granted (or on API < 34), runs hosted inside this
         * foreground service; otherwise starts the orchestrator directly so Local Offline mode
         * still works without forcing microphone permission or triggering an FGS exception.
         */
        fun startLocalOrFallback(context: Context, modeOverride: AgentMode = AgentMode.LOCAL_OFFLINE) {
            val appCtx = context.applicationContext
            val canStartMicFgs = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
                PermissionChecker.isMicrophonePermissionGranted(appCtx)
            if (canStartMicFgs) {
                val intent = Intent(appCtx, PassionDriveForegroundService::class.java).apply {
                    action = ACTION_START_LOCAL
                    putExtra(EXTRA_MODE_OVERRIDE, modeOverride.name)
                }
                if (!startForegroundServiceSafely(appCtx, intent, "ACTION_START_LOCAL(fallback)")) {
                    Log.w(TAG, "Foreground service start unavailable for local mode; falling back directly")
                    ServiceLocator.sessionOrchestrator?.startSession(modeOverride)
                }
            } else {
                ServiceLocator.sessionOrchestrator?.startSession(modeOverride)
            }
            PassionQuickSettingsTile.requestTileUpdate(appCtx)
            runCatching { PassionDriveWidgetProvider.updateAllWidgets(appCtx) }
        }

        fun startWithProjection(
            context: Context,
            resultCode: Int,
            data: Intent,
            modeOverride: AgentMode? = null
        ) {
            val intent = Intent(context, PassionDriveForegroundService::class.java).apply {
                action = ACTION_START_PROJECTION
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_PROJECTION_DATA, data)
                if (modeOverride != null) {
                    putExtra(EXTRA_MODE_OVERRIDE, modeOverride.name)
                }
            }
            startForegroundServiceSafely(context, intent, "ACTION_START_PROJECTION")
        }

        private fun startForegroundServiceSafely(
            context: Context,
            intent: Intent,
            label: String
        ): Boolean {
            return runCatching {
                ContextCompat.startForegroundService(context, intent)
                true
            }.onFailure { t ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    t is ForegroundServiceStartNotAllowedException
                ) {
                    Log.e(TAG, "System blocked foreground service start for $label", t)
                } else {
                    Log.e(TAG, "Failed to start foreground service for $label", t)
                }
            }.getOrDefault(false)
        }

        fun stop(context: Context) {
            if (!isRunning) return
            val intent = Intent(context, PassionDriveForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }

        fun emergencyStop(context: Context) {
            if (!isRunning) return
            val intent = Intent(context, PassionDriveForegroundService::class.java).apply {
                action = ACTION_EMERGENCY_STOP
            }
            runCatching { context.startService(intent) }
        }
    }
}
