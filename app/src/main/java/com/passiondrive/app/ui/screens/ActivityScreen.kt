package com.passiondrive.app.ui.screens

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.passiondrive.app.core.model.AuditLogEntry
import com.passiondrive.app.core.model.SafetyDecisionType
import com.passiondrive.app.core.model.SessionUiState
import com.passiondrive.app.core.model.Speaker
import com.passiondrive.app.core.model.TranscriptEntry
import com.passiondrive.app.ui.components.PassionCard
import com.passiondrive.app.ui.theme.BorderSubtle
import com.passiondrive.app.ui.theme.CardSurface
import com.passiondrive.app.ui.theme.CardSurfaceElevated
import com.passiondrive.app.ui.theme.DangerRed
import com.passiondrive.app.ui.theme.ElectricAmber
import com.passiondrive.app.ui.theme.ElevatedCarbon
import com.passiondrive.app.ui.theme.LiveEmerald
import com.passiondrive.app.ui.theme.ObsidianBg
import com.passiondrive.app.ui.theme.PassionCrimson
import com.passiondrive.app.ui.theme.SkyCyan
import com.passiondrive.app.ui.theme.TextMuted
import com.passiondrive.app.ui.theme.TextPrimary
import com.passiondrive.app.ui.theme.TextSecondary
import com.passiondrive.app.ui.theme.parseHexColor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ActivityScreen(
    sessionState: SessionUiState,
    accentHex: String,
    onClearLogs: () -> Unit
) {
    val context = LocalContext.current
    val accent = parseHexColor(accentHex, PassionCrimson)
    var selectedSegment by rememberSaveable { mutableIntStateOf(0) } // 0 = Transcript, 1 = Audit Log
    var searchQuery by rememberSaveable { mutableStateOf("") }

    val query = searchQuery.trim().lowercase()
    val filteredTranscripts = remember(sessionState.transcripts, query) {
        if (query.isEmpty()) sessionState.transcripts
        else sessionState.transcripts.filter {
            it.text.lowercase().contains(query) || it.speaker.name.lowercase().contains(query)
        }
    }
    val filteredAuditLogs = remember(sessionState.auditLogs, query) {
        if (query.isEmpty()) sessionState.auditLogs.reversed()
        else sessionState.auditLogs.filter {
            it.toolName.lowercase().contains(query) ||
                it.summary.lowercase().contains(query) ||
                (it.targetPackage?.lowercase()?.contains(query) == true) ||
                it.detail.lowercase().contains(query)
        }.reversed()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        // Header + Export / Clear
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "Activity & Audit",
                    style = MaterialTheme.typography.headlineMedium,
                    color = TextPrimary
                )
                Text(
                    text = "${sessionState.transcripts.size} messages · ${sessionState.auditLogs.size} tool actions",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(
                    onClick = {
                        exportActivityLog(context, sessionState.transcripts, sessionState.auditLogs)
                    },
                    enabled = sessionState.transcripts.isNotEmpty() || sessionState.auditLogs.isNotEmpty()
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = "Export activity log",
                        tint = TextSecondary
                    )
                }
                IconButton(
                    onClick = onClearLogs,
                    enabled = sessionState.transcripts.isNotEmpty() || sessionState.auditLogs.isNotEmpty()
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "Clear logs",
                        tint = DangerRed.copy(alpha = 0.85f)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Segmented Toggle: Live Transcript vs Safety Audit Log
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = ElevatedCarbon,
            border = BorderStroke(1.dp, BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(modifier = Modifier.padding(4.dp)) {
                SegmentTab(
                    label = "Live Transcript",
                    count = sessionState.transcripts.size,
                    selected = selectedSegment == 0,
                    accent = accent,
                    onClick = { selectedSegment = 0 },
                    modifier = Modifier.weight(1f)
                )
                SegmentTab(
                    label = "Safety Audit",
                    count = sessionState.auditLogs.size,
                    selected = selectedSegment == 1,
                    accent = ElectricAmber,
                    onClick = { selectedSegment = 1 },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Search input
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = TextMuted,
                    modifier = Modifier.size(18.dp)
                )
            },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Clear search",
                            tint = TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            },
            placeholder = {
                Text(
                    text = if (selectedSegment == 0) "Search transcripts…" else "Search tool calls, apps, decisions…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextMuted
                )
            },
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = accent,
                unfocusedBorderColor = BorderSubtle,
                focusedContainerColor = ElevatedCarbon,
                unfocusedContainerColor = ElevatedCarbon,
                focusedTextColor = TextPrimary,
                unfocusedTextColor = TextPrimary
            )
        )

        Spacer(modifier = Modifier.height(12.dp))

        if (selectedSegment == 0) {
            if (filteredTranscripts.isEmpty()) {
                EmptyActivityPlaceholder(
                    icon = Icons.Rounded.Forum,
                    title = if (query.isEmpty()) "No live transcripts yet" else "No matching transcripts",
                    subtitle = if (query.isEmpty()) {
                        "Start a Passion Drive session or send a Quick Command to see voice replies and actions in real time."
                    } else {
                        "Try a different search filter."
                    }
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(filteredTranscripts, key = { it.id }) { entry ->
                        TranscriptBubbleItem(entry = entry, accent = accent)
                    }
                }
            }
        } else {
            if (filteredAuditLogs.isEmpty()) {
                EmptyActivityPlaceholder(
                    icon = Icons.Rounded.Shield,
                    title = if (query.isEmpty()) "No audit records yet" else "No matching audit entries",
                    subtitle = if (query.isEmpty()) {
                        "Every tap, swipe, text input, and safety decision is logged here transparently."
                    } else {
                        "Try searching by tool name or package ID."
                    }
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(filteredAuditLogs, key = { it.id }) { entry ->
                        AuditLogCard(entry = entry)
                    }
                }
            }
        }
    }
}

