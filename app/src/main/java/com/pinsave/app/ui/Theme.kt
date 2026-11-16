package com.pinsave.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Red = Color(0xFF973544)
val RedDeep = Color(0xFF722031)
val Cream = Color(0xFFF4E4CD)
val CreamDeep = Color(0xFFEBD3B6)
val Ink = Color(0xFF3A1A20)

private val LightScheme = lightColorScheme(
    primary = Red, onPrimary = Cream,
    primaryContainer = CreamDeep, onPrimaryContainer = RedDeep,
    secondary = RedDeep, onSecondary = Cream,
    secondaryContainer = CreamDeep, onSecondaryContainer = RedDeep,
    errorContainer = Color(0xFFF6D5CF), onErrorContainer = Color(0xFF5A1410),
    background = Cream, onBackground = Ink,
    surface = Color(0xFFFBF1E3), onSurface = Ink,
    surfaceVariant = CreamDeep, onSurfaceVariant = Color(0xFF6B3B44),
    outline = Color(0xFFC9A98E), error = Color(0xFFB3261E)
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFFE0788A), onPrimary = Color(0xFF2B0E14),
    primaryContainer = Color(0xFF4A1A24), onPrimaryContainer = Cream,
    secondary = Cream, onSecondary = Ink,
    secondaryContainer = Color(0xFF4A1A24), onSecondaryContainer = Cream,
    errorContainer = Color(0xFF5A1410), onErrorContainer = Color(0xFFFFDAD4),
    background = Color(0xFF1C1013), onBackground = Cream,
    surface = Color(0xFF2A171B), onSurface = Cream,
    surfaceVariant = Color(0xFF3A2328), onSurfaceVariant = Color(0xFFD9BFA8),
    outline = Color(0xFF6A4A50), error = Color(0xFFFFB4AB)
)

@Composable
fun PinsaveTheme(mode: String, content: @Composable () -> Unit) {
    val dark = when (mode) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
    MaterialTheme(colorScheme = if (dark) DarkScheme else LightScheme, content = content)
}
