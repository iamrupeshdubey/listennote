package io.github.pdftts.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// Warm editorial paper palette (daytime study) + deep forest-sage & terracotta accents.
private val LightColors = lightColorScheme(
    primary = Color(0xFF2E5A4C),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCEBE5),
    onPrimaryContainer = Color(0xFF142E26),
    secondary = Color(0xFF556B62),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE7EDE9),
    onSecondaryContainer = Color(0xFF1F2E28),
    tertiary = Color(0xFFC86D3B),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFF7E2D5),
    onTertiaryContainer = Color(0xFF421F0B),
    background = Color(0xFFFAF7F2),
    onBackground = Color(0xFF1C1A17),
    surface = Color(0xFFFAF7F2),
    onSurface = Color(0xFF1C1A17),
    surfaceVariant = Color(0xFFF0EAE0),
    onSurfaceVariant = Color(0xFF5E584F),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF6F1E9),
    surfaceContainer = Color(0xFFF0EAE0),
    surfaceContainerHigh = Color(0xFFE9E2D6),
    surfaceContainerHighest = Color(0xFFE1D9CB),
    outline = Color(0xFF8C8478),
    outlineVariant = Color(0xFFDAD1C3),
)

// OLED-friendly midnight study palette (late-night commutes).
private val DarkColors = darkColorScheme(
    primary = Color(0xFF7AB8A2),
    onPrimary = Color(0xFF0A261E),
    primaryContainer = Color(0xFF1F3D34),
    onPrimaryContainer = Color(0xFFCDE9DE),
    secondary = Color(0xFF9EB5AB),
    onSecondary = Color(0xFF182620),
    secondaryContainer = Color(0xFF24302B),
    onSecondaryContainer = Color(0xFFD4E3DC),
    tertiary = Color(0xFFE59560),
    onTertiary = Color(0xFF3E1C06),
    tertiaryContainer = Color(0xFF502A14),
    onTertiaryContainer = Color(0xFFFBDAC5),
    background = Color(0xFF0D0F12),
    onBackground = Color(0xFFECE9E2),
    surface = Color(0xFF0D0F12),
    onSurface = Color(0xFFECE9E2),
    surfaceVariant = Color(0xFF1B1F26),
    onSurfaceVariant = Color(0xFFA7A299),
    surfaceContainerLowest = Color(0xFF08090B),
    surfaceContainerLow = Color(0xFF14171D),
    surfaceContainer = Color(0xFF191D24),
    surfaceContainerHigh = Color(0xFF21262E),
    surfaceContainerHighest = Color(0xFF292F39),
    outline = Color(0xFF6B6E75),
    outlineVariant = Color(0xFF2E333C),
)

private val EditorialTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 30.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.5).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 25.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 21.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 10.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.6.sp,
    ),
)

/** Editorial Material 3 theme tailored for long reading & late-night commutes. */
@Composable
fun PdfTtsTheme(content: @Composable () -> Unit) {
    val colors = if (isSystemInDarkTheme()) DarkColors else LightColors
    MaterialTheme(
        colorScheme = colors,
        typography = EditorialTypography,
        content = content,
    )
}
