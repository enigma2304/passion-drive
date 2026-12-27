package com.passiondrive.app.ai

import android.content.Intent
import com.passiondrive.app.core.contract.AudioIO
import com.passiondrive.app.core.contract.CredentialStore
import com.passiondrive.app.core.contract.DeviceController
import com.passiondrive.app.core.contract.OverlayCallbacks
import com.passiondrive.app.core.contract.OverlayController
import com.passiondrive.app.core.contract.ScreenCaptureSource
import com.passiondrive.app.core.contract.SettingsStore
import com.passiondrive.app.core.model.AgentMode
import com.passiondrive.app.core.model.AnnotationShape
import com.passiondrive.app.core.model.AppSettings
import com.passiondrive.app.core.model.NormalizedRect
import com.passiondrive.app.core.model.PendingConfirmation
import com.passiondrive.app.core.model.SafetyDecisionType
import com.passiondrive.app.core.model.ScreenAnnotation
import com.passiondrive.app.core.model.SessionState
import com.passiondrive.app.core.model.SessionUiState
import com.passiondrive.app.core.model.ToolExecutionResult
import com.passiondrive.app.core.model.UiNodeInfo
import com.passiondrive.app.security.SafetyPolicyEngine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AgentSessionControllerTest {

    private val json = Json { ignoreUnknownKeys = true }

    private class FakeDeviceController(
        initialPackage: String? = "com.android.chrome"
    ) : DeviceController {
        val activePackageFlow = MutableStateFlow(initialPackage)
        val emergencyStopFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
        var accessibilityConnected: Boolean = true
        var screenNodes: List<UiNodeInfo> = emptyList()

        val taps = mutableListOf<Pair<Int, Int>>()
        val doubleTaps = mutableListOf<Pair<Int, Int>>()
        val longPresses = mutableListOf<Triple<Int, Int, Long>>()
        val scrolls = mutableListOf<String>()
        val scrollCalls = mutableListOf<Pair<String, Float>>()
        val typedTexts = mutableListOf<String>()
        val systemKeys = mutableListOf<String>()
        val openedApps = mutableListOf<String>()

        override suspend fun tap(xNorm: Int, yNorm: Int): ToolExecutionResult {
            taps += xNorm to yNorm
            return ToolExecutionResult(true, "Tapped ($xNorm, $yNorm)")
        }

        override suspend fun doubleTap(xNorm: Int, yNorm: Int): ToolExecutionResult {
            doubleTaps += xNorm to yNorm
            return ToolExecutionResult(true, "Double-tapped ($xNorm, $yNorm)")
        }

        override suspend fun longPress(xNorm: Int, yNorm: Int, durationMs: Long): ToolExecutionResult {
            longPresses += Triple(xNorm, yNorm, durationMs)
            return ToolExecutionResult(true, "Long-pressed ($xNorm, $yNorm)")
        }

        override suspend fun swipe(
            startXNorm: Int,
            startYNorm: Int,
            endXNorm: Int,
            endYNorm: Int,
            durationMs: Long
        ): ToolExecutionResult = ToolExecutionResult(true, "Swiped")

        override suspend fun scroll(direction: String, amount: Float): ToolExecutionResult {
            scrolls += direction
            scrollCalls += direction to amount
            return ToolExecutionResult(true, "Scrolled $direction")
        }

        override suspend fun typeText(
            text: String,
            replaceExisting: Boolean,
            pressEnter: Boolean
        ): ToolExecutionResult {
            typedTexts += text
            return ToolExecutionResult(true, "Typed $text")
        }

        override suspend fun pressSystemKey(key: String): ToolExecutionResult {
            systemKeys += key
            return ToolExecutionResult(true, "Pressed $key")
        }

        override suspend fun openApp(appNameOrPackage: String): ToolExecutionResult {
            openedApps += appNameOrPackage
            return ToolExecutionResult(true, "Opened $appNameOrPackage")
        }

        override suspend fun getScreenElements(maxNodes: Int): List<UiNodeInfo> =
            screenNodes.take(maxNodes)

        override fun getActivePackage(): String? = activePackageFlow.value
        override fun isAccessibilityConnected(): Boolean = accessibilityConnected
        override fun observeActivePackage(): StateFlow<String?> = activePackageFlow.asStateFlow()
        override fun observeEmergencyStop(): SharedFlow<Unit> = emergencyStopFlow.asSharedFlow()
    }

    private class FakeScreenCaptureSource : ScreenCaptureSource {
        val mutableFrames = MutableSharedFlow<ByteArray>(extraBufferCapacity = 32)
        override val framesFlow: SharedFlow<ByteArray> = mutableFrames.asSharedFlow()

        var capturing: Boolean = false
        var isPausedState: Boolean = false
        var stopCount: Int = 0

        override fun startCapture(resultCode: Int, data: Intent, fps: Float) {
            capturing = true
            isPausedState = false
        }

        override fun stopCapture() {
            capturing = false
            stopCount++
        }

        override fun setPaused(paused: Boolean) {
            this.isPausedState = paused
        }

        override fun isCapturing(): Boolean = capturing
    }

    private class FakeAudioIO : AudioIO {
        val mutableInputAudio = MutableSharedFlow<ByteArray>(extraBufferCapacity = 32)
        override val inputAudioFlow: SharedFlow<ByteArray> = mutableInputAudio.asSharedFlow()

        val mutableMicLevel = MutableStateFlow(0f)
        override val micLevelFlow: StateFlow<Float> = mutableMicLevel.asStateFlow()

        var inputStarted: Boolean = false
        var stopInputCount: Int = 0
        var isMutedState: Boolean = false
        val playedPcmChunks = mutableListOf<ByteArray>()
        var flushPlaybackCount: Int = 0
        var stopPlaybackCount: Int = 0

        override fun startInput() {
            inputStarted = true
        }

        override fun stopInput() {
            inputStarted = false
            stopInputCount++
        }

        override fun setMuted(muted: Boolean) {
            this.isMutedState = muted
        }

        override fun playPcm24k(pcmBytes: ByteArray) {
            playedPcmChunks += pcmBytes
        }

        override fun flushPlayback() {
            flushPlaybackCount++
        }

        override fun stopPlayback() {
            stopPlaybackCount++
        }
    }

    private class FakeOverlayController : OverlayController {
        var controlBarVisible: Boolean = false
        val stateHistory = mutableListOf<SessionUiState>()
        val annotations = mutableListOf<ScreenAnnotation>()
        var clearAnnotationsCount: Int = 0
        var activeConfirmation: PendingConfirmation? = null
        var dismissConfirmationCount: Int = 0
        var registeredCallbacks: OverlayCallbacks? = null

        override fun showControlBar() {
            controlBarVisible = true
        }

        override fun hideControlBar() {
            controlBarVisible = false
        }

        override fun updateState(state: SessionUiState) {
            stateHistory += state
        }

        override fun showAnnotation(annotation: ScreenAnnotation) {
            annotations += annotation
        }

        override fun clearAnnotations() {
            annotations.clear()
            clearAnnotationsCount++
        }

        override fun showConfirmation(confirmation: PendingConfirmation) {
            activeConfirmation = confirmation
        }

        override fun dismissConfirmation() {
            activeConfirmation = null
            dismissConfirmationCount++
        }

        override fun setCallbacks(callbacks: OverlayCallbacks?) {
            this.registeredCallbacks = callbacks
        }
    }

    private class FakeCredentialStore(private var key: String? = "unit-test-placeholder-credential") : CredentialStore {
        override fun getApiKey(): String? = key
        override fun saveApiKey(apiKey: String) {
            key = apiKey
        }

        override fun clearApiKey() {
            key = null
        }

        override fun hasApiKey(): Boolean = !key.isNullOrBlank()
    }

    private class FakeSettingsStore(initial: AppSettings = AppSettings()) : SettingsStore {
        private val _flow = MutableStateFlow(initial)
        override val settingsFlow: StateFlow<AppSettings> = _flow.asStateFlow()

        override fun updateSettings(transform: (AppSettings) -> AppSettings) {
            _flow.value = transform(_flow.value)
        }
    }

    private class FakeWebSocket(
        private val originalRequest: Request,
        val listener: WebSocketListener
    ) : WebSocket {
        val sentMessages = mutableListOf<String>()
        var closed: Boolean = false
        var closeCode: Int? = null
        var closeReason: String? = null

        override fun request(): Request = originalRequest
        override fun queueSize(): Long = 0L

        override fun send(text: String): Boolean {
            if (closed) return false
            sentMessages += text
            return true
        }

        override fun send(bytes: ByteString): Boolean {
            if (closed) return false
            sentMessages += bytes.utf8()
            return true
        }

        override fun close(code: Int, reason: String?): Boolean {
            closed = true
            closeCode = code
            closeReason = reason
            return true
        }

        override fun cancel() {
            closed = true
        }

        fun simulateOpen() {
            val response = Response.Builder()
                .request(originalRequest)
                .protocol(Protocol.HTTP_1_1)
                .code(101)
                .message("Switching Protocols")
                .build()
            listener.onOpen(this, response)
        }

        fun simulateServerText(payload: String) {
            listener.onMessage(this, payload)
        }
    }

    private class FakeWebSocketFactory : WebSocket.Factory {
        val createdSockets = mutableListOf<FakeWebSocket>()
        val latestSocket: FakeWebSocket? get() = createdSockets.lastOrNull()

        override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
            val socket = FakeWebSocket(request, listener)
            createdSockets += socket
            return socket
        }
    }

    private data class Harness(
        val device: FakeDeviceController,
        val capture: FakeScreenCaptureSource,
        val audio: FakeAudioIO,
        val overlay: FakeOverlayController,
        val policy: SafetyPolicyEngine,
        val credentials: FakeCredentialStore,
        val settings: FakeSettingsStore,
        val wsFactory: FakeWebSocketFactory,
        val liveClient: GeminiLiveClient,
        val controller: AgentSessionController
    )

    private fun TestScope.createHarness(
        initialSettings: AppSettings = AppSettings(),
        apiKey: String? = "unit-test-placeholder-credential",
        initialPackage: String? = "com.android.chrome"
    ): Harness {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val device = FakeDeviceController(initialPackage = initialPackage)
        val capture = FakeScreenCaptureSource()
        val audio = FakeAudioIO()
        val overlay = FakeOverlayController()
        val policy = SafetyPolicyEngine(clock = { 10_000L })
        val credentials = FakeCredentialStore(apiKey)
        val settings = FakeSettingsStore(initialSettings)
        val wsFactory = FakeWebSocketFactory()
        val liveClient = GeminiLiveClient.withFactory(
            webSocketFactory = wsFactory,
            scope = backgroundScope,
            clockMs = { testScheduler.currentTime }
        )
        val controller = AgentSessionController(
            deviceController = device,
            screenCapture = capture,
            audioIO = audio,
            overlayController = overlay,
            safetyPolicy = policy,
            credentialStore = credentials,
            settingsStore = settings,
            liveClient = liveClient,
            dispatcher = testDispatcher
        )
        return Harness(device, capture, audio, overlay, policy, credentials, settings, wsFactory, liveClient, controller)
    }

    // -------------------------------------------------------------------------
    // 1. Local Offline session end-to-end
    // -------------------------------------------------------------------------

    @Test
    fun localOfflineSession_executesTapAndCircleAnnotationLogsAuditAndStopsCleanly() = runTest {
        val h = createHarness(
            initialSettings = AppSettings(mode = AgentMode.LOCAL_OFFLINE),
            apiKey = null
        )

        assertEquals(SessionState.IDLE, h.controller.uiState.value.sessionState)

        h.controller.startSession(AgentMode.LOCAL_OFFLINE)
        runCurrent()

        assertEquals(SessionState.LIVE, h.controller.uiState.value.sessionState)
        assertTrue(h.overlay.controlBarVisible)
        assertTrue(h.wsFactory.createdSockets.isEmpty())

        // Execute tap 500 500
        h.controller.sendTextCommand("tap 500 500")
        advanceUntilIdle()

        assertEquals(listOf(500 to 500), h.device.taps)
        assertTrue(h.overlay.annotations.any { it.shape == AnnotationShape.RIPPLE && it.x == 500 && it.y == 500 })
        val tapAudit = h.controller.uiState.value.auditLogs.firstOrNull { it.toolName == "tap" }
        assertNotNull(tapAudit)
        assertEquals(SafetyDecisionType.ALLOW, tapAudit?.decision)
        assertTrue(tapAudit!!.succeeded)

        // Execute circle 500 500 Tap here
        h.controller.sendTextCommand("circle 500 500 Tap here")
        advanceUntilIdle()

        val circleAnn = h.overlay.annotations.lastOrNull { it.shape == AnnotationShape.CIRCLE }
        assertNotNull(circleAnn)
        assertEquals(500, circleAnn?.x)
        assertEquals(500, circleAnn?.y)
        assertEquals("Tap here", circleAnn?.label)

        // Stop cleanly
        h.controller.stopSession("Done testing")
        advanceUntilIdle()

        assertEquals(SessionState.IDLE, h.controller.uiState.value.sessionState)
        assertFalse(h.overlay.controlBarVisible)
        assertTrue(h.overlay.annotations.isEmpty())
        assertTrue(h.overlay.clearAnnotationsCount > 0)
    }

    // -------------------------------------------------------------------------
    // 2. Gemini Live handshake, streaming, audio output, and barge-in
    // -------------------------------------------------------------------------

    @Test
    fun geminiLiveSession_handshakeStreamingAudioPlaybackAndBargeInFlush() = runTest {
        val h = createHarness(initialSettings = AppSettings(mode = AgentMode.GEMINI_LIVE))

        h.controller.startSession(AgentMode.GEMINI_LIVE)
        runCurrent()

        assertEquals(SessionState.CONNECTING, h.controller.uiState.value.sessionState)
        val socket = h.wsFactory.latestSocket
        assertNotNull(socket)

        // Open WebSocket -> setup frame sent immediately
        socket!!.simulateOpen()
        runCurrent()
        assertEquals(1, socket.sentMessages.size)
        val setupObj = json.parseToJsonElement(socket.sentMessages[0]).jsonObject
        assertTrue("First message must be setup", setupObj.containsKey("setup"))

        // Audio/video MUST NOT be sent before setupComplete
        assertFalse(h.liveClient.sendAudioPcm16k(byteArrayOf(1, 2, 3, 4)))
        assertFalse(h.liveClient.sendVideoFrameJpeg(byteArrayOf(5, 6, 7, 8)))
        assertEquals(1, socket.sentMessages.size)

        // Server acknowledges setupComplete -> transitions to LIVE and starts media streams
        socket.simulateServerText("""{"setupComplete":{}}""")
        runCurrent()

        assertEquals(SessionState.LIVE, h.controller.uiState.value.sessionState)
        assertTrue(h.audio.inputStarted)

        // Forward 16kHz mic audio -> sent as realtimeInput.audio
        val micPcm = byteArrayOf(11, 22, 33, 44)
        h.audio.mutableInputAudio.emit(micPcm)
        runCurrent()

        val audioFrame = json.parseToJsonElement(socket.sentMessages.last()).jsonObject
        assertEquals(
            "audio/pcm;rate=16000",
            audioFrame["realtimeInput"]!!.jsonObject["audio"]!!.jsonObject["mimeType"]!!.jsonPrimitive.content
        )

        // Forward JPEG screen frame -> sent as realtimeInput.video
        val jpegFrame = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x01, 0x02)
        h.capture.mutableFrames.emit(jpegFrame)
        runCurrent()

        val videoFrame = json.parseToJsonElement(socket.sentMessages.last()).jsonObject
        assertEquals(
            "image/jpeg",
            videoFrame["realtimeInput"]!!.jsonObject["video"]!!.jsonObject["mimeType"]!!.jsonPrimitive.content
        )

        // Server sends 24kHz audio output + output transcription -> played through AudioIO
        val responseAudio = byteArrayOf(9, 8, 7, 6, 5, 4)
        val b64Audio = GeminiLiveProtocol.encodeBase64(responseAudio)
        socket.simulateServerText(
            """{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"$b64Audio"}}]},"outputTranscription":{"text":"Sure, let me help."}}}"""
        )
        runCurrent()

        assertEquals(1, h.audio.playedPcmChunks.size)
        assertArrayEquals(responseAudio, h.audio.playedPcmChunks[0])
        assertEquals("Sure, let me help.", h.controller.uiState.value.latestCaption)

        // Barge-in (interrupted = true) -> immediately flushes audio playback & transitions to LISTENING
        val flushesBeforeBargeIn = h.audio.flushPlaybackCount
        socket.simulateServerText("""{"serverContent":{"interrupted":true}}""")
        runCurrent()

        assertEquals(flushesBeforeBargeIn + 1, h.audio.flushPlaybackCount)
        assertEquals(SessionState.LISTENING, h.controller.uiState.value.sessionState)

        h.controller.stopSession()
        runCurrent()
    }

    // -------------------------------------------------------------------------
    // 3. Privacy auto-pause & automatic resume
    // -------------------------------------------------------------------------

    @Test
    fun privacyAutoPause_pausesOnBankingAppAndResumesOnSafeApp() = runTest {
        val h = createHarness(initialSettings = AppSettings(mode = AgentMode.GEMINI_LIVE))

        h.controller.startSession(AgentMode.GEMINI_LIVE)
        runCurrent()
        val socket = h.wsFactory.latestSocket!!
        socket.simulateOpen()
        socket.simulateServerText("""{"setupComplete":{}}""")
        runCurrent()

        assertEquals(SessionState.LIVE, h.controller.uiState.value.sessionState)
        assertFalse(h.capture.isPausedState)

        // Switch foreground app to Chase banking app
        h.device.activePackageFlow.value = "com.chase.sig.android"
        runCurrent()

        assertEquals(SessionState.PAUSED_PRIVACY, h.controller.uiState.value.sessionState)
        assertTrue(h.capture.isPausedState)
        assertTrue(h.controller.uiState.value.isScreenPaused)
        assertNotNull(h.controller.uiState.value.privacyPauseReason)

        // Video frames emitted during privacy pause MUST NOT be sent over WebSocket
        val sentBefore = socket.sentMessages.size
        h.capture.mutableFrames.emit(byteArrayOf(1, 2, 3))
        runCurrent()
        assertEquals(sentBefore, socket.sentMessages.size)

        // Return to non-sensitive app -> automatically resumes
        h.device.activePackageFlow.value = "com.android.chrome"
        runCurrent()

        assertEquals(SessionState.LIVE, h.controller.uiState.value.sessionState)
        assertFalse(h.capture.isPausedState)
        assertFalse(h.controller.uiState.value.isScreenPaused)
        assertNull(h.controller.uiState.value.privacyPauseReason)

        h.controller.stopSession()
        runCurrent()
    }

    // -------------------------------------------------------------------------
    // 4. High-risk confirmation gate (approve, deny, and ToolCallCancellation)
    // -------------------------------------------------------------------------

    @Test
    fun highRiskToolCall_awaitsConfirmationAndExecutesWhenApproved() = runTest {
        val h = createHarness(initialSettings = AppSettings(mode = AgentMode.GEMINI_LIVE))
        h.device.screenNodes = listOf(
            UiNodeInfo(
                text = "Pay now",
                contentDesc = null,
                viewId = "com.shop:id/pay_btn",
                className = "android.widget.Button",
                packageName = "com.android.chrome",
                isClickable = true,
                isEditable = false,
                isScrollable = false,
                isPassword = false,
                boundsNorm = NormalizedRect(400, 700, 600, 800)
            )
        )

        h.controller.startSession(AgentMode.GEMINI_LIVE)
        runCurrent()
        val socket = h.wsFactory.latestSocket!!
        socket.simulateOpen()
        socket.simulateServerText("""{"setupComplete":{}}""")
        runCurrent()

        // Server requests tap on "Pay now" button
        socket.simulateServerText(
            """{"toolCall":{"functionCalls":[{"id":"pay_1","name":"tap","args":{"x":500,"y":750}}]}}"""
        )
        runCurrent()

        // Blocked in AWAITING_CONFIRMATION; tap NOT executed yet
        assertEquals(SessionState.AWAITING_CONFIRMATION, h.controller.uiState.value.sessionState)
        assertEquals("pay_1", h.overlay.activeConfirmation?.callId)
        assertTrue(h.device.taps.isEmpty())

        // User approves
        h.controller.respondToConfirmation("pay_1", approved = true)
        runCurrent()

        assertEquals(listOf(500 to 750), h.device.taps)
        assertNull(h.overlay.activeConfirmation)
        assertEquals(SessionState.LIVE, h.controller.uiState.value.sessionState)

        // Verify toolResponse sent back to Gemini Live
        val responseMsg = json.parseToJsonElement(socket.sentMessages.last()).jsonObject
        val funcResp = responseMsg["toolResponse"]!!.jsonObject["functionResponses"]!!.jsonArray[0].jsonObject
        assertEquals("pay_1", funcResp["id"]!!.jsonPrimitive.content)
        assertEquals("true", funcResp["response"]!!.jsonObject["success"]!!.jsonPrimitive.content)

        h.controller.stopSession()
        runCurrent()
    }

    @Test
    fun highRiskToolCall_blocksExecutionWhenDeniedAndRespectsToolCallCancellation() = runTest {
        val h = createHarness(initialSettings = AppSettings(mode = AgentMode.GEMINI_LIVE))
        h.device.screenNodes = listOf(
            UiNodeInfo(
                text = "Pay now",
                contentDesc = null,
                viewId = null,
                className = "android.widget.Button",
                packageName = "com.android.chrome",
                isClickable = true,
                isEditable = false,
                isScrollable = false,
                isPassword = false,
                boundsNorm = NormalizedRect(400, 700, 600, 800)
            )
        )

        h.controller.startSession(AgentMode.GEMINI_LIVE)
        runCurrent()
        val socket = h.wsFactory.latestSocket!!
        socket.simulateOpen()
        socket.simulateServerText("""{"setupComplete":{}}""")
        runCurrent()

        // Case A: User denies confirmation
        socket.simulateServerText(
            """{"toolCall":{"functionCalls":[{"id":"pay_deny","name":"tap","args":{"x":500,"y":750}}]}}"""
        )
        runCurrent()
        assertEquals(SessionState.AWAITING_CONFIRMATION, h.controller.uiState.value.sessionState)

        h.controller.respondToConfirmation("pay_deny", approved = false)
        runCurrent()

        assertTrue("Denied tap must not execute", h.device.taps.isEmpty())
        assertEquals(SessionState.LIVE, h.controller.uiState.value.sessionState)
        val denyResp = json.parseToJsonElement(socket.sentMessages.last())
            .jsonObject["toolResponse"]!!
            .jsonObject["functionResponses"]!!
            .jsonArray[0].jsonObject["response"]!!.jsonObject
        assertEquals("true", denyResp["denied_by_user"]!!.jsonPrimitive.content)

        // Case B: Server sends ToolCallCancellation while awaiting confirmation
        val sentBeforeCancel = socket.sentMessages.size
        socket.simulateServerText(
            """{"toolCall":{"functionCalls":[{"id":"pay_cancel","name":"tap","args":{"x":500,"y":750}}]}}"""
        )
        runCurrent()
        assertEquals(SessionState.AWAITING_CONFIRMATION, h.controller.uiState.value.sessionState)
        assertEquals("pay_cancel", h.overlay.activeConfirmation?.callId)

        socket.simulateServerText("""{"toolCallCancellation":{"ids":["pay_cancel"]}}""")
        runCurrent()

        assertTrue("Cancelled tap must not execute", h.device.taps.isEmpty())
        assertNull(h.overlay.activeConfirmation)
        assertEquals(SessionState.LIVE, h.controller.uiState.value.sessionState)
        assertEquals("Cancelled call must not send toolResponse", sentBeforeCancel, socket.sentMessages.size)

        h.controller.stopSession()
        runCurrent()
    }

    // -------------------------------------------------------------------------
    // 5. Emergency stop tears down every subsystem immediately
    // -------------------------------------------------------------------------

    @Test
    fun emergencyStop_immediatelyTearsDownAllSubsystemsAndResetsToIdle() = runTest {
        val h = createHarness(initialSettings = AppSettings(mode = AgentMode.GEMINI_LIVE))
        h.device.screenNodes = listOf(
            UiNodeInfo(
                text = "Delete all",
                contentDesc = null,
                viewId = null,
                className = "android.widget.Button",
                packageName = "com.android.chrome",
                isClickable = true,
                isEditable = false,
                isScrollable = false,
                isPassword = false,
                boundsNorm = NormalizedRect(400, 700, 600, 800)
            )
        )

        h.controller.startSession(AgentMode.GEMINI_LIVE)
        runCurrent()
        val socket = h.wsFactory.latestSocket!!
        socket.simulateOpen()
        socket.simulateServerText("""{"setupComplete":{}}""")
        runCurrent()

        // Put session into AWAITING_CONFIRMATION with active annotation
        h.overlay.showAnnotation(
            ScreenAnnotation(id = "ann_1", shape = AnnotationShape.CIRCLE, x = 500, y = 500)
        )
        socket.simulateServerText(
            """{"toolCall":{"functionCalls":[{"id":"del_1","name":"tap","args":{"x":500,"y":750}}]}}"""
        )
        runCurrent()
        assertEquals(SessionState.AWAITING_CONFIRMATION, h.controller.uiState.value.sessionState)

        // Trigger emergency stop!
        h.controller.emergencyStop()
        runCurrent()

        assertEquals(SessionState.IDLE, h.controller.uiState.value.sessionState)
        assertFalse(h.audio.inputStarted)
        assertTrue(h.audio.stopInputCount >= 1)
        assertTrue(h.audio.flushPlaybackCount >= 1)
        assertTrue(h.audio.stopPlaybackCount >= 1)
        assertTrue(h.capture.stopCount >= 1)
        assertFalse(h.overlay.controlBarVisible)
        assertTrue(h.overlay.annotations.isEmpty())
        assertNull(h.overlay.activeConfirmation)
        assertTrue(h.overlay.dismissConfirmationCount >= 1)
        assertTrue(socket.closed)
        assertEquals(GeminiLiveClient.WS_NORMAL_CLOSURE, socket.closeCode)
        assertTrue("Pending confirmation must never execute on emergencyStop", h.device.taps.isEmpty())
    }

    @Test
    fun startSession_geminiLiveWithoutApiKeyTransitionsToErrorState() = runTest {
        val h = createHarness(
            initialSettings = AppSettings(mode = AgentMode.GEMINI_LIVE),
            apiKey = ""
        )

        h.controller.startSession(AgentMode.GEMINI_LIVE)
        runCurrent()

        assertEquals(SessionState.ERROR, h.controller.uiState.value.sessionState)
        assertNotNull(h.controller.uiState.value.errorMessage)
        assertTrue(h.wsFactory.createdSockets.isEmpty())
    }

    // -------------------------------------------------------------------------
    // 6. v1.0.1 scroll distance mapping & loop confirmation history reset
    // -------------------------------------------------------------------------

    @Test
    fun scrollTool_mapsDistanceSmallAndLargeToExpectedAmounts() = runTest {
        val h = createHarness(initialSettings = AppSettings(mode = AgentMode.GEMINI_LIVE))

        h.controller.startSession(AgentMode.GEMINI_LIVE)
        runCurrent()
        val socket = h.wsFactory.latestSocket!!
        socket.simulateOpen()
        socket.simulateServerText("""{"setupComplete":{}}""")
        runCurrent()

        socket.simulateServerText(
            """{"toolCall":{"functionCalls":[{"id":"scr_small","name":"scroll","args":{"direction":"down","distance":"small","speed":"gentle"}}]}}"""
        )
        advanceTimeBy(250L)
        runCurrent()

        socket.simulateServerText(
            """{"toolCall":{"functionCalls":[{"id":"scr_large","name":"scroll","args":{"direction":"up","distance":"large","speed":"fast"}}]}}"""
        )
        advanceTimeBy(250L)
        runCurrent()

        assertEquals(2, h.device.scrollCalls.size)
        assertEquals("down", h.device.scrollCalls[0].first)
        assertEquals(0.28f, h.device.scrollCalls[0].second, 0.001f)
        assertEquals("up", h.device.scrollCalls[1].first)
        assertEquals(0.72f, h.device.scrollCalls[1].second, 0.001f)

        h.controller.stopSession()
        runCurrent()
    }

    @Test
    fun loopConfirmationApproval_clearsLoopHistorySoNextScrollIsAllowedImmediately() = runTest {
        val h = createHarness(initialSettings = AppSettings(mode = AgentMode.GEMINI_LIVE))

        h.controller.startSession(AgentMode.GEMINI_LIVE)
        runCurrent()
        val socket = h.wsFactory.latestSocket!!
        socket.simulateOpen()
        socket.simulateServerText("""{"setupComplete":{}}""")
        runCurrent()

        // First 9 consecutive identical scrolls are allowed without confirmation
        repeat(9) { idx ->
            socket.simulateServerText(
                """{"toolCall":{"functionCalls":[{"id":"scr_${idx + 1}","name":"scroll","args":{"direction":"down"}}]}}"""
            )
            advanceTimeBy(250L)
            runCurrent()
            assertNull("Scroll #${idx + 1} should not require confirmation", h.overlay.activeConfirmation)
        }
        assertEquals(9, h.device.scrollCalls.size)

        // 10th consecutive scroll triggers loop-guard confirmation
        socket.simulateServerText(
            """{"toolCall":{"functionCalls":[{"id":"scr_10","name":"scroll","args":{"direction":"down"}}]}}"""
        )
        runCurrent()
        assertEquals(SessionState.AWAITING_CONFIRMATION, h.controller.uiState.value.sessionState)
        assertEquals("scr_10", h.overlay.activeConfirmation?.callId)
        assertEquals(9, h.device.scrollCalls.size)

        // User approves -> clears loop history and executes 10th scroll
        h.controller.respondToConfirmation("scr_10", approved = true)
        advanceTimeBy(250L)
        runCurrent()
        assertEquals(10, h.device.scrollCalls.size)
        assertNull(h.overlay.activeConfirmation)
        assertEquals(SessionState.LIVE, h.controller.uiState.value.sessionState)

        // Subsequent (11th) scroll is immediately allowed without re-prompting
        socket.simulateServerText(
            """{"toolCall":{"functionCalls":[{"id":"scr_11","name":"scroll","args":{"direction":"down"}}]}}"""
        )
        advanceTimeBy(250L)
        runCurrent()
        assertEquals(11, h.device.scrollCalls.size)
        assertNull(h.overlay.activeConfirmation)
        assertEquals(SessionState.LIVE, h.controller.uiState.value.sessionState)

        h.controller.stopSession()
        runCurrent()
    }
}