@Composable
private fun SegmentTab(
    label: String,
    count: Int,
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
        color = if (selected) accent.copy(alpha = 0.18f) else Color.Transparent,
        border = if (selected) BorderStroke(1.dp, accent.copy(alpha = 0.5f)) else null
    ) {
        Row(
            modifier = Modifier.padding(vertical = 9.dp, horizontal = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) TextPrimary else TextSecondary
            )
            if (count > 0) {
                Spacer(modifier = Modifier.width(6.dp))
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (selected) accent else CardSurfaceElevated
                ) {
                    Text(
                        text = count.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (selected) Color.White else TextSecondary,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun TranscriptBubbleItem(
    entry: TranscriptEntry,
    accent: Color
) {
    val timeText = remember(entry.timestampMs) { formatTime(entry.timestampMs) }

    when (entry.speaker) {
        Speaker.USER -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                Surface(
                    modifier = Modifier.widthIn(max = 300.dp),
                    shape = RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp),
                    color = accent.copy(alpha = 0.22f),
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.5f))
                ) {
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Text(
                            text = entry.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextPrimary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "You · $timeText",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary
                        )
                    }
                }
            }
        }

        Speaker.GEMINI -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Start
            ) {
                Surface(
                    modifier = Modifier.widthIn(max = 310.dp),
                    shape = RoundedCornerShape(18.dp, 18.dp, 18.dp, 4.dp),
                    color = CardSurface,
                    border = BorderStroke(1.dp, BorderSubtle)
                ) {
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = SkyCyan,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "Passion Drive · $timeText",
                                style = MaterialTheme.typography.labelSmall,
                                color = SkyCyan
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = entry.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextPrimary
                        )
                    }
                }
            }
        }

        Speaker.ACTION -> {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = ElectricAmber.copy(alpha = 0.1f),
                border = BorderStroke(1.dp, ElectricAmber.copy(alpha = 0.35f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Bolt,
                        contentDescription = null,
                        tint = ElectricAmber,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = entry.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = timeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = TextMuted
                    )
                }
            }
        }

        Speaker.SYSTEM -> {
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = ElevatedCarbon,
                    border = BorderStroke(1.dp, BorderSubtle)
                ) {
                    Text(
                        text = "${entry.text} · $timeText",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun AuditLogCard(entry: AuditLogEntry) {
    val timeText = remember(entry.timestampMs) { formatTime(entry.timestampMs) }
    val (decisionLabel, decisionColor) = when (entry.decision) {
        SafetyDecisionType.ALLOW -> "ALLOW" to LiveEmerald
        SafetyDecisionType.REQUIRE_CONFIRMATION -> "CONFIRM" to ElectricAmber
        SafetyDecisionType.BLOCK -> "BLOCK" to DangerRed
    }

    PassionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = decisionColor.copy(alpha = 0.18f),
                    border = BorderStroke(1.dp, decisionColor.copy(alpha = 0.45f))
                ) {
                    Text(
                        text = decisionLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = decisionColor,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
                Text(
                    text = entry.toolName,
                    style = MaterialTheme.typography.titleSmall,
                    color = TextPrimary
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = if (entry.succeeded) Icons.Rounded.CheckCircle else Icons.Rounded.Error,
                    contentDescription = if (entry.succeeded) "Succeeded" else "Failed",
                    tint = if (entry.succeeded) LiveEmerald else DangerRed,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = timeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = entry.summary,
            style = MaterialTheme.typography.bodyMedium,
            color = TextPrimary
        )

        if (!entry.targetPackage.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = ObsidianBg
            ) {
                Text(
                    text = entry.targetPackage,
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }

        if (entry.detail.isNotBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = entry.detail,
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
        }
    }
}

@Composable
private fun EmptyActivityPlaceholder(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = TextMuted,
                modifier = Modifier.size(44.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = TextPrimary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
        }
    }
}

private fun formatTime(timestampMs: Long): String {
    return try {
        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(timestampMs))
    } catch (_: Exception) {
        ""
    }
}

private fun exportActivityLog(
    context: Context,
    transcripts: List<TranscriptEntry>,
    auditLogs: List<AuditLogEntry>
) {
    val sb = StringBuilder()
    sb.appendLine("=== Passion Drive Activity & Safety Audit Export ===")
    sb.appendLine()
    sb.appendLine("--- Transcript (${transcripts.size}) ---")
    transcripts.forEach { t ->
        sb.appendLine("[${formatTime(t.timestampMs)}] ${t.speaker.name}: ${t.text}")
    }
    sb.appendLine()
    sb.appendLine("--- Safety Audit Log (${auditLogs.size}) ---")
    auditLogs.forEach { a ->
        sb.appendLine(
            "[${formatTime(a.timestampMs)}] ${a.decision.name} | ${a.toolName} | " +
                "${a.targetPackage ?: "system"} | ok=${a.succeeded} | ${a.summary} ${a.detail}"
        )
    }

    val shareIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "Passion Drive Activity & Audit Log")
        putExtra(Intent.EXTRA_TEXT, sb.toString())
    }
    context.startActivity(Intent.createChooser(shareIntent, "Export Passion Drive Log"))
}
