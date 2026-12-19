package com.fahad.offlineagent.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Brand palette. Deliberately not Material You dynamic colour: an assistant app
 * should look the same on every phone, the way ChatGPT / Claude / DeepSeek do.
 * Light = warm paper, dark = neutral graphite, single near-black accent.
 */
private val Light = lightColorScheme(
    primary = Color(0xFF1B1B19),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFEDEDE7),
    onPrimaryContainer = Color(0xFF1B1B19),

    secondary = Color(0xFF5B5B52),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE9E8E1),
    onSecondaryContainer = Color(0xFF23231F),

    tertiary = Color(0xFF3F6B58),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFDCEBE2),
    onTertiaryContainer = Color(0xFF10291E),

    background = Color(0xFFFBFAF7),
    onBackground = Color(0xFF1B1B19),

    surface = Color(0xFFFBFAF7),
    onSurface = Color(0xFF1B1B19),
    surfaceVariant = Color(0xFFF0EFE9),
    onSurfaceVariant = Color(0xFF6E6E65),

    surfaceDim = Color(0xFFE7E6DF),
    surfaceBright = Color(0xFFFBFAF7),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF7F6F2),
    surfaceContainer = Color(0xFFF3F2EC),
    surfaceContainerHigh = Color(0xFFEDECE6),
    surfaceContainerHighest = Color(0xFFE7E6DF),

    outline = Color(0xFFD8D7CE),
    outlineVariant = Color(0xFFE7E6DE),
    inverseSurface = Color(0xFF2F2F2B),
    inverseOnSurface = Color(0xFFF4F3EE),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFEDEDE6),
    onPrimary = Color(0xFF161614),
    primaryContainer = Color(0xFF2A2A26),
    onPrimaryContainer = Color(0xFFEDEDE6),

    secondary = Color(0xFFC9C9BF),
    onSecondary = Color(0xFF23231F),
    secondaryContainer = Color(0xFF2E2E29),
    onSecondaryContainer = Color(0xFFE6E6DE),

    tertiary = Color(0xFF8FC7AC),
    onTertiary = Color(0xFF0B2A1C),
    tertiaryContainer = Color(0xFF2A3F33),
    onTertiaryContainer = Color(0xFFD3EBDE),

    background = Color(0xFF131312),
    onBackground = Color(0xFFEDEDE6),

    surface = Color(0xFF131312),
    onSurface = Color(0xFFEDEDE6),
    surfaceVariant = Color(0xFF26261F),
    onSurfaceVariant = Color(0xFFA5A59B),

    surfaceDim = Color(0xFF131312),
    surfaceBright = Color(0xFF393934),
    surfaceContainerLowest = Color(0xFF0D0D0C),
    surfaceContainerLow = Color(0xFF191918),
    surfaceContainer = Color(0xFF1D1D1C),
    surfaceContainerHigh = Color(0xFF252524),
    surfaceContainerHighest = Color(0xFF2E2E2C),

    outline = Color(0xFF3C3C37),
    outlineVariant = Color(0xFF2C2C28),
    inverseSurface = Color(0xFFEDEDE6),
    inverseOnSurface = Color(0xFF1B1B19),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
)

/** Chat-tuned type: 15sp body with generous leading reads best for long replies. */
private val AgentTypography = Typography(
    headlineSmall = TextStyle(fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
    titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 23.sp, letterSpacing = 0.1.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp, letterSpacing = 0.1.sp),
    bodySmall = TextStyle(fontSize = 12.5.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.5.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.2.sp),
)

@Composable
fun AgentTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (dark) Dark else Light,
        typography = AgentTypography,
        content = content,
    )
}
