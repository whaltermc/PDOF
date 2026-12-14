package io.pdof.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Dark = darkColorScheme(
    primary = Color(0xFF7AC7FF),
    onPrimary = Color(0xFF00243A),
    primaryContainer = Color(0xFF00344F),
    onPrimaryContainer = Color(0xFFCCE7FF),
    secondary = Color(0xFFB8C8DA),
    background = Color(0xFF101318),
    onBackground = Color(0xFFE2E6EC),
    surface = Color(0xFF161A20),
    onSurface = Color(0xFFE2E6EC),
    surfaceVariant = Color(0xFF22272F),
    onSurfaceVariant = Color(0xFFC3CAD4),
    error = Color(0xFFFFB4AB),
)

private val Light = lightColorScheme(
    primary = Color(0xFF00639B),
    secondary = Color(0xFF51606F),
)

@Composable
fun PdofTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) Dark else Light,
        content = content,
    )
}
