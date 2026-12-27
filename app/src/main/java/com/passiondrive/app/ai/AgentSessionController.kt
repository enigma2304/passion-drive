package com.passiondrive.app.ai

import android.util.Log
import com.passiondrive.app.BuildConfig
import com.passiondrive.app.core.ServiceLocator
import com.passiondrive.app.core.contract.AudioIO
import com.passiondrive.app.core.contract.CredentialStore
import com.passiondrive.app.core.contract.DeviceController
import com.passiondrive.app.core.contract.OverlayCallbacks
import com.passiondrive.app.core.contract.OverlayController
import com.passiondrive.app.core.contract.SafetyPolicy
import com.passiondrive.app.core.contract.ScreenCaptureSource
import com.passiondrive.app.core.contract.SessionOrchestrator
import com.passiondrive.app.core.contract.SettingsStore
import com.passiondrive.app.core.model.AgentMode
import com.passiondrive.app.core.model.AnnotationShape
import com.passiondrive.app.core.model.AuditLogEntry
import com.passiondrive.app.core.model.PendingConfirmation
import com.passiondrive.app.core.model.SafetyDecisionType
import com.passiondrive.app.core.model.ScreenAnnotation
import com.passiondrive.app.core.model.SessionState
import com.passiondrive.app.core.model.SessionUiState
import com.passiondrive.app.core.model.Speaker
import com.passiondrive.app.core.model.ToolExecutionResult
import com.passiondrive.app.core.model.TranscriptEntry
import com.passiondrive.app.core.util.CoordinateMapper
import com.passiondrive.app.platform.AndroidDeviceController
import com.passiondrive.app.platform.ScreenCaptureManager
import com.passiondrive.app.security.SafetyPolicyEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * Central real-time AI session orchestrator for Passion Drive.
 *
 * Bridges [AudioIO], [ScreenCaptureSource], [GeminiLiveClient] / [LocalCommandParser],
 * [SafetyPolicy], [DeviceController], and [OverlayController] with full barge-in support,
 * high-risk confirmation gates, sensitive-app privacy auto-pause, audit logging, and instant
 * emergency stop.
 */
