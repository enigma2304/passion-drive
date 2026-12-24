package com.passiondrive.app

import android.app.Application
import com.passiondrive.app.ai.AgentSessionController
import com.passiondrive.app.core.ServiceLocator
import com.passiondrive.app.core.model.SessionState
import com.passiondrive.app.overlay.AndroidOverlayController
import com.passiondrive.app.platform.AndroidDeviceController
import com.passiondrive.app.platform.AudioEngine
import com.passiondrive.app.platform.PassionDriveForegroundService
import com.passiondrive.app.platform.PassionQuickSettingsTile
import com.passiondrive.app.platform.ScreenCaptureManager
import com.passiondrive.app.security.SafetyPolicyEngine
import com.passiondrive.app.security.SecureCredentialStore
import com.passiondrive.app.widget.PassionDriveWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Application entry point for Passion Drive.
 *
 * Initializes [ServiceLocator] and wires all concrete module implementations in strict
 * dependency order (Core Settings -> Security -> Platform -> Overlay -> AI Orchestrator),
 * and keeps system launch surfaces (Quick Settings Tile & Home Screen Widget) synchronized
 * with live session state transitions even when [MainActivity] is not in memory.
 */
class PassionDriveApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()

        // 0. Core context & SettingsStore (AppSettingsRepository)
        ServiceLocator.init(this)

        // 1. Security & Privacy modules
        val credentialStore = SecureCredentialStore(this)
        val safetyPolicy = SafetyPolicyEngine()
        ServiceLocator.registerCredentialStore(credentialStore)
        ServiceLocator.registerSafetyPolicy(safetyPolicy)

        // 2. Android Platform modules
        val deviceController = AndroidDeviceController(this)
        val screenCaptureSource = ScreenCaptureManager(this)
        val audioIO = AudioEngine(this)
        ServiceLocator.registerDeviceController(deviceController)
        ServiceLocator.registerScreenCaptureSource(screenCaptureSource)
        ServiceLocator.registerAudioIO(audioIO)

        // 3. WindowManager Overlay HUD & Skydive Annotation Canvas
        val overlayController = AndroidOverlayController(this)
        ServiceLocator.registerOverlayController(overlayController)

        // 4. AI Session Orchestrator (implements SessionOrchestrator + OverlayCallbacks)
        val sessionController = AgentSessionController(
            deviceController = deviceController,
            screenCapture = screenCaptureSource,
            audioIO = audioIO,
            overlayController = overlayController,
            safetyPolicy = safetyPolicy,
            credentialStore = credentialStore,
            settingsStore = ServiceLocator.settingsStore
        )
        overlayController.setCallbacks(sessionController)
        ServiceLocator.registerSessionOrchestrator(sessionController)

        // 5. Keep Quick Settings Tile, Home Screen Widget, and Foreground Service synchronized
        //    across all session transitions (including Local Offline mode & emergency stops).
        appScope.launch {
            var previousState: SessionState? = null
            sessionController.uiState
                .map { it.sessionState }
                .distinctUntilChanged()
                .collect { state ->
                    if (previousState != null && previousState != state) {
                        if ((state == SessionState.IDLE || state == SessionState.ERROR) &&
                            PassionDriveForegroundService.isRunning
                        ) {
                            PassionDriveForegroundService.stop(this@PassionDriveApp)
                        }
                        PassionQuickSettingsTile.requestTileUpdate(this@PassionDriveApp)
                        runCatching { PassionDriveWidgetProvider.updateAllWidgets(this@PassionDriveApp) }
                    }
                    previousState = state
                }
        }
    }
}
