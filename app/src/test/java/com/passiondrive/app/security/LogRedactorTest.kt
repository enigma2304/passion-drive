package com.passiondrive.app.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogRedactorTest {

    @Test
    fun maskApiKey_handlesNullBlankShortAndStandardKeys() {
        assertEquals("", LogRedactor.maskApiKey(null))
        assertEquals("", LogRedactor.maskApiKey(""))
        assertEquals("", LogRedactor.maskApiKey("    "))

        assertEquals("••••••", LogRedactor.maskApiKey("short"))
        assertEquals("••••••", LogRedactor.maskApiKey("1234567"))

        val syntheticKey = listOf("AI", "za", "Sy", "A1b2C3d4E5f6G7h8I9j0K1l2M3n4O59xQ").joinToString("")
        val masked = LogRedactor.maskApiKey("  $syntheticKey  ")
        assertEquals("AIza••••••9xQ", masked)
        assertFalse(masked.contains("SyA1b2"))
    }

    @Test
    fun redactUrl_redactsAllSensitiveQueryParamsAndPreservesOthers() {
        val syntheticQueryKey = listOf("AI", "za", "Sy", "UnitTestQueryKey00000000000000").joinToString("")
        val rawUrl =
            "wss://generativelanguage.googleapis.com/ws/BidiGenerateContent" +
                "?key=$syntheticQueryKey&model=gemini-live-1&token=tok_998877&access_token=acc_1122#frag"

        val redacted = LogRedactor.redactUrl(rawUrl)

        assertTrue(redacted.contains("?key=[REDACTED]"))
        assertTrue(redacted.contains("&model=gemini-live-1"))
        assertTrue(redacted.contains("&token=[REDACTED]"))
        assertTrue(redacted.contains("&access_token=[REDACTED]"))
        assertTrue(redacted.endsWith("#frag"))
        assertFalse(redacted.contains(syntheticQueryKey))
        assertFalse(redacted.contains("tok_998877"))
        assertFalse(redacted.contains("acc_1122"))
    }

    @Test
    fun redactUrl_redactsApiKeySecretAndAuthParamsCaseInsensitively() {
        val url = "https://example.com/api?API_KEY=my_secret_1&apikey=my_secret_2&secret=top_secret&auth=auth_val"
        val redacted = LogRedactor.redactUrl(url)

        assertEquals(
            "https://example.com/api?API_KEY=[REDACTED]&apikey=[REDACTED]&secret=[REDACTED]&auth=[REDACTED]",
            redacted
        )
    }

    @Test
    fun redactSensitiveText_masksStandaloneGoogleApiKeys() {
        val syntheticKey = listOf("AI", "za", "Sy", "UnitTestStandalone0000000000000").joinToString("")
        val raw = "WebSocket handshake failed for $syntheticKey at line 42"
        val redacted = LogRedactor.redactSensitiveText(raw)

        assertEquals("WebSocket handshake failed for [REDACTED_API_KEY] at line 42", redacted)
        assertFalse(redacted.contains("UnitTestStandalone"))
    }

    @Test
    fun redactSensitiveText_redactsBearerAndGoogApiKeyHeaders() {
        val syntheticBearer = listOf("test", "Bearer", "Token", ".payload.sig").joinToString("")
        val syntheticHeaderKey = listOf("AI", "za", "Sy", "UnitTestHeader0000000000000000").joinToString("")
        val raw = "Headers: Authorization: Bearer $syntheticBearer, x-goog-api-key: $syntheticHeaderKey"
        val redacted = LogRedactor.redactSensitiveText(raw)

        assertTrue(redacted.contains("Authorization: Bearer [REDACTED]"))
        assertTrue(redacted.contains("x-goog-api-key: [REDACTED]"))
        assertFalse(redacted.contains(syntheticBearer))
        assertFalse(redacted.contains("UnitTestHeader"))
    }

    @Test
    fun redactSensitiveText_handlesEmptyAndNonSensitiveTextUnchanged() {
        assertEquals("", LogRedactor.redactSensitiveText(""))
        val benign = "Connected to Gemini Live session on com.android.chrome"
        assertEquals(benign, LogRedactor.redactSensitiveText(benign))
    }
}
