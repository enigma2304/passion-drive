package com.passiondrive.app.core.settings

import android.content.Context
import android.content.SharedPreferences
import com.passiondrive.app.core.contract.SettingsStore
import com.passiondrive.app.core.model.AgentMode
import com.passiondrive.app.core.model.AppSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * SharedPreferences-backed [SettingsStore] providing reactive [AppSettings] updates.
 * Note: Never stores secrets (API keys belong strictly in [com.passiondrive.app.core.contract.CredentialStore]).
 */
class AppSettingsRepository(context: Context) : SettingsStore {

    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    private val lock = Any()
    private val _settingsFlow = MutableStateFlow(readFromPrefs())
    override val settingsFlow: StateFlow<AppSettings> = _settingsFlow.asStateFlow()

    override fun updateSettings(transform: (AppSettings) -> AppSettings) {
        synchronized(lock) {
            val updated = sanitize(transform(_settingsFlow.value))
            writeToPrefs(updated)
            _settingsFlow.value = updated
        }
    }

    private fun readFromPrefs(): AppSettings {
        val defaults = AppSettings()
        val modeName = prefs.getString(KEY_MODE, defaults.mode.name)
        val parsedMode = runCatching {
            if (modeName != null) AgentMode.valueOf(modeName) else defaults.mode
        }.getOrDefault(defaults.mode)

        val protectedSet = prefs.getStringSet(KEY_PROTECTED_PACKAGES, emptySet())
            ?.filter { it.isNotBlank() }
            ?.toSet()
            ?: emptySet()

        return sanitize(
            AppSettings(
                modelName = prefs.getString(KEY_MODEL_NAME, defaults.modelName)
                    ?.takeIf { it.isNotBlank() } ?: defaults.modelName,
                voiceName = prefs.getString(KEY_VOICE_NAME, defaults.voiceName)
                    ?.takeIf { it.isNotBlank() } ?: defaults.voiceName,
                screenFps = prefs.getFloat(KEY_SCREEN_FPS, defaults.screenFps),
                mode = parsedMode,
                safetyGuardrailsEnabled = prefs.getBoolean(
                    KEY_SAFETY_GUARDRAILS,
                    defaults.safetyGuardrailsEnabled
                ),
                confirmHighRiskActions = prefs.getBoolean(
                    KEY_CONFIRM_HIGH_RISK,
                    defaults.confirmHighRiskActions
                ),
                autoPauseSensitiveApps = prefs.getBoolean(
                    KEY_AUTO_PAUSE_SENSITIVE,
                    defaults.autoPauseSensitiveApps
                ),
                showFloatingCaptions = prefs.getBoolean(
                    KEY_SHOW_FLOATING_CAPTIONS,
                    defaults.showFloatingCaptions
                ),
                overlayAccentHex = prefs.getString(KEY_OVERLAY_ACCENT, defaults.overlayAccentHex)
                    ?.takeIf { it.isNotBlank() } ?: defaults.overlayAccentHex,
                protectedPackages = protectedSet,
                telemetryEnabled = prefs.getBoolean(
                    KEY_TELEMETRY_ENABLED,
                    defaults.telemetryEnabled
                ),
                autoDisableAccessibilityOnStop = prefs.getBoolean(
                    KEY_AUTO_DISABLE_A11Y_ON_STOP,
                    defaults.autoDisableAccessibilityOnStop
                )
            )
        )
    }

    private fun writeToPrefs(settings: AppSettings) {
        prefs.edit()
            .putString(KEY_MODEL_NAME, settings.modelName)
            .putString(KEY_VOICE_NAME, settings.voiceName)
            .putFloat(KEY_SCREEN_FPS, settings.screenFps)
            .putString(KEY_MODE, settings.mode.name)
            .putBoolean(KEY_SAFETY_GUARDRAILS, settings.safetyGuardrailsEnabled)
            .putBoolean(KEY_CONFIRM_HIGH_RISK, settings.confirmHighRiskActions)
            .putBoolean(KEY_AUTO_PAUSE_SENSITIVE, settings.autoPauseSensitiveApps)
            .putBoolean(KEY_SHOW_FLOATING_CAPTIONS, settings.showFloatingCaptions)
            .putString(KEY_OVERLAY_ACCENT, settings.overlayAccentHex)
            .putStringSet(KEY_PROTECTED_PACKAGES, settings.protectedPackages.toSet())
            .putBoolean(KEY_TELEMETRY_ENABLED, settings.telemetryEnabled)
            .putBoolean(KEY_AUTO_DISABLE_A11Y_ON_STOP, settings.autoDisableAccessibilityOnStop)
            .apply()
    }

    private fun sanitize(settings: AppSettings): AppSettings = settings.copy(
        modelName = settings.modelName.trim().ifEmpty { AppSettings().modelName },
        voiceName = settings.voiceName.trim().ifEmpty { AppSettings().voiceName },
        screenFps = settings.screenFps.coerceIn(MIN_SCREEN_FPS, MAX_SCREEN_FPS),
        overlayAccentHex = settings.overlayAccentHex.trim().ifEmpty { AppSettings().overlayAccentHex },
        protectedPackages = settings.protectedPackages
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    )

    companion object {
        private const val PREFS_NAME = "passion_drive_settings"
        private const val KEY_MODEL_NAME = "model_name"
        private const val KEY_VOICE_NAME = "voice_name"
        private const val KEY_SCREEN_FPS = "screen_fps"
        private const val KEY_MODE = "agent_mode"
        private const val KEY_SAFETY_GUARDRAILS = "safety_guardrails_enabled"
        private const val KEY_CONFIRM_HIGH_RISK = "confirm_high_risk_actions"
        private const val KEY_AUTO_PAUSE_SENSITIVE = "auto_pause_sensitive_apps"
        private const val KEY_SHOW_FLOATING_CAPTIONS = "show_floating_captions"
        private const val KEY_OVERLAY_ACCENT = "overlay_accent_hex"
        private const val KEY_PROTECTED_PACKAGES = "protected_packages"
        private const val KEY_TELEMETRY_ENABLED = "telemetry_enabled"
        private const val KEY_AUTO_DISABLE_A11Y_ON_STOP = "auto_disable_accessibility_on_stop"

        const val MIN_SCREEN_FPS = 0.25f
        const val MAX_SCREEN_FPS = 5.0f
    }
}
