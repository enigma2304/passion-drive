package com.passiondrive.app.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.net.URLEncoder
import java.util.Base64
import kotlin.math.roundToInt

/**
 * Represents a single function invocation requested by the Gemini Live model via `toolCall`.
 */
data class GeminiFunctionCall(
    val id: String,
    val name: String,
    val args: Map<String, JsonElement> = emptyMap()
) {
    fun stringArg(key: String): String? =
        (args[key] as? JsonPrimitive)?.contentOrNull

    fun intArg(key: String): Int? {
        val primitive = args[key] as? JsonPrimitive ?: return null
        return primitive.intOrNull
            ?: primitive.doubleOrNull?.roundToInt()
            ?: primitive.contentOrNull?.toDoubleOrNull()?.roundToInt()
    }

    fun longArg(key: String): Long? {
        val primitive = args[key] as? JsonPrimitive ?: return null
        return primitive.longOrNull
            ?: primitive.doubleOrNull?.toLong()
            ?: primitive.contentOrNull?.toLongOrNull()
    }

    fun floatArg(key: String): Float? {
        val primitive = args[key] as? JsonPrimitive ?: return null
        return primitive.doubleOrNull?.toFloat()
            ?: primitive.contentOrNull?.toFloatOrNull()
    }

    fun booleanArg(key: String): Boolean? {
        val primitive = args[key] as? JsonPrimitive ?: return null
        return primitive.booleanOrNull
            ?: primitive.contentOrNull?.lowercase()?.let {
                when (it) {
                    "true", "1", "yes" -> true
                    "false", "0", "no" -> false
                    else -> null
                }
            }
    }

    /**
     * Converts structured JSON arguments into a flat string map suitable for
     * [com.passiondrive.app.core.contract.SafetyPolicy.evaluateToolCall].
     */
    fun toStringArgsMap(): Map<String, String> =
        args.mapNotNull { (key, value) ->
            val rendered = when (value) {
                is JsonPrimitive -> value.contentOrNull
                else -> value.toString()
            }
            rendered?.let { key to it }
        }.toMap()
}

/**
 * Payload sent back to Gemini Live inside `toolResponse.functionResponses`.
 */
data class FunctionResponsePayload(
    val id: String,
    val name: String,
    val response: JsonObject
)

/**
 * Parsed server events emitted by Gemini Live's `BidiGenerateContent` WebSocket stream.
 */
sealed class GeminiServerEvent {
    data object SetupComplete : GeminiServerEvent()

    data class AudioChunk(
        val pcm24kBytes: ByteArray,
        val mimeType: String = GeminiLiveProtocol.OUTPUT_AUDIO_MIME_TYPE
    ) : GeminiServerEvent() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is AudioChunk) return false
            return mimeType == other.mimeType && pcm24kBytes.contentEquals(other.pcm24kBytes)
        }

        override fun hashCode(): Int {
            var result = pcm24kBytes.contentHashCode()
            result = 31 * result + mimeType.hashCode()
            return result
        }
    }

    data class InputTranscript(val text: String) : GeminiServerEvent()

    data class OutputTranscript(val text: String) : GeminiServerEvent()

    data object TurnComplete : GeminiServerEvent()

    data object Interrupted : GeminiServerEvent()

    data class ToolCall(val calls: List<GeminiFunctionCall>) : GeminiServerEvent()

    data class ToolCallCancellation(val ids: List<String>) : GeminiServerEvent()

    data class GoAway(val timeLeft: String?) : GeminiServerEvent()

    data class SessionResumptionUpdate(
        val newHandle: String?,
        val resumable: Boolean
    ) : GeminiServerEvent()

    data class Unknown(val rawType: String) : GeminiServerEvent()
}

/**
 * Pure Kotlin JSON protocol builder and parser for Google's official Gemini Live API
 * (`BidiGenerateContent` over WebSocket).
 *
 * Uses [java.util.Base64] so encoding and decoding work identically on Android (minSdk 29)
 * and pure JVM unit tests.
 */
