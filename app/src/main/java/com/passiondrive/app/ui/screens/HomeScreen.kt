package com.passiondrive.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ScreenShare
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import android.content.Intent
import android.net.Uri
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.ui.platform.LocalContext
import com.passiondrive.app.BuildConfig
import com.passiondrive.app.core.model.AgentMode
import com.passiondrive.app.core.model.AppSettings
import com.passiondrive.app.core.model.PermissionStatus
import com.passiondrive.app.core.model.SessionState
import com.passiondrive.app.core.model.SessionUiState
import com.passiondrive.app.core.model.Speaker
import com.passiondrive.app.telemetry.RemoteRuntimeConfig
import com.passiondrive.app.ui.components.PassionCard
import com.passiondrive.app.ui.components.SessionStatusPill
import com.passiondrive.app.ui.components.VoiceWaveformBar
import com.passiondrive.app.ui.components.isLiveActive
import com.passiondrive.app.ui.theme.BorderSubtle
import com.passiondrive.app.ui.theme.CardSurface
import com.passiondrive.app.ui.theme.CardSurfaceElevated
import com.passiondrive.app.ui.theme.DangerRed
import com.passiondrive.app.ui.theme.DangerRedDark
import com.passiondrive.app.ui.theme.ElectricAmber
import com.passiondrive.app.ui.theme.ElevatedCarbon
import com.passiondrive.app.ui.theme.LiveEmerald
import com.passiondrive.app.ui.theme.ObsidianBg
import com.passiondrive.app.ui.theme.PassionCrimson
import com.passiondrive.app.ui.theme.PrivacyViolet
import com.passiondrive.app.ui.theme.SkyCyan
import com.passiondrive.app.ui.theme.TextMuted
import com.passiondrive.app.ui.theme.TextPrimary
import com.passiondrive.app.ui.theme.TextSecondary
import com.passiondrive.app.ui.theme.parseHexColor

