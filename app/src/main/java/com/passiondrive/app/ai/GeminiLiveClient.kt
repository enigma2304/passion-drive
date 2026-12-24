package com.passiondrive.app.ai

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Configuration for establishing a Gemini Live `BidiGenerateContent` session.
 */
data class GeminiLiveConfig(
    val apiKey: String,
    val modelName: String = GeminiLiveProtocol.DEFAULT_MODEL,
    val voiceName: String = GeminiLiveProtocol.DEFAULT_VOICE,
    val systemInstruction: String = PassionToolRegistry.SYSTEM_INSTRUCTION,
    val functionDeclarations: JsonArray = PassionToolRegistry.functionDeclarations(),
    val inactivityTimeoutMs: Long = GeminiLiveClient.DEFAULT_INACTIVITY_TIMEOUT_MS
) {
    override fun toString(): String =
        "GeminiLiveConfig(apiKey=***REDACTED***, modelName=$modelName, voiceName=$voiceName, " +
            "inactivityTimeoutMs=$inactivityTimeoutMs)"
}

/**
 * Production OkHttp WebSocket client for Google's Gemini Live API (`BidiGenerateContent`).
 *
 * Key protocol guarantees:
 * 1. Sends the `setup` handshake immediately on `onOpen`.
 * 2. Never transmits `realtimeInput` or `toolResponse` prior to receiving `setupComplete`.
 * 3. Decodes both UTF-8 text frames and binary WebSocket frames (which Gemini Live servers
 *    frequently emit for JSON envelopes).
 * 4. Tracks `sessionResumptionUpdate.newHandle` and seamlessly reconnects on `goAway`.
 * 5. Enforces a client-side inactivity watchdog (115s default) to disconnect cleanly with
 *    WebSocket code 1000 before the server's 120-second idle termination.
 * 6. Redacts API keys from all logs and surfaced errors.
 */
