package com.passiondrive.app.ui.theme

import androidx.compose.ui.graphics.Color

// Core Obsidian & Carbon Surfaces
val ObsidianBg = Color(0xFF0B0D12)
val ElevatedCarbon = Color(0xFF141821)
val CardSurface = Color(0xFF1B212E)
val CardSurfaceElevated = Color(0xFF232B3B)
val BorderSubtle = Color(0xFF2B3548)
val BorderStrong = Color(0xFF3A4760)

// Brand & Semantic Accents
val PassionCrimson = Color(0xFFFF4D6D)
val PassionCrimsonDark = Color(0xFFD92E52)
val ElectricAmber = Color(0xFFFFB703)
val LiveEmerald = Color(0xFF10B981)
val PrivacyViolet = Color(0xFF8B5CF6)
val SkyCyan = Color(0xFF38BDF8)
val DangerRed = Color(0xFFEF4444)
val DangerRedDark = Color(0xFFDC2626)

// Typography Neutrals
val TextPrimary = Color(0xFFF8FAFC)
val TextSecondary = Color(0xFF94A3B8)
val TextMuted = Color(0xFF64748B)

data class AccentPreset(
    val name: String,
    val hex: String,
    val color: Color
)

val OverlayAccentPresets: List<AccentPreset> = listOf(
    AccentPreset("Crimson", "#FF4D6D", PassionCrimson),
    AccentPreset("Amber", "#FFB703", ElectricAmber),
    AccentPreset("Emerald", "#10B981", LiveEmerald),
    AccentPreset("Cyan", "#38BDF8", SkyCyan),
    AccentPreset("Violet", "#8B5CF6", PrivacyViolet)
)

fun parseHexColor(hex: String?, fallback: Color = PassionCrimson): Color {
    if (hex.isNullOrBlank()) return fallback
    return try {
        Color(android.graphics.Color.parseColor(hex.trim()))
    } catch (_: IllegalArgumentException) {
        fallback
    }
}
