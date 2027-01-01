package com.passiondrive.app.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.passiondrive.app.core.model.PendingConfirmation
import com.passiondrive.app.core.model.SessionState
import com.passiondrive.app.ui.theme.BorderSubtle
import com.passiondrive.app.ui.theme.CardSurface
import com.passiondrive.app.ui.theme.CardSurfaceElevated
import com.passiondrive.app.ui.theme.DangerRed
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
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin

@Composable
fun PassionCard(
    modifier: Modifier = Modifier,
    borderColor: Color = BorderSubtle,
    containerColor: Color = CardSurface,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        tonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            content = content
        )
    }
}

fun sessionStateLabel(state: SessionState): String = when (state) {
    SessionState.IDLE -> "Idle"
    SessionState.CONNECTING -> "Connecting"
    SessionState.LIVE -> "Watching Screen"
    SessionState.LISTENING -> "Listening"
    SessionState.THINKING -> "Thinking"
    SessionState.ACTING -> "Acting"
    SessionState.AWAITING_CONFIRMATION -> "Awaiting Confirmation"
    SessionState.PAUSED_PRIVACY -> "Paused for Privacy"
    SessionState.ERROR -> "Attention Needed"
}

fun sessionStateColor(state: SessionState, accent: Color = PassionCrimson): Color = when (state) {
    SessionState.IDLE -> TextMuted
    SessionState.CONNECTING -> ElectricAmber
    SessionState.LIVE -> SkyCyan
    SessionState.LISTENING -> LiveEmerald
    SessionState.THINKING -> ElectricAmber
    SessionState.ACTING -> accent
    SessionState.AWAITING_CONFIRMATION -> ElectricAmber
    SessionState.PAUSED_PRIVACY -> PrivacyViolet
    SessionState.ERROR -> DangerRed
}

fun SessionState.isLiveActive(): Boolean =
    this != SessionState.IDLE && this != SessionState.ERROR

@Composable
fun SessionStatusPill(
    state: SessionState,
    accent: Color = PassionCrimson,
    modifier: Modifier = Modifier
) {
    val color = sessionStateColor(state, accent)
    val isLive = state.isLiveActive()

    val infiniteTransition = rememberInfiniteTransition(label = "statusPulse")
    val dotAlpha by infiniteTransition.animateFloat(
        initialValue = if (isLive) 0.45f else 1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(750, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "statusDotAlpha"
    )

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        color = color.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(color.copy(alpha = dotAlpha))
            )
            Text(
                text = sessionStateLabel(state).uppercase(),
                style = MaterialTheme.typography.labelMedium,
                color = color,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
fun VoiceWaveformBar(
    level: Float,
    isActive: Boolean,
    isMuted: Boolean,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "waveform")
    val phase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200),
            repeatMode = RepeatMode.Restart
        ),
        label = "wavePhase"
    )

    val barColor = when {
        isMuted -> DangerRed.copy(alpha = 0.5f)
        isActive -> accentColor
        else -> TextMuted.copy(alpha = 0.35f)
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(28.dp)
    ) {
        val barCount = 21
        val spacing = 5.dp.toPx()
        val barWidth = ((size.width - spacing * (barCount - 1)) / barCount).coerceAtLeast(3f)
        val minHeight = 4.dp.toPx()
        val centerIdx = (barCount - 1) / 2f

        for (i in 0 until barCount) {
            val distanceFactor = 1f - (abs(i - centerIdx) / (centerIdx + 1f)) * 0.72f
            val amplitude = if (isActive && !isMuted) {
                val liveLevel = max(0.18f, level.coerceIn(0f, 1f))
                val wave = 0.3f + 0.7f * abs(sin(phase + i * 0.55f))
                (liveLevel * wave * distanceFactor).coerceIn(0.1f, 1f)
            } else {
                0.1f * distanceFactor
            }

            val barHeight = minHeight + (size.height - minHeight) * amplitude
            val left = i * (barWidth + spacing)
            val top = (size.height - barHeight) / 2f

            drawRoundRect(
                color = barColor.copy(alpha = if (isActive && !isMuted) 0.55f + 0.45f * amplitude else 0.35f),
                topLeft = Offset(left, top),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
            )
        }
    }
}

