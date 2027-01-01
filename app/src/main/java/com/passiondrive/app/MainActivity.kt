package com.passiondrive.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.passiondrive.app.core.ServiceLocator
import com.passiondrive.app.core.model.AgentMode
import com.passiondrive.app.platform.PassionDriveForegroundService
import com.passiondrive.app.ui.MainViewModel
import com.passiondrive.app.ui.PermissionChecker
import com.passiondrive.app.ui.components.AccessibilityDisclosureDialog
import com.passiondrive.app.ui.components.InAppConfirmationDialog
import com.passiondrive.app.ui.screens.ActivityScreen
import com.passiondrive.app.ui.screens.HomeScreen
import com.passiondrive.app.ui.screens.SettingsScreen
import com.passiondrive.app.ui.theme.ElevatedCarbon
import com.passiondrive.app.ui.theme.ObsidianBg
import com.passiondrive.app.ui.theme.PassionCrimson
import com.passiondrive.app.ui.theme.PassionDriveTheme
import com.passiondrive.app.ui.theme.TextMuted
import com.passiondrive.app.ui.theme.TextPrimary
import com.passiondrive.app.ui.theme.parseHexColor
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/**
 * Main host activity for Passion Drive.
 *
 * Hosts the dark-first Material 3 Jetpack Compose dashboard (Drive, Activity, Settings),
 * manages runtime permission requests and on-demand MediaProjection screen-capture consent,
 * and handles auto-launch intents from the Home Screen Widget and Quick Settings Tile.
 */
