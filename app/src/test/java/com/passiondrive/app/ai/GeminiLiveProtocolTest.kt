package com.passiondrive.app.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiLiveProtocolTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun buildWebSocketUrl_andRedactApiKey_behaveSafely() {
        val fakeKey = listOf("AI", "za", "Sy", "ProtocolUnitTest000000000000000").joinToString("")
        val url = GeminiLiveProtocol.buildWebSocketUrl("  $fakeKey  ")
        assertTrue(url.startsWith("${GeminiLiveProtocol.WS_BASE_URL}?key="))
        assertTrue(url.contains(fakeKey))

        val redacted = GeminiLiveProtocol.redactApiKey("Failed connecting to $url with $fakeKey")
        assertFalse(redacted.contains(fakeKey))
        assertTrue(redacted.contains("?key=REDACTED"))
        assertTrue(redacted.contains("AIza***REDACTED***"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun buildWebSocketUrl_throwsOnBlankApiKey() {
        GeminiLiveProtocol.buildWebSocketUrl("   ")
    }

    @Test
    fun normalizeModelName_addsPrefixAndDefaults() {
        assertEquals("models/gemini-live-1", GeminiLiveProtocol.normalizeModelName(null))
        assertEquals("models/gemini-live-1", GeminiLiveProtocol.normalizeModelName("   "))
        assertEquals("models/gemini-live-1", GeminiLiveProtocol.normalizeModelName("gemini-live-1"))
        assertEquals("models/gemini-live-1", GeminiLiveProtocol.normalizeModelName("models/gemini-live-1"))
        assertEquals("models/gemini-2.5-flash", GeminiLiveProtocol.normalizeModelName("gemini-2.5-flash"))
    }

    @Test
    fun buildSetupMessage_containsAllRequiredFieldsAndTwelveTools() {
        val raw = GeminiLiveProtocol.buildSetupMessage(
            modelName = "gemini-live-1",
            voiceName = "Kore",
            resumptionHandle = "resume_handle_42"
        )
        val root = json.parseToJsonElement(raw).jsonObject
        val setup = root["setup"]?.jsonObject
        assertNotNull(setup)

        // Model name normalized
        assertEquals("models/gemini-live-1", setup!!["model"]?.jsonPrimitive?.content)

        // Generation config: responseModalities = ["AUDIO"] + voice config
        val genConfig = setup["generationConfig"]!!.jsonObject
        val modalities = genConfig["responseModalities"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("AUDIO"), modalities)
        val voiceName = genConfig["speechConfig"]!!
            .jsonObject["voiceConfig"]!!
            .jsonObject["prebuiltVoiceConfig"]!!
            .jsonObject["voiceName"]!!
            .jsonPrimitive.content
        assertEquals("Kore", voiceName)

        // Input & output transcription enabled
        assertTrue(setup["inputAudioTranscription"] is JsonObject)
        assertTrue(setup["outputAudioTranscription"] is JsonObject)

        // Session resumption handle included
        val resumption = setup["sessionResumption"]!!.jsonObject
        assertEquals("resume_handle_42", resumption["handle"]?.jsonPrimitive?.content)

        // System instruction included
        val sysText = setup["systemInstruction"]!!
            .jsonObject["parts"]!!
            .jsonArray[0]
            .jsonObject["text"]!!
            .jsonPrimitive.content
        assertEquals(PassionToolRegistry.SYSTEM_INSTRUCTION, sysText)

        // All 12 functionDeclarations present
        val tools = setup["tools"]!!.jsonArray
        assertEquals(1, tools.size)
        val declarations = tools[0].jsonObject["functionDeclarations"]!!.jsonArray
        assertEquals(12, declarations.size)
        val names = declarations.map { it.jsonObject["name"]!!.jsonPrimitive.content }.toSet()
        assertEquals(PassionToolRegistry.ALL_TOOL_NAMES, names)
    }

    @Test
    fun buildSetupMessage_scrollDeclarationIncludesDistanceAndSpeedEnums() {
        val raw = GeminiLiveProtocol.buildSetupMessage()
        val declarations = json.parseToJsonElement(raw)
            .jsonObject["setup"]!!
            .jsonObject["tools"]!!
            .jsonArray[0]
            .jsonObject["functionDeclarations"]!!
            .jsonArray

        val scrollDecl = declarations.firstOrNull {
            it.jsonObject["name"]?.jsonPrimitive?.content == PassionToolRegistry.TOOL_SCROLL
        }?.jsonObject
        assertNotNull("Expected scroll tool declaration", scrollDecl)

        val params = scrollDecl!!["parameters"]!!.jsonObject
        val properties = params["properties"]!!.jsonObject

        val directionEnum = properties["direction"]!!.jsonObject["enum"]!!.jsonArray
            .map { it.jsonPrimitive.content }
        assertEquals(listOf("up", "down", "left", "right"), directionEnum)

        val distanceEnum = properties["distance"]!!.jsonObject["enum"]!!.jsonArray
            .map { it.jsonPrimitive.content }
        assertEquals(listOf("small", "medium", "large"), distanceEnum)

        val speedEnum = properties["speed"]!!.jsonObject["enum"]!!.jsonArray
            .map { it.jsonPrimitive.content }
        assertEquals(listOf("gentle", "normal", "fast"), speedEnum)

        val required = params["required"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("direction"), required)
    }

    @Test
    fun buildSetupMessage_withoutResumptionHandleOmitsHandleField() {
        val raw = GeminiLiveProtocol.buildSetupMessage(
            modelName = "",
            voiceName = "   ",
            resumptionHandle = null
        )
        val setup = json.parseToJsonElement(raw).jsonObject["setup"]!!.jsonObject
        assertEquals("models/gemini-live-1", setup["model"]!!.jsonPrimitive.content)

        val voiceName = setup["generationConfig"]!!
            .jsonObject["speechConfig"]!!
            .jsonObject["voiceConfig"]!!
            .jsonObject["prebuiltVoiceConfig"]!!
            .jsonObject["voiceName"]!!
            .jsonPrimitive.content
        assertEquals(GeminiLiveProtocol.DEFAULT_VOICE, voiceName)

        val resumption = setup["sessionResumption"]!!.jsonObject
        assertFalse(resumption.containsKey("handle"))
    }

    @Test
    fun buildAudioInputMessage_serializesPcm16kBase64Correctly() {
        val pcmBytes = byteArrayOf(0x01, 0x02, 0x7F, -128, 0x55, 0x00)
        val raw = GeminiLiveProtocol.buildAudioInputMessage(pcmBytes)
        val audio = json.parseToJsonElement(raw)
            .jsonObject["realtimeInput"]!!
            .jsonObject["audio"]!!
            .jsonObject

        assertEquals("audio/pcm;rate=16000", audio["mimeType"]?.jsonPrimitive?.content)
        val decoded = GeminiLiveProtocol.decodeBase64(audio["data"]!!.jsonPrimitive.content)
        assertArrayEquals(pcmBytes, decoded)
    }

    @Test
    fun buildVideoFrameMessage_serializesJpegBase64Correctly() {
        val jpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x10, 0x20)
        val raw = GeminiLiveProtocol.buildVideoFrameMessage(jpegBytes)
        val video = json.parseToJsonElement(raw)
            .jsonObject["realtimeInput"]!!
            .jsonObject["video"]!!
            .jsonObject

        assertEquals("image/jpeg", video["mimeType"]?.jsonPrimitive?.content)
        val decoded = GeminiLiveProtocol.decodeBase64(video["data"]!!.jsonPrimitive.content)
        assertArrayEquals(jpegBytes, decoded)
    }

    @Test
    fun buildTextInputMessage_serializesRealtimeText() {
        val raw = GeminiLiveProtocol.buildTextInputMessage("Open Settings and turn on Dark Theme")
        val text = json.parseToJsonElement(raw)
            .jsonObject["realtimeInput"]!!
            .jsonObject["text"]!!
            .jsonPrimitive.content

        assertEquals("Open Settings and turn on Dark Theme", text)
    }

    @Test
    fun buildToolResponseMessage_serializesMultipleFunctionResponses() {
        val responses = listOf(
            FunctionResponsePayload(
                id = "call-1",
                name = "tap",
                response = buildJsonObject {
                    put("success", true)
                    put("message", "Tapped (500, 500)")
                }
            ),
            FunctionResponsePayload(
                id = "call-2",
                name = "annotate_screen",
                response = buildJsonObject {
                    put("success", true)
                    put("shape", "circle")
                }
            )
        )
        val raw = GeminiLiveProtocol.buildToolResponseMessage(responses)
        val arr = json.parseToJsonElement(raw)
            .jsonObject["toolResponse"]!!
            .jsonObject["functionResponses"]!!
            .jsonArray

        assertEquals(2, arr.size)
        val first = arr[0].jsonObject
        assertEquals("call-1", first["id"]?.jsonPrimitive?.content)
        assertEquals("tap", first["name"]?.jsonPrimitive?.content)
        assertEquals("true", first["response"]!!.jsonObject["success"]?.jsonPrimitive?.content)

        val second = arr[1].jsonObject
        assertEquals("call-2", second["id"]?.jsonPrimitive?.content)
        assertEquals("annotate_screen", second["name"]?.jsonPrimitive?.content)
        assertEquals("circle", second["response"]!!.jsonObject["shape"]?.jsonPrimitive?.content)
    }

    @Test
    fun parseServerMessage_parsesSetupComplete() {
        val events = GeminiLiveProtocol.parseServerMessage("""{"setupComplete":{}}""")
        assertEquals(listOf(GeminiServerEvent.SetupComplete), events)
    }

    @Test
    fun parseServerMessage_parsesCompoundServerContentInOrder() {
        val audioBytes = byteArrayOf(10, 20, 30, 40, -10, -20)
        val b64 = GeminiLiveProtocol.encodeBase64(audioBytes)
        val payload = """
            {
              "serverContent": {
                "modelTurn": {
                  "parts": [
                    {
                      "inlineData": {
                        "mimeType": "audio/pcm;rate=24000",
                        "data": "$b64"
                      }
                    }
                  ]
                },
                "outputTranscription": {
                  "text": "Opening Settings now."
                },
                "turnComplete": true
              }
            }
        """.trimIndent()

        val events = GeminiLiveProtocol.parseServerMessage(payload)
        assertEquals(3, events.size)

        val chunk = events[0] as GeminiServerEvent.AudioChunk
        assertEquals("audio/pcm;rate=24000", chunk.mimeType)
        assertArrayEquals(audioBytes, chunk.pcm24kBytes)

        assertEquals(GeminiServerEvent.OutputTranscript("Opening Settings now."), events[1])
        assertEquals(GeminiServerEvent.TurnComplete, events[2])
    }

    @Test
    fun parseServerMessage_parsesInputTranscriptionAndInterrupted() {
        val inputEvents = GeminiLiveProtocol.parseServerMessage(
            """{"serverContent":{"inputTranscription":{"text":"scroll down please"}}}"""
        )
        assertEquals(listOf(GeminiServerEvent.InputTranscript("scroll down please")), inputEvents)

        val interruptedEvents = GeminiLiveProtocol.parseServerMessage(
            """{"serverContent":{"interrupted":true}}"""
        )
        assertEquals(listOf(GeminiServerEvent.Interrupted), interruptedEvents)
    }

    @Test
    fun parseServerMessage_parsesMultipleToolCallsAndTypedArgs() {
        val payload = """
            {
              "toolCall": {
                "functionCalls": [
                  {
                    "id": "fc_1",
                    "name": "tap",
                    "args": { "x": 512, "y": 240.6, "target_label": "Search" }
                  },
                  {
                    "id": "fc_2",
                    "name": "type_text",
                    "args": { "text": "weather", "submit": true }
                  }
                ]
              }
            }
        """.trimIndent()

        val events = GeminiLiveProtocol.parseServerMessage(payload)
        assertEquals(1, events.size)
        val toolCall = events[0] as GeminiServerEvent.ToolCall
        assertEquals(2, toolCall.calls.size)

        val tap = toolCall.calls[0]
        assertEquals("fc_1", tap.id)
        assertEquals("tap", tap.name)
        assertEquals(512, tap.intArg("x"))
        assertEquals(241, tap.intArg("y"))
        assertEquals("Search", tap.stringArg("target_label"))
        assertNull(tap.intArg("missing"))
        assertEquals(
            mapOf("x" to "512", "y" to "240.6", "target_label" to "Search"),
            tap.toStringArgsMap()
        )

        val typeText = toolCall.calls[1]
        assertEquals("fc_2", typeText.id)
        assertEquals("type_text", typeText.name)
        assertEquals("weather", typeText.stringArg("text"))
        assertEquals(true, typeText.booleanArg("submit"))
    }

    @Test
    fun parseServerMessage_parsesCancellationGoAwayAndSessionResumption() {
        val cancelEvents = GeminiLiveProtocol.parseServerMessage(
            """{"toolCallCancellation":{"ids":["fc_1","fc_2"]}}"""
        )
        assertEquals(
            listOf(GeminiServerEvent.ToolCallCancellation(listOf("fc_1", "fc_2"))),
            cancelEvents
        )

        val goAwayEvents = GeminiLiveProtocol.parseServerMessage(
            """{"goAway":{"timeLeft":"30s"}}"""
        )
        assertEquals(listOf(GeminiServerEvent.GoAway("30s")), goAwayEvents)

        val resumeEvents = GeminiLiveProtocol.parseServerMessage(
            """{"sessionResumptionUpdate":{"newHandle":"tok_abc123","resumable":true}}"""
        )
        assertEquals(
            listOf(GeminiServerEvent.SessionResumptionUpdate("tok_abc123", resumable = true)),
            resumeEvents
        )
    }

    @Test
    fun parseServerMessage_handlesMalformedEmptyAndUnknownPayloadsSafely() {
        assertEquals(
            listOf(GeminiServerEvent.Unknown("malformed_json")),
            GeminiLiveProtocol.parseServerMessage("{not valid json")
        )
        assertEquals(
            listOf(GeminiServerEvent.Unknown("non_object_json")),
            GeminiLiveProtocol.parseServerMessage("[1, 2, 3]")
        )
        assertEquals(
            listOf(GeminiServerEvent.Unknown("empty")),
            GeminiLiveProtocol.parseServerMessage("{}")
        )
        assertEquals(
            listOf(GeminiServerEvent.Unknown("usageMetadata")),
            GeminiLiveProtocol.parseServerMessage("""{"usageMetadata":{"totalTokenCount":42}}""")
        )
    }
}
