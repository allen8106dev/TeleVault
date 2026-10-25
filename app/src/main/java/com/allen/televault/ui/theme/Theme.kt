package com.allen.televault.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Light = lightColorScheme(
    primary = Color(0xFF165DDE), onPrimary = Color.White, primaryContainer = Color(0xFFDCE8FF),
    onPrimaryContainer = Color(0xFF0A2860), secondary = Color(0xFF0B6E76), secondaryContainer = Color(0xFFD1F4F2),
    tertiary = Color(0xFF27734E), background = Color(0xFFF5F7FC), surface = Color(0xFFF5F7FC),
    surfaceContainer = Color(0xFFEBEFF7), surfaceContainerLow = Color(0xFFFFFFFF),
    onSurface = Color(0xFF14213A), onSurfaceVariant = Color(0xFF4C5A70), outlineVariant = Color(0xFFD6DDE9),
)
private val Dark = darkColorScheme(
    primary = Color(0xFFA8C7FF), onPrimary = Color(0xFF002F70), primaryContainer = Color(0xFF174784),
    onPrimaryContainer = Color(0xFFDCE8FF), secondary = Color(0xFF80D4D5), secondaryContainer = Color(0xFF054F54),
    tertiary = Color(0xFF8ED9AE), background = Color(0xFF0B1220), surface = Color(0xFF0B1220),
    surfaceContainer = Color(0xFF192438), surfaceContainerLow = Color(0xFF121D30),
    onSurface = Color(0xFFE3EAF6), onSurfaceVariant = Color(0xFFB3BFD1), outlineVariant = Color(0xFF334158),
)

@Composable
fun TeleVaultTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (darkTheme) Dark else Light, typography = Typography, content = content)
}
