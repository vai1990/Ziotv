package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val PlusTvDarkColorScheme = darkColorScheme(
    primary = VistaarAccent,
    onPrimary = VistaarInk,
    primaryContainer = VistaarAccentDark,
    onPrimaryContainer = VistaarText,
    secondary = VistaarText,
    onSecondary = VistaarInk,
    secondaryContainer = VistaarSurfaceBright,
    onSecondaryContainer = VistaarText,
    tertiary = VistaarStar,
    onTertiary = VistaarInk,
    background = VistaarBg,
    onBackground = VistaarText,
    surface = VistaarSurface2,
    onSurface = VistaarText,
    surfaceVariant = VistaarSurface,
    onSurfaceVariant = VistaarMuted,
    surfaceContainerLowest = VistaarBg,
    surfaceContainerLow = VistaarSurface2,
    surfaceContainer = VistaarSurface,
    surfaceContainerHigh = VistaarSurfaceBright,
    outline = Color(0xFF2A303C),
    outlineVariant = VistaarHair,
    error = VistaarLive,
    onError = Color.White,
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
