package com.x6812.kprobe.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

enum class AppThemeMode { DARK, AMOLED_BLACK, LIGHT, SYSTEM }

private val CyberDarkPalette = darkColorScheme(
    primary = Color(0xFF56D6F4),
    onPrimary = Color(0xFF003642),
    primaryContainer = Color(0xFF004E5F),
    onPrimaryContainer = Color(0xFFB3EBFF),
    secondary = Color(0xFF6DDBAC),
    onSecondary = Color(0xFF003825),
    secondaryContainer = Color(0xFF005137),
    onSecondaryContainer = Color(0xFF89F8C7),
    tertiary = Color(0xFFFFB951),
    background = Color(0xFF0E1318),
    surface = Color(0xFF151C24),
    surfaceVariant = Color(0xFF1F2933),
    onSurfaceVariant = Color(0xFFBFC8D2)
)

private val AmoledPalette = CyberDarkPalette.copy(
    background = Color.Black,
    surface = Color(0xFF090C10),
    surfaceVariant = Color(0xFF12171F)
)

private val CrispLightPalette = lightColorScheme(
    primary = Color(0xFF00677D),
    secondary = Color(0xFF006C4A),
    tertiary = Color(0xFF825500)
)

@Composable
fun KernelProbeTheme(
    mode: AppThemeMode = AppThemeMode.DARK,
    content: @Composable () -> Unit
) {
    val scheme = when (mode) {
        AppThemeMode.LIGHT -> CrispLightPalette
        AppThemeMode.DARK -> CyberDarkPalette
        AppThemeMode.AMOLED_BLACK -> AmoledPalette
        AppThemeMode.SYSTEM -> if (isSystemInDarkTheme()) CyberDarkPalette else CrispLightPalette
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