class GeminiLiveClient private constructor(
    private val webSocketFactory: WebSocket.Factory,
    private val scope: CoroutineScope,
    private val clockMs: () -> Long
) {
    constructor(
        httpClient: OkHttpClient = defaultOkHttpClient(),
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        clockMs: () -> Long = { System.currentTimeMillis() }
    ) : this(
        webSocketFactory = httpClient,
        scope = scope,
        clockMs = clockMs
    )

    enum class ConnectionState {
        DISCONNECTED,
        CONNECTING,
        SETTING_UP,
        READY,
        RECONNECTING,
        CLOSED,
        ERROR
    }

    private val lock = Any()
    private val setupCompleted = AtomicBoolean(false)
    private val lastClientActivityMs = AtomicLong(0L)
    private val isReconnecting = AtomicBoolean(false)
    private val connectionGeneration = AtomicLong(0L)

    @Volatile
    private var activeSocket: WebSocket? = null

    @Volatile
    private var activeConfig: GeminiLiveConfig? = null

    @Volatile
    private var manualDisconnect: Boolean = false

    @Volatile
    private var sessionResumptionHandle: String? = null

    private var inactivityWatchdogJob: Job? = null
    private var reconnectJob: Job? = null

    private val pendingTextQueue = ArrayDeque<String>(MAX_BUFFERED_TEXT_MESSAGES)

    private val _events = MutableSharedFlow<GeminiServerEvent>(
        replay = 0,
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val events: SharedFlow<GeminiServerEvent> = _events.asSharedFlow()

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    val isSetupComplete: Boolean
        get() = setupCompleted.get()

    val currentResumptionHandle: String?
        get() = sessionResumptionHandle

    /**
     * Opens a Gemini Live WebSocket connection and immediately performs the `setup` handshake.
     */
    fun connect(config: GeminiLiveConfig, resumptionHandle: String? = null) {
        val trimmedKey = config.apiKey.trim()
        if (trimmedKey.isEmpty()) {
            val msg = "Cannot connect to Gemini Live: API key is empty."
            _lastError.value = msg
            _connectionState.value = ConnectionState.ERROR
            return
        }

        val url = GeminiLiveProtocol.buildWebSocketUrl(trimmedKey)
        val effectiveHandle = resumptionHandle?.takeIf { it.isNotBlank() }

        synchronized(lock) {
            manualDisconnect = false
            isReconnecting.set(false)
            reconnectJob?.cancel()
            reconnectJob = null
            inactivityWatchdogJob?.cancel()
            inactivityWatchdogJob = null

            val previousSocket = activeSocket
            activeSocket = null
            connectionGeneration.incrementAndGet()
            previousSocket?.close(WS_NORMAL_CLOSURE, "Replacing connection")

            setupCompleted.set(false)
            pendingTextQueue.clear()
            activeConfig = config
            sessionResumptionHandle = effectiveHandle
            _lastError.value = null
            _connectionState.value = ConnectionState.CONNECTING

            openSocketLocked(url, config, effectiveHandle)
        }
    }

    /**
     * Transmits 16 kHz mono PCM16 microphone audio to Gemini Live.
     * Strictly returns `false` without sending until `setupComplete` has been received.
     */
    fun sendAudioPcm16k(pcmBytes: ByteArray): Boolean {
        if (pcmBytes.isEmpty() || !setupCompleted.get()) return false
        val socket = activeSocket ?: return false
        val payload = GeminiLiveProtocol.buildAudioInputMessage(pcmBytes)
        return sendFrame(socket, payload)
    }

    /**
     * Transmits a JPEG screen capture frame to Gemini Live.
     * Strictly returns `false` without sending until `setupComplete` has been received.
     */
    fun sendVideoFrameJpeg(jpegBytes: ByteArray): Boolean {
        if (jpegBytes.isEmpty() || !setupCompleted.get()) return false
        val socket = activeSocket ?: return false
        val payload = GeminiLiveProtocol.buildVideoFrameMessage(jpegBytes)
        return sendFrame(socket, payload)
    }

    /**
     * Transmits a text command to Gemini Live. If the session is still handshaking
     * (`CONNECTING` / `SETTING_UP` / `RECONNECTING`), buffers the text and flushes it
     * immediately after `setupComplete` is received so no `realtimeInput` is ever sent early.
     */
    fun sendText(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        if (!setupCompleted.get()) {
            val state = _connectionState.value
            if (state == ConnectionState.CONNECTING ||
                state == ConnectionState.SETTING_UP ||
                state == ConnectionState.RECONNECTING
            ) {
                synchronized(lock) {
                    if (pendingTextQueue.size >= MAX_BUFFERED_TEXT_MESSAGES) {
                        pendingTextQueue.removeFirst()
                    }
                    pendingTextQueue.addLast(trimmed)
                }
                return true
            }
            return false
        }
        val socket = activeSocket ?: return false
        val payload = GeminiLiveProtocol.buildTextInputMessage(trimmed)
        return sendFrame(socket, payload)
    }

    /**
     * Sends function execution responses back to Gemini Live.
     * Strictly returns `false` until `setupComplete` has been received.
     */
    fun sendToolResponses(responses: List<FunctionResponsePayload>): Boolean {
        if (responses.isEmpty() || !setupCompleted.get()) return false
        val socket = activeSocket ?: return false
        val payload = GeminiLiveProtocol.buildToolResponseMessage(responses)
        return sendFrame(socket, payload)
    }

    /**
     * Cleanly closes the WebSocket (code 1000) and stops the inactivity watchdog.
     */
    fun disconnect(reason: String = "Client disconnected") {
        val safeReason = GeminiLiveProtocol.redactApiKey(reason).take(120)
        synchronized(lock) {
            manualDisconnect = true
            isReconnecting.set(false)
            connectionGeneration.incrementAndGet()
            reconnectJob?.cancel()
            reconnectJob = null
            inactivityWatchdogJob?.cancel()
            inactivityWatchdogJob = null
            setupCompleted.set(false)
            pendingTextQueue.clear()

            val socket = activeSocket
            activeSocket = null
            socket?.close(WS_NORMAL_CLOSURE, safeReason)
            _connectionState.value = ConnectionState.CLOSED
        }
        logDebug("Disconnected Gemini Live WebSocket: $safeReason")
    }

    private fun openSocketLocked(
        url: String,
        config: GeminiLiveConfig,
        resumptionHandle: String?
    ) {
        val generation = connectionGeneration.incrementAndGet()
        val request = Request.Builder()
            .url(url)
            .build()

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!isCurrentGeneration(generation)) {
                    webSocket.close(WS_NORMAL_CLOSURE, "Stale socket")
                    return
                }
                synchronized(lock) {
                    if (!isCurrentGeneration(generation)) {
                        webSocket.close(WS_NORMAL_CLOSURE, "Stale socket")
                        return
                    }
                    activeSocket = webSocket
                }
                logDebug("WebSocket opened; sending BidiGenerateContent setup handshake.")
                _connectionState.value = ConnectionState.SETTING_UP
                touchActivity()

                val setupJson = GeminiLiveProtocol.buildSetupMessage(
                    modelName = config.modelName,
                    voiceName = config.voiceName,
                    systemInstruction = config.systemInstruction,
                    functionDeclarations = config.functionDeclarations,
                    resumptionHandle = resumptionHandle
                )
                val sent = webSocket.send(setupJson)
                if (!sent) {
                    val err = "Failed to transmit Gemini Live setup handshake."
                    _lastError.value = err
                    _connectionState.value = ConnectionState.ERROR
                    webSocket.close(WS_NORMAL_CLOSURE, "Setup send failure")
                    return
                }
                startInactivityWatchdog(generation, webSocket, config.inactivityTimeoutMs)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!isCurrentGeneration(generation)) return
                handleIncomingPayload(generation, webSocket, text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (!isCurrentGeneration(generation)) return
                // Gemini Live BidiGenerateContent frequently delivers JSON inside binary UTF-8 frames.
                handleIncomingPayload(generation, webSocket, bytes.utf8())
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (!isCurrentGeneration(generation)) return
                val safeReason = GeminiLiveProtocol.redactApiKey(reason)
                logDebug("WebSocket closing (code=$code, reason=$safeReason)")
                webSocket.close(WS_NORMAL_CLOSURE, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!isCurrentGeneration(generation)) return
                val safeReason = GeminiLiveProtocol.redactApiKey(reason)
                logDebug("WebSocket closed (code=$code, reason=$safeReason)")
                synchronized(lock) {
                    if (isCurrentGeneration(generation)) {
                        activeSocket = null
                        setupCompleted.set(false)
                        inactivityWatchdogJob?.cancel()
                        inactivityWatchdogJob = null
                        if (!isReconnecting.get()) {
                            _connectionState.value = ConnectionState.CLOSED
                        }
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!isCurrentGeneration(generation)) return
                val rawMessage = buildString {
                    append(t.message ?: t.javaClass.simpleName)
                    if (response != null) {
                        append(" (HTTP ${response.code}: ${response.message})")
                    }
                }
                val safeMessage = GeminiLiveProtocol.redactApiKey(rawMessage)
                logWarn("WebSocket failure: $safeMessage")
                synchronized(lock) {
                    if (isCurrentGeneration(generation)) {
                        activeSocket = null
                        setupCompleted.set(false)
                        inactivityWatchdogJob?.cancel()
                        inactivityWatchdogJob = null
                        if (!manualDisconnect) {
                            _lastError.value = safeMessage
                            _connectionState.value = ConnectionState.ERROR
                        }
                    }
                }
            }
        }

        val createdSocket = webSocketFactory.newWebSocket(request, listener)
        if (isCurrentGeneration(generation)) {
            activeSocket = createdSocket
        }
    }

    private fun handleIncomingPayload(generation: Long, webSocket: WebSocket, rawJson: String) {
        val parsedEvents = GeminiLiveProtocol.parseServerMessage(rawJson)
        for (event in parsedEvents) {
            if (!isCurrentGeneration(generation)) return
            when (event) {
                is GeminiServerEvent.SetupComplete -> {
                    setupCompleted.set(true)
                    isReconnecting.set(false)
                    _connectionState.value = ConnectionState.READY
                    touchActivity()
                    _events.tryEmit(event)
                    flushPendingTextMessages(generation, webSocket)
                }

                is GeminiServerEvent.SessionResumptionUpdate -> {
                    if (!event.newHandle.isNullOrBlank()) {
                        sessionResumptionHandle = event.newHandle
                        logDebug("Updated Gemini Live session resumption handle (resumable=${event.resumable}).")
                    }
                    _events.tryEmit(event)
                }

                is GeminiServerEvent.GoAway -> {
                    logWarn("Received Gemini Live goAway (timeLeft=${event.timeLeft}). Scheduling clean reconnect.")
                    _events.tryEmit(event)
                    scheduleReconnectOnGoAway()
                }

                else -> {
                    _events.tryEmit(event)
                }
            }
        }
    }

    private fun flushPendingTextMessages(generation: Long, socket: WebSocket) {
        val queued = mutableListOf<String>()
        synchronized(lock) {
            while (pendingTextQueue.isNotEmpty()) {
                queued += pendingTextQueue.removeFirst()
            }
        }
        for (text in queued) {
            if (!setupCompleted.get() || !isCurrentGeneration(generation)) break
            sendFrame(socket, GeminiLiveProtocol.buildTextInputMessage(text))
        }
    }

    private fun scheduleReconnectOnGoAway() {
        val config = activeConfig ?: return
        if (manualDisconnect) return
        if (!isReconnecting.compareAndSet(false, true)) return

        _connectionState.value = ConnectionState.RECONNECTING
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(RECONNECT_DELAY_MS)
            if (manualDisconnect) {
                isReconnecting.set(false)
                return@launch
            }
            val handle = sessionResumptionHandle
            val url = GeminiLiveProtocol.buildWebSocketUrl(config.apiKey)
            synchronized(lock) {
                if (manualDisconnect) {
                    isReconnecting.set(false)
                    return@launch
                }
                inactivityWatchdogJob?.cancel()
                inactivityWatchdogJob = null
                setupCompleted.set(false)
                val oldSocket = activeSocket
                activeSocket = null
                connectionGeneration.incrementAndGet()
                oldSocket?.close(WS_NORMAL_CLOSURE, "Reconnecting after goAway")
                openSocketLocked(url, config, handle)
            }
        }
    }

    private fun startInactivityWatchdog(generation: Long, socket: WebSocket, timeoutMs: Long) {
        if (timeoutMs <= 0L) return
        val checkIntervalMs = (timeoutMs / 10L).coerceIn(100L, 5_000L)
        synchronized(lock) {
            inactivityWatchdogJob?.cancel()
            inactivityWatchdogJob = scope.launch {
                while (isActive && isCurrentGeneration(generation) && !manualDisconnect) {
                    delay(checkIntervalMs)
                    if (!isCurrentGeneration(generation) || manualDisconnect) break
                    val idleMs = clockMs() - lastClientActivityMs.get()
                    if (idleMs >= timeoutMs) {
                        logWarn("Client inactivity timeout (${timeoutMs}ms) reached; closing WebSocket cleanly (1000).")
                        synchronized(lock) {
                            if (isCurrentGeneration(generation)) {
                                activeSocket = null
                                setupCompleted.set(false)
                                connectionGeneration.incrementAndGet()
                                socket.close(WS_NORMAL_CLOSURE, "Client inactivity timeout")
                                _connectionState.value = ConnectionState.CLOSED
                            }
                        }
                        break
                    }
                }
            }
        }
    }

    private fun sendFrame(socket: WebSocket, jsonPayload: String): Boolean {
        if (activeSocket !== socket) return false
        val accepted = socket.send(jsonPayload)
        if (accepted) {
            touchActivity()
        }
        return accepted
    }

    private fun touchActivity() {
        lastClientActivityMs.set(clockMs())
    }

    private fun isCurrentGeneration(generation: Long): Boolean =
        connectionGeneration.get() == generation

    private fun logDebug(message: String) {
        val safe = GeminiLiveProtocol.redactApiKey(message)
        runCatching { Log.d(TAG, safe) }
    }

    private fun logWarn(message: String) {
        val safe = GeminiLiveProtocol.redactApiKey(message)
        runCatching { Log.w(TAG, safe) }
    }

    companion object {
        private const val TAG = "GeminiLiveClient"
        const val WS_NORMAL_CLOSURE: Int = 1000
        const val DEFAULT_INACTIVITY_TIMEOUT_MS: Long = 115_000L
        private const val RECONNECT_DELAY_MS: Long = 250L
        private const val MAX_BUFFERED_TEXT_MESSAGES: Int = 8

        /**
         * Creates a default OkHttpClient tuned for long-lived Gemini Live WebSockets.
         */
        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        /**
         * Test-friendly factory allowing injection of a custom [WebSocket.Factory] without real sockets.
         */
        fun withFactory(
            webSocketFactory: WebSocket.Factory,
            scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
            clockMs: () -> Long = { System.currentTimeMillis() }
        ): GeminiLiveClient = GeminiLiveClient(
            webSocketFactory = webSocketFactory,
            scope = scope,
            clockMs = clockMs
        )
    }
}
