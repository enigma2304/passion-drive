package com.passiondrive.app.core.model

import kotlinx.serialization.Serializable

/**
 * Lifecycle state of a Passion Drive live agent session.
 */
@Serializable
enum class SessionState {
    IDLE,
    CONNECTING,
    LIVE,
    LISTENING,
    THINKING,
    ACTING,
    AWAITING_CONFIRMATION,
    PAUSED_PRIVACY,
    ERROR
}

/**
 * Execution mode for Passion Drive.
 */
@Serializable
enum class AgentMode {
    GEMINI_LIVE,
    LOCAL_OFFLINE
}

/**
 * Attribution for a single transcript entry in the live session feed.
 */
@Serializable
enum class Speaker {
    USER,
    GEMINI,
    SYSTEM,
    ACTION
}

/**
 * A single conversational or action transcript item displayed in the UI.
 */
@Serializable
data class TranscriptEntry(
    val id: String,
    val timestampMs: Long,
    val speaker: Speaker,
    val text: String
)

/**
 * Safety evaluation outcome produced by [com.passiondrive.app.core.contract.SafetyPolicy].
 */
@Serializable
enum class SafetyDecisionType {
    ALLOW,
    REQUIRE_CONFIRMATION,
    BLOCK
}

/**
 * Immutable audit record for every tool invocation attempted during a session.
 */
@Serializable
data class AuditLogEntry(
    val id: String,
    val timestampMs: Long,
    val toolName: String,
    val summary: String,
    val targetPackage: String?,
    val decision: SafetyDecisionType,
    val succeeded: Boolean,
    val detail: String = ""
)

/**
 * Screen rectangle in normalized `[0..1000]` coordinates independent of display density or aspect ratio.
 */
@Serializable
data class NormalizedRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val centerX: Int
        get() = (left + right) / 2

    val centerY: Int
        get() = (top + bottom) / 2

    val width: Int
        get() = (right - left).coerceAtLeast(0)

    val height: Int
        get() = (bottom - top).coerceAtLeast(0)
}

/**
 * Sanitized representation of an interactive or informational AccessibilityNodeInfo element.
 */
@Serializable
data class UiNodeInfo(
    val text: String?,
    val contentDesc: String?,
    val viewId: String?,
    val className: String?,
    val packageName: String?,
    val isClickable: Boolean,
    val isEditable: Boolean,
    val isScrollable: Boolean,
    val isPassword: Boolean,
    val boundsNorm: NormalizedRect
)

/**
 * Visual overlay annotation primitive drawn on top of the screen during guidance or action execution.
 */
@Serializable
enum class AnnotationShape {
    CIRCLE,
    BOX,
    ARROW,
    RIPPLE,
    LABEL
}

/**
 * Transient on-screen visual annotation specified in normalized `[0..1000]` coordinates.
 */
@Serializable
data class ScreenAnnotation(
    val id: String,
    val shape: AnnotationShape,
    val x: Int,
    val y: Int,
    val width: Int = 120,
    val height: Int = 120,
    val endX: Int? = null,
    val endY: Int? = null,
    val label: String? = null,
    val colorHex: String = "#FF4D6D",
    val durationMs: Long = 3500L,
    val createdAtMs: Long = System.currentTimeMillis()
)

/**
 * Decision returned by [com.passiondrive.app.core.contract.SafetyPolicy.evaluateToolCall].
 */
@Serializable
data class SafetyVerdict(
    val decision: SafetyDecisionType,
    val reason: String,
    val riskLevel: String = "LOW"
)

/**
 * User confirmation prompt payload for high-risk actions requiring explicit approval.
 */
@Serializable
data class PendingConfirmation(
    val callId: String,
    val toolName: String,
    val humanSummary: String,
    val targetPackage: String?,
    val reason: String
)

/**
 * Result returned by device automation and agent tool executions.
 */
@Serializable
data class ToolExecutionResult(
    val success: Boolean,
    val message: String,
    val data: Map<String, String> = emptyMap()
)

/**
 * Snapshot of all Android runtime and special permissions needed for full Passion Drive functionality.
 */
@Serializable
data class PermissionStatus(
    val accessibilityEnabled: Boolean,
    val overlayEnabled: Boolean,
    val microphoneGranted: Boolean,
    val notificationsGranted: Boolean,
    val screenCaptureReady: Boolean
) {
    val allRequiredReady: Boolean
        get() = accessibilityEnabled && overlayEnabled && microphoneGranted && notificationsGranted
}

/**
 * User-configurable runtime settings persisted by [com.passiondrive.app.core.contract.SettingsStore].
 */
@Serializable
data class AppSettings(
    val modelName: String = "gemini-live-1",
    val voiceName: String = "Puck",
    val screenFps: Float = 1.0f,
    val mode: AgentMode = AgentMode.GEMINI_LIVE,
    val safetyGuardrailsEnabled: Boolean = true,
    val confirmHighRiskActions: Boolean = true,
    val autoPauseSensitiveApps: Boolean = true,
    val showFloatingCaptions: Boolean = true,
    val overlayAccentHex: String = "#FF4D6D",
    val protectedPackages: Set<String> = emptySet(),
    val telemetryEnabled: Boolean = true,
    val autoDisableAccessibilityOnStop: Boolean = true
)

/**
 * Immutable UI state emitted by [com.passiondrive.app.core.contract.SessionOrchestrator]
 * and rendered by both the main Compose UI and the floating overlay HUD.
 */
@Serializable
data class SessionUiState(
    val sessionState: SessionState = SessionState.IDLE,
    val mode: AgentMode = AgentMode.GEMINI_LIVE,
    val isMicMuted: Boolean = false,
    val isScreenPaused: Boolean = false,
    val micLevel: Float = 0f,
    val activePackage: String? = null,
    val privacyPauseReason: String? = null,
    val latestCaption: String = "",
    val statusMessage: String = "Ready",
    val pendingConfirmation: PendingConfirmation? = null,
    val transcripts: List<TranscriptEntry> = emptyList(),
    val auditLogs: List<AuditLogEntry> = emptyList(),
    val errorMessage: String? = null
)
