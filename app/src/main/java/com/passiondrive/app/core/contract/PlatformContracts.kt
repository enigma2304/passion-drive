package com.passiondrive.app.core.contract

import android.content.Intent
import com.passiondrive.app.core.model.AgentMode
import com.passiondrive.app.core.model.AppSettings
import com.passiondrive.app.core.model.PendingConfirmation
import com.passiondrive.app.core.model.SafetyVerdict
import com.passiondrive.app.core.model.ScreenAnnotation
import com.passiondrive.app.core.model.SessionUiState
import com.passiondrive.app.core.model.ToolExecutionResult
import com.passiondrive.app.core.model.UiNodeInfo
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Abstraction over Android AccessibilityService device inspection and gesture injection.
 * All coordinates are specified in normalized `[0..1000]` screen space.
 */
interface DeviceController {
    suspend fun tap(xNorm: Int, yNorm: Int): ToolExecutionResult
    suspend fun doubleTap(xNorm: Int, yNorm: Int): ToolExecutionResult
    suspend fun longPress(xNorm: Int, yNorm: Int, durationMs: Long = 600L): ToolExecutionResult
    suspend fun swipe(
        startXNorm: Int,
        startYNorm: Int,
        endXNorm: Int,
        endYNorm: Int,
        durationMs: Long = 350L
    ): ToolExecutionResult

    suspend fun scroll(direction: String, amount: Float = 0.6f): ToolExecutionResult
    suspend fun typeText(
        text: String,
        replaceExisting: Boolean = false,
        pressEnter: Boolean = false
    ): ToolExecutionResult

    suspend fun pressSystemKey(key: String): ToolExecutionResult
    suspend fun openApp(appNameOrPackage: String): ToolExecutionResult
    suspend fun getScreenElements(maxNodes: Int = 80): List<UiNodeInfo>
    fun getActivePackage(): String?
    fun isAccessibilityConnected(): Boolean
    fun observeActivePackage(): StateFlow<String?>
    fun observeEmergencyStop(): SharedFlow<Unit>
}

/**
 * Abstraction over MediaProjection virtual-display screen capture producing JPEG-encoded frames.
 */
interface ScreenCaptureSource {
    /** Hot stream of JPEG-encoded screen frames throttled to the configured FPS. */
    val framesFlow: SharedFlow<ByteArray>

    fun startCapture(resultCode: Int, data: Intent, fps: Float = 1.0f)
    fun stopCapture()
    fun setPaused(paused: Boolean)
    fun isCapturing(): Boolean
}

/**
 * Full-duplex audio pipeline: 16 kHz mono PCM16 microphone input and 24 kHz mono PCM16 playback.
 */
interface AudioIO {
    /** Hot stream of 16 kHz mono PCM16 microphone audio chunks. */
    val inputAudioFlow: SharedFlow<ByteArray>

    /** Normalized RMS microphone input level in `[0.0f..1.0f]` for waveform rendering. */
    val micLevelFlow: StateFlow<Float>

    fun startInput()
    fun stopInput()
    fun setMuted(muted: Boolean)
    fun playPcm24k(pcmBytes: ByteArray)
    fun flushPlayback()
    fun stopPlayback()
}

/**
 * User interactions originating from the floating overlay HUD.
 */
interface OverlayCallbacks {
    fun onStopClicked()
    fun onToggleMute()
    fun onToggleScreenPause()
    fun onSendTextCommand(text: String)
    fun onConfirmAction(callId: String)
    fun onDenyAction(callId: String)
}

/**
 * System-wide floating HUD and annotation canvas rendered via WindowManager overlay.
 */
interface OverlayController {
    fun showControlBar()
    fun hideControlBar()
    fun updateState(state: SessionUiState)
    fun showAnnotation(annotation: ScreenAnnotation)
    fun clearAnnotations()
    fun showConfirmation(confirmation: PendingConfirmation)
    fun dismissConfirmation()
    fun setCallbacks(callbacks: OverlayCallbacks?)
}

/**
 * Security & privacy guardrail evaluator enforcing sensitive-app pausing,
 * high-risk confirmation gates, UI redaction, and action rate-limiting.
 */
interface SafetyPolicy {
    fun isSensitivePackage(
        packageName: String?,
        protectedPackages: Set<String> = emptySet()
    ): Boolean

    fun evaluateToolCall(
        toolName: String,
        args: Map<String, String>,
        activePackage: String?,
        settings: AppSettings
    ): SafetyVerdict

    fun evaluateToolCall(
        toolName: String,
        args: Map<String, String>,
        activePackage: String?,
        screenNodes: List<UiNodeInfo>,
        settings: AppSettings
    ): SafetyVerdict = evaluateToolCall(
        toolName = toolName,
        args = args,
        activePackage = activePackage,
        settings = settings
    )

    fun sanitizeUiText(node: UiNodeInfo): String?
    fun resetRateLimiter()
    fun recordAction(toolName: String)
}

/**
 * Hardware-backed encrypted credential store for Gemini API keys.
 */
interface CredentialStore {
    fun getApiKey(): String?
    fun saveApiKey(apiKey: String)
    fun clearApiKey()
    fun hasApiKey(): Boolean
}

/**
 * Reactive store for persisted [AppSettings].
 */
interface SettingsStore {
    val settingsFlow: StateFlow<AppSettings>
    fun updateSettings(transform: (AppSettings) -> AppSettings)
}

/**
 * High-level coordinator bridging AudioIO, ScreenCaptureSource, Gemini Live / Offline engine,
 * SafetyPolicy, DeviceController, and OverlayController.
 */
interface SessionOrchestrator {
    val uiState: StateFlow<SessionUiState>
    fun startSession(modeOverride: AgentMode? = null)
    fun stopSession(reason: String = "Stopped by user")
    fun emergencyStop()
    fun toggleMute()
    fun toggleScreenPause()
    fun sendTextCommand(text: String)
    fun respondToConfirmation(callId: String, approved: Boolean)
    fun clearLogs()
}
