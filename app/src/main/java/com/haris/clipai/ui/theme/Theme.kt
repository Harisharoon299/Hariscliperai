package com.haris.clipai.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val GamingScheme = darkColorScheme(
    primary = Neon,
    onPrimary = Ink,
    primaryContainer = NeonDim,
    onPrimaryContainer = Neon,
    secondary = Neon,
    onSecondary = Ink,
    background = Ink,
    onBackground = TextPrimary,
    surface = Charcoal,
    onSurface = TextPrimary,
    surfaceVariant = CardColor,
    onSurfaceVariant = TextSecondary,
    outline = Color(0xFF3A3A3C),
    error = Danger
)

@Composable
fun HarisClipTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = GamingScheme, typography = AppTypography, content = content)
}
