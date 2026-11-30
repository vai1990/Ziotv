package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val PlusTvDarkColorScheme = darkColorScheme(
    primary = ElectricCrimson,
    onPrimary = Color.White,
    primaryContainer = ElectricCrimsonDark,
    onPrimaryContainer = TextPrimary,
    secondary = BroadcastCyan,
    onSecondary = ObsidianBg,
    secondaryContainer = BroadcastCyanDark,
    onSecondaryContainer = TextPrimary,
    tertiary = AmberSignal,
    onTertiary = ObsidianBg,
    background = ObsidianBg,
    onBackground = TextPrimary,
    surface = ObsidianSurface,
    onSurface = TextPrimary,
    surfaceVariant = ObsidianSurfaceHigh,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = ObsidianBg,
    surfaceContainerLow = ObsidianSurface,
    surfaceContainer = ObsidianSurfaceHigh,
    surfaceContainerHigh = ObsidianSurfaceBright,
    outline = ObsidianOutline,
    outlineVariant = Color(0xFF1E293B),
    error = Color(0xFFFF5C77),
    onError = ObsidianBg,
)

@Composable
fun PlusTvTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = PlusTvDarkColorScheme,
        typography = Typography,
        content = content,
    )
}

@Composable
fun MyApplicationTheme(
    darkTheme: Boolean = true,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    PlusTvTheme(content = content)
}