@Composable
fun HomeScreen(
    sessionState: SessionUiState,
    settings: AppSettings,
    remoteConfig: RemoteRuntimeConfig = RemoteRuntimeConfig(),
    permissions: PermissionStatus,
    hasApiKey: Boolean,
    onLaunchClicked: () -> Unit,
    onStopClicked: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleScreenPause: () -> Unit,
    onModeSelected: (AgentMode) -> Unit,
    onSendTextCommand: (String) -> Unit,
    onRequestAccessibility: () -> Unit,
    onRequestOverlay: () -> Unit,
    onRequestMicrophone: () -> Unit,
    onRequestNotifications: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenActivity: () -> Unit,
    onPaymentSafeSleep: () -> Unit = {}
) {
    val context = LocalContext.current
    val accent = parseHexColor(settings.overlayAccentHex, PassionCrimson)
    val isLive = sessionState.sessionState.isLiveActive()
    val isUpdateRequired = remoteConfig.minSupportedVersionCode > BuildConfig.VERSION_CODE
    val isUpdateAvailable = !isUpdateRequired &&
        remoteConfig.latestVersion.isNotBlank() &&
        isNewerVersionName(remoteConfig.latestVersion, BuildConfig.VERSION_NAME)
    val isStartBlocked = remoteConfig.remoteKillSwitch || isUpdateRequired
    var quickCommand by rememberSaveable { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Brand Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Passion Drive",
                        style = MaterialTheme.typography.headlineMedium,
                        color = TextPrimary
                    )
                    Text(
                        text = if (isLive && !sessionState.activePackage.isNullOrBlank()) {
                            "Active: ${sessionState.activePackage}"
                        } else {
                            "Real-time voice & screen control"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                SessionStatusPill(
                    state = sessionState.sessionState,
                    accent = accent
                )
            }
        }

        // Remote Kill Switch Banner
        if (remoteConfig.remoteKillSwitch) {
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = DangerRed.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, DangerRed.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = DangerRed,
                            modifier = Modifier.size(22.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Remote Safety Pause Active",
                                style = MaterialTheme.typography.titleSmall,
                                color = Color(0xFFFCA5A5),
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = remoteConfig.killSwitchReason.ifBlank {
                                    "Sessions are temporarily paused by the Passion Drive administrator."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = TextPrimary
                            )
                        }
                    }
                }
            }
        }

        // Maintenance / Broadcast Banner
        if (remoteConfig.maintenanceBanner.isNotBlank()) {
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = ElectricAmber.copy(alpha = 0.13f),
                    border = BorderStroke(1.dp, ElectricAmber.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Campaign,
                            contentDescription = null,
                            tint = ElectricAmber,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = remoteConfig.maintenanceBanner,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextPrimary
                        )
                    }
                }
            }
        }

        // Update Required / Update Available Banner
        if (isUpdateRequired || isUpdateAvailable) {
            item {
                val apkUrl = remoteConfig.latestApkUrl.trim()
                val canOpenUrl = apkUrl.startsWith("https://")
                val bannerColor = if (isUpdateRequired) DangerRed else SkyCyan
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .then(
                            if (canOpenUrl) {
                                Modifier.clickable {
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(apkUrl)))
                                    }
                                }
                            } else {
                                Modifier
                            }
                        ),
                    shape = RoundedCornerShape(16.dp),
                    color = bannerColor.copy(alpha = 0.13f),
                    border = BorderStroke(1.dp, bannerColor.copy(alpha = 0.45f))
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SystemUpdate,
                            contentDescription = null,
                            tint = bannerColor,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (isUpdateRequired) {
                                    "Update Required (v${remoteConfig.latestVersion.ifBlank { "latest" }})"
                                } else {
                                    "Update Available: v${remoteConfig.latestVersion}"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                color = TextPrimary,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (canOpenUrl) {
                                    "Tap to download the latest signed Passion Drive APK."
                                } else {
                                    "Please install the latest release from GitHub."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary
                            )
                        }
                        if (canOpenUrl) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                contentDescription = "Download update",
                                tint = bannerColor,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }

        // Hero Live Control Orb Card
        item {
            PassionCard(
                borderColor = if (isLive) accent.copy(alpha = 0.55f) else BorderSubtle,
                containerColor = ElevatedCarbon
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    LiveLaunchOrb(
                        isLive = isLive,
                        sessionState = sessionState.sessionState,
                        accentColor = if (!isLive && isStartBlocked) TextMuted else accent,
                        onClick = { if (isLive) onStopClicked() else onLaunchClicked() }
                    )

                    Spacer(modifier = Modifier.height(14.dp))

                    Text(
                        text = when {
                            sessionState.sessionState == SessionState.PAUSED_PRIVACY ->
                                sessionState.privacyPauseReason ?: "Paused automatically for sensitive app"
                            sessionState.latestCaption.isNotBlank() && isLive ->
                                sessionState.latestCaption
                            else -> sessionState.statusMessage
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (sessionState.sessionState == SessionState.PAUSED_PRIVACY) {
                            PrivacyViolet
                        } else {
                            TextSecondary
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )

                    if (!sessionState.errorMessage.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = DangerRed.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, DangerRed.copy(alpha = 0.4f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = DangerRed,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = sessionState.errorMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFFFCA5A5)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    VoiceWaveformBar(
                        level = sessionState.micLevel,
                        isActive = isLive,
                        isMuted = sessionState.isMicMuted,
                        accentColor = accent
                    )

                    AnimatedVisibility(visible = isLive) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            LiveQuickControlButton(
                                icon = if (sessionState.isMicMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                                label = if (sessionState.isMicMuted) "Unmute" else "Mute",
                                active = sessionState.isMicMuted,
                                activeColor = DangerRed,
                                onClick = onToggleMute,
                                modifier = Modifier.weight(1f)
                            )
                            LiveQuickControlButton(
                                icon = if (sessionState.isScreenPaused) Icons.Rounded.PlayCircle else Icons.Rounded.PauseCircle,
                                label = if (sessionState.isScreenPaused) "Resume" else "Pause Screen",
                                active = sessionState.isScreenPaused,
                                activeColor = ElectricAmber,
                                onClick = onToggleScreenPause,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // Mode Segmented Pill
                    ModeSelectorRow(
                        selectedMode = settings.mode,
                        accent = accent,
                        onSelect = onModeSelected
                    )

                    if (settings.mode == AgentMode.GEMINI_LIVE && !hasApiKey) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onOpenSettings() },
                            shape = RoundedCornerShape(12.dp),
                            color = ElectricAmber.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, ElectricAmber.copy(alpha = 0.4f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Key,
                                        contentDescription = null,
                                        tint = ElectricAmber,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = "Add your Gemini API key in Settings to use Gemini Live",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = ElectricAmber
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Rounded.ChevronRight,
                                    contentDescription = null,
                                    tint = ElectricAmber
                                )
                            }
                        }
                    }
                }
            }
        }

        // Quick Text Command Bar
        item {
            PassionCard {
                Text(
                    text = "Quick Command",
                    style = MaterialTheme.typography.titleSmall,
                    color = TextPrimary
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Send an instruction directly (e.g., \"open settings\", \"scroll down\", \"go home\")",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = quickCommand,
                        onValueChange = { quickCommand = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        placeholder = {
                            Text(
                                text = "Ask Passion Drive to do something…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextMuted
                            )
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = accent,
                            unfocusedBorderColor = BorderSubtle,
                            focusedContainerColor = ObsidianBg,
                            unfocusedContainerColor = ObsidianBg,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary,
                            cursorColor = accent
                        ),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(
                            onSend = {
                                if (quickCommand.isNotBlank()) {
                                    onSendTextCommand(quickCommand)
                                    quickCommand = ""
                                }
                            }
                        )
                    )
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (quickCommand.isNotBlank()) accent else CardSurfaceElevated
                    ) {
                        IconButton(
                            onClick = {
                                if (quickCommand.isNotBlank()) {
                                    onSendTextCommand(quickCommand)
                                    quickCommand = ""
                                }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = "Send command",
                                tint = if (quickCommand.isNotBlank()) Color.White else TextMuted
                            )
                        }
                    }
                }
            }
        }

        // Permission Readiness Checklist Card
        item {
            val readyCount = listOf(
                permissions.accessibilityEnabled,
                permissions.overlayEnabled,
                permissions.microphoneGranted,
                permissions.notificationsGranted
            ).count { it }

            PassionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "Permission Readiness",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary
                        )
                        Text(
                            text = if (permissions.allRequiredReady) {
                                "All core permissions granted"
                            } else {
                                "Grant permissions for full hands-free control"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (readyCount == 4) LiveEmerald.copy(alpha = 0.16f) else CardSurfaceElevated
                    ) {
                        Text(
                            text = "$readyCount/4 Ready",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (readyCount == 4) LiveEmerald else ElectricAmber,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                LinearProgressIndicator(
                    progress = { readyCount / 4f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = if (readyCount == 4) LiveEmerald else accent,
                    trackColor = ObsidianBg,
                    strokeCap = StrokeCap.Round
                )

                Spacer(modifier = Modifier.height(12.dp))

                PermissionRow(
                    icon = Icons.Rounded.AccessibilityNew,
                    title = "Accessibility Service",
                    subtitle = "Tap, swipe, scroll, and inspect UI elements",
                    granted = permissions.accessibilityEnabled,
                    accent = accent,
                    onEnableClick = onRequestAccessibility
                )
                Spacer(modifier = Modifier.height(8.dp))
                PermissionRow(
                    icon = Icons.Rounded.Layers,
                    title = "Display Over Other Apps",
                    subtitle = "Floating STOP bar & Skydive visual highlights",
                    granted = permissions.overlayEnabled,
                    accent = accent,
                    onEnableClick = onRequestOverlay
                )
                Spacer(modifier = Modifier.height(8.dp))
                PermissionRow(
                    icon = Icons.Rounded.Mic,
                    title = "Microphone",
                    subtitle = "Real-time bidirectional voice conversation",
                    granted = permissions.microphoneGranted,
                    accent = accent,
                    onEnableClick = onRequestMicrophone
                )
                Spacer(modifier = Modifier.height(8.dp))
                PermissionRow(
                    icon = Icons.Rounded.Notifications,
                    title = "Notifications",
                    subtitle = "Persistent live session status & quick stop",
                    granted = permissions.notificationsGranted,
                    accent = accent,
                    onEnableClick = onRequestNotifications
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(ObsidianBg.copy(alpha = 0.65f))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ScreenShare,
                        contentDescription = null,
                        tint = if (permissions.screenCaptureReady) LiveEmerald else SkyCyan,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = if (permissions.screenCaptureReady) {
                            "Live screen capture is active"
                        } else {
                            "Screen capture consent is requested on-demand when you start a session"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
            }
        }

        // Recent Activity Preview
        if (sessionState.transcripts.isNotEmpty()) {
            item {
                PassionCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Recent Activity",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary
                        )
                        TextButton(onClick = onOpenActivity) {
                            Text("View All", color = accent)
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    sessionState.transcripts.takeLast(3).reversed().forEach { entry ->
                        val badgeColor = when (entry.speaker) {
                            Speaker.USER -> accent
                            Speaker.GEMINI -> SkyCyan
                            Speaker.ACTION -> ElectricAmber
                            Speaker.SYSTEM -> TextMuted
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(badgeColor)
                            )
                            Text(
                                text = "${entry.speaker.name}: ",
                                style = MaterialTheme.typography.labelSmall,
                                color = badgeColor
                            )
                            Text(
                                text = entry.text,
                                style = MaterialTheme.typography.bodySmall,
                                color = TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }

        // Payment-Safe Mode 1-Tap Card (shown whenever Accessibility Service is currently active)
        if (permissions.accessibilityEnabled) {
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = LiveEmerald.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, LiveEmerald.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = LiveEmerald,
                            modifier = Modifier.size(22.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Using UPI or Banking Apps?",
                                style = MaterialTheme.typography.titleSmall,
                                color = TextPrimary,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Put Accessibility to sleep in 1 tap so payment apps don't flag an active service.",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary
                            )
                        }
                        Button(
                            onClick = onPaymentSafeSleep,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = LiveEmerald,
                                contentColor = Color(0xFF04130C)
                            ),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                text = "Sleep",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }

        // Quick Launch & Safety Shortcuts Card
        item {
            PassionCard {
                Text(
                    text = "Quick Launch & Safety Shortcuts",
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary
                )
                Spacer(modifier = Modifier.height(10.dp))
                TipRow(
                    icon = Icons.Rounded.Tune,
                    tint = SkyCyan,
                    title = "Quick Settings Tile",
                    body = "Add Passion Drive to your notification shade tiles for 1-swipe launch from any app."
                )
                Spacer(modifier = Modifier.height(8.dp))
                TipRow(
                    icon = Icons.Rounded.Widgets,
                    tint = ElectricAmber,
                    title = "Home Screen Widget",
                    body = "Pin the Passion Drive widget to your launcher for instant Start / Stop status."
                )
                Spacer(modifier = Modifier.height(8.dp))
                TipRow(
                    icon = Icons.Rounded.Shield,
                    tint = LiveEmerald,
                    title = "Payment-Safe Auto-Sleep",
                    body = "Accessibility automatically sleeps when sessions end, overlays detach in UPI/banking apps, and keystrokes are never intercepted."
                )
            }
        }

        item { Spacer(modifier = Modifier.height(12.dp)) }
    }
}

@Composable
private fun LiveLaunchOrb(
    isLive: Boolean,
    sessionState: SessionState,
    accentColor: Color,
    onClick: () -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "orbPulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 0.88f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (isLive) 950 else 2000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orbScale"
    )

    val ringColor = when {
        sessionState == SessionState.PAUSED_PRIVACY -> PrivacyViolet
        isLive -> DangerRed
        else -> accentColor
    }

    Box(
        modifier = Modifier
            .size(164.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val baseRadius = size.minDimension / 2f
            drawCircle(
                color = ringColor.copy(alpha = if (isLive) 0.16f else 0.10f),
                radius = baseRadius * pulseScale
            )
            drawCircle(
                color = ringColor.copy(alpha = if (isLive) 0.24f else 0.15f),
                radius = baseRadius * 0.84f
            )
        }

        Box(
            modifier = Modifier
                .size(118.dp)
                .clip(CircleShape)
                .background(
                    brush = if (isLive) {
                        Brush.linearGradient(listOf(DangerRed, DangerRedDark))
                    } else {
                        Brush.linearGradient(listOf(accentColor, ElectricAmber))
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = if (isLive) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                    contentDescription = if (isLive) "Stop Passion Drive" else "Start Passion Drive",
                    tint = Color.White,
                    modifier = Modifier.size(38.dp)
                )
                Text(
                    text = if (isLive) "STOP" else "START",
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                    fontWeight = FontWeight.ExtraBold
                )
            }
        }
    }
}

@Composable
private fun LiveQuickControlButton(
    icon: ImageVector,
    label: String,
    active: Boolean,
    activeColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = if (active) activeColor.copy(alpha = 0.18f) else CardSurface,
        border = BorderStroke(1.dp, if (active) activeColor.copy(alpha = 0.5f) else BorderSubtle)
    ) {
        Row(
            modifier = Modifier.padding(vertical = 10.dp, horizontal = 12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (active) activeColor else TextPrimary,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (active) activeColor else TextPrimary
            )
        }
    }
}

@Composable
private fun ModeSelectorRow(
    selectedMode: AgentMode,
    accent: Color,
    onSelect: (AgentMode) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = ObsidianBg,
        border = BorderStroke(1.dp, BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(modifier = Modifier.padding(4.dp)) {
            ModePillOption(
                title = "Gemini Live",
                icon = Icons.Rounded.AutoAwesome,
                selected = selectedMode == AgentMode.GEMINI_LIVE,
                accent = accent,
                onClick = { onSelect(AgentMode.GEMINI_LIVE) },
                modifier = Modifier.weight(1f)
            )
            ModePillOption(
                title = "Local Offline",
                icon = Icons.Rounded.WifiOff,
                selected = selectedMode == AgentMode.LOCAL_OFFLINE,
                accent = SkyCyan,
                onClick = { onSelect(AgentMode.LOCAL_OFFLINE) },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun ModePillOption(
    title: String,
    icon: ImageVector,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = if (selected) accent.copy(alpha = 0.2f) else Color.Transparent,
        border = if (selected) BorderStroke(1.dp, accent.copy(alpha = 0.55f)) else null
    ) {
        Row(
            modifier = Modifier.padding(vertical = 9.dp, horizontal = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) accent else TextMuted,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) TextPrimary else TextSecondary
            )
        }
    }
}

@Composable
private fun PermissionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    accent: Color,
    onEnableClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(ObsidianBg.copy(alpha = 0.55f))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(if (granted) LiveEmerald.copy(alpha = 0.16f) else CardSurfaceElevated),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (granted) LiveEmerald else TextSecondary,
                modifier = Modifier.size(19.dp)
            )
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = TextPrimary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
        }

        if (granted) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = "Enabled",
                tint = LiveEmerald,
                modifier = Modifier.size(22.dp)
            )
        } else {
            Button(
                onClick = onEnableClick,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = accent,
                    contentColor = Color.White
                ),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.height(32.dp)
            ) {
                Text("Enable", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun TipRow(
    icon: ImageVector,
    tint: Color,
    title: String,
    body: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(tint.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(18.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = TextPrimary
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
        }
    }
}

private fun isNewerVersionName(remote: String, current: String): Boolean {
    val rParts = remote.trim().removePrefix("v").split('.').mapNotNull { it.toIntOrNull() }
    val cParts = current.trim().removePrefix("v").split('.').mapNotNull { it.toIntOrNull() }
    if (rParts.isEmpty() || cParts.isEmpty()) return false
    val maxLen = maxOf(rParts.size, cParts.size)
    for (i in 0 until maxLen) {
        val r = rParts.getOrElse(i) { 0 }
        val c = cParts.getOrElse(i) { 0 }
        if (r != c) return r > c
    }
    return false
}