object GeminiLiveProtocol {

    const val WS_BASE_URL: String =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

    const val DEFAULT_MODEL: String = "models/gemini-live-1"
    const val DEFAULT_VOICE: String = "Puck"
    const val INPUT_AUDIO_MIME_TYPE: String = "audio/pcm;rate=16000"
    const val OUTPUT_AUDIO_MIME_TYPE: String = "audio/pcm;rate=24000"
    const val VIDEO_FRAME_MIME_TYPE: String = "image/jpeg"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    private val queryKeyRegex = Regex("""([?&]key=)[^&\s"']+""", RegexOption.IGNORE_CASE)
    private val googleApiKeyRegex = Regex("""AIza[0-9A-Za-z_\-]{20,}""")

    /**
     * Builds the authenticated Gemini Live WebSocket URL. Never log the return value directly;
     * pass it through [redactApiKey] first.
     */
    fun buildWebSocketUrl(apiKey: String): String {
        val trimmed = apiKey.trim()
        require(trimmed.isNotEmpty()) { "Gemini API key must not be blank." }
        val encodedKey = URLEncoder.encode(trimmed, Charsets.UTF_8.name())
        return "$WS_BASE_URL?key=$encodedKey"
    }

    /**
     * Redacts `key=...` query parameters and raw Google API key tokens from strings prior to logging.
     */
    fun redactApiKey(input: String): String {
        val queryRedacted = queryKeyRegex.replace(input, "$1REDACTED")
        return googleApiKeyRegex.replace(queryRedacted, "AIza***REDACTED***")
    }

    /**
     * Ensures the model resource path starts with `models/`, defaulting to [DEFAULT_MODEL].
     */
    fun normalizeModelName(modelName: String?): String {
        val trimmed = modelName?.trim().orEmpty()
        if (trimmed.isEmpty()) return DEFAULT_MODEL
        return if (trimmed.startsWith("models/")) trimmed else "models/$trimmed"
    }

    /**
     * Encodes raw bytes to standard Base64 without line breaks.
     */
    fun encodeBase64(bytes: ByteArray): String =
        Base64.getEncoder().encodeToString(bytes)

    /**
     * Decodes Base64 payloads safely (tolerating MIME line wrapping if present).
     */
    fun decodeBase64(base64: String): ByteArray =
        Base64.getMimeDecoder().decode(base64)

    /**
     * Builds the initial `BidiGenerateContentSetup` handshake message that MUST be transmitted
     * immediately upon WebSocket open and acknowledged with `setupComplete` before sending
     * any `realtimeInput`.
     */
    fun buildSetupMessage(
        modelName: String = DEFAULT_MODEL,
        voiceName: String = DEFAULT_VOICE,
        systemInstruction: String = PassionToolRegistry.SYSTEM_INSTRUCTION,
        functionDeclarations: JsonArray = PassionToolRegistry.functionDeclarations(),
        resumptionHandle: String? = null
    ): String {
        val normalizedModel = normalizeModelName(modelName)
        val effectiveVoice = voiceName.trim().ifEmpty { DEFAULT_VOICE }
        val payload = buildJsonObject {
            putJsonObject("setup") {
                put("model", normalizedModel)
                putJsonObject("generationConfig") {
                    putJsonArray("responseModalities") {
                        add(JsonPrimitive("AUDIO"))
                    }
                    putJsonObject("speechConfig") {
                        putJsonObject("voiceConfig") {
                            putJsonObject("prebuiltVoiceConfig") {
                                put("voiceName", effectiveVoice)
                            }
                        }
                    }
                }
                putJsonObject("inputAudioTranscription") {}
                putJsonObject("outputAudioTranscription") {}
                putJsonObject("sessionResumption") {
                    if (!resumptionHandle.isNullOrBlank()) {
                        put("handle", resumptionHandle.trim())
                    }
                }
                if (systemInstruction.isNotBlank()) {
                    putJsonObject("systemInstruction") {
                        putJsonArray("parts") {
                            add(
                                buildJsonObject {
                                    put("text", systemInstruction)
                                }
                            )
                        }
                    }
                }
                if (functionDeclarations.isNotEmpty()) {
                    putJsonArray("tools") {
                        add(
                            buildJsonObject {
                                put("functionDeclarations", functionDeclarations)
                            }
                        )
                    }
                }
            }
        }
        return payload.toString()
    }

