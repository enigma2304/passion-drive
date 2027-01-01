package com.passiondrive.app

import android.app.Application
import com.passiondrive.app.ai.AgentSessionController
import com.passiondrive.app.core.ServiceLocator
import com.passiondrive.app.core.model.SessionState
import com.passiondrive.app.overlay.AndroidOverlayController
import com.passiondrive.app.platform.AndroidDeviceController
import com.passiondrive.app.platform.AudioEngine
import com.passiondrive.app.platform.PassionAccessibilityService
import com.passiondrive.app.platform.PassionDriveForegroundService
import com.passiondrive.app.platform.PassionQuickSettingsTile
import com.passiondrive.app.platform.ScreenCaptureManager
import com.passiondrive.app.security.SafetyPolicyEngine
import com.passiondrive.app.security.SecureCredentialStore
import com.passiondrive.app.telemetry.PassionCrashHandler
import com.passiondrive.app.telemetry.TelemetryClient
import com.passiondrive.app.ui.PermissionChecker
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
 * dependency order (Core Settings -> Telemetry -> Security -> Platform -> Overlay -> AI Orchestrator),
 * and keeps system launch surfaces (Quick Settings Tile & Home Screen Widget) synchronized
 * with live session state transitions even when [MainActivity] is not in memory.
 */
class PassionDriveApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()

        // 0. Core context & SettingsStore (AppSettingsRepository)
        ServiceLocator.init(this)

        // 0.5. Opt-in zero-PII Telemetry, Remote Policy & Crash Handler
        val telemetryClient = TelemetryClient.create(this, ServiceLocator.settingsStore)
        ServiceLocator.registerTelemetryClient(telemetryClient)
        PassionCrashHandler.install(telemetryClient)
        telemetryClient.flushPendingCrashAsync()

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

        // Startup heartbeat & remote policy fetch (no-op POST if user opted out in Settings)
        val startupPerms = runCatching { PermissionChecker.inspect(this) }.getOrNull()
        telemetryClient.sendHeartbeatAsync(
            mode = ServiceLocator.settingsStore.settingsFlow.value.mode,
            accessibilityEnabled = startupPerms?.accessibilityEnabled ?: false,
            overlayEnabled = startupPerms?.overlayEnabled ?: false
        )

        // 5. Keep Quick Settings Tile, Home Screen Widget, Foreground Service, Payment-Safe
        //    Auto-Sleep, and opt-in zero-PII telemetry synchronized across all state transitions.
        appScope.launch {
            var previousState: SessionState? = null
            var sessionStartedAtMs: Long? = null
            sessionController.uiState
                .map { Triple(it.sessionState, it.mode, it.errorMessage ?: it.statusMessage) }
                .distinctUntilChanged { old, new -> old.first == new.first && old.second == new.second }
                .collect { (state, mode, statusDetail) ->
                    val wasActive = previousState != null && isActiveState(previousState!!)
                    val isActive = isActiveState(state)

                    if (previousState != null && previousState != state) {
                        if ((state == SessionState.IDLE || state == SessionState.ERROR) &&
                            PassionDriveForegroundService.isRunning
                        ) {
                            PassionDriveForegroundService.stop(this@PassionDriveApp)
                        }
                        PassionQuickSettingsTile.requestTileUpdate(this@PassionDriveApp)
                        runCatching { PassionDriveWidgetProvider.updateAllWidgets(this@PassionDriveApp) }

                        val perms = runCatching { PermissionChecker.inspect(this@PassionDriveApp) }.getOrNull()
                        if (!wasActive && isActive) {
                            sessionStartedAtMs = System.currentTimeMillis()
                            telemetryClient.sendHeartbeatAsync(
                                mode = mode,
                                accessibilityEnabled = perms?.accessibilityEnabled ?: false,
                                overlayEnabled = perms?.overlayEnabled ?: false,
                                sessionStarted = true
                            )
                            telemetryClient.sendLogAsync(
                                level = "INFO",
                                category = "SESSION",
                                code = "SESSION_STARTED",
                                message = "Mode: ${mode.name}"
                            )
                        } else if (wasActive && !isActive) {
                            val durationSec = sessionStartedAtMs?.let { started ->
                                ((System.currentTimeMillis() - started) / 1000L).toInt().coerceAtLeast(0)
                            } ?: 0
                            sessionStartedAtMs = null

                            // Payment-Safe Auto-Sleep: automatically disable Accessibility Service
                            // when a session finishes so UPI & banking apps are not blocked.
                            if (ServiceLocator.settingsStore.settingsFlow.value.autoDisableAccessibilityOnStop &&
                                PassionAccessibilityService.isServiceConnected()
                            ) {
                                PassionAccessibilityService.requestDisableService()
                            }

                            val postStopPerms = runCatching { PermissionChecker.inspect(this@PassionDriveApp) }.getOrNull()
                            telemetryClient.sendHeartbeatAsync(
                                mode = mode,
                                accessibilityEnabled = postStopPerms?.accessibilityEnabled ?: false,
                                overlayEnabled = postStopPerms?.overlayEnabled ?: false,
                                sessionDurationSec = durationSec
                            )
                            if (state == SessionState.ERROR) {
                                telemetryClient.sendLogAsync(
                                    level = "ERROR",
                                    category = "SESSION",
                                    code = "SESSION_ERROR",
                                    message = statusDetail
                                )
                            }
                        } else if (!wasActive && state == SessionState.ERROR) {
                            telemetryClient.sendLogAsync(
                                level = "ERROR",
                                category = "SESSION",
                                code = "SESSION_START_ERROR",
                                message = statusDetail
                            )
                        }
                    }
                    previousState = state
                }
        }

        // 6. Enforce remote kill switch immediately if toggled on by Super Admin while live.
        appScope.launch {
            telemetryClient.remoteConfigFlow.collect { cfg ->
                if (cfg.remoteKillSwitch && isActiveState(sessionController.uiState.value.sessionState)) {
                    sessionController.emergencyStop()
                    telemetryClient.sendLogAsync(
                        level = "WARN",
                        category = "POLICY",
                        code = "REMOTE_KILL_SWITCH_ENFORCED",
                        message = cfg.killSwitchReason.ifBlank { "Remote kill switch activated" }
                    )
                }
            }
        }
    }

    private fun isActiveState(state: SessionState): Boolean =
        state != SessionState.IDLE && state != SessionState.ERROR
}
