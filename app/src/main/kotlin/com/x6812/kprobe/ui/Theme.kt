// app/src/main/kotlin/com/x6812/kprobe/ui/Theme.kt
package com.x6812.kprobe.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

enum class AppThemeMode { SYSTEM, LIGHT, DARK, AMOLED_BLACK }

private val DarkPalette = darkColorScheme(
    primary = Color(0xFF4FD8EB),
    secondary = Color(0xFF6CDBAC),
    tertiary = Color(0xFFFFB951)
)

private val AmoledPalette = DarkPalette.copy(
    background = Color.Black,
    surface = Color(0xFF0A0A0A),
    surfaceVariant = Color(0xFF141414)
)

private val LightPalette = lightColorScheme(
    primary = Color(0xFF006874),
    secondary = Color(0xFF006C4C)
)

@Composable
fun KernelProbeTheme(
    mode: AppThemeMode = AppThemeMode.DARK,
    content: @Composable () -> Unit
) {
    val scheme = when (mode) {
        AppThemeMode.LIGHT -> LightPalette
        AppThemeMode.DARK -> DarkPalette
        AppThemeMode.AMOLED_BLACK -> AmoledPalette
        AppThemeMode.SYSTEM -> if (isSystemInDarkTheme()) DarkPalette else LightPalette
    }
    MaterialTheme(colorScheme = scheme, content = content)
}