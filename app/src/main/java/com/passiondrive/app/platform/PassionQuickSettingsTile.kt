package com.passiondrive.app.platform

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import com.passiondrive.app.MainActivity
import com.passiondrive.app.R
import com.passiondrive.app.core.ServiceLocator
import com.passiondrive.app.core.model.AgentMode
import com.passiondrive.app.core.model.SessionState
import com.passiondrive.app.widget.PassionDriveWidgetProvider

/**
 * Android Quick Settings tile allowing one-tap launch or instant shutdown of Passion Drive
 * directly from the system notification shade.
 */
class PassionQuickSettingsTile : TileService() {

    override fun onTileAdded() {
        super.onTileAdded()
        syncTileState()
    }

    override fun onStartListening() {
        super.onStartListening()
        syncTileState()
    }

    override fun onClick() {
        super.onClick()
        ServiceLocator.init(applicationContext)

        if (isSessionActive()) {
            Log.i(TAG, "Quick Settings tile tapped while active -> stopping Passion Drive")
            ServiceLocator.sessionOrchestrator?.stopSession("Stopped from Quick Settings")
            PassionDriveForegroundService.stop(applicationContext)
            runCatching { PassionDriveWidgetProvider.updateAllWidgets(applicationContext) }
            updateTileAppearance(active = false, subtitleText = "Tap to Start")
            return
        }

        if (!PermissionChecker.isAccessibilityServiceEnabled(this)) {
            Log.i(TAG, "Quick Settings tile tapped without Accessibility -> opening MainActivity")
            launchMainActivityForSetup()
            return
        }

        val configuredMode = runCatching {
            ServiceLocator.settingsStore.settingsFlow.value.mode
        }.getOrDefault(AgentMode.GEMINI_LIVE)

        if (configuredMode == AgentMode.LOCAL_OFFLINE) {
            Log.i(TAG, "Quick Settings tile tapped -> starting LOCAL_OFFLINE session")
            PassionDriveForegroundService.startLocalOrFallback(
                context = applicationContext,
                modeOverride = AgentMode.LOCAL_OFFLINE
            )
            updateTileAppearance(active = true, subtitleText = "Local Mode · Tap to Stop")
        } else {
            val hasApiKey = ServiceLocator.credentialStore?.hasApiKey() == true
            val hasMic = PermissionChecker.isMicrophonePermissionGranted(this)
            if (!hasApiKey || !hasMic) {
                Log.i(TAG, "Quick Settings tile tapped without API key or mic -> opening MainActivity")
                launchMainActivityForSetup()
                return
            }
            Log.i(TAG, "Quick Settings tile tapped -> requesting MediaProjection consent")
            launchProjectionConsent()
        }
    }

    private fun launchMainActivityForSetup() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(MainActivity.EXTRA_AUTO_LAUNCH, true)
        }
        launchActivityCollapsed(intent, REQ_QS_SETUP)
    }

    private fun launchProjectionConsent() {
        val consentIntent = MediaProjectionConsentActivity.createIntent(
            context = this,
            modeOverride = AgentMode.GEMINI_LIVE
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        launchActivityCollapsed(consentIntent, REQ_QS_CONSENT)
    }

    private fun launchActivityCollapsed(intent: Intent, requestCode: Int) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pendingIntent = PendingIntent.getActivity(
                    this,
                    requestCode,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                startActivityAndCollapse(pendingIntent)
            } else {
                startActivityAndCollapseLegacy(intent)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to launch activity from Quick Settings tile", t)
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun startActivityAndCollapseLegacy(intent: Intent) {
        startActivityAndCollapse(intent)
    }

    private fun syncTileState() {
        val active = isSessionActive()
        val sessionState = ServiceLocator.sessionOrchestrator?.uiState?.value?.sessionState
        val subtitle = when {
            !active -> "Tap to Start"
            sessionState == SessionState.PAUSED_PRIVACY -> "Paused · Tap to Stop"
            sessionState == SessionState.AWAITING_CONFIRMATION -> "Needs Approval"
            else -> "Live · Tap to Stop"
        }
        updateTileAppearance(active = active, subtitleText = subtitle)
    }

    private fun updateTileAppearance(active: Boolean, subtitleText: String) {
        val tile = qsTile ?: return
        tile.label = getString(R.string.qs_tile_label)
        tile.subtitle = subtitleText
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }

    private fun isSessionActive(): Boolean {
        if (PassionDriveForegroundService.isRunning) return true
        val state = ServiceLocator.sessionOrchestrator?.uiState?.value?.sessionState
        return state != null && state != SessionState.IDLE && state != SessionState.ERROR
    }

    companion object {
        private const val TAG = "PassionQuickTile"
        private const val REQ_QS_CONSENT = 4202
        private const val REQ_QS_SETUP = 4203

        fun requestTileUpdate(context: Context) {
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, PassionQuickSettingsTile::class.java)
                )
            }
        }
    }
}
