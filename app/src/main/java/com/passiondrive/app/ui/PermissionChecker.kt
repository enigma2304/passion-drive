package com.passiondrive.app.ui

import android.content.Context
import com.passiondrive.app.core.model.PermissionStatus
import com.passiondrive.app.platform.PermissionChecker as PlatformPermissionChecker

/**
 * UI-layer facade delegating to [PlatformPermissionChecker] for consistent permission
 * inspection and safe system Settings deep-links across all modules.
 */
object PermissionChecker {

    fun inspect(context: Context): PermissionStatus =
        PlatformPermissionChecker.getStatus(context)

    fun isAccessibilityServiceEnabled(context: Context): Boolean =
        PlatformPermissionChecker.isAccessibilityServiceEnabled(context)

    fun canDrawOverlays(context: Context): Boolean =
        PlatformPermissionChecker.isOverlayPermissionGranted(context)

    fun hasMicrophonePermission(context: Context): Boolean =
        PlatformPermissionChecker.isMicrophonePermissionGranted(context)

    fun hasNotificationPermission(context: Context): Boolean =
        PlatformPermissionChecker.isNotificationPermissionGranted(context)

    fun openAccessibilitySettings(context: Context) {
        PlatformPermissionChecker.openAccessibilitySettings(context)
    }

    fun openOverlaySettings(context: Context) {
        PlatformPermissionChecker.openOverlaySettings(context)
    }

    fun openNotificationSettings(context: Context) {
        PlatformPermissionChecker.openNotificationSettings(context)
    }
}