class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    private val snackbarEvents = Channel<String>(Channel.BUFFERED)
    private val tabSwitchEvents = Channel<Int>(Channel.BUFFERED)
    private val disclosureEvents = Channel<Unit>(Channel.BUFFERED)

    private var pendingLaunchAfterPermissions = false

    private val runtimePermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        viewModel.refreshPermissions()
        val micGranted = results[Manifest.permission.RECORD_AUDIO]
            ?: PermissionChecker.hasMicrophonePermission(this)
        if (pendingLaunchAfterPermissions) {
            pendingLaunchAfterPermissions = false
            if (micGranted) {
                requestMediaProjectionAndStart()
            } else {
                snackbarEvents.trySend("Microphone permission is needed for Gemini Live voice.")
            }
        }
    }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            runCatching {
                // Android 14/15 order: ForegroundService calls startForeground(MEDIA_PROJECTION | MICROPHONE)
                // first, then ScreenCaptureManager.startCapture(), then SessionOrchestrator.startSession().
                PassionDriveForegroundService.startWithProjection(
                    context = this,
                    resultCode = result.resultCode,
                    data = data,
                    modeOverride = AgentMode.GEMINI_LIVE
                )
            }.onFailure { err ->
                snackbarEvents.trySend("Unable to start live service: ${err.message ?: "unknown error"}")
            }
        } else {
            snackbarEvents.trySend("Screen capture cancelled. You can retry or switch to Local Offline mode.")
        }
        viewModel.refreshPermissions()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )

        handleLaunchIntent(intent)

        setContent {
            val sessionState by viewModel.sessionState.collectAsStateWithLifecycle()
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            val remoteConfig by viewModel.remoteConfig.collectAsStateWithLifecycle()
            val permissions by viewModel.permissions.collectAsStateWithLifecycle()
            val hasApiKey by viewModel.hasApiKey.collectAsStateWithLifecycle()
            val maskedApiKey by viewModel.maskedApiKey.collectAsStateWithLifecycle()
            val apiKeyFeedback by viewModel.apiKeyFeedback.collectAsStateWithLifecycle()

            var selectedTab by rememberSaveable { mutableIntStateOf(TAB_DRIVE) }
            var showAccessibilityDisclosure by rememberSaveable { mutableStateOf(false) }

            val snackbarHostState = remember { SnackbarHostState() }
            val scope = rememberCoroutineScope()

            LaunchedEffect(Unit) {
                launch {
                    snackbarEvents.receiveAsFlow().collect { msg ->
                        snackbarHostState.showSnackbar(msg)
                    }
                }
                launch {
                    tabSwitchEvents.receiveAsFlow().collect { tab ->
                        selectedTab = tab
                    }
                }
                launch {
                    disclosureEvents.receiveAsFlow().collect {
                        showAccessibilityDisclosure = true
                    }
                }
            }

            PassionDriveTheme(accentHex = settings.overlayAccentHex) {
                val accent = parseHexColor(settings.overlayAccentHex, PassionCrimson)

                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    containerColor = ObsidianBg,
                    snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                    bottomBar = {
                        PassionBottomBar(
                            selectedTab = selectedTab,
                            accent = accent,
                            onTabSelected = { selectedTab = it }
                        )
                    }
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        when (selectedTab) {
                            TAB_DRIVE -> HomeScreen(
                                sessionState = sessionState,
                                settings = settings,
                                remoteConfig = remoteConfig,
                                permissions = permissions,
                                hasApiKey = hasApiKey,
                                onLaunchClicked = {
                                    initiateSessionStart(
                                        onNeedAccessibilityDisclosure = {
                                            showAccessibilityDisclosure = true
                                        }
                                    )
                                },
                                onStopClicked = { viewModel.stopSession("Stopped from dashboard") },
                                onToggleMute = { viewModel.toggleMute() },
                                onToggleScreenPause = { viewModel.toggleScreenPause() },
                                onModeSelected = { viewModel.setMode(it) },
                                onSendTextCommand = { viewModel.sendTextCommand(it) },
                                onRequestAccessibility = { showAccessibilityDisclosure = true },
                                onRequestOverlay = { PermissionChecker.openOverlaySettings(this@MainActivity) },
                                onRequestMicrophone = { requestRuntimePermissions(includeNotifications = false) },
                                onRequestNotifications = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        requestRuntimePermissions(includeNotifications = true)
                                    } else {
                                        PermissionChecker.openNotificationSettings(this@MainActivity)
                                    }
                                },
                                onOpenSettings = { selectedTab = TAB_SETTINGS },
                                onOpenActivity = { selectedTab = TAB_ACTIVITY },
                                onPaymentSafeSleep = {
                                    val slept = viewModel.sleepAccessibilityForPayments()
                                    if (slept) {
                                        snackbarEvents.trySend("Payment-Safe Mode: Accessibility disabled. Payment & banking apps are unblocked.")
                                    } else {
                                        PermissionChecker.openAccessibilitySettings(this@MainActivity)
                                    }
                                }
                            )

                            TAB_ACTIVITY -> ActivityScreen(
                                sessionState = sessionState,
                                accentHex = settings.overlayAccentHex,
                                onClearLogs = {
                                    viewModel.clearLogs()
                                    scope.launch { snackbarHostState.showSnackbar("Activity & audit logs cleared") }
                                }
                            )

                            TAB_SETTINGS -> SettingsScreen(
                                settings = settings,
                                hasApiKey = hasApiKey,
                                maskedApiKey = maskedApiKey,
                                apiKeyFeedback = apiKeyFeedback,
                                anonymousInstallIdPrefix = viewModel.anonymousInstallIdPrefix,
                                onSaveApiKey = { viewModel.saveApiKey(it) },
                                onTestApiKey = { viewModel.testApiKey(it) },
                                onClearApiKey = { viewModel.clearApiKey() },
                                onModelSelected = { viewModel.setModelName(it) },
                                onVoiceSelected = { viewModel.setVoiceName(it) },
                                onFpsChanged = { viewModel.setScreenFps(it) },
                                onSafetyGuardrailsChanged = { viewModel.setSafetyGuardrailsEnabled(it) },
                                onConfirmHighRiskChanged = { viewModel.setConfirmHighRiskActions(it) },
                                onAutoPauseSensitiveChanged = { viewModel.setAutoPauseSensitiveApps(it) },
                                onAutoDisableAccessibilityChanged = { viewModel.setAutoDisableAccessibilityOnStop(it) },
                                onShowCaptionsChanged = { viewModel.setShowFloatingCaptions(it) },
                                onTelemetryEnabledChanged = { viewModel.setTelemetryEnabled(it) },
                                onAccentSelected = { viewModel.setOverlayAccentHex(it) },
                                onAddProtectedPackage = { viewModel.addProtectedPackage(it) },
                                onRemoveProtectedPackage = { viewModel.removeProtectedPackage(it) }
                            )
                        }
                    }

                    if (showAccessibilityDisclosure) {
                        AccessibilityDisclosureDialog(
                            onDismiss = { showAccessibilityDisclosure = false },
                            onContinueToSettings = {
                                showAccessibilityDisclosure = false
                                PermissionChecker.openAccessibilitySettings(this@MainActivity)
                            }
                        )
                    }

                    val pendingConfirmation = sessionState.pendingConfirmation
                    if (pendingConfirmation != null && !permissions.overlayEnabled) {
                        InAppConfirmationDialog(
                            confirmation = pendingConfirmation,
                            onApprove = { viewModel.respondToConfirmation(pendingConfirmation.callId, approved = true) },
                            onDeny = { viewModel.respondToConfirmation(pendingConfirmation.callId, approved = false) },
                            onStopAll = { viewModel.emergencyStop() }
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshPermissions()
        viewModel.refreshApiKeyState()
        viewModel.refreshRemoteConfig()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunchIntent(intent)
    }

    private fun handleLaunchIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == ACTION_STOP_SESSION) {
            viewModel.stopSession("Stopped via shortcut")
            return
        }
        if (intent.getBooleanExtra(EXTRA_AUTO_LAUNCH, false)) {
            intent.removeExtra(EXTRA_AUTO_LAUNCH)
            initiateSessionStart(onNeedAccessibilityDisclosure = {
                disclosureEvents.trySend(Unit)
                snackbarEvents.trySend("Enable Passion Drive Accessibility Service to control your screen.")
            })
        }
    }

    private fun initiateSessionStart(onNeedAccessibilityDisclosure: () -> Unit) {
        viewModel.refreshPermissions()
        viewModel.refreshApiKeyState()
        val remoteCfg = viewModel.remoteConfig.value
        if (remoteCfg.remoteKillSwitch) {
            val reason = remoteCfg.killSwitchReason.ifBlank {
                "Sessions are temporarily paused by the administrator."
            }
            snackbarEvents.trySend(reason)
            return
        }
        if (remoteCfg.minSupportedVersionCode > BuildConfig.VERSION_CODE) {
            val latest = remoteCfg.latestVersion.ifBlank { "latest" }
            snackbarEvents.trySend("Please update Passion Drive to v$latest to start a session.")
            return
        }

        val currentSettings = viewModel.settings.value
        val currentPerms = viewModel.permissions.value

        if (!currentPerms.accessibilityEnabled) {
            onNeedAccessibilityDisclosure()
            return
        }

        if (currentSettings.mode == AgentMode.LOCAL_OFFLINE) {
            PassionDriveForegroundService.startLocalOrFallback(this, AgentMode.LOCAL_OFFLINE)
            viewModel.refreshPermissions()
            return
        }

        if (!viewModel.hasApiKey.value) {
            tabSwitchEvents.trySend(TAB_SETTINGS)
            snackbarEvents.trySend("Save your Gemini API key first, or switch to Local Offline mode.")
            return
        }

        if (!currentPerms.microphoneGranted) {
            pendingLaunchAfterPermissions = true
            requestRuntimePermissions(includeNotifications = true)
            return
        }

        if (ServiceLocator.screenCaptureSource?.isCapturing() == true &&
            PassionDriveForegroundService.isRunning
        ) {
            viewModel.startSession(AgentMode.GEMINI_LIVE)
        } else {
            requestMediaProjectionAndStart()
        }
    }

    private fun requestRuntimePermissions(includeNotifications: Boolean) {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (includeNotifications && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        runtimePermissionsLauncher.launch(perms.toTypedArray())
    }

    private fun requestMediaProjectionAndStart() {
        val projectionManager =
            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (projectionManager == null) {
            snackbarEvents.trySend("Screen capture service unavailable on this device.")
            return
        }
        val captureIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            projectionManager.createScreenCaptureIntent(
                MediaProjectionConfig.createConfigForDefaultDisplay()
            )
        } else {
            projectionManager.createScreenCaptureIntent()
        }
        screenCaptureLauncher.launch(captureIntent)
    }

    companion object {
        const val EXTRA_AUTO_LAUNCH = "com.passiondrive.app.extra.AUTO_LAUNCH"
        const val ACTION_STOP_SESSION = "com.passiondrive.app.action.STOP_SESSION"

        private const val TAB_DRIVE = 0
        private const val TAB_ACTIVITY = 1
        private const val TAB_SETTINGS = 2
    }
}

private data class NavDestination(
    val index: Int,
    val label: String,
    val icon: ImageVector
)

@Composable
private fun PassionBottomBar(
    selectedTab: Int,
    accent: Color,
    onTabSelected: (Int) -> Unit
) {
    val items = listOf(
        NavDestination(0, "Drive", Icons.Rounded.AutoAwesome),
        NavDestination(1, "Activity", Icons.Rounded.History),
        NavDestination(2, "Settings", Icons.Rounded.Settings)
    )

    NavigationBar(
        containerColor = ElevatedCarbon,
        tonalElevation = 0.dp
    ) {
        items.forEach { item ->
            val selected = selectedTab == item.index
            NavigationBarItem(
                selected = selected,
                onClick = { onTabSelected(item.index) },
                icon = {
                    Icon(
                        imageVector = item.icon,
                        contentDescription = item.label
                    )
                },
                label = { Text(item.label) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = accent,
                    selectedTextColor = TextPrimary,
                    indicatorColor = accent.copy(alpha = 0.16f),
                    unselectedIconColor = TextMuted,
                    unselectedTextColor = TextMuted
                )
            )
        }
    }
}
