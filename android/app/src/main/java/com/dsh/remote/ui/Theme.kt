package com.dsh.remote.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** 会话运行状态点的绿色。 */
val RunningGreen = Color(0xFF2EBD59)

private val LightScheme = lightColorScheme(
    primary = Color(0xFF2F6BFF),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCE5FF),
    onPrimaryContainer = Color(0xFF00174B),
    secondary = Color(0xFF4F5B7A),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDDE3F5),
    onSecondaryContainer = Color(0xFF121B33),
    surface = Color(0xFFFDFBFF),
    onSurface = Color(0xFF1B1B1F),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    outline = Color(0xFF74777F),
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFFA9C2FF),
    onPrimary = Color(0xFF002C6E),
    primaryContainer = Color(0xFF1F4291),
    onPrimaryContainer = Color(0xFFDCE5FF),
    secondary = Color(0xFFB9C3DC),
    onSecondary = Color(0xFF232B3D),
    secondaryContainer = Color(0xFF3A4358),
    onSecondaryContainer = Color(0xFFDDE3F5),
    surface = Color(0xFF131316),
    onSurface = Color(0xFFE4E2E6),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    outline = Color(0xFF8E9099),
)

/** Material3 主题，跟随系统深色模式。 */
@Composable
fun DshRemoteTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkScheme else LightScheme,
        typography = Typography(),
        content = content,
    )
}