class AgentSessionController(
    private val deviceController: DeviceController,
    private val screenCapture: ScreenCaptureSource,
    private val audioIO: AudioIO,
    private val overlayController: OverlayController,
    private val safetyPolicy: SafetyPolicy,
    private val credentialStore: CredentialStore,
    private val settingsStore: SettingsStore,
    private val liveClient: GeminiLiveClient = GeminiLiveClient(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default
) : SessionOrchestrator, OverlayCallbacks {

    private val stateLock = Any()

    private val _uiState = MutableStateFlow(
        SessionUiState(
            sessionState = SessionState.IDLE,
            mode = settingsStore.settingsFlow.value.mode
        )
    )
    override val uiState: StateFlow<SessionUiState> = _uiState.asStateFlow()

    @Volatile
    private var sessionJob: Job? = null

    @Volatile
    private var sessionScope: CoroutineScope? = null

    @Volatile
    private var mediaStreamingJob: Job? = null

    @Volatile
    private var activeMode: AgentMode = settingsStore.settingsFlow.value.mode

    @Volatile
    private var isSessionActive: Boolean = false

    @Volatile
    private var isPrivacyPaused: Boolean = false

    @Volatile
    private var userManuallyPausedScreen: Boolean = false

    @Volatile
    private var activeUserTranscriptId: String? = null

    @Volatile
    private var activeGeminiTranscriptId: String? = null

    private val pendingConfirmations = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val activeToolJobs = ConcurrentHashMap<String, Job>()
    private val cancelledCallIds = ConcurrentHashMap.newKeySet<String>()

    init {
        runCatching { overlayController.setCallbacks(this) }
    }

    override fun startSession(modeOverride: AgentMode?) {
        val settings = settingsStore.settingsFlow.value
        val mode = modeOverride ?: settings.mode

        val remoteCfg = ServiceLocator.telemetryClient?.remoteConfigFlow?.value
        if (remoteCfg?.remoteKillSwitch == true) {
            val reason = remoteCfg.killSwitchReason.ifBlank {
                "Sessions are temporarily paused by the Passion Drive administrator."
            }
            updateState {
                it.copy(
                    sessionState = SessionState.ERROR,
                    mode = mode,
                    statusMessage = "Paused by administrator",
                    errorMessage = reason
                )
            }
            appendTranscript(Speaker.SYSTEM, reason)
            ServiceLocator.telemetryClient?.sendLogAsync(
                level = "WARN",
                category = "POLICY",
                code = "START_BLOCKED_KILL_SWITCH",
                message = reason
            )
            return
        }

        if (remoteCfg != null && remoteCfg.minSupportedVersionCode > BuildConfig.VERSION_CODE) {
            val latest = remoteCfg.latestVersion.ifBlank { "the latest release" }
            val message = "Update required: please install Passion Drive v$latest to continue."
            updateState {
                it.copy(
                    sessionState = SessionState.ERROR,
                    mode = mode,
                    statusMessage = "Update required",
                    errorMessage = message
                )
            }
            appendTranscript(Speaker.SYSTEM, message)
            return
        }

        if (mode == AgentMode.GEMINI_LIVE) {
            val apiKey = credentialStore.getApiKey()?.trim()
            if (apiKey.isNullOrEmpty()) {
                val message = "Gemini API key is not set. Add your key in Settings or switch to Local Offline Mode."
                updateState {
                    it.copy(
                        sessionState = SessionState.ERROR,
                        mode = mode,
                        statusMessage = "API key required",
                        errorMessage = message
                    )
                }
                appendTranscript(Speaker.SYSTEM, message)
                return
            }
        }

        // Tear down any existing session cleanly before starting a fresh one.
        teardownInternal(hideOverlay = false)

        activeMode = mode
        isSessionActive = true
        isPrivacyPaused = false
        userManuallyPausedScreen = false
        activeUserTranscriptId = null
        activeGeminiTranscriptId = null
        cancelledCallIds.clear()
        safetyPolicy.resetRateLimiter()

        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        sessionScope = scope
        sessionJob = scope.coroutineContext[Job]

        runCatching {
            overlayController.setCallbacks(this)
            overlayController.showControlBar()
        }

        val initialState = if (mode == AgentMode.LOCAL_OFFLINE) {
            SessionState.LIVE
        } else {
            SessionState.CONNECTING
        }
        val initialStatus = if (mode == AgentMode.LOCAL_OFFLINE) {
            "Offline Ready"
        } else {
            "Connecting to Gemini Live..."
        }

        updateState {
            it.copy(
                sessionState = initialState,
                mode = mode,
                isMicMuted = false,
                isScreenPaused = false,
                micLevel = 0f,
                activePackage = deviceController.getActivePackage(),
                privacyPauseReason = null,
                pendingConfirmation = null,
                statusMessage = initialStatus,
                errorMessage = null
            )
        }

        // Start session-wide safety and telemetry observers.
        startSessionObservers(scope)

        // Immediately evaluate current foreground package for sensitive-app privacy pause.
        evaluatePrivacyForPackage(deviceController.getActivePackage())

        if (mode == AgentMode.LOCAL_OFFLINE) {
            appendTranscript(
                Speaker.SYSTEM,
                "Local Offline Mode active. ${LocalCommandParser.helpText()}"
            )
            return
        }

        // Gemini Live real-time bidirectional voice + vision + tool calling mode.
        val apiKey = credentialStore.getApiKey()?.trim().orEmpty()
        startGeminiLiveCollectors(scope)
        liveClient.connect(
            GeminiLiveConfig(
                apiKey = apiKey,
                modelName = settings.modelName,
                voiceName = settings.voiceName,
                systemInstruction = PassionToolRegistry.SYSTEM_INSTRUCTION,
                functionDeclarations = PassionToolRegistry.functionDeclarations()
            )
        )
    }

    override fun stopSession(reason: String) {
        val safeReason = GeminiLiveProtocol.redactApiKey(reason).ifBlank { "Stopped by user" }
        teardownInternal(hideOverlay = true)
        updateState {
            it.copy(
                sessionState = SessionState.IDLE,
                isMicMuted = false,
                isScreenPaused = false,
                micLevel = 0f,
                privacyPauseReason = null,
                pendingConfirmation = null,
                statusMessage = safeReason,
                errorMessage = null
            )
        }
        appendTranscript(Speaker.SYSTEM, safeReason)
    }

    override fun emergencyStop() {
        logWarn("Emergency stop triggered; terminating active session immediately.")
        teardownInternal(hideOverlay = true)
        updateState {
            it.copy(
                sessionState = SessionState.IDLE,
                isMicMuted = false,
                isScreenPaused = false,
                micLevel = 0f,
                privacyPauseReason = null,
                pendingConfirmation = null,
                statusMessage = "Emergency stopped",
                errorMessage = null
            )
        }
        appendTranscript(Speaker.SYSTEM, "Emergency stop triggered. Session halted.")
    }

    override fun toggleMute() {
        val nextMuted = !_uiState.value.isMicMuted
        runCatching { audioIO.setMuted(nextMuted) }
        updateState {
            it.copy(
                isMicMuted = nextMuted,
                statusMessage = if (nextMuted) "Microphone muted" else defaultLiveStatus()
            )
        }
    }

    override fun toggleScreenPause() {
        userManuallyPausedScreen = !userManuallyPausedScreen
        val effectivePaused = userManuallyPausedScreen || isPrivacyPaused
        runCatching { screenCapture.setPaused(effectivePaused) }
        updateState {
            it.copy(
                isScreenPaused = effectivePaused,
                statusMessage = when {
                    isPrivacyPaused -> "Paused for privacy"
                    userManuallyPausedScreen -> "Screen sharing paused"
                    else -> defaultLiveStatus()
                }
            )
        }
    }

    override fun sendTextCommand(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return

        resetStreamingTranscriptTurns()
        appendTranscript(Speaker.USER, trimmed)

        // Auto-start offline mode if idle and configured for LOCAL_OFFLINE.
        if (!isSessionActive && settingsStore.settingsFlow.value.mode == AgentMode.LOCAL_OFFLINE) {
            startSession(AgentMode.LOCAL_OFFLINE)
        }

        if (!isSessionActive) {
            appendTranscript(Speaker.SYSTEM, "Start a session before sending commands.")
            return
        }

        if (activeMode == AgentMode.LOCAL_OFFLINE) {
            handleOfflineCommand(trimmed)
            return
        }

        val sent = liveClient.sendText(trimmed)
        if (!sent) {
            appendTranscript(
                Speaker.SYSTEM,
                "Unable to send message: Gemini Live is not connected."
            )
            return
        }

        if (!isPrivacyPaused) {
            updateState {
                it.copy(
                    sessionState = SessionState.THINKING,
                    statusMessage = "Thinking..."
                )
            }
        }
    }

    override fun respondToConfirmation(callId: String, approved: Boolean) {
        if (approved) {
            runCatching { (safetyPolicy as? SafetyPolicyEngine)?.clearLoopHistory() }
        }
        val deferred = pendingConfirmations.remove(callId)
        if (deferred != null && !deferred.isCompleted) {
            deferred.complete(approved)
        }
        if (_uiState.value.pendingConfirmation?.callId == callId) {
            runCatching { overlayController.dismissConfirmation() }
            updateState { it.copy(pendingConfirmation = null) }
        }
    }

    override fun clearLogs() {
        activeUserTranscriptId = null
        activeGeminiTranscriptId = null
        updateState {
            it.copy(
                transcripts = emptyList(),
                auditLogs = emptyList(),
                latestCaption = ""
            )
        }
    }

    // --- OverlayCallbacks ---

    override fun onStopClicked() {
        emergencyStop()
    }

    override fun onToggleMute() {
        toggleMute()
    }

    override fun onToggleScreenPause() {
        toggleScreenPause()
    }

    override fun onSendTextCommand(text: String) {
        sendTextCommand(text)
    }

    override fun onConfirmAction(callId: String) {
        respondToConfirmation(callId, approved = true)
    }

    override fun onDenyAction(callId: String) {
        respondToConfirmation(callId, approved = false)
    }

    // --- Internal Session Coordination ---

    private fun startSessionObservers(scope: CoroutineScope) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            deviceController.observeEmergencyStop().collect {
                emergencyStop()
            }
        }

        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            deviceController.observeActivePackage().collect { pkg ->
                evaluatePrivacyForPackage(pkg)
            }
        }

        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            settingsStore.settingsFlow.collect { latestSettings ->
                if (screenCapture is ScreenCaptureManager) {
                    screenCapture.updateFps(latestSettings.screenFps)
                }
                evaluatePrivacyForPackage(deviceController.getActivePackage())
            }
        }

        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var lastMicEmitMs = 0L
            var lastEmittedMicLevel = 0f
            audioIO.micLevelFlow.collect { level ->
                if (!isSessionActive) return@collect
                val clamped = level.coerceIn(0f, 1f)
                val nowMs = System.currentTimeMillis()
                val elapsedMs = nowMs - lastMicEmitMs
                val droppingToZero = clamped == 0f && lastEmittedMicLevel > 0f
                val significantDelta = abs(clamped - lastEmittedMicLevel) >= MIC_LEVEL_MIN_DELTA
                if ((elapsedMs >= MIC_LEVEL_THROTTLE_MS && significantDelta) || droppingToZero) {
                    lastMicEmitMs = nowMs
                    lastEmittedMicLevel = clamped
                    updateState { it.copy(micLevel = clamped) }
                }
            }
        }
    }

    private fun startGeminiLiveCollectors(scope: CoroutineScope) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var observedCurrentAttempt = false
            liveClient.connectionState.collect { connState ->
                if (!isSessionActive || activeMode != AgentMode.GEMINI_LIVE) return@collect
                when (connState) {
                    GeminiLiveClient.ConnectionState.CONNECTING,
                    GeminiLiveClient.ConnectionState.SETTING_UP -> {
                        observedCurrentAttempt = true
                        if (!isPrivacyPaused) {
                            updateState {
                                it.copy(
                                    sessionState = SessionState.CONNECTING,
                                    statusMessage = "Connecting to Gemini Live..."
                                )
                            }
                        }
                    }

                    GeminiLiveClient.ConnectionState.RECONNECTING -> {
                        observedCurrentAttempt = true
                        if (!isPrivacyPaused) {
                            updateState {
                                it.copy(
                                    sessionState = SessionState.CONNECTING,
                                    statusMessage = "Resuming Gemini Live session..."
                                )
                            }
                        }
                    }

                    GeminiLiveClient.ConnectionState.READY -> {
                        observedCurrentAttempt = true
                        if (!isPrivacyPaused) {
                            updateState {
                                it.copy(
                                    sessionState = SessionState.LIVE,
                                    statusMessage = "Gemini Live",
                                    errorMessage = null
                                )
                            }
                        }
                    }

                    GeminiLiveClient.ConnectionState.ERROR -> {
                        if (!observedCurrentAttempt) return@collect
                        val err = liveClient.lastError.value ?: "Gemini Live connection error"
                        stopMediaStreams()
                        updateState {
                            it.copy(
                                sessionState = SessionState.ERROR,
                                statusMessage = "Connection error",
                                errorMessage = err
                            )
                        }
                        appendTranscript(Speaker.SYSTEM, "Connection error: $err")
                    }

                    GeminiLiveClient.ConnectionState.CLOSED -> {
                        if (!observedCurrentAttempt) return@collect
                        if (isSessionActive) {
                            stopSession("Gemini Live session closed")
                        }
                    }

                    GeminiLiveClient.ConnectionState.DISCONNECTED -> Unit
                }
            }
        }

        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            liveClient.events.collect { event ->
                if (!isSessionActive || activeMode != AgentMode.GEMINI_LIVE) return@collect
                handleGeminiEvent(scope, event)
            }
        }
    }

    private fun handleGeminiEvent(scope: CoroutineScope, event: GeminiServerEvent) {
        when (event) {
            is GeminiServerEvent.SetupComplete -> {
                startMediaStreams(scope)
                appendTranscript(Speaker.SYSTEM, "Connected to Gemini Live.")
                if (!isPrivacyPaused) {
                    updateState {
                        it.copy(
                            sessionState = SessionState.LIVE,
                            statusMessage = "Gemini Live",
                            errorMessage = null
                        )
                    }
                }
            }

            is GeminiServerEvent.AudioChunk -> {
                runCatching { audioIO.playPcm24k(event.pcm24kBytes) }
            }

            is GeminiServerEvent.InputTranscript -> {
                appendStreamingTranscript(Speaker.USER, event.text)
                if (!isPrivacyPaused &&
                    _uiState.value.sessionState != SessionState.ACTING &&
                    _uiState.value.sessionState != SessionState.AWAITING_CONFIRMATION
                ) {
                    updateState {
                        it.copy(
                            sessionState = SessionState.LISTENING,
                            statusMessage = "Listening..."
                        )
                    }
                }
            }

            is GeminiServerEvent.OutputTranscript -> {
                appendStreamingTranscript(Speaker.GEMINI, event.text)
            }

            is GeminiServerEvent.TurnComplete -> {
                resetStreamingTranscriptTurns()
                if (!isPrivacyPaused &&
                    _uiState.value.sessionState != SessionState.AWAITING_CONFIRMATION &&
                    _uiState.value.sessionState != SessionState.ERROR &&
                    _uiState.value.sessionState != SessionState.IDLE
                ) {
                    updateState {
                        it.copy(
                            sessionState = SessionState.LIVE,
                            statusMessage = defaultLiveStatus()
                        )
                    }
                }
            }

            is GeminiServerEvent.Interrupted -> {
                // Barge-in: flush buffered assistant speech immediately so the user takes control.
                runCatching { audioIO.flushPlayback() }
                resetStreamingTranscriptTurns()
                if (!isPrivacyPaused &&
                    _uiState.value.sessionState != SessionState.AWAITING_CONFIRMATION
                ) {
                    updateState {
                        it.copy(
                            sessionState = SessionState.LISTENING,
                            statusMessage = "Listening..."
                        )
                    }
                }
            }

            is GeminiServerEvent.ToolCall -> {
                resetStreamingTranscriptTurns()
                launchToolBatch(scope, event.calls)
            }

            is GeminiServerEvent.ToolCallCancellation -> {
                handleToolCallCancellation(event.ids)
            }

            is GeminiServerEvent.GoAway -> {
                appendTranscript(
                    Speaker.SYSTEM,
                    "Refreshing live session connection..."
                )
            }

            is GeminiServerEvent.SessionResumptionUpdate -> Unit
            is GeminiServerEvent.Unknown -> Unit
        }
    }

    private fun startMediaStreams(scope: CoroutineScope) {
        mediaStreamingJob?.cancel()
        runCatching {
            audioIO.startInput()
            audioIO.setMuted(_uiState.value.isMicMuted)
        }
        mediaStreamingJob = scope.launch {
            launch {
                audioIO.inputAudioFlow.collect { pcmChunk ->
                    if (isSessionActive &&
                        activeMode == AgentMode.GEMINI_LIVE &&
                        !_uiState.value.isMicMuted &&
                        !isPrivacyPaused
                    ) {
                        liveClient.sendAudioPcm16k(pcmChunk)
                    }
                }
            }

            launch {
                screenCapture.framesFlow.collect { jpegFrame ->
                    if (isSessionActive &&
                        activeMode == AgentMode.GEMINI_LIVE &&
                        !userManuallyPausedScreen &&
                        !isPrivacyPaused
                    ) {
                        liveClient.sendVideoFrameJpeg(jpegFrame)
                    }
                }
            }
        }
    }

    private fun stopMediaStreams() {
        mediaStreamingJob?.cancel()
        mediaStreamingJob = null
        runCatching { audioIO.stopInput() }
    }

    private fun evaluatePrivacyForPackage(packageName: String?) {
        if (!isSessionActive) return
        val settings = settingsStore.settingsFlow.value
        val shouldPause = settings.autoPauseSensitiveApps &&
            safetyPolicy.isSensitivePackage(packageName, settings.protectedPackages)

        if (shouldPause) {
            val wasPaused = isPrivacyPaused
            isPrivacyPaused = true
            runCatching { screenCapture.setPaused(true) }
            val reason = if (!packageName.isNullOrBlank()) {
                "Sensitive app detected ($packageName)"
            } else {
                "Sensitive app detected"
            }
            updateState {
                it.copy(
                    sessionState = SessionState.PAUSED_PRIVACY,
                    activePackage = packageName,
                    isScreenPaused = true,
                    privacyPauseReason = reason,
                    statusMessage = "Paused for privacy"
                )
            }
            if (!wasPaused) {
                appendTranscript(
                    Speaker.SYSTEM,
                    "Privacy pause active: screen streaming and automation paused for $packageName."
                )
            }
        } else if (isPrivacyPaused) {
            isPrivacyPaused = false
            runCatching { screenCapture.setPaused(userManuallyPausedScreen) }
            val restoredState = when {
                activeMode == AgentMode.LOCAL_OFFLINE -> SessionState.LIVE
                liveClient.isSetupComplete -> SessionState.LIVE
                else -> SessionState.CONNECTING
            }
            updateState {
                it.copy(
                    sessionState = restoredState,
                    activePackage = packageName,
                    isScreenPaused = userManuallyPausedScreen,
                    privacyPauseReason = null,
                    statusMessage = if (userManuallyPausedScreen) "Screen sharing paused" else defaultLiveStatus()
                )
            }
            appendTranscript(Speaker.SYSTEM, "Privacy pause lifted; session resumed.")
        } else {
            updateState { it.copy(activePackage = packageName) }
        }
    }

    private fun handleOfflineCommand(text: String) {
        val parsed = LocalCommandParser.parse(text)
        if (parsed == null) {
            appendTranscript(
                Speaker.SYSTEM,
                "Unrecognized offline command. ${LocalCommandParser.helpText()}"
            )
            return
        }

        val scope = sessionScope ?: return
        val callId = "local_${UUID.randomUUID().toString().take(8)}"
        val functionCall = parsed.toFunctionCall(callId)
        val job = scope.launch {
            try {
                executeSingleToolCall(functionCall, sendBackToGemini = false)
            } finally {
                activeToolJobs.remove(callId)
            }
        }
        activeToolJobs[callId] = job
    }

    private fun launchToolBatch(scope: CoroutineScope, calls: List<GeminiFunctionCall>) {
        val batchJob = scope.launch {
            val responses = mutableListOf<FunctionResponsePayload>()
            for (call in calls) {
                if (!isSessionActive) break
                if (cancelledCallIds.remove(call.id)) {
                    continue
                }
                val callJob = scope.launch {
                    val payload = executeSingleToolCall(call, sendBackToGemini = true)
                    if (!cancelledCallIds.remove(call.id) && payload != null) {
                        responses += payload
                    }
                }
                if (call.id.isNotBlank()) {
                    activeToolJobs[call.id] = callJob
                }
                try {
                    callJob.join()
                } finally {
                    if (call.id.isNotBlank()) {
                        activeToolJobs.remove(call.id, callJob)
                    }
                }
            }
            if (isSessionActive && responses.isNotEmpty() && activeMode == AgentMode.GEMINI_LIVE) {
                liveClient.sendToolResponses(responses)
            }
        }
        batchJob.invokeOnCompletion {
            calls.forEach { call ->
                if (call.id.isNotBlank()) {
                    activeToolJobs.remove(call.id)
                }
            }
        }
    }

    private fun handleToolCallCancellation(ids: List<String>) {
        for (id in ids) {
            cancelledCallIds.add(id)
            pendingConfirmations.remove(id)?.cancel()
            activeToolJobs.remove(id)?.cancel()
            if (_uiState.value.pendingConfirmation?.callId == id) {
                runCatching { overlayController.dismissConfirmation() }
                updateState {
                    it.copy(
                        pendingConfirmation = null,
                        sessionState = if (isPrivacyPaused) SessionState.PAUSED_PRIVACY else SessionState.LIVE,
                        statusMessage = if (isPrivacyPaused) "Paused for privacy" else defaultLiveStatus()
                    )
                }
            }
        }
    }

    private suspend fun executeSingleToolCall(
        call: GeminiFunctionCall,
        sendBackToGemini: Boolean
    ): FunctionResponsePayload? {
        val settings = settingsStore.settingsFlow.value
        val activePkg = deviceController.getActivePackage()
        val argsMap = call.toStringArgsMap()
        val summary = summarizeToolCall(call)

        val needsScreenNodes = call.name in SCREEN_CONTEXT_TOOLS ||
            activePkg.equals("com.android.settings", ignoreCase = true)
        val screenNodes = if (needsScreenNodes && deviceController.isAccessibilityConnected()) {
            runCatching { deviceController.getScreenElements(maxNodes = 80) }
                .getOrDefault(emptyList())
        } else {
            emptyList()
        }

        val baseVerdict = safetyPolicy.evaluateToolCall(
            toolName = call.name,
            args = argsMap,
            activePackage = activePkg,
            screenNodes = screenNodes,
            settings = settings
        )

        val effectiveDecision: SafetyDecisionType
        val effectiveReason: String
        if (baseVerdict.decision == SafetyDecisionType.BLOCK) {
            effectiveDecision = SafetyDecisionType.BLOCK
            effectiveReason = baseVerdict.reason
        } else if (isPrivacyPaused && call.name != PassionToolRegistry.TOOL_CLEAR_ANNOTATIONS) {
            effectiveDecision = SafetyDecisionType.BLOCK
            effectiveReason = "Paused for privacy while a sensitive app is in the foreground."
        } else {
            effectiveDecision = baseVerdict.decision
            effectiveReason = baseVerdict.reason
        }

        // 1. BLOCK verdict
        if (effectiveDecision == SafetyDecisionType.BLOCK) {
            recordAudit(
                toolName = call.name,
                summary = summary,
                targetPackage = activePkg,
                decision = SafetyDecisionType.BLOCK,
                succeeded = false,
                detail = effectiveReason
            )
            appendTranscript(Speaker.SYSTEM, "Blocked: $summary ($effectiveReason)")
            return FunctionResponsePayload(
                id = call.id,
                name = call.name,
                response = buildJsonObject {
                    put("success", false)
                    put("blocked", true)
                    put("error", effectiveReason)
                }
            )
        }

        // 2. REQUIRE_CONFIRMATION verdict
        if (effectiveDecision == SafetyDecisionType.REQUIRE_CONFIRMATION) {
            val confirmation = PendingConfirmation(
                callId = call.id,
                toolName = call.name,
                humanSummary = summary,
                targetPackage = activePkg,
                reason = effectiveReason
            )
            val deferred = CompletableDeferred<Boolean>()
            pendingConfirmations[call.id] = deferred

            updateState {
                it.copy(
                    sessionState = SessionState.AWAITING_CONFIRMATION,
                    pendingConfirmation = confirmation,
                    statusMessage = "Confirm: $summary"
                )
            }
            runCatching { overlayController.showConfirmation(confirmation) }

            val approved = try {
                deferred.await()
            } catch (_: CancellationException) {
                return null
            } finally {
                pendingConfirmations.remove(call.id, deferred)
                runCatching { overlayController.dismissConfirmation() }
                updateState { state ->
                    if (state.pendingConfirmation?.callId == call.id) {
                        state.copy(pendingConfirmation = null)
                    } else {
                        state
                    }
                }
            }

            if (!approved) {
                recordAudit(
                    toolName = call.name,
                    summary = summary,
                    targetPackage = activePkg,
                    decision = SafetyDecisionType.REQUIRE_CONFIRMATION,
                    succeeded = false,
                    detail = "Denied by user"
                )
                appendTranscript(Speaker.ACTION, "Denied: $summary")
                restoreLiveStateAfterAction()
                return FunctionResponsePayload(
                    id = call.id,
                    name = call.name,
                    response = buildJsonObject {
                        put("success", false)
                        put("denied_by_user", true)
                        put("message", "User denied the requested action.")
                    }
                )
            }
        }

        // 3. Execute approved / allowed tool
        updateState {
            it.copy(
                sessionState = SessionState.ACTING,
                statusMessage = summary
            )
        }
        safetyPolicy.recordAction(call.name)

        val executionPayload = try {
            dispatchToolExecution(call, settings.overlayAccentHex)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val safeError = GeminiLiveProtocol.redactApiKey(t.message ?: t.javaClass.simpleName)
            ToolDispatchOutcome(
                succeeded = false,
                detail = safeError,
                responseJson = buildJsonObject {
                    put("success", false)
                    put("error", safeError)
                }
            )
        }

        recordAudit(
            toolName = call.name,
            summary = summary,
            targetPackage = activePkg,
            decision = effectiveDecision,
            succeeded = executionPayload.succeeded,
            detail = executionPayload.detail
        )

        val actionFeedLine = if (executionPayload.succeeded) {
            if (!sendBackToGemini && executionPayload.detail.isNotBlank()) {
                "$summary — ${executionPayload.detail}"
            } else {
                summary
            }
        } else {
            "$summary failed: ${executionPayload.detail}"
        }
        appendTranscript(Speaker.ACTION, actionFeedLine)

        restoreLiveStateAfterAction()

        return FunctionResponsePayload(
            id = call.id,
            name = call.name,
            response = executionPayload.responseJson
        )
    }

    private data class ToolDispatchOutcome(
        val succeeded: Boolean,
        val detail: String,
        val responseJson: JsonObject
    )

    private suspend fun dispatchToolExecution(
        call: GeminiFunctionCall,
        accentHex: String
    ): ToolDispatchOutcome {
        return when (call.name) {
            PassionToolRegistry.TOOL_TAP -> {
                val x = CoordinateMapper.clampNormalized(call.intArg("x") ?: return missingArgOutcome("x"))
                val y = CoordinateMapper.clampNormalized(call.intArg("y") ?: return missingArgOutcome("y"))
                val label = call.stringArg("target_label")
                showTransientGestureFeedback(
                    shape = AnnotationShape.RIPPLE,
                    x = x,
                    y = y,
                    label = label,
                    colorHex = accentHex,
                    durationMs = 1100L
                )
                deviceController.tap(x, y).toDispatchOutcome()
            }

            PassionToolRegistry.TOOL_DOUBLE_TAP -> {
                val x = CoordinateMapper.clampNormalized(call.intArg("x") ?: return missingArgOutcome("x"))
                val y = CoordinateMapper.clampNormalized(call.intArg("y") ?: return missingArgOutcome("y"))
                showTransientGestureFeedback(
                    shape = AnnotationShape.RIPPLE,
                    x = x,
                    y = y,
                    label = "2x",
                    colorHex = accentHex,
                    durationMs = 1100L
                )
                deviceController.doubleTap(x, y).toDispatchOutcome()
            }

            PassionToolRegistry.TOOL_LONG_PRESS -> {
                val x = CoordinateMapper.clampNormalized(call.intArg("x") ?: return missingArgOutcome("x"))
                val y = CoordinateMapper.clampNormalized(call.intArg("y") ?: return missingArgOutcome("y"))
                val durationMs = (call.longArg("duration_ms") ?: 600L).coerceIn(250L, 5000L)
                showTransientGestureFeedback(
                    shape = AnnotationShape.CIRCLE,
                    x = x,
                    y = y,
                    label = "Hold",
                    colorHex = accentHex,
                    durationMs = durationMs + 500L
                )
                deviceController.longPress(x, y, durationMs).toDispatchOutcome()
            }

            PassionToolRegistry.TOOL_SWIPE -> {
                val sx = CoordinateMapper.clampNormalized(call.intArg("start_x") ?: return missingArgOutcome("start_x"))
                val sy = CoordinateMapper.clampNormalized(call.intArg("start_y") ?: return missingArgOutcome("start_y"))
                val ex = CoordinateMapper.clampNormalized(call.intArg("end_x") ?: return missingArgOutcome("end_x"))
                val ey = CoordinateMapper.clampNormalized(call.intArg("end_y") ?: return missingArgOutcome("end_y"))
                val durationMs = (call.longArg("duration_ms") ?: 350L).coerceIn(100L, 2000L)
                runCatching {
                    overlayController.showAnnotation(
                        ScreenAnnotation(
                            id = newId("ann"),
                            shape = AnnotationShape.ARROW,
                            x = sx,
                            y = sy,
                            endX = ex,
                            endY = ey,
                            colorHex = accentHex,
                            durationMs = 1300L
                        )
                    )
                }
                val swipeResult = deviceController.swipe(sx, sy, ex, ey, durationMs)
                if (swipeResult.success) {
                    delay(POST_SCROLL_SETTLE_DELAY_MS)
                    runCatching { (screenCapture as? ScreenCaptureManager)?.requestImmediateFrame() }
                }
                swipeResult.toDispatchOutcome()
            }

            PassionToolRegistry.TOOL_SCROLL -> {
                val direction = (call.stringArg("direction") ?: "down").lowercase()
                val amount = when (call.stringArg("distance")?.lowercase()) {
                    "small" -> SCROLL_DISTANCE_SMALL
                    "medium" -> SCROLL_DISTANCE_MEDIUM
                    "large" -> SCROLL_DISTANCE_LARGE
                    else -> call.floatArg("amount")?.coerceIn(0.15f, 0.85f) ?: SCROLL_DISTANCE_MEDIUM
                }
                val speed = when (call.stringArg("speed")?.lowercase()) {
                    "gentle" -> "gentle"
                    "fast" -> "fast"
                    else -> "normal"
                }
                val scrollResult = if (deviceController is AndroidDeviceController) {
                    deviceController.scroll(direction, amount, speed)
                } else {
                    deviceController.scroll(direction, amount)
                }
                if (scrollResult.success) {
                    delay(POST_SCROLL_SETTLE_DELAY_MS)
                    runCatching { (screenCapture as? ScreenCaptureManager)?.requestImmediateFrame() }
                }
                scrollResult.toDispatchOutcome()
            }

            PassionToolRegistry.TOOL_TYPE_TEXT -> {
                val text = call.stringArg("text") ?: return missingArgOutcome("text")
                val submit = call.booleanArg("submit") ?: false
                deviceController.typeText(
                    text = text,
                    replaceExisting = false,
                    pressEnter = submit
                ).toDispatchOutcome()
            }

            PassionToolRegistry.TOOL_PRESS_SYSTEM_KEY -> {
                val key = call.stringArg("key")?.lowercase() ?: return missingArgOutcome("key")
                deviceController.pressSystemKey(key).toDispatchOutcome()
            }

            PassionToolRegistry.TOOL_OPEN_APP -> {
                val appName = call.stringArg("app_name") ?: return missingArgOutcome("app_name")
                deviceController.openApp(appName).toDispatchOutcome()
            }

            PassionToolRegistry.TOOL_GET_SCREEN_ELEMENTS -> {
                val maxNodes = (call.intArg("max_elements") ?: 60).coerceIn(1, 120)
                val nodes = deviceController.getScreenElements(maxNodes)
                val activePkg = deviceController.getActivePackage()
                val elementsArray = buildJsonArray {
                    for (node in nodes) {
                        val sanitizedText = if (node.isPassword) {
                            safetyPolicy.sanitizeUiText(node)
                        } else if (!node.text.isNullOrBlank()) {
                            safetyPolicy.sanitizeUiText(node.copy(contentDesc = null))
                        } else {
                            null
                        }
                        val safeDesc = if (node.isPassword || node.contentDesc.isNullOrBlank()) {
                            null
                        } else {
                            safetyPolicy.sanitizeUiText(node.copy(text = null))
                        }
                        add(
                            buildJsonObject {
                                if (!sanitizedText.isNullOrBlank()) put("text", sanitizedText)
                                if (!safeDesc.isNullOrBlank()) put("content_desc", safeDesc)
                                if (!node.viewId.isNullOrBlank()) put("view_id", node.viewId)
                                put("clickable", node.isClickable)
                                put("editable", node.isEditable)
                                put("scrollable", node.isScrollable)
                                if (node.isPassword) put("password_redacted", true)
                                putJsonObject("bounds") {
                                    put("left", node.boundsNorm.left)
                                    put("top", node.boundsNorm.top)
                                    put("right", node.boundsNorm.right)
                                    put("bottom", node.boundsNorm.bottom)
                                    put("cx", node.boundsNorm.centerX)
                                    put("cy", node.boundsNorm.centerY)
                                }
                            }
                        )
                    }
                }
                ToolDispatchOutcome(
                    succeeded = true,
                    detail = "Found ${nodes.size} UI elements",
                    responseJson = buildJsonObject {
                        put("success", true)
                        put("active_package", activePkg ?: "unknown")
                        put("element_count", nodes.size)
                        put("elements", elementsArray)
                    }
                )
            }

            PassionToolRegistry.TOOL_ANNOTATE_SCREEN -> {
                val shapeName = call.stringArg("shape")?.lowercase() ?: return missingArgOutcome("shape")
                val shape = parseAnnotationShape(shapeName)
                val x = CoordinateMapper.clampNormalized(call.intArg("x") ?: return missingArgOutcome("x"))
                val y = CoordinateMapper.clampNormalized(call.intArg("y") ?: return missingArgOutcome("y"))
                val width = (call.intArg("width") ?: 140).coerceIn(20, 1000)
                val height = (call.intArg("height") ?: 140).coerceIn(20, 1000)
                val endX = call.intArg("end_x")?.let(CoordinateMapper::clampNormalized)
                val endY = call.intArg("end_y")?.let(CoordinateMapper::clampNormalized)
                val label = call.stringArg("label")
                val color = sanitizeHexColor(call.stringArg("color"), fallback = accentHex)
                val durationMs = (call.longArg("duration_ms") ?: 3500L).coerceIn(500L, 15_000L)

                val annotation = ScreenAnnotation(
                    id = newId("ann"),
                    shape = shape,
                    x = x,
                    y = y,
                    width = width,
                    height = height,
                    endX = endX,
                    endY = endY,
                    label = label,
                    colorHex = color,
                    durationMs = durationMs
                )
                overlayController.showAnnotation(annotation)
                ToolDispatchOutcome(
                    succeeded = true,
                    detail = "Drew ${shape.name.lowercase()} at ($x, $y)",
                    responseJson = buildJsonObject {
                        put("success", true)
                        put("annotation_id", annotation.id)
                        put("shape", shape.name.lowercase())
                    }
                )
            }

            PassionToolRegistry.TOOL_CLEAR_ANNOTATIONS -> {
                overlayController.clearAnnotations()
                ToolDispatchOutcome(
                    succeeded = true,
                    detail = "Cleared annotations",
                    responseJson = buildJsonObject {
                        put("success", true)
                        put("message", "All annotations cleared.")
                    }
                )
            }

            PassionToolRegistry.TOOL_WAIT -> {
                val durationMs = (call.longArg("duration_ms") ?: 1000L).coerceIn(100L, 5000L)
                delay(durationMs)
                ToolDispatchOutcome(
                    succeeded = true,
                    detail = "Waited ${durationMs}ms",
                    responseJson = buildJsonObject {
                        put("success", true)
                        put("waited_ms", durationMs)
                    }
                )
            }

            else -> {
                val msg = "Unsupported tool: ${call.name}"
                ToolDispatchOutcome(
                    succeeded = false,
                    detail = msg,
                    responseJson = buildJsonObject {
                        put("success", false)
                        put("error", msg)
                    }
                )
            }
        }
    }

    private fun ToolExecutionResult.toDispatchOutcome(): ToolDispatchOutcome =
        ToolDispatchOutcome(
            succeeded = success,
            detail = message,
            responseJson = buildJsonObject {
                put("success", success)
                put("message", message)
                if (data.isNotEmpty()) {
                    putJsonObject("data") {
                        data.forEach { (k, v) -> put(k, v) }
                    }
                }
            }
        )

    private fun missingArgOutcome(argName: String): ToolDispatchOutcome {
        val msg = "Missing required argument '$argName'."
        return ToolDispatchOutcome(
            succeeded = false,
            detail = msg,
            responseJson = buildJsonObject {
                put("success", false)
                put("error", msg)
            }
        )
    }

    private fun showTransientGestureFeedback(
        shape: AnnotationShape,
        x: Int,
        y: Int,
        label: String?,
        colorHex: String,
        durationMs: Long
    ) {
        runCatching {
            overlayController.showAnnotation(
                ScreenAnnotation(
                    id = newId("tap"),
                    shape = shape,
                    x = x,
                    y = y,
                    width = 110,
                    height = 110,
                    label = label,
                    colorHex = colorHex,
                    durationMs = durationMs
                )
            )
        }
    }

    private fun restoreLiveStateAfterAction() {
        if (!isSessionActive) return
        val current = _uiState.value.sessionState
        if (current == SessionState.IDLE || current == SessionState.ERROR) return
        val targetState = if (isPrivacyPaused) SessionState.PAUSED_PRIVACY else SessionState.LIVE
        val targetStatus = if (isPrivacyPaused) "Paused for privacy" else defaultLiveStatus()
        updateState {
            it.copy(
                sessionState = targetState,
                statusMessage = targetStatus
            )
        }
    }

    private fun teardownInternal(hideOverlay: Boolean) {
        isSessionActive = false
        isPrivacyPaused = false
        userManuallyPausedScreen = false
        activeUserTranscriptId = null
        activeGeminiTranscriptId = null
        cancelledCallIds.clear()

        // Complete all pending confirmations negatively so no coroutine leaks.
        val confirmations = pendingConfirmations.values.toList()
        pendingConfirmations.clear()
        confirmations.forEach { deferred ->
            if (!deferred.isCompleted) {
                deferred.complete(false)
            }
        }

        // Cancel active tool calls and media streams.
        val jobs = activeToolJobs.values.toList()
        activeToolJobs.clear()
        jobs.forEach { it.cancel() }

        mediaStreamingJob?.cancel()
        mediaStreamingJob = null

        sessionJob?.cancel()
        sessionJob = null
        sessionScope = null

        // Stop audio, screen capture, WebSocket, and overlays safely.
        runCatching { audioIO.flushPlayback() }
        runCatching { audioIO.stopPlayback() }
        runCatching { audioIO.stopInput() }
        runCatching { screenCapture.stopCapture() }
        runCatching { liveClient.disconnect("Session stopped") }
        runCatching { overlayController.clearAnnotations() }
        runCatching { overlayController.dismissConfirmation() }
        if (hideOverlay) {
            runCatching { overlayController.hideControlBar() }
        }
    }

    private fun appendTranscript(speaker: Speaker, text: String) {
        val clean = GeminiLiveProtocol.redactApiKey(text).trim()
        if (clean.isEmpty()) return
        val entry = TranscriptEntry(
            id = newId("tr"),
            timestampMs = System.currentTimeMillis(),
            speaker = speaker,
            text = clean
        )
        updateState { state ->
            val updated = (state.transcripts + entry).takeLast(MAX_TRANSCRIPT_ENTRIES)
            val caption = if (speaker == Speaker.USER || speaker == Speaker.GEMINI) {
                clean
            } else {
                state.latestCaption
            }
            state.copy(
                transcripts = updated,
                latestCaption = caption
            )
        }
    }

    private fun appendStreamingTranscript(speaker: Speaker, chunk: String) {
        val safeChunk = GeminiLiveProtocol.redactApiKey(chunk)
        if (safeChunk.isEmpty()) return

        synchronized(stateLock) {
            val activeId = when (speaker) {
                Speaker.USER -> activeUserTranscriptId
                Speaker.GEMINI -> activeGeminiTranscriptId
                else -> null
            }
            val currentList = _uiState.value.transcripts
            val last = currentList.lastOrNull()

            if (activeId != null && last != null && last.id == activeId && last.speaker == speaker) {
                val mergedText = mergeTranscriptChunk(last.text, safeChunk)
                val updatedEntry = last.copy(text = mergedText)
                val updatedList = currentList.dropLast(1) + updatedEntry
                updateState {
                    it.copy(
                        transcripts = updatedList,
                        latestCaption = mergedText
                    )
                }
            } else {
                val trimmed = safeChunk.trimStart()
                if (trimmed.isEmpty()) return
                val entry = TranscriptEntry(
                    id = newId("tr"),
                    timestampMs = System.currentTimeMillis(),
                    speaker = speaker,
                    text = trimmed
                )
                if (speaker == Speaker.USER) {
                    activeUserTranscriptId = entry.id
                    activeGeminiTranscriptId = null
                } else if (speaker == Speaker.GEMINI) {
                    activeGeminiTranscriptId = entry.id
                    activeUserTranscriptId = null
                }
                updateState { state ->
                    state.copy(
                        transcripts = (state.transcripts + entry).takeLast(MAX_TRANSCRIPT_ENTRIES),
                        latestCaption = trimmed
                    )
                }
            }
        }
    }

    private fun resetStreamingTranscriptTurns() {
        synchronized(stateLock) {
            activeUserTranscriptId = null
            activeGeminiTranscriptId = null
        }
    }

    private fun recordAudit(
        toolName: String,
        summary: String,
        targetPackage: String?,
        decision: SafetyDecisionType,
        succeeded: Boolean,
        detail: String
    ) {
        val entry = AuditLogEntry(
            id = newId("aud"),
            timestampMs = System.currentTimeMillis(),
            toolName = toolName,
            summary = GeminiLiveProtocol.redactApiKey(summary),
            targetPackage = targetPackage,
            decision = decision,
            succeeded = succeeded,
            detail = GeminiLiveProtocol.redactApiKey(detail)
        )
        updateState { state ->
            state.copy(
                auditLogs = (state.auditLogs + entry).takeLast(MAX_AUDIT_ENTRIES)
            )
        }
    }

    private fun updateState(transform: (SessionUiState) -> SessionUiState) {
        val updated = _uiState.updateAndGet(transform)
        runCatching { overlayController.updateState(updated) }
    }

    private fun defaultLiveStatus(): String =
        if (activeMode == AgentMode.LOCAL_OFFLINE) "Offline Ready" else "Gemini Live"

    private fun summarizeToolCall(call: GeminiFunctionCall): String = when (call.name) {
        PassionToolRegistry.TOOL_TAP -> {
            val label = call.stringArg("target_label")
            val x = call.intArg("x")
            val y = call.intArg("y")
            if (!label.isNullOrBlank()) "Tap $label ($x, $y)" else "Tap ($x, $y)"
        }

        PassionToolRegistry.TOOL_DOUBLE_TAP -> "Double-tap (${call.intArg("x")}, ${call.intArg("y")})"
        PassionToolRegistry.TOOL_LONG_PRESS -> "Long-press (${call.intArg("x")}, ${call.intArg("y")})"
        PassionToolRegistry.TOOL_SWIPE -> "Swipe (${call.intArg("start_x")}, ${call.intArg("start_y")}) -> (${call.intArg("end_x")}, ${call.intArg("end_y")})"
        PassionToolRegistry.TOOL_SCROLL -> "Scroll ${call.stringArg("direction") ?: "down"}"
        PassionToolRegistry.TOOL_TYPE_TEXT -> {
            val preview = call.stringArg("text").orEmpty().take(32)
            "Type \"$preview\""
        }

        PassionToolRegistry.TOOL_PRESS_SYSTEM_KEY -> "System key: ${call.stringArg("key")}"
        PassionToolRegistry.TOOL_OPEN_APP -> "Open ${call.stringArg("app_name")}"
        PassionToolRegistry.TOOL_GET_SCREEN_ELEMENTS -> "Inspect screen elements"
        PassionToolRegistry.TOOL_ANNOTATE_SCREEN -> "Annotate ${call.stringArg("shape")} at (${call.intArg("x")}, ${call.intArg("y")})"
        PassionToolRegistry.TOOL_CLEAR_ANNOTATIONS -> "Clear annotations"
        PassionToolRegistry.TOOL_WAIT -> "Wait ${call.longArg("duration_ms") ?: 1000L}ms"
        else -> call.name
    }

    private fun parseAnnotationShape(raw: String): AnnotationShape = when (raw.lowercase()) {
        "circle" -> AnnotationShape.CIRCLE
        "box", "rect", "rectangle" -> AnnotationShape.BOX
        "arrow", "point" -> AnnotationShape.ARROW
        "ripple" -> AnnotationShape.RIPPLE
        "label", "text" -> AnnotationShape.LABEL
        else -> AnnotationShape.CIRCLE
    }

    private fun sanitizeHexColor(raw: String?, fallback: String): String {
        val candidate = raw?.trim().orEmpty()
        return if (HEX_COLOR_REGEX.matches(candidate)) candidate else fallback
    }

    private fun mergeTranscriptChunk(existing: String, chunk: String): String {
        if (existing.isEmpty()) return chunk.trimStart()
        val needsSpace = !existing.last().isWhitespace() &&
            !chunk.first().isWhitespace() &&
            chunk.first() !in NO_LEADING_SPACE_CHARS
        return if (needsSpace) "$existing $chunk" else "$existing$chunk"
    }

    private fun newId(prefix: String): String =
        "${prefix}_${UUID.randomUUID().toString().take(8)}"

    private fun logWarn(message: String) {
        val safe = GeminiLiveProtocol.redactApiKey(message)
        runCatching { Log.w(TAG, safe) }
    }

    companion object {
        private const val TAG = "AgentSessionController"
        private const val MAX_TRANSCRIPT_ENTRIES = 200
        private const val MAX_AUDIT_ENTRIES = 200
        private const val MIC_LEVEL_THROTTLE_MS = 80L
        private const val MIC_LEVEL_MIN_DELTA = 0.03f
        private const val POST_SCROLL_SETTLE_DELAY_MS = 180L
        private const val SCROLL_DISTANCE_SMALL = 0.28f
        private const val SCROLL_DISTANCE_MEDIUM = 0.50f
        private const val SCROLL_DISTANCE_LARGE = 0.72f
        private val HEX_COLOR_REGEX = Regex("""^#([0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})$""")
        private val NO_LEADING_SPACE_CHARS = setOf('.', ',', '!', '?', ';', ':', '\'', '"', ')', ']')
        private val SCREEN_CONTEXT_TOOLS = setOf(
            PassionToolRegistry.TOOL_TAP,
            PassionToolRegistry.TOOL_DOUBLE_TAP,
            PassionToolRegistry.TOOL_LONG_PRESS,
            PassionToolRegistry.TOOL_SWIPE,
            PassionToolRegistry.TOOL_SCROLL,
            PassionToolRegistry.TOOL_TYPE_TEXT
        )
    }
}
