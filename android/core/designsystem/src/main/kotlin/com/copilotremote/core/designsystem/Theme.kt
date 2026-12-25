package com.copilotremote.core.designsystem

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object CopilotColors {
    val Obsidian = Color(0xFF090B10)
    val SurfaceDark = Color(0xFF10141D)
    val CardSurface = Color(0xFF161B26)
    val PillSurface = Color(0xFF1C2230)
    val PillSurfacePressed = Color(0xFF252D40)
    val NavBarSurface = Color(0xFF0E121A)
    val NavPillActive = Color(0xFF1B2B46)
    val BorderSubtle = Color(0xFF252C3B)
    val ComposerGlowGreen = Color(0xFF2EA043)
    val ComposerGlowBlue = Color(0xFF38BDF8)
    val AccentBlue = Color(0xFF58A6FF)
    val AccentMint = Color(0xFF7EE787)
    val AccentViolet = Color(0xFFA78BFA)
    val AccentAmber = Color(0xFFF59E0B)
    val AccentRed = Color(0xFFF87171)
    val TextPrimary = Color(0xFFF1F5F9)
    val TextSecondary = Color(0xFF94A3B8)
    val TextMuted = Color(0xFF64748B)
    val CodeBg = Color(0xFF0B0F17)
    val UserBubble = Color(0xFF1D2A3F)
}

private val CopilotDarkColorScheme = darkColorScheme(
    primary = CopilotColors.AccentBlue,
    onPrimary = CopilotColors.Obsidian,
    secondary = CopilotColors.AccentMint,
    onSecondary = CopilotColors.Obsidian,
    tertiary = CopilotColors.AccentViolet,
    background = CopilotColors.Obsidian,
    onBackground = CopilotColors.TextPrimary,
    surface = CopilotColors.SurfaceDark,
    onSurface = CopilotColors.TextPrimary,
    surfaceVariant = CopilotColors.CardSurface,
    onSurfaceVariant = CopilotColors.TextSecondary,
    outline = CopilotColors.BorderSubtle,
    error = CopilotColors.AccentRed,
)

private val CopilotTypography = Typography(
    headlineMedium = TextStyle(
        fontSize = 26.sp,
        lineHeight = 32.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.4).sp,
        color = CopilotColors.TextPrimary,
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.SemiBold,
        color = CopilotColors.TextPrimary,
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Medium,
        color = CopilotColors.TextPrimary,
    ),
    bodyLarge = TextStyle(
        fontSize = 15.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
        color = CopilotColors.TextPrimary,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
        color = CopilotColors.TextSecondary,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        color = CopilotColors.TextSecondary,
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium,
        fontFamily = FontFamily.SansSerif,
        color = CopilotColors.TextMuted,
    ),
)

@Composable
fun CopilotRemoteTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = CopilotDarkColorScheme,
        typography = CopilotTypography,
        content = content,
    )
}