@Composable
fun AccessibilityDisclosureDialog(
    onDismiss: () -> Unit,
    onContinueToSettings: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ElevatedCarbon,
        shape = RoundedCornerShape(24.dp),
        icon = {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(PassionCrimson.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Shield,
                    contentDescription = null,
                    tint = PassionCrimson,
                    modifier = Modifier.size(26.dp)
                )
            }
        },
        title = {
            Text(
                text = "Before You Enable Accessibility",
                style = MaterialTheme.typography.titleLarge,
                color = TextPrimary
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "Passion Drive uses Android Accessibility Service and on-demand Screen Capture so you can control your phone hands-free by voice.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )

                DisclosureBullet(
                    icon = Icons.Rounded.TouchApp,
                    tint = PassionCrimson,
                    title = "What it does",
                    body = "Reads non-sensitive UI layout labels and dispatches taps, swipes, scrolling, and text input ONLY while you run a live session."
                )
                DisclosureBullet(
                    icon = Icons.Rounded.Lock,
                    tint = PrivacyViolet,
                    title = "Banking & payment protection",
                    body = "Password fields are redacted, all overlays detach inside banking/UPI apps, and Payment-Safe Auto-Sleep turns Accessibility off automatically when your session stops."
                )
                DisclosureBullet(
                    icon = Icons.Rounded.Visibility,
                    tint = LiveEmerald,
                    title = "Always under your control",
                    body = "A floating STOP button and persistent notification STOP stay accessible during every session, and hardware keystrokes are never intercepted."
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Not Now", color = TextSecondary)
            }
        },
        confirmButton = {
            Button(
                onClick = onContinueToSettings,
                colors = ButtonDefaults.buttonColors(
                    containerColor = PassionCrimson,
                    contentColor = Color.White
                ),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("Continue to Settings")
            }
        }
    )
}

@Composable
private fun DisclosureBullet(
    icon: ImageVector,
    tint: Color,
    title: String,
    body: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(CardSurface)
            .padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(18.dp)
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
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

@Composable
fun InAppConfirmationDialog(
    confirmation: PendingConfirmation,
    onApprove: () -> Unit,
    onDeny: () -> Unit,
    onStopAll: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDeny,
        containerColor = ElevatedCarbon,
        shape = RoundedCornerShape(24.dp),
        icon = {
            Icon(
                imageVector = Icons.Rounded.Warning,
                contentDescription = null,
                tint = ElectricAmber,
                modifier = Modifier.size(30.dp)
            )
        },
        title = {
            Text(
                text = "Safety Confirmation Required",
                style = MaterialTheme.typography.titleLarge,
                color = TextPrimary
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = PassionCrimson.copy(alpha = 0.2f)
                    ) {
                        Text(
                            text = confirmation.toolName,
                            style = MaterialTheme.typography.labelSmall,
                            color = PassionCrimson,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = CardSurfaceElevated
                    ) {
                        Text(
                            text = confirmation.targetPackage ?: "System UI",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }

                Text(
                    text = confirmation.humanSummary,
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary
                )

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = CardSurface,
                    border = BorderStroke(1.dp, BorderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "REASON",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextMuted
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = confirmation.reason,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))
                OutlinedButton(
                    onClick = onStopAll,
                    modifier = Modifier.fillMaxWidth(),
                    border = BorderStroke(1.dp, DangerRed.copy(alpha = 0.6f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = DangerRed),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Stop All & End Session")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDeny) {
                Text("Deny", color = TextSecondary)
            }
        },
        confirmButton = {
            Button(
                onClick = onApprove,
                colors = ButtonDefaults.buttonColors(
                    containerColor = LiveEmerald,
                    contentColor = ObsidianBg
                ),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Approve Once", fontWeight = FontWeight.Bold)
            }
        }
    )
}
