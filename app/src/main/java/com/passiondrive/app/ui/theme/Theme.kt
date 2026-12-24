package com.passiondrive.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

@Composable
fun PassionDriveTheme(
    accentHex: String = "#FF4D6D",
    content: @Composable () -> Unit
) {
    val accent = parseHexColor(accentHex, PassionCrimson)
    val colorScheme = darkColorScheme(
        primary = accent,
        onPrimary = Color.White,
        primaryContainer = accent.copy(alpha = 0.2f),
        onPrimaryContainer = TextPrimary,
        secondary = ElectricAmber,
        onSecondary = ObsidianBg,
        secondaryContainer = ElectricAmber.copy(alpha = 0.16f),
        onSecondaryContainer = ElectricAmber,
        tertiary = SkyCyan,
        onTertiary = ObsidianBg,
        tertiaryContainer = SkyCyan.copy(alpha = 0.16f),
        onTertiaryContainer = SkyCyan,
        background = ObsidianBg,
        onBackground = TextPrimary,
        surface = ElevatedCarbon,
        onSurface = TextPrimary,
        surfaceVariant = CardSurface,
        onSurfaceVariant = TextSecondary,
        surfaceContainerLowest = ObsidianBg,
        surfaceContainerLow = ElevatedCarbon,
        surfaceContainer = CardSurface,
        surfaceContainerHigh = CardSurfaceElevated,
        outline = BorderSubtle,
        outlineVariant = BorderStrong,
        error = DangerRed,
        onError = Color.White,
        errorContainer = DangerRed.copy(alpha = 0.18f),
        onErrorContainer = Color(0xFFFCA5A5)
    )

    MaterialTheme(
        colorScheme = colorScheme,
        typography = PassionDriveTypography,
        content = content
    )
}
