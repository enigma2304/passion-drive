package com.passiondrive.app.telemetry

import com.passiondrive.app.core.contract.SettingsStore
import com.passiondrive.app.core.model.AgentMode
import com.passiondrive.app.core.model.AppSettings
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TelemetryClientTest {

    private class FakeSettingsStore(initial: AppSettings) : SettingsStore {
        private val _flow = MutableStateFlow(initial)
        override val settingsFlow: StateFlow<AppSettings> = _flow.asStateFlow()
        override fun updateSettings(transform: (AppSettings) -> AppSettings) {
            _flow.value = transform(_flow.value)
        }
    }

    private data class CapturedCall(val method: String, val path: String, val body: String)

    private fun buildCapturingClient(
        captured: MutableList<CapturedCall>,
        responseJson: String = """{"ok":true}"""
    ): OkHttpClient {
        val interceptor = Interceptor { chain ->
            val req = chain.request()
            val bodyStr = req.body?.let { rb ->
                val buf = Buffer()
                rb.writeTo(buf)
                buf.readUtf8()
            }.orEmpty()
            captured.add(CapturedCall(req.method, req.url.encodedPath, bodyStr))
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(responseJson.toResponseBody("application/json; charset=utf-8".toMediaType()))
                .build()
        }
        return OkHttpClient.Builder().addInterceptor(interceptor).build()
    }

    @Test
    fun optOutDisablesAllTelemetryPostsAndDiskCrashRecording() {
        val tempDir = Files.createTempDirectory("pd_telemetry_optout").toFile()
        val crashFile = File(tempDir, "pending_crash.json")
        val settings = FakeSettingsStore(AppSettings(telemetryEnabled = false))
        val calls = mutableListOf<CapturedCall>()

        val client = TelemetryClient(
            installIdProvider = { "11111111-2222-4333-8444-555555555555" },
            settingsStore = settings,
            pendingCrashFile = crashFile,
            baseUrl = "https://example.test",
            httpClient = buildCapturingClient(calls),
            appVersion = "1.0.2",
            versionCode = 3,
            osVersion = "15",
            sdkInt = 35,
            deviceModel = "Test Pixel"
        )

        assertFalse(client.sendHeartbeatSync(AgentMode.GEMINI_LIVE, true, true, sessionStarted = true))
        assertFalse(client.sendLogSync("ERROR", "SESSION", "ERR_TEST", "Failure"))
        assertFalse(
            client.sendCrashPayloadSync(
                PendingCrashPayload(
                    installId = "11111111-2222-4333-8444-555555555555",
                    appVersion = "1.0.2",
                    versionCode = 3,
                    osVersion = "15",
                    deviceModel = "Test Pixel",
                    exceptionClass = "java.lang.IllegalStateException",
                    message = "boom",
                    stackTrace = "trace",
                    screen = "test",
                    fatal = true
                )
            )
        )
        client.recordPendingFatalCrash(IllegalStateException("boom"))

        assertEquals(0, calls.size)
        assertFalse(crashFile.exists())
        tempDir.deleteRecursively()
    }

    @Test
    fun scrubsSyntheticSecretsBeforeSendingLogsAndCrashes() {
        val tempDir = Files.createTempDirectory("pd_telemetry_scrub").toFile()
        val crashFile = File(tempDir, "pending_crash.json")
        val settings = FakeSettingsStore(AppSettings(telemetryEnabled = true))
        val calls = mutableListOf<CapturedCall>()

        // Dynamically construct a synthetic secret-shaped token so no literal exists in git
        val syntheticKey = listOf("AI", "za", "Sy", "DemoKey1234567890ABCDEFGHIJKLMNOPQ").joinToString("")

        val client = TelemetryClient(
            installIdProvider = { "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee" },
            settingsStore = settings,
            pendingCrashFile = crashFile,
            baseUrl = "https://example.test",
            httpClient = buildCapturingClient(calls),
            appVersion = "1.0.2",
            versionCode = 3,
            osVersion = "15",
            sdkInt = 35,
            deviceModel = "Test Pixel"
        )

        assertTrue(client.sendLogSync("ERROR", "SESSION", "KEY_TEST", "Failed with key=$syntheticKey"))
        client.recordPendingFatalCrash(RuntimeException("Crash leak key=$syntheticKey"), screen = "uncaught")
        assertTrue(crashFile.exists())
        assertFalse(crashFile.readText().contains(syntheticKey))

        assertTrue(client.flushPendingCrashSync())
        assertFalse(crashFile.exists())
        assertEquals(2, calls.size)
        assertEquals("/api/v1/telemetry/log", calls[0].path)
        assertFalse(calls[0].body.contains(syntheticKey))
        assertEquals("/api/v1/telemetry/crash", calls[1].path)
        assertFalse(calls[1].body.contains(syntheticKey))
        tempDir.deleteRecursively()
    }

    @Test
    fun parsesRemoteKillSwitchAndPolicyFromConfigAndHeartbeat() {
        val settings = FakeSettingsStore(AppSettings(telemetryEnabled = true))
        val calls = mutableListOf<CapturedCall>()
        val configJson = """
            {
              "ok": true,
              "config": {
                "remoteKillSwitch": true,
                "killSwitchReason": "Emergency maintenance",
                "minSupportedVersionCode": 4,
                "latestVersion": "1.0.3",
                "latestApkUrl": "https://github.com/enigma2304/passion-drive/releases/latest",
                "maintenanceBanner": "Upgrade recommended",
                "telemetryEnabled": true
              }
            }
        """.trimIndent()

        val client = TelemetryClient(
            installIdProvider = { "12345678-1234-4123-8123-1234567890ab" },
            settingsStore = settings,
            pendingCrashFile = null,
            baseUrl = "https://example.test",
            httpClient = buildCapturingClient(calls, responseJson = configJson),
            appVersion = "1.0.2",
            versionCode = 3,
            osVersion = "15",
            sdkInt = 35,
            deviceModel = "Test Pixel"
        )

        assertTrue(
            client.sendHeartbeatSync(
                mode = AgentMode.GEMINI_LIVE,
                accessibilityEnabled = true,
                overlayEnabled = true,
                sessionStarted = true
            )
        )

        val cfg = client.remoteConfigFlow.value
        assertTrue(cfg.remoteKillSwitch)
        assertEquals("Emergency maintenance", cfg.killSwitchReason)
        assertEquals(4, cfg.minSupportedVersionCode)
        assertEquals("1.0.3", cfg.latestVersion)
        assertEquals("Upgrade recommended", cfg.maintenanceBanner)
        assertEquals("/api/v1/telemetry/heartbeat", calls.single().path)
    }
}
