package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val NeonChatColorScheme = lightColorScheme(
    primary = NeonPink,
    onPrimary = Color.White,
    primaryContainer = NeonPinkLight,
    onPrimaryContainer = NeonPink,

    secondary = NeonCyan,
    onSecondary = Color.White,
    secondaryContainer = NeonCyanLight,
    onSecondaryContainer = NeonCyan,

    tertiary = NeonPurple,
    onTertiary = Color.White,
    tertiaryContainer = NeonPurpleLight,
    onTertiaryContainer = NeonPurple,

    background = BackgroundLight,
    onBackground = TextPrimary,

    surface = SurfaceLight,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceVariantLight,
    onSurfaceVariant = TextSecondary,

    outline = BorderLight,
    outlineVariant = BorderLight.copy(alpha = 0.5f),

    error = ErrorRed,
    onError = Color.White
)

@Composable
fun NeonChatTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = NeonChatColorScheme,
        typography = Typography,
        content = content
    )
}