    /**
     * Builds a `realtimeInput` message carrying 16 kHz mono PCM16 audio encoded as Base64.
     */
    fun buildAudioInputMessage(pcm16kBase64: String): String {
        val payload = buildJsonObject {
            putJsonObject("realtimeInput") {
                putJsonObject("audio") {
                    put("data", pcm16kBase64)
                    put("mimeType", INPUT_AUDIO_MIME_TYPE)
                }
            }
        }
        return payload.toString()
    }

    /**
     * Convenience overload encoding raw 16 kHz PCM16 bytes into a `realtimeInput.audio` frame.
     */
    fun buildAudioInputMessage(pcm16kBytes: ByteArray): String =
        buildAudioInputMessage(encodeBase64(pcm16kBytes))

    /**
     * Builds a `realtimeInput` message carrying a JPEG screen capture frame encoded as Base64.
     */
    fun buildVideoFrameMessage(jpegBase64: String): String {
        val payload = buildJsonObject {
            putJsonObject("realtimeInput") {
                putJsonObject("video") {
                    put("data", jpegBase64)
                    put("mimeType", VIDEO_FRAME_MIME_TYPE)
                }
            }
        }
        return payload.toString()
    }

    /**
     * Convenience overload encoding raw JPEG bytes into a `realtimeInput.video` frame.
     */
    fun buildVideoFrameMessage(jpegBytes: ByteArray): String =
        buildVideoFrameMessage(encodeBase64(jpegBytes))

    /**
     * Builds a `realtimeInput` text command message.
     */
    fun buildTextInputMessage(text: String): String {
        val payload = buildJsonObject {
            putJsonObject("realtimeInput") {
                put("text", text)
            }
        }
        return payload.toString()
    }

    /**
     * Builds a `toolResponse` message returning one or more function execution results to Gemini Live.
     */
    fun buildToolResponseMessage(responses: List<FunctionResponsePayload>): String {
        val payload = buildJsonObject {
            putJsonObject("toolResponse") {
                putJsonArray("functionResponses") {
                    for (item in responses) {
                        add(
                            buildJsonObject {
                                put("id", item.id)
                                put("name", item.name)
                                put("response", item.response)
                            }
                        )
                    }
                }
            }
        }
        return payload.toString()
    }

