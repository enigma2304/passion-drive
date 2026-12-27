package com.passiondrive.app.telemetry

import android.content.Context
import android.os.Build
import android.util.Log
import com.passiondrive.app.BuildConfig
import com.passiondrive.app.core.contract.SettingsStore
import com.passiondrive.app.core.model.AgentMode
import com.passiondrive.app.security.LogRedactor
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Opt-in, strictly zero-PII telemetry, crash-reporting, and remote runtime policy client
 * communicating with the Passion Drive Super Admin backend.
 *
 * Privacy guarantees:
 * - Uses only a randomly generated per-install UUID (no Android ID, IMEI, email, or phone number).
 * - Scrubs all outgoing messages and stack traces via [LogRedactor] before transmission.
 * - Never transmits screenshots, UI trees, accessibility content, API keys, or voice transcripts.
 * - Respects [com.passiondrive.app.core.model.AppSettings.telemetryEnabled]; when disabled,
 *   all outbound telemetry POSTs are complete no-ops.
 */
class TelemetryClient(
    private val installIdProvider: () -> String,
    private val settingsStore: SettingsStore,
    private val pendingCrashFile: File?,
    private val baseUrl: String = BuildConfig.TELEMETRY_BASE_URL,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val appVersion: String = BuildConfig.VERSION_NAME,
    private val versionCode: Int = BuildConfig.VERSION_CODE,
    private val osVersion: String = Build.VERSION.RELEASE ?: "unknown",
    private val sdkInt: Int = Build.VERSION.SDK_INT,
    private val deviceModel: String = buildDeviceModel()
) {

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _remoteConfigFlow = MutableStateFlow(RemoteRuntimeConfig())
    val remoteConfigFlow: StateFlow<RemoteRuntimeConfig> = _remoteConfigFlow.asStateFlow()

    val installId: String
        get() = installIdProvider()

    private val normalizedBaseUrl: String
        get() = baseUrl.trim().trimEnd('/')

    private fun isLocalTelemetryEnabled(): Boolean =
        settingsStore.settingsFlow.value.telemetryEnabled

    /**
     * Fetches public runtime policy (remote kill switch, minimum version, maintenance banner)
     * without sending any device identifiers.
     */
    fun refreshRemoteConfigAsync() {
        scope.launch { fetchRemoteConfigSync() }
    }

    fun fetchRemoteConfigSync(): RemoteRuntimeConfig? {
        val url = "$normalizedBaseUrl/api/v1/config"
        val req = Request.Builder().url(url).get().build()
        return runCatching {
            httpClient.newCall(req).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val raw = response.body?.string().orEmpty()
                parseRemoteConfig(raw)?.also { _remoteConfigFlow.value = it }
            }
        }.onFailure { err ->
            Log.w(TAG, "Remote config fetch skipped: ${LogRedactor.redactSensitiveText(err.message ?: "")}")
        }.getOrNull()
    }

    /**
     * Sends an anonymized install heartbeat and updates [remoteConfigFlow] from the response.
     * No-op when user has disabled diagnostics in Settings.
     */
    fun sendHeartbeatAsync(
        mode: AgentMode,
        accessibilityEnabled: Boolean,
        overlayEnabled: Boolean,
        sessionStarted: Boolean = false,
        sessionDurationSec: Int = 0
    ) {
        if (!isLocalTelemetryEnabled()) {
            refreshRemoteConfigAsync()
            return
        }
        scope.launch {
            sendHeartbeatSync(
                mode = mode,
                accessibilityEnabled = accessibilityEnabled,
                overlayEnabled = overlayEnabled,
                sessionStarted = sessionStarted,
                sessionDurationSec = sessionDurationSec
            )
        }
    }

    fun sendHeartbeatSync(
        mode: AgentMode,
        accessibilityEnabled: Boolean,
        overlayEnabled: Boolean,
        sessionStarted: Boolean = false,
        sessionDurationSec: Int = 0
    ): Boolean {
        if (!isLocalTelemetryEnabled()) return false

        val payload = buildJsonObject {
            put("installId", installId)
            put("appVersion", appVersion)
            put("versionCode", versionCode)
            put("osVersion", osVersion)
            put("sdkInt", sdkInt)
            put("deviceModel", deviceModel)
            put("mode", mode.name)
            put("accessibilityEnabled", accessibilityEnabled)
            put("overlayEnabled", overlayEnabled)
            put("sessionStarted", sessionStarted)
            put("sessionDurationSec", sessionDurationSec.coerceAtLeast(0))
        }.toString()

        val req = Request.Builder()
            .url("$normalizedBaseUrl/api/v1/telemetry/heartbeat")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return runCatching {
            httpClient.newCall(req).execute().use { response ->
                if (!response.isSuccessful) return@use false
                val body = response.body?.string().orEmpty()
                parseEmbeddedConfig(body)?.let { _remoteConfigFlow.value = it }
                true
            }
        }.onFailure { err ->
            Log.w(TAG, "Heartbeat failed: ${LogRedactor.redactSensitiveText(err.message ?: "")}")
        }.getOrDefault(false)
    }

    /**
     * Sends a redacted diagnostic event (`INFO`, `WARN`, `ERROR`).
     * Never includes screenshots, UI trees, transcripts, or credentials.
     */
    fun sendLogAsync(
        level: String,
        category: String,
        code: String,
        message: String
    ) {
        if (!isLocalTelemetryEnabled()) return
        if (!_remoteConfigFlow.value.telemetryEnabled) return
        scope.launch {
            sendLogSync(level, category, code, message)
        }
    }

    fun sendLogSync(
        level: String,
        category: String,
        code: String,
        message: String
    ): Boolean {
        if (!isLocalTelemetryEnabled()) return false
        val safeMessage = LogRedactor.redactSensitiveText(message).take(400)
        val payload = buildJsonObject {
            put("installId", installId)
            put("level", level.uppercase())
            put("category", category.uppercase())
            put("code", code.take(64))
            put("message", safeMessage)
            put("appVersion", appVersion)
            put("versionCode", versionCode)
        }.toString()

        val req = Request.Builder()
            .url("$normalizedBaseUrl/api/v1/telemetry/log")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return runCatching {
            httpClient.newCall(req).execute().use { it.isSuccessful }
        }.onFailure { err ->
            Log.w(TAG, "Diagnostic log failed: ${LogRedactor.redactSensitiveText(err.message ?: "")}")
        }.getOrDefault(false)
    }

    /**
     * Reports a redacted non-fatal or fatal crash payload to the Super Admin backend.
     */
    fun sendCrashAsync(
        exceptionClass: String,
        message: String,
        stackTrace: String,
        screen: String = "runtime",
        fatal: Boolean = false
    ) {
        if (!isLocalTelemetryEnabled()) return
        scope.launch {
            sendCrashPayloadSync(
                PendingCrashPayload(
                    installId = installId,
                    appVersion = appVersion,
                    versionCode = versionCode,
                    osVersion = osVersion,
                    deviceModel = deviceModel,
                    exceptionClass = exceptionClass.take(160),
                    message = LogRedactor.redactSensitiveText(message).take(500),
                    stackTrace = LogRedactor.redactSensitiveText(stackTrace).take(8000),
                    screen = screen.take(80),
                    fatal = fatal
                )
            )
        }
    }

    fun sendCrashPayloadSync(crash: PendingCrashPayload): Boolean {
        if (!isLocalTelemetryEnabled()) return false
        val payload = buildJsonObject {
            put("installId", crash.installId)
            put("appVersion", crash.appVersion)
            put("versionCode", crash.versionCode)
            put("osVersion", crash.osVersion)
            put("deviceModel", crash.deviceModel)
            put("exceptionClass", crash.exceptionClass.take(160))
            put("message", LogRedactor.redactSensitiveText(crash.message).take(500))
            put("stackTrace", LogRedactor.redactSensitiveText(crash.stackTrace).take(8000))
            put("screen", crash.screen.take(80))
            put("fatal", crash.fatal)
        }.toString()

        val req = Request.Builder()
            .url("$normalizedBaseUrl/api/v1/telemetry/crash")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return runCatching {
            httpClient.newCall(req).execute().use { it.isSuccessful }
        }.onFailure { err ->
            Log.w(TAG, "Crash report upload failed: ${LogRedactor.redactSensitiveText(err.message ?: "")}")
        }.getOrDefault(false)
    }

    /**
     * Persists a fatal crash payload synchronously to disk during uncaught exception handling.
     */
    fun recordPendingFatalCrash(throwable: Throwable, screen: String = "uncaught") {
        val target = pendingCrashFile ?: return
        if (!isLocalTelemetryEnabled()) return
        runCatching {
            val payload = PendingCrashPayload(
                installId = installId,
                appVersion = appVersion,
                versionCode = versionCode,
                osVersion = osVersion,
                deviceModel = deviceModel,
                exceptionClass = throwable.javaClass.name.take(160),
                message = LogRedactor.redactSensitiveText(throwable.message.orEmpty()).take(500),
                stackTrace = LogRedactor.redactSensitiveText(throwable.stackTraceToString()).take(8000),
                screen = screen.take(80),
                fatal = true
            )
            target.writeText(json.encodeToString(PendingCrashPayload.serializer(), payload))
        }
    }

    /**
     * Flushes any previously recorded fatal crash file asynchronously on app startup.
     */
    fun flushPendingCrashAsync() {
        val target = pendingCrashFile ?: return
        if (!target.isFile) return
        if (!isLocalTelemetryEnabled()) {
            runCatching { target.delete() }
            return
        }
        scope.launch {
            flushPendingCrashSync()
        }
    }

    fun flushPendingCrashSync(): Boolean {
        val target = pendingCrashFile ?: return false
        if (!target.isFile) return false
        if (!isLocalTelemetryEnabled()) {
            runCatching { target.delete() }
            return false
        }
        val payload = runCatching {
            json.decodeFromString(PendingCrashPayload.serializer(), target.readText())
        }.getOrNull()
        if (payload == null) {
            runCatching { target.delete() }
            return false
        }
        val sent = sendCrashPayloadSync(payload)
        if (sent) {
            runCatching { target.delete() }
        }
        return sent
    }

    private fun parseEmbeddedConfig(rawJson: String): RemoteRuntimeConfig? {
        return runCatching {
            val root = json.parseToJsonElement(rawJson).jsonObject
            val cfgObj = root["config"]?.jsonObject ?: return null
            parseConfigObject(cfgObj)
        }.getOrNull()
    }

    private fun parseRemoteConfig(rawJson: String): RemoteRuntimeConfig? {
        return runCatching {
            val obj = json.parseToJsonElement(rawJson).jsonObject
            parseConfigObject(obj)
        }.getOrNull()
    }

    private fun parseConfigObject(obj: kotlinx.serialization.json.JsonObject): RemoteRuntimeConfig {
        return RemoteRuntimeConfig(
            remoteKillSwitch = obj["remoteKillSwitch"]?.jsonPrimitive?.booleanOrNull ?: false,
            killSwitchReason = obj["killSwitchReason"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            minSupportedVersionCode = obj["minSupportedVersionCode"]?.jsonPrimitive?.intOrNull ?: 1,
            latestVersion = obj["latestVersion"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            latestApkUrl = obj["latestApkUrl"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            maintenanceBanner = obj["maintenanceBanner"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            telemetryEnabled = obj["telemetryEnabled"]?.jsonPrimitive?.booleanOrNull ?: true
        )
    }

    companion object {
        private const val TAG = "TelemetryClient"
        private const val PREFS_NAME = "passion_drive_telemetry_prefs"
        private const val KEY_INSTALL_ID = "anonymous_install_id"
        private const val PENDING_CRASH_FILENAME = "pending_crash.json"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun create(context: Context, settingsStore: SettingsStore): TelemetryClient {
            val appCtx = context.applicationContext
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val idLock = Any()
            val installIdProvider: () -> String = {
                synchronized(idLock) {
                    val existing = prefs.getString(KEY_INSTALL_ID, null)?.trim()
                    if (!existing.isNullOrEmpty()) {
                        existing
                    } else {
                        val generated = UUID.randomUUID().toString()
                        prefs.edit().putString(KEY_INSTALL_ID, generated).apply()
                        generated
                    }
                }
            }
            val crashFile = File(appCtx.filesDir, PENDING_CRASH_FILENAME)
            return TelemetryClient(
                installIdProvider = installIdProvider,
                settingsStore = settingsStore,
                pendingCrashFile = crashFile
            )
        }

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .build()

        private fun buildDeviceModel(): String {
            val manufacturer = Build.MANUFACTURER?.trim().orEmpty()
            val model = Build.MODEL?.trim().orEmpty()
            return when {
                model.isEmpty() && manufacturer.isEmpty() -> "Android"
                manufacturer.isEmpty() -> model
                model.startsWith(manufacturer, ignoreCase = true) -> model
                else -> "$manufacturer $model"
            }.take(80)
        }
    }
}
