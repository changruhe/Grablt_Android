package com.changruhe.grabit.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** 与 iOS 版一致：iOS 标准蓝 #007AFF 作为主题色，浅色白底 / 深色黑底跟随系统 */
val IOSBlue = Color(0xFF007AFF)
val XhsRed = Color(0xFFFF2442)
val DouyinCyan = Color(0xFF00C2C7)
val WeiboRed = Color(0xFFE6162D)
val KuaishouOrange = Color(0xFFFF7900)

private val LightColors: ColorScheme = lightColorScheme(
    primary = IOSBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD7E9FF),
    onPrimaryContainer = Color(0xFF00284A),
    secondary = Color(0xFF5F6368),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE8E9EB),
    onSecondaryContainer = Color(0xFF1B1C1E),
    background = Color.White,
    onBackground = Color(0xFF1C1B1F),
    surface = Color.White,
    onSurface = Color(0xFF1C1B1F),
    surfaceVariant = Color(0xFFF2F2F7),
    onSurfaceVariant = Color(0xFF6E6E73),
    surfaceContainerHigh = Color(0xFFF7F7FA),
    surfaceContainerHighest = Color(0xFFECECF1),
    outline = Color(0xFFC7C7CC),
    error = Color(0xFFFF3B30),
)

private val DarkColors: ColorScheme = darkColorScheme(
    primary = IOSBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF0A3D7A),
    onPrimaryContainer = Color(0xFFD7E9FF),
    secondary = Color(0xFF9AA0A6),
    onSecondary = Color(0xFF1B1C1E),
    secondaryContainer = Color(0xFF2E3134),
    onSecondaryContainer = Color(0xFFE8E9EB),
    background = Color.Black,
    onBackground = Color(0xFFF2F2F7),
    surface = Color.Black,
    onSurface = Color(0xFFF2F2F7),
    surfaceVariant = Color(0xFF1C1C1E),
    onSurfaceVariant = Color(0xFF9A9AA0),
    surfaceContainerHigh = Color(0xFF1C1C1E),
    surfaceContainerHighest = Color(0xFF2A2A2E),
    outline = Color(0xFF48484A),
    error = Color(0xFFFF453A),
)

@Composable
fun grabItColorScheme(): ColorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors
