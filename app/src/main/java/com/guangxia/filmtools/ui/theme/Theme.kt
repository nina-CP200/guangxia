package com.guangxia.filmtools.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Leica Black Paint (Das Wesentliche) — matte OLED black, engraved white, surgical Leica red (< 2% area)
val Carbon = Color(0xFF000000)
val Panel = Color(0xFF0C0C0C)
val PanelRaised = Color(0xFF141414)
val PanelSoft = Color(0xFF222222)
val Paper = Color(0xFFFFFFFF)
val Muted = Color(0xFF8E8E8E)
val MutedDim = Color(0xFF4D4D4D)
val LeicaRed = Color(0xFFE20613)
val Danger = LeicaRed

val AppAccent = LeicaRed
val MeterAccent = LeicaRed
val FlashAccent = LeicaRed
val FilmAccent = LeicaRed

// Kept as compatibility aliases for platform/calibration components
val Amber = LeicaRed
val AmberSoft = Color(0xFFCC2A33)

// Sharp architectural precision — zero puffy rounded cards
val InstrumentShape = RoundedCornerShape(4.dp)
val ControlShape = RoundedCornerShape(2.dp)
val RecessShape = RoundedCornerShape(0.dp)

val LocalToolAccent = staticCompositionLocalOf { LeicaRed }

@Composable
fun ToolAccent(color: Color, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalToolAccent provides color) {
        MaterialTheme(
            colorScheme = MaterialTheme.colorScheme.copy(primary = color, onPrimary = Paper),
            typography = MaterialTheme.typography,
            content = content,
        )
    }
}

private val colors = darkColorScheme(
    primary = LeicaRed,
    onPrimary = Paper,
    secondary = Paper,
    onSecondary = Carbon,
    background = Carbon,
    onBackground = Paper,
    surface = Panel,
    onSurface = Paper,
    surfaceVariant = PanelRaised,
    onSurfaceVariant = Muted,
    outline = PanelSoft,
    outlineVariant = PanelSoft,
    error = Danger,
    onError = Paper,
)

@Composable
fun GuangXiaTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = colors,
        typography = MaterialTheme.typography.copy(
            displayLarge = TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Light,
                fontSize = 54.sp,
                lineHeight = 58.sp,
                letterSpacing = (-1.2).sp,
                fontFeatureSettings = "tnum",
            ),
            displayMedium = TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Light,
                fontSize = 36.sp,
                lineHeight = 42.sp,
                letterSpacing = (-0.6).sp,
                fontFeatureSettings = "tnum",
            ),
            headlineLarge = TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Light,
                fontSize = 26.sp,
                lineHeight = 32.sp,
                letterSpacing = (-0.4).sp,
            ),
            headlineMedium = TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Normal,
                fontSize = 20.sp,
                lineHeight = 26.sp,
                letterSpacing = (-0.2).sp,
            ),
            titleMedium = TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Medium,
                fontSize = 15.sp,
                lineHeight = 20.sp,
                letterSpacing = 0.2.sp,
            ),
            bodyLarge = TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Normal,
                fontSize = 15.sp,
                lineHeight = 22.sp,
            ),
            bodyMedium = TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Normal,
                fontSize = 13.sp,
                lineHeight = 19.sp,
            ),
            bodySmall = TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Normal,
                fontSize = 12.sp,
                lineHeight = 17.sp,
            ),
            labelLarge = TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Normal,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                letterSpacing = 0.8.sp,
            ),
            labelSmall = TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Normal,
                fontSize = 10.sp,
                lineHeight = 14.sp,
                letterSpacing = 1.2.sp,
            ),
        ),
        shapes = Shapes(
            extraSmall = RoundedCornerShape(0.dp),
            small = RoundedCornerShape(2.dp),
            medium = ControlShape,
            large = InstrumentShape,
            extraLarge = RoundedCornerShape(4.dp),
        ),
        content = content,
    )
}
