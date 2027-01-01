package com.passiondrive.app.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.passiondrive.app.BuildConfig
import com.passiondrive.app.core.model.AppSettings
import com.passiondrive.app.ui.components.PassionCard
import com.passiondrive.app.ui.theme.BorderSubtle
import com.passiondrive.app.ui.theme.CardSurfaceElevated
import com.passiondrive.app.ui.theme.DangerRed
import com.passiondrive.app.ui.theme.ElectricAmber
import com.passiondrive.app.ui.theme.LiveEmerald
import com.passiondrive.app.ui.theme.ObsidianBg
import com.passiondrive.app.ui.theme.OverlayAccentPresets
import com.passiondrive.app.ui.theme.PassionCrimson
import com.passiondrive.app.ui.theme.PrivacyViolet
import com.passiondrive.app.ui.theme.SkyCyan
import com.passiondrive.app.ui.theme.TextMuted
import com.passiondrive.app.ui.theme.TextPrimary
import com.passiondrive.app.ui.theme.TextSecondary
import com.passiondrive.app.ui.theme.parseHexColor
import java.util.Locale

private val PresetModels = listOf(
    "gemini-live-1" to "Recommended",
    "gemini-4-live" to "Preview"
)

private val PresetVoices = listOf(
    "Puck" to "Upbeat",
    "Charon" to "Calm",
    "Kore" to "Crisp",
    "Fenrir" to "Deep",
    "Aoede" to "Warm"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    hasApiKey: Boolean,
    maskedApiKey: String,
    apiKeyFeedback: String?,
    anonymousInstallIdPrefix: String = "",
    onSaveApiKey: (String) -> Unit,
    onTestApiKey: (String?) -> Unit,
    onClearApiKey: () -> Unit,
    onModelSelected: (String) -> Unit,
    onVoiceSelected: (String) -> Unit,
    onFpsChanged: (Float) -> Unit,
    onSafetyGuardrailsChanged: (Boolean) -> Unit,
    onConfirmHighRiskChanged: (Boolean) -> Unit,
    onAutoPauseSensitiveChanged: (Boolean) -> Unit,
    onAutoDisableAccessibilityChanged: (Boolean) -> Unit = {},
    onShowCaptionsChanged: (Boolean) -> Unit,
    onTelemetryEnabledChanged: (Boolean) -> Unit = {},
    onAccentSelected: (String) -> Unit,
    onAddProtectedPackage: (String) -> Unit,
    onRemoveProtectedPackage: (String) -> Unit
) {
    val context = LocalContext.current
    val accent = parseHexColor(settings.overlayAccentHex, PassionCrimson)

    var apiKeyDraft by remember { mutableStateOf("") }
    var showApiKeyPlain by remember { mutableStateOf(false) }
    var customModelDraft by rememberSaveable(settings.modelName) {
        mutableStateOf(
            if (PresetModels.none { it.first == settings.modelName }) settings.modelName else ""
        )
    }
    var newPackageDraft by rememberSaveable { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Column {
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.headlineMedium,
                    color = TextPrimary
                )
                Text(
                    text = "Configure Gemini Live, audio voice, safety guardrails, and HUD style",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
        }

        // 1. Gemini Live API Key Card
        item {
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
                        Icon(
                            imageVector = Icons.Rounded.Key,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "Gemini Live API Key",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (hasApiKey) LiveEmerald.copy(alpha = 0.16f) else ElectricAmber.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = if (hasApiKey) "Stored" else "Not Set",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (hasApiKey) LiveEmerald else ElectricAmber,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                if (hasApiKey && maskedApiKey.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = ObsidianBg,
                        border = BorderStroke(1.dp, BorderSubtle),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = maskedApiKey,
                                style = MaterialTheme.typography.labelMedium,
                                color = TextPrimary
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Lock,
                                    contentDescription = null,
                                    tint = LiveEmerald,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = "Keystore AES-256",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = LiveEmerald
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                }

                OutlinedTextField(
                    value = apiKeyDraft,
                    onValueChange = { apiKeyDraft = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = {
                        Text(
                            text = if (hasApiKey) "Paste new Gemini API key to replace…" else "Paste Gemini API key (AIza…)",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextMuted
                        )
                    },
                    visualTransformation = if (showApiKeyPlain) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(onClick = { showApiKeyPlain = !showApiKeyPlain }) {
                            Icon(
                                imageVector = if (showApiKeyPlain) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (showApiKeyPlain) "Hide key" else "Reveal key",
                                tint = TextSecondary
                            )
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = accent,
                        unfocusedBorderColor = BorderSubtle,
                        focusedContainerColor = ObsidianBg,
                        unfocusedContainerColor = ObsidianBg,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary
                    )
                )

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            onSaveApiKey(apiKeyDraft)
                            apiKeyDraft = ""
                        },
                        enabled = apiKeyDraft.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = accent,
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Save Key")
                    }
                    OutlinedButton(
                        onClick = { onTestApiKey(apiKeyDraft.ifBlank { null }) },
                        border = BorderStroke(1.dp, BorderSubtle),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Verify", color = TextPrimary)
                    }
                    if (hasApiKey) {
                        TextButton(onClick = {
                            onClearApiKey()
                            apiKeyDraft = ""
                        }) {
                            Text("Clear", color = DangerRed)
                        }
                    }
                }

                if (!apiKeyFeedback.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = apiKeyFeedback,
                        style = MaterialTheme.typography.bodySmall,
                        color = SkyCyan
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(ObsidianBg.copy(alpha = 0.6f))
                        .clickable {
                            runCatching {
                                val intent = Intent(
                                    Intent.ACTION_VIEW,
                                    Uri.parse("https://aistudio.google.com/apikey")
                                )
                                context.startActivity(intent)
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Get a key at Google AI Studio",
                            style = MaterialTheme.typography.labelLarge,
                            color = SkyCyan
                        )
                        Text(
                            text = "aistudio.google.com/apikey · Encrypted locally in Android Keystore",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = "Open Google AI Studio",
                        tint = SkyCyan,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // 2. Model, Voice & Screen FPS Card
        item {
            PassionCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.RecordVoiceOver,
                        contentDescription = null,
                        tint = ElectricAmber,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "Model, Voice & Vision",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "Live Model",
                    style = MaterialTheme.typography.titleSmall,
                    color = TextSecondary
                )
                Spacer(modifier = Modifier.height(6.dp))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    PresetModels.forEach { (modelId, tag) ->
                        val selected = settings.modelName == modelId
                        FilterChip(
                            selected = selected,
                            onClick = {
                                onModelSelected(modelId)
                                customModelDraft = ""
                            },
                            label = { Text("$modelId · $tag") },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = accent.copy(alpha = 0.22f),
                                selectedLabelColor = TextPrimary,
                                containerColor = ObsidianBg,
                                labelColor = TextSecondary
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = BorderSubtle,
                                selectedBorderColor = accent
                            )
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = customModelDraft,
                        onValueChange = { customModelDraft = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        placeholder = {
                            Text(
                                text = "Custom model ID (current: ${settings.modelName})",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextMuted
                            )
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = accent,
                            unfocusedBorderColor = BorderSubtle,
                            focusedContainerColor = ObsidianBg,
                            unfocusedContainerColor = ObsidianBg,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                    OutlinedButton(
                        onClick = {
                            if (customModelDraft.isNotBlank()) {
                                onModelSelected(customModelDraft.trim())
                            }
                        },
                        enabled = customModelDraft.isNotBlank(),
                        border = BorderStroke(1.dp, accent.copy(alpha = 0.6f)),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Apply", color = accent)
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "Voice Persona",
                    style = MaterialTheme.typography.titleSmall,
                    color = TextSecondary
                )
                Spacer(modifier = Modifier.height(6.dp))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    PresetVoices.forEach { (voice, vibe) ->
                        val selected = settings.voiceName.equals(voice, ignoreCase = true)
                        FilterChip(
                            selected = selected,
                            onClick = { onVoiceSelected(voice) },
                            label = { Text("$voice ($vibe)") },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ElectricAmber.copy(alpha = 0.2f),
                                selectedLabelColor = TextPrimary,
                                containerColor = ObsidianBg,
                                labelColor = TextSecondary
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = BorderSubtle,
                                selectedBorderColor = ElectricAmber
                            )
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Live Screen Capture Rate",
                        style = MaterialTheme.typography.titleSmall,
                        color = TextSecondary
                    )
                    Text(
                        text = String.format(Locale.US, "%.1f FPS", settings.screenFps),
                        style = MaterialTheme.typography.labelLarge,
                        color = accent,
                        fontWeight = FontWeight.Bold
                    )
                }
                Slider(
                    value = settings.screenFps.coerceIn(0.5f, 1.0f),
                    onValueChange = onFpsChanged,
                    valueRange = 0.5f..1.0f,
                    steps = 4,
                    colors = SliderDefaults.colors(
                        thumbColor = accent,
                        activeTrackColor = accent,
                        inactiveTrackColor = BorderSubtle
                    )
                )
                Text(
                    text = "Lower FPS saves battery & bandwidth; 1.0 FPS provides crispest real-time visual guidance.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMuted
                )
            }
        }

        // 3. Safety & Privacy Guardrails + Overlay Theme Card
        item {
            PassionCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Shield,
                        contentDescription = null,
                        tint = LiveEmerald,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "Safety & Privacy Guardrails",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                SettingsSwitchRow(
                    title = "Master Safety Guardrails",
                    subtitle = "Enforce rate limits, sensitive-field redaction, and action policies",
                    checked = settings.safetyGuardrailsEnabled,
                    accent = LiveEmerald,
                    onCheckedChange = onSafetyGuardrailsChanged
                )
                HorizontalDivider(color = BorderSubtle.copy(alpha = 0.5f), modifier = Modifier.padding(vertical = 8.dp))
                SettingsSwitchRow(
                    title = "Confirm High-Risk Actions",
                    subtitle = "Pause and ask approval before sending messages, paying, deleting, or typing passwords",
                    checked = settings.confirmHighRiskActions,
                    accent = ElectricAmber,
                    onCheckedChange = onConfirmHighRiskChanged
                )
                HorizontalDivider(color = BorderSubtle.copy(alpha = 0.5f), modifier = Modifier.padding(vertical = 8.dp))
                SettingsSwitchRow(
                    title = "Auto-Pause in Banking & Password Apps",
                    subtitle = "Automatically suspend screen capture, detach all overlays, and block automation inside banking & UPI apps",
                    checked = settings.autoPauseSensitiveApps,
                    accent = PrivacyViolet,
                    onCheckedChange = onAutoPauseSensitiveChanged
                )
                HorizontalDivider(color = BorderSubtle.copy(alpha = 0.5f), modifier = Modifier.padding(vertical = 8.dp))
                SettingsSwitchRow(
                    title = "Payment-Safe Auto-Sleep",
                    subtitle = "Automatically disable Accessibility Service (disableSelf) when your session stops so UPI & banking apps are not blocked",
                    checked = settings.autoDisableAccessibilityOnStop,
                    accent = LiveEmerald,
                    onCheckedChange = onAutoDisableAccessibilityChanged
                )
                HorizontalDivider(color = BorderSubtle.copy(alpha = 0.5f), modifier = Modifier.padding(vertical = 8.dp))
                SettingsSwitchRow(
                    title = "Show Floating Live Captions",
                    subtitle = "Display rolling real-time transcript snippet inside the floating HUD",
                    checked = settings.showFloatingCaptions,
                    accent = SkyCyan,
                    onCheckedChange = onShowCaptionsChanged
                )
                HorizontalDivider(color = BorderSubtle.copy(alpha = 0.5f), modifier = Modifier.padding(vertical = 8.dp))
                SettingsSwitchRow(
                    title = "Anonymous Diagnostics & Crash Reports",
                    subtitle = buildString {
                        append("Share opt-in zero-PII app health & redacted crash traces")
                        if (anonymousInstallIdPrefix.isNotBlank()) {
                            append(" (ID: $anonymousInstallIdPrefix…)")
                        }
                        append(". Never uploads screenshots, transcripts, or API keys.")
                    },
                    checked = settings.telemetryEnabled,
                    accent = SkyCyan,
                    onCheckedChange = onTelemetryEnabledChanged
                )

                Spacer(modifier = Modifier.height(16.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Palette,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Overlay & Skydive Highlight Accent",
                        style = MaterialTheme.typography.titleSmall,
                        color = TextPrimary
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    OverlayAccentPresets.forEach { preset ->
                        val isSelected = settings.overlayAccentHex.equals(preset.hex, ignoreCase = true)
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onAccentSelected(preset.hex) }
                                .padding(horizontal = 6.dp, vertical = 4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(preset.color)
                                    .border(
                                        width = if (isSelected) 2.5.dp else 1.dp,
                                        color = if (isSelected) Color.White else Color.Transparent,
                                        shape = CircleShape
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = "Selected",
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = preset.name,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isSelected) TextPrimary else TextMuted
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "Custom Protected Apps",
                    style = MaterialTheme.typography.titleSmall,
                    color = TextPrimary
                )
                Text(
                    text = "Built-in banking, wallet, and password manager apps are already protected. Add extra package IDs below:",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = newPackageDraft,
                        onValueChange = { newPackageDraft = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        placeholder = {
                            Text(
                                text = "e.g. com.mybank.mobile",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextMuted
                            )
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = PrivacyViolet,
                            unfocusedBorderColor = BorderSubtle,
                            focusedContainerColor = ObsidianBg,
                            unfocusedContainerColor = ObsidianBg,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (newPackageDraft.contains('.')) PrivacyViolet else CardSurfaceElevated
                    ) {
                        IconButton(
                            onClick = {
                                if (newPackageDraft.contains('.')) {
                                    onAddProtectedPackage(newPackageDraft)
                                    newPackageDraft = ""
                                }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = "Add protected package",
                                tint = if (newPackageDraft.contains('.')) Color.White else TextMuted
                            )
                        }
                    }
                }

                if (settings.protectedPackages.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        settings.protectedPackages.sorted().forEach { pkg ->
                            InputChip(
                                selected = false,
                                onClick = { onRemoveProtectedPackage(pkg) },
                                label = {
                                    Text(
                                        text = pkg,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                trailingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Remove $pkg",
                                        modifier = Modifier.size(14.dp)
                                    )
                                },
                                colors = InputChipDefaults.inputChipColors(
                                    containerColor = PrivacyViolet.copy(alpha = 0.16f),
                                    labelColor = TextPrimary,
                                    trailingIconColor = TextSecondary
                                ),
                                border = InputChipDefaults.inputChipBorder(
                                    enabled = true,
                                    selected = false,
                                    borderColor = PrivacyViolet.copy(alpha = 0.45f)
                                )
                            )
                        }
                    }
                }
            }
        }

        // 4. About & Compliance Card
        item {
            PassionCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = null,
                        tint = SkyCyan,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "About & Privacy Guarantees",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Passion Drive v${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.titleSmall,
                    color = TextPrimary
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "• Hardware-backed Android Keystore encryption for your Gemini API key.\n" +
                        "• Screen capture (MediaProjection) and Accessibility actions run strictly during user-started sessions.\n" +
                        "• Zero hardware keystroke interception; overlays completely detach inside banking & UPI apps.\n" +
                        "• Payment-Safe Auto-Sleep disables Accessibility automatically when your session stops.\n" +
                        "• Opt-in zero-PII diagnostics & crash reports can be turned off anytime above.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
        }

        item { Spacer(modifier = Modifier.height(12.dp)) }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    accent: Color,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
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
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = accent,
                uncheckedThumbColor = TextSecondary,
                uncheckedTrackColor = ObsidianBg,
                uncheckedBorderColor = BorderSubtle
            )
        )
    }
}
