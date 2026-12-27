package com.passiondrive.app.core

import android.content.Context
import com.passiondrive.app.core.contract.AudioIO
import com.passiondrive.app.core.contract.CredentialStore
import com.passiondrive.app.core.contract.DeviceController
import com.passiondrive.app.core.contract.OverlayController
import com.passiondrive.app.core.contract.SafetyPolicy
import com.passiondrive.app.core.contract.ScreenCaptureSource
import com.passiondrive.app.core.contract.SessionOrchestrator
import com.passiondrive.app.core.contract.SettingsStore
import com.passiondrive.app.core.settings.AppSettingsRepository
import com.passiondrive.app.telemetry.TelemetryClient

/**
 * Thread-safe application-scoped service locator holding shared module instances.
 *
 * Initialized once in [com.passiondrive.app.PassionDriveApp.onCreate]. Each feature module
 * registers its concrete implementation here so Android components (Activities, Services,
 * Quick Settings Tile, AppWidgetProvider) resolve contracts cleanly without tight coupling.
 */
object ServiceLocator {

    private val lock = Any()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var _settingsStore: SettingsStore? = null

    @Volatile
    private var _credentialStore: CredentialStore? = null

    @Volatile
    private var _safetyPolicy: SafetyPolicy? = null

    @Volatile
    private var _deviceController: DeviceController? = null

    @Volatile
    private var _screenCaptureSource: ScreenCaptureSource? = null

    @Volatile
    private var _audioIO: AudioIO? = null

    @Volatile
    private var _overlayController: OverlayController? = null

    @Volatile
    private var _sessionOrchestrator: SessionOrchestrator? = null

    @Volatile
    private var _telemetryClient: TelemetryClient? = null

    val isInitialized: Boolean
        get() = appContext != null

    /**
     * Initializes core application context and default [SettingsStore]. Idempotent.
     */
    fun init(context: Context) {
        synchronized(lock) {
            val applicationContext = context.applicationContext
            appContext = applicationContext
            if (_settingsStore == null) {
                _settingsStore = AppSettingsRepository(applicationContext)
            }
        }
    }

    fun requireContext(): Context =
        appContext ?: error("ServiceLocator.init(context) must be called before accessing context.")

    val settingsStore: SettingsStore
        get() = _settingsStore
            ?: error("SettingsStore not initialized. Call ServiceLocator.init(context) first.")

    val credentialStore: CredentialStore?
        get() = _credentialStore

    val safetyPolicy: SafetyPolicy?
        get() = _safetyPolicy

    val deviceController: DeviceController?
        get() = _deviceController

    val screenCaptureSource: ScreenCaptureSource?
        get() = _screenCaptureSource

    val audioIO: AudioIO?
        get() = _audioIO

    val overlayController: OverlayController?
        get() = _overlayController

    val sessionOrchestrator: SessionOrchestrator?
        get() = _sessionOrchestrator

    val telemetryClient: TelemetryClient?
        get() = _telemetryClient

    fun requireCredentialStore(): CredentialStore =
        _credentialStore ?: error("CredentialStore has not been registered in ServiceLocator.")

    fun requireSafetyPolicy(): SafetyPolicy =
        _safetyPolicy ?: error("SafetyPolicy has not been registered in ServiceLocator.")

    fun requireDeviceController(): DeviceController =
        _deviceController ?: error("DeviceController has not been registered in ServiceLocator.")

    fun requireScreenCaptureSource(): ScreenCaptureSource =
        _screenCaptureSource ?: error("ScreenCaptureSource has not been registered in ServiceLocator.")

    fun requireAudioIO(): AudioIO =
        _audioIO ?: error("AudioIO has not been registered in ServiceLocator.")

    fun requireOverlayController(): OverlayController =
        _overlayController ?: error("OverlayController has not been registered in ServiceLocator.")

    fun requireSessionOrchestrator(): SessionOrchestrator =
        _sessionOrchestrator ?: error("SessionOrchestrator has not been registered in ServiceLocator.")

    fun registerSettingsStore(store: SettingsStore) {
        synchronized(lock) { _settingsStore = store }
    }

    fun registerCredentialStore(store: CredentialStore) {
        synchronized(lock) { _credentialStore = store }
    }

    fun registerSafetyPolicy(policy: SafetyPolicy) {
        synchronized(lock) { _safetyPolicy = policy }
    }

    fun registerDeviceController(controller: DeviceController) {
        synchronized(lock) { _deviceController = controller }
    }

    fun registerScreenCaptureSource(source: ScreenCaptureSource) {
        synchronized(lock) { _screenCaptureSource = source }
    }

    fun registerAudioIO(audioIO: AudioIO) {
        synchronized(lock) { _audioIO = audioIO }
    }

    fun registerOverlayController(controller: OverlayController) {
        synchronized(lock) { _overlayController = controller }
    }

    fun registerSessionOrchestrator(orchestrator: SessionOrchestrator) {
        synchronized(lock) { _sessionOrchestrator = orchestrator }
    }

    fun registerTelemetryClient(client: TelemetryClient) {
        synchronized(lock) { _telemetryClient = client }
    }

    /**
     * Resets all registered services. Intended strictly for unit/instrumentation tests.
     */
    fun resetForTesting() {
        synchronized(lock) {
            appContext = null
            _settingsStore = null
            _credentialStore = null
            _safetyPolicy = null
            _deviceController = null
            _screenCaptureSource = null
            _audioIO = null
            _overlayController = null
            _sessionOrchestrator = null
            _telemetryClient = null
        }
    }
}
