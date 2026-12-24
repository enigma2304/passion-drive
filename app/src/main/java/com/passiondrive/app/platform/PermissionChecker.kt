package com.passiondrive.app.platform

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.passiondrive.app.core.ServiceLocator
import com.passiondrive.app.core.model.PermissionStatus

/**
 * Utility for inspecting all Android runtime and special permissions required by Passion Drive
 * and creating deep-link [Intent]s to the corresponding system settings screens.
 */
object PermissionChecker {

    private const val EXTRA_FRAGMENT_ARG_KEY = ":settings:fragment_args_key"
    private const val EXTRA_SHOW_FRAGMENT_ARGUMENTS = ":settings:show_fragment_args"

    /**
     * Computes a fresh [PermissionStatus] snapshot covering Accessibility, System Overlay,
     * Microphone, Notifications, and active Screen Capture readiness.
     */
    fun getStatus(context: Context): PermissionStatus {
        return PermissionStatus(
            accessibilityEnabled = isAccessibilityServiceEnabled(context),
            overlayEnabled = isOverlayPermissionGranted(context),
            microphoneGranted = isMicrophonePermissionGranted(context),
            notificationsGranted = isNotificationPermissionGranted(context),
            screenCaptureReady = isScreenCaptureReady()
        )
    }

    fun isAccessibilityServiceEnabled(context: Context): Boolean {
        if (PassionAccessibilityService.isServiceConnected()) {
            return true
        }

        val accessibilityEnabled = runCatching {
            Settings.Secure.getInt(
                context.contentResolver,
                Settings.Secure.ACCESSIBILITY_ENABLED,
                0
            )
        }.getOrDefault(0)
        if (accessibilityEnabled != 1) {
            return false
        }

        val enabledServices = runCatching {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
        }.getOrNull() ?: return false

        val expectedComponent = ComponentName(context, PassionAccessibilityService::class.java)
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabledServices)
        while (splitter.hasNext()) {
            val componentStr = splitter.next()
            val enabledComponent = ComponentName.unflattenFromString(componentStr)
            if (enabledComponent == expectedComponent) {
                return true
            }
        }
        return false
    }

    fun isOverlayPermissionGranted(context: Context): Boolean {
        return runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
    }

    fun isMicrophonePermissionGranted(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun isNotificationPermissionGranted(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            runCatching { NotificationManagerCompat.from(context).areNotificationsEnabled() }
                .getOrDefault(true)
        }
    }

    fun isScreenCaptureReady(): Boolean {
        return ServiceLocator.screenCaptureSource?.isCapturing() == true
    }

    fun createAccessibilitySettingsIntent(context: Context): Intent {
        val componentName = ComponentName(context, PassionAccessibilityService::class.java)
            .flattenToString()
        val argsBundle = Bundle().apply {
            putString(EXTRA_FRAGMENT_ARG_KEY, componentName)
        }
        return Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            putExtra(EXTRA_FRAGMENT_ARG_KEY, componentName)
            putExtra(EXTRA_SHOW_FRAGMENT_ARGUMENTS, argsBundle)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    fun createOverlaySettingsIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).apply {
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    fun createNotificationSettingsIntent(context: Context): Intent {
        return Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    fun createAppDetailsSettingsIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}")
        ).apply {
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    fun openAccessibilitySettings(context: Context) {
        launchSettingsSafely(
            context = context,
            primary = createAccessibilitySettingsIntent(context),
            fallback = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        )
    }

    fun openOverlaySettings(context: Context) {
        launchSettingsSafely(
            context = context,
            primary = createOverlaySettingsIntent(context),
            fallback = createAppDetailsSettingsIntent(context)
        )
    }

    fun openNotificationSettings(context: Context) {
        launchSettingsSafely(
            context = context,
            primary = createNotificationSettingsIntent(context),
            fallback = createAppDetailsSettingsIntent(context)
        )
    }

    fun openAppDetailsSettings(context: Context) {
        launchSettingsSafely(
            context = context,
            primary = createAppDetailsSettingsIntent(context),
            fallback = Intent(Settings.ACTION_SETTINGS)
        )
    }

    private fun launchSettingsSafely(context: Context, primary: Intent, fallback: Intent) {
        runCatching {
            context.startActivity(primary)
        }.onFailure {
            if (context !is Activity) {
                fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(fallback) }
        }
    }
}
