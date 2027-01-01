package com.passiondrive.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.passiondrive.app.core.ServiceLocator
import com.passiondrive.app.core.model.AgentMode
import com.passiondrive.app.core.model.AppSettings
import com.passiondrive.app.core.model.PermissionStatus
import com.passiondrive.app.core.model.SessionState
import com.passiondrive.app.core.model.SessionUiState
import com.passiondrive.app.platform.PassionDriveForegroundService
import com.passiondrive.app.platform.PassionQuickSettingsTile
import com.passiondrive.app.security.LogRedactor
import com.passiondrive.app.telemetry.RemoteRuntimeConfig
import com.passiondrive.app.widget.PassionDriveWidgetProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Primary ViewModel powering the Passion Drive Compose interface.
 *
 * Bridges [ServiceLocator.sessionOrchestrator], [ServiceLocator.settingsStore],
 * [ServiceLocator.credentialStore], [ServiceLocator.telemetryClient], and Android
 * permission readiness into reactive StateFlows.
 */
class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val _sessionState = MutableStateFlow(SessionUiState())
    val sessionState: StateFlow<SessionUiState> = _sessionState.asStateFlow()

    val settings: StateFlow<AppSettings> = ServiceLocator.settingsStore.settingsFlow

    private val fallbackRemoteConfig = MutableStateFlow(RemoteRuntimeConfig())
    val remoteConfig: StateFlow<RemoteRuntimeConfig>
        get() = ServiceLocator.telemetryClient?.remoteConfigFlow ?: fallbackRemoteConfig

    val anonymousInstallIdPrefix: String
        get() = ServiceLocator.telemetryClient?.installId?.take(8).orEmpty()

    private val _permissions = MutableStateFlow(PermissionChecker.inspect(application))
    val permissions: StateFlow<PermissionStatus> = _permissions.asStateFlow()

    private val _hasApiKey = MutableStateFlow(false)
    val hasApiKey: StateFlow<Boolean> = _hasApiKey.asStateFlow()

    private val _maskedApiKey = MutableStateFlow("")
    val maskedApiKey: StateFlow<String> = _maskedApiKey.asStateFlow()

    private val _apiKeyFeedback = MutableStateFlow<String?>(null)
    val apiKeyFeedback: StateFlow<String?> = _apiKeyFeedback.asStateFlow()

    init {
        refreshApiKeyState()
        refreshPermissions()
        refreshRemoteConfig()

        val orchestrator = ServiceLocator.sessionOrchestrator
        if (orchestrator != null) {
            viewModelScope.launch {
                var lastState: SessionState? = null
                orchestrator.uiState.collect { uiState ->
                    _sessionState.value = uiState
                    if (lastState != uiState.sessionState) {
                        lastState = uiState.sessionState
                        refreshPermissions()
                        PassionQuickSettingsTile.requestTileUpdate(getApplication())
                        runCatching {
                            PassionDriveWidgetProvider.updateAllWidgets(getApplication())
                        }
                    }
                }
            }
        }
    }

    fun refreshPermissions() {
        _permissions.value = PermissionChecker.inspect(getApplication())
    }

    fun refreshApiKeyState() {
        val store = ServiceLocator.credentialStore
        val raw = store?.getApiKey()?.trim().orEmpty()
        _hasApiKey.value = raw.isNotEmpty()
        _maskedApiKey.value = maskKey(raw)
    }

    fun startSession(modeOverride: AgentMode? = null) {
        ServiceLocator.sessionOrchestrator?.startSession(modeOverride)
        refreshPermissions()
    }

    fun stopSession(reason: String = "Stopped by user") {
        ServiceLocator.sessionOrchestrator?.stopSession(reason)
        PassionDriveForegroundService.stop(getApplication())
        PassionQuickSettingsTile.requestTileUpdate(getApplication())
        runCatching { PassionDriveWidgetProvider.updateAllWidgets(getApplication()) }
        refreshPermissions()
    }

    fun emergencyStop() {
        ServiceLocator.sessionOrchestrator?.emergencyStop()
        PassionDriveForegroundService.emergencyStop(getApplication())
        PassionQuickSettingsTile.requestTileUpdate(getApplication())
        runCatching { PassionDriveWidgetProvider.updateAllWidgets(getApplication()) }
        refreshPermissions()
    }

    fun toggleMute() {
        ServiceLocator.sessionOrchestrator?.toggleMute()
    }

    fun toggleScreenPause() {
        ServiceLocator.sessionOrchestrator?.toggleScreenPause()
    }

    fun sendTextCommand(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        ServiceLocator.sessionOrchestrator?.sendTextCommand(trimmed)
    }

    fun respondToConfirmation(callId: String, approved: Boolean) {
        ServiceLocator.sessionOrchestrator?.respondToConfirmation(callId, approved)
    }

    fun clearLogs() {
        ServiceLocator.sessionOrchestrator?.clearLogs()
    }

    fun setMode(mode: AgentMode) {
        ServiceLocator.settingsStore.updateSettings { it.copy(mode = mode) }
    }

    fun setModelName(modelName: String) {
        val clean = modelName.trim()
        if (clean.isEmpty()) return
        ServiceLocator.settingsStore.updateSettings { it.copy(modelName = clean) }
    }

    fun setVoiceName(voiceName: String) {
        ServiceLocator.settingsStore.updateSettings { it.copy(voiceName = voiceName) }
    }

    fun setScreenFps(fps: Float) {
        val clamped = fps.coerceIn(0.5f, 1.0f)
        val rounded = (clamped * 10f).toInt() / 10f
        ServiceLocator.settingsStore.updateSettings { it.copy(screenFps = rounded) }
    }

    fun setSafetyGuardrailsEnabled(enabled: Boolean) {
        ServiceLocator.settingsStore.updateSettings { it.copy(safetyGuardrailsEnabled = enabled) }
    }

    fun setConfirmHighRiskActions(enabled: Boolean) {
        ServiceLocator.settingsStore.updateSettings { it.copy(confirmHighRiskActions = enabled) }
    }

    fun setAutoPauseSensitiveApps(enabled: Boolean) {
        ServiceLocator.settingsStore.updateSettings { it.copy(autoPauseSensitiveApps = enabled) }
    }

    fun refreshRemoteConfig() {
        ServiceLocator.telemetryClient?.refreshRemoteConfigAsync()
    }

    fun setTelemetryEnabled(enabled: Boolean) {
        ServiceLocator.settingsStore.updateSettings { it.copy(telemetryEnabled = enabled) }
        if (enabled) {
            val perms = PermissionChecker.inspect(getApplication())
            ServiceLocator.telemetryClient?.sendHeartbeatAsync(
                mode = settings.value.mode,
                accessibilityEnabled = perms.accessibilityEnabled,
                overlayEnabled = perms.overlayEnabled
            )
        }
    }

    fun setAutoDisableAccessibilityOnStop(enabled: Boolean) {
        ServiceLocator.settingsStore.updateSettings {
            it.copy(autoDisableAccessibilityOnStop = enabled)
        }
    }

    fun sleepAccessibilityForPayments(): Boolean {
        val orchestrator = ServiceLocator.sessionOrchestrator
        val currentState = orchestrator?.uiState?.value?.sessionState
        if (currentState != null && currentState != SessionState.IDLE && currentState != SessionState.ERROR) {
            orchestrator.stopSession("Payment-Safe Mode enabled")
            PassionDriveForegroundService.stop(getApplication())
        }
        val disabled = com.passiondrive.app.platform.PassionAccessibilityService.requestDisableService()
        refreshPermissions()
        PassionQuickSettingsTile.requestTileUpdate(getApplication())
        runCatching { PassionDriveWidgetProvider.updateAllWidgets(getApplication()) }
        return disabled
    }

    fun setShowFloatingCaptions(enabled: Boolean) {
        ServiceLocator.settingsStore.updateSettings { it.copy(showFloatingCaptions = enabled) }
    }

    fun setOverlayAccentHex(hex: String) {
        ServiceLocator.settingsStore.updateSettings { it.copy(overlayAccentHex = hex) }
    }

    fun addProtectedPackage(packageName: String) {
        val clean = packageName.trim().lowercase()
        if (clean.isEmpty() || !clean.contains('.')) return
        ServiceLocator.settingsStore.updateSettings { current ->
            current.copy(protectedPackages = current.protectedPackages + clean)
        }
    }

    fun removeProtectedPackage(packageName: String) {
        ServiceLocator.settingsStore.updateSettings { current ->
            current.copy(protectedPackages = current.protectedPackages - packageName)
        }
    }

    fun saveApiKey(rawKey: String) {
        val trimmed = rawKey.trim()
        val store = ServiceLocator.credentialStore
        if (store == null) {
            _apiKeyFeedback.value = "Secure credential store is not initialized yet."
            return
        }
        if (trimmed.length < 16) {
            _apiKeyFeedback.value = "Please enter a valid Gemini API key."
            return
        }
        store.saveApiKey(trimmed)
        refreshApiKeyState()
        _apiKeyFeedback.value = "API key encrypted & saved in Android Keystore."
    }

    fun clearApiKey() {
        ServiceLocator.credentialStore?.clearApiKey()
        refreshApiKeyState()
        _apiKeyFeedback.value = "API key cleared from device."
    }

    fun testApiKey(candidate: String?) {
        val keyToCheck = candidate?.trim()?.takeIf { it.isNotEmpty() }
            ?: ServiceLocator.credentialStore?.getApiKey()?.trim().orEmpty()
        _apiKeyFeedback.value = when {
            keyToCheck.isEmpty() -> "No API key configured. Paste a key from Google AI Studio."
            keyToCheck.startsWith("AIza") && keyToCheck.length >= 30 ->
                "Key format verified (AIza…${keyToCheck.takeLast(4)}). Ready for Gemini Live."
            keyToCheck.length >= 20 ->
                "Custom key stored (${keyToCheck.length} chars). Ready to connect."
            else -> "Key looks unusually short — double-check your Gemini API key."
        }
    }

    fun clearApiKeyFeedback() {
        _apiKeyFeedback.value = null
    }

    private fun maskKey(raw: String): String = LogRedactor.maskApiKey(raw)
}
