package com.allen.televault.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Light = lightColorScheme(
    primary = Color(0xFF2256C4), onPrimary = Color.White, primaryContainer = Color(0xFFDCE8FF),
    onPrimaryContainer = Color(0xFF0A2860), secondary = Color(0xFF006C62), secondaryContainer = Color(0xFFCCF2EB),
    onSecondary = Color.White, onSecondaryContainer = Color(0xFF043E38),
    surfaceContainerLowest = Color.White, surfaceContainerHigh = Color(0xFFE2E9F5),
    surfaceContainerHighest = Color(0xFFDCE3F0), surfaceVariant = Color(0xFFE2E9F5),
    outline = Color(0xFF68758B), surfaceTint = Color(0xFF2256C4),
    tertiary = Color(0xFF216C46), background = Color(0xFFF5F7FC), surface = Color(0xFFF5F7FC),
    surfaceContainer = Color(0xFFEBEFF7), surfaceContainerLow = Color(0xFFFFFFFF),
    onSurface = Color(0xFF14213A), onSurfaceVariant = Color(0xFF4C5A70), outlineVariant = Color(0xFFD6DDE9),
)
private val Dark = darkColorScheme(
    primary = Color(0xFFA8C7FF), onPrimary = Color(0xFF002F70), primaryContainer = Color(0xFF174784),
    onPrimaryContainer = Color(0xFFDCE8FF), secondary = Color(0xFF80D4D5), secondaryContainer = Color(0xFF054F54),
    onSecondary = Color(0xFF003735), onSecondaryContainer = Color(0xFFB1F5EC),
    surfaceContainerLowest = Color(0xFF080F1B), surfaceContainerHigh = Color(0xFF202E44),
    surfaceContainerHighest = Color(0xFF2A3950), surfaceVariant = Color(0xFF29384C),
    outline = Color(0xFF909FB7), surfaceTint = Color(0xFFA8C7FF),
    tertiary = Color(0xFF8ED9AE), background = Color(0xFF0B1220), surface = Color(0xFF0B1220),
    surfaceContainer = Color(0xFF192438), surfaceContainerLow = Color(0xFF121D30),
    onSurface = Color(0xFFE3EAF6), onSurfaceVariant = Color(0xFFB3BFD1), outlineVariant = Color(0xFF334158),
)

@Composable
fun TeleVaultTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (darkTheme) Dark else Light, typography = Typography, content = content)
}
