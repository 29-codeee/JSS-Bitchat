package com.jss.bitchat.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val CampusDarkColorScheme = darkColorScheme(
    primary = CampusGreen,
    onPrimary = Color(0xFF0A140E),
    primaryContainer = CampusGreenSoft,
    onPrimaryContainer = CampusGreenHighlight,
    secondary = CampusGreenDark,
    onSecondary = CampusInk,
    secondaryContainer = CampusSurfaceElevated,
    onSecondaryContainer = CampusInk,
    tertiary = CampusAmberText,
    onTertiary = Color(0xFF1F160C),
    background = CampusBg,
    onBackground = CampusInk,
    surface = CampusSurface,
    onSurface = CampusInk,
    surfaceVariant = CampusSurfaceElevated,
    onSurfaceVariant = CampusMuted,
    outline = CampusBorder,
    outlineVariant = CampusBorder,
    error = CampusErrorText,
    onError = Color(0xFF1F0A0A),
    errorContainer = CampusErrorBg,
    onErrorContainer = CampusErrorText
)

@Composable
fun JSSBitChatTheme(
    darkTheme: Boolean = true,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = CampusDarkColorScheme,
        typography = Typography,
        content = content
    )
}
