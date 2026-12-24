package com.passiondrive.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.passiondrive.app.MainActivity
import com.passiondrive.app.R
import com.passiondrive.app.core.ServiceLocator
import com.passiondrive.app.core.model.SessionState
import com.passiondrive.app.platform.PassionDriveForegroundService
import com.passiondrive.app.platform.PassionQuickSettingsTile

/**
 * Home Screen AppWidget allowing one-tap launch or immediate stop of Passion Drive
 * directly from the Android launcher.
 */
class PassionDriveWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        for (appWidgetId in appWidgetIds) {
            updateWidget(context, appWidgetManager, appWidgetId)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_STOP_FROM_WIDGET -> {
                ServiceLocator.init(context.applicationContext)
                ServiceLocator.sessionOrchestrator?.stopSession("Stopped from Home Widget")
                PassionDriveForegroundService.stop(context.applicationContext)
                PassionQuickSettingsTile.requestTileUpdate(context.applicationContext)
                updateAllWidgets(context)
            }
            ACTION_REFRESH_WIDGET -> {
                updateAllWidgets(context)
            }
        }
    }

    companion object {
        const val ACTION_STOP_FROM_WIDGET = "com.passiondrive.app.widget.ACTION_STOP_FROM_WIDGET"
        const val ACTION_REFRESH_WIDGET = "com.passiondrive.app.widget.ACTION_REFRESH_WIDGET"

        fun updateAllWidgets(context: Context) {
            val appWidgetManager = AppWidgetManager.getInstance(context)
            val component = ComponentName(context, PassionDriveWidgetProvider::class.java)
            val ids = appWidgetManager.getAppWidgetIds(component)
            if (ids.isEmpty()) return
            for (id in ids) {
                updateWidget(context, appWidgetManager, id)
            }
        }

        private fun updateWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int
        ) {
            val sessionState = ServiceLocator.sessionOrchestrator?.uiState?.value?.sessionState
                ?: SessionState.IDLE
            val isActive = PassionDriveForegroundService.isRunning ||
                (sessionState != SessionState.IDLE && sessionState != SessionState.ERROR)
            val isPausedPrivacy = sessionState == SessionState.PAUSED_PRIVACY

            val views = RemoteViews(context.packageName, R.layout.widget_passion_drive)

            val statusText = when {
                isPausedPrivacy -> context.getString(R.string.widget_status_paused)
                isActive -> context.getString(R.string.widget_status_live)
                else -> context.getString(R.string.widget_status_idle)
            }
            views.setTextViewText(R.id.widget_status, statusText)
            views.setImageViewResource(
                R.id.widget_status_dot,
                if (isActive) R.drawable.bg_widget_status_dot_live
                else R.drawable.bg_widget_status_dot_idle
            )

            views.setTextViewText(
                R.id.widget_toggle_button,
                if (isActive) context.getString(R.string.widget_action_stop)
                else context.getString(R.string.widget_action_start)
            )
            views.setInt(
                R.id.widget_toggle_button,
                "setBackgroundResource",
                if (isActive) R.drawable.bg_widget_button_stop
                else R.drawable.bg_widget_button_start
            )

            // Root click opens dashboard (and auto-launches if idle)
            val launchIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(MainActivity.EXTRA_AUTO_LAUNCH, !isActive)
            }
            val launchPendingIntent = PendingIntent.getActivity(
                context,
                appWidgetId * 2,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root, launchPendingIntent)

            // Button click: immediately stop if live, otherwise launch with auto-start
            val buttonPendingIntent = if (isActive) {
                val stopIntent = Intent(context, PassionDriveWidgetProvider::class.java).apply {
                    action = ACTION_STOP_FROM_WIDGET
                }
                PendingIntent.getBroadcast(
                    context,
                    appWidgetId * 2 + 1,
                    stopIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            } else {
                launchPendingIntent
            }
            views.setOnClickPendingIntent(R.id.widget_toggle_button, buttonPendingIntent)

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }
}
