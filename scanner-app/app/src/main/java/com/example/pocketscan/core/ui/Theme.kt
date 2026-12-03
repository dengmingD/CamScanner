package com.example.pocketscan.core.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF0B3D6E),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD7E4F5),
    onPrimaryContainer = Color(0xFF062844),
    secondary = Color(0xFF4C6178),
    onSecondary = Color.White,
    surface = Color(0xFFF7F8FA),
    onSurface = Color(0xFF1F2328),
    surfaceVariant = Color(0xFFE6EBF1),
    onSurfaceVariant = Color(0xFF44515E),
    outline = Color(0xFFB7C1CC)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF9FC7F0),
    onPrimary = Color(0xFF00213A),
    primaryContainer = Color(0xFF0B3D6E),
    onPrimaryContainer = Color(0xFFD7E4F5),
    secondary = Color(0xFFB4C8DC),
    onSecondary = Color(0xFF1E3245),
    surface = Color(0xFF12171C),
    onSurface = Color(0xFFE4E8EC),
    surfaceVariant = Color(0xFF2A3138),
    onSurfaceVariant = Color(0xFFC0C8D0),
    outline = Color(0xFF5A6570)
)

@Composable
fun PocketScanTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = Typography(),
        content = content
    )
}