    /**
     * Parses a raw JSON server message from `BidiGenerateContent` into an ordered list of
     * [GeminiServerEvent]s so compound `serverContent` envelopes (e.g., audio + transcription +
     * `turnComplete`) never lose any event.
     */
    fun parseServerMessage(rawJson: String): List<GeminiServerEvent> {
        val root = try {
            json.parseToJsonElement(rawJson) as? JsonObject
        } catch (_: Exception) {
            return listOf(GeminiServerEvent.Unknown("malformed_json"))
        } ?: return listOf(GeminiServerEvent.Unknown("non_object_json"))

        val events = mutableListOf<GeminiServerEvent>()

        if (root.containsKey("setupComplete")) {
            events += GeminiServerEvent.SetupComplete
        }

        (root["serverContent"] as? JsonObject)?.let { serverContent ->
            parseServerContent(serverContent, events)
        }

        (root["toolCall"] as? JsonObject)?.let { toolCallObj ->
            val callsArray = toolCallObj["functionCalls"] as? JsonArray
            val parsedCalls = callsArray?.mapNotNull { elem ->
                val callObj = elem as? JsonObject ?: return@mapNotNull null
                val name = (callObj["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val id = (callObj["id"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val argsObj = callObj["args"] as? JsonObject
                GeminiFunctionCall(
                    id = id,
                    name = name,
                    args = argsObj?.toMap() ?: emptyMap()
                )
            }.orEmpty()
            if (parsedCalls.isNotEmpty()) {
                events += GeminiServerEvent.ToolCall(parsedCalls)
            }
        }

        (root["toolCallCancellation"] as? JsonObject)?.let { cancelObj ->
            val ids = (cancelObj["ids"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?.filter { it.isNotBlank() }
                .orEmpty()
            if (ids.isNotEmpty()) {
                events += GeminiServerEvent.ToolCallCancellation(ids)
            }
        }

        (root["goAway"] as? JsonObject)?.let { goAwayObj ->
            val timeLeft = (goAwayObj["timeLeft"] as? JsonPrimitive)?.contentOrNull
            events += GeminiServerEvent.GoAway(timeLeft)
        }

        (root["sessionResumptionUpdate"] as? JsonObject)?.let { resumeObj ->
            val newHandle = (resumeObj["newHandle"] as? JsonPrimitive)?.contentOrNull
            val resumable = (resumeObj["resumable"] as? JsonPrimitive)?.booleanOrNull ?: false
            events += GeminiServerEvent.SessionResumptionUpdate(
                newHandle = newHandle,
                resumable = resumable
            )
        }

        if (events.isEmpty()) {
            val rawType = root.keys.joinToString(",").ifEmpty { "empty" }
            events += GeminiServerEvent.Unknown(rawType)
        }

        return events
    }

    private fun parseServerContent(
        serverContent: JsonObject,
        out: MutableList<GeminiServerEvent>
    ) {
        val interrupted = (serverContent["interrupted"] as? JsonPrimitive)?.booleanOrNull == true
        if (interrupted) {
            out += GeminiServerEvent.Interrupted
        }

        val modelTurn = serverContent["modelTurn"] as? JsonObject
        val parts = modelTurn?.get("parts") as? JsonArray
        parts?.forEach { partElem ->
            val partObj = partElem as? JsonObject ?: return@forEach
            val inlineData = partObj["inlineData"] as? JsonObject
            if (inlineData != null) {
                val mimeType = (inlineData["mimeType"] as? JsonPrimitive)?.contentOrNull
                    ?: OUTPUT_AUDIO_MIME_TYPE
                val base64Data = (inlineData["data"] as? JsonPrimitive)?.contentOrNull
                if (!base64Data.isNullOrEmpty() && mimeType.startsWith("audio/", ignoreCase = true)) {
                    val decoded = runCatching { decodeBase64(base64Data) }.getOrNull()
                    if (decoded != null && decoded.isNotEmpty()) {
                        out += GeminiServerEvent.AudioChunk(
                            pcm24kBytes = decoded,
                            mimeType = mimeType
                        )
                    }
                }
            }
        }

        val inputTranscription = serverContent["inputTranscription"] as? JsonObject
        val inputText = (inputTranscription?.get("text") as? JsonPrimitive)?.contentOrNull
        if (!inputText.isNullOrEmpty()) {
            out += GeminiServerEvent.InputTranscript(inputText)
        }

        val outputTranscription = serverContent["outputTranscription"] as? JsonObject
        val outputText = (outputTranscription?.get("text") as? JsonPrimitive)?.contentOrNull
        if (!outputText.isNullOrEmpty()) {
            out += GeminiServerEvent.OutputTranscript(outputText)
        }

        val turnComplete = (serverContent["turnComplete"] as? JsonPrimitive)?.booleanOrNull == true
        if (turnComplete) {
            out += GeminiServerEvent.TurnComplete
        }
    }
}
