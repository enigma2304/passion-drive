package com.passiondrive.app.telemetry

import kotlinx.serialization.Serializable

/**
 * Global runtime policy fetched from the Passion Drive Super Admin backend.
 */
@Serializable
data class RemoteRuntimeConfig(
    val remoteKillSwitch: Boolean = false,
    val killSwitchReason: String = "",
    val minSupportedVersionCode: Int = 1,
    val latestVersion: String = "",
    val latestApkUrl: String = "",
    val maintenanceBanner: String = "",
    val telemetryEnabled: Boolean = true
)

/**
 * Redacted crash payload persisted to disk on uncaught fatal exceptions and
 * flushed asynchronously on the next app launch.
 */
@Serializable
data class PendingCrashPayload(
    val installId: String,
    val appVersion: String,
    val versionCode: Int,
    val osVersion: String,
    val deviceModel: String,
    val exceptionClass: String,
    val message: String,
    val stackTrace: String,
    val screen: String,
    val fatal: Boolean = true
)
