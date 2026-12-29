package app.phoneagent

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Pilot's look: dark black-blue glass, like the dot and the bubble. Light text, one clear blue accent. */
object Brand {
    val Navy = Color(0xFF04070F)        // deepest black-blue
    val NavyMid = Color(0xFF0A1330)
    val Sky = Color(0xFF3D7BFF)         // the accent: buttons, links, progress
    val SkySoft = Color(0x293D7BFF)
    val Sunset = Color(0xFF8CC8FF)      // second accent (light sky), was orange in v0.5
    val SunsetSoft = Color(0x268CC8FF)
    val Cloud = Color(0xFF060B18)       // screen background
    val Card = Color(0xFF0E1730)        // glass card
    val Ink = Color(0xFFE9EEFA)         // main text
    val InkSoft = Color(0xFF98A2BC)     // secondary text
    val Line = Color(0xFF1F2A48)
    val Good = Color(0xFF4ADE80)
    val GoodSoft = Color(0xFF0F2A1C)
    val Bad = Color(0xFFF87171)
    val BadSoft = Color(0xFF2A1215)

    val Night = Brush.verticalGradient(listOf(Color(0xFF1C2F5E), NavyMid, Navy))
    val Dawn = Brush.verticalGradient(listOf(Color(0xFF0B1430), Cloud))
}

@OptIn(ExperimentalTextApi::class)
private fun manrope(w: Int) = Font(
    R.font.manrope, weight = FontWeight(w),
    variationSettings = FontVariation.Settings(FontVariation.weight(w))
)

val Manrope = FontFamily(manrope(400), manrope(500), manrope(600), manrope(700), manrope(800))

private val type = Typography(
    displaySmall = TextStyle(fontFamily = Manrope, fontWeight = FontWeight(800), fontSize = 34.sp, lineHeight = 40.sp, letterSpacing = (-0.8).sp),
    headlineMedium = TextStyle(fontFamily = Manrope, fontWeight = FontWeight(800), fontSize = 28.sp, lineHeight = 34.sp, letterSpacing = (-0.6).sp),
    headlineSmall = TextStyle(fontFamily = Manrope, fontWeight = FontWeight(700), fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = (-0.3).sp),
    titleLarge = TextStyle(fontFamily = Manrope, fontWeight = FontWeight(700), fontSize = 19.sp, lineHeight = 25.sp),
    titleMedium = TextStyle(fontFamily = Manrope, fontWeight = FontWeight(700), fontSize = 16.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontFamily = Manrope, fontWeight = FontWeight(600), fontSize = 14.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontFamily = Manrope, fontWeight = FontWeight(500), fontSize = 16.sp, lineHeight = 23.sp),
    bodyMedium = TextStyle(fontFamily = Manrope, fontWeight = FontWeight(500), fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontFamily = Manrope, fontWeight = FontWeight(500), fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontFamily = Manrope, fontWeight = FontWeight(700), fontSize = 15.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontFamily = Manrope, fontWeight = FontWeight(700), fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 1.2.sp),
    labelSmall = TextStyle(fontFamily = Manrope, fontWeight = FontWeight(700), fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 1.4.sp),
)

private val colors = darkColorScheme(
    primary = Brand.Sky,
    onPrimary = Color.White,
    primaryContainer = Brand.SkySoft,
    onPrimaryContainer = Brand.Ink,
    secondary = Brand.Sunset,
    onSecondary = Brand.Navy,
    secondaryContainer = Brand.SunsetSoft,
    onSecondaryContainer = Brand.Ink,
    tertiary = Brand.NavyMid,
    background = Brand.Cloud,
    onBackground = Brand.Ink,
    surface = Brand.Card,
    onSurface = Brand.Ink,
    surfaceVariant = Color(0xFF131E3A),
    onSurfaceVariant = Brand.InkSoft,
    surfaceContainerLowest = Color(0xFF08101F),
    surfaceContainerLow = Color(0xFF0B1428),
    surfaceContainer = Color(0xFF0E1730),
    surfaceContainerHigh = Color(0xFF131E3A),
    surfaceContainerHighest = Color(0xFF182544),
    outline = Color(0xFF2C3A5E),
    outlineVariant = Brand.Line,
    error = Brand.Bad,
    errorContainer = Brand.BadSoft,
)

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

@Composable
fun PhoneAgentTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, typography = type, shapes = shapes, content = content)
}
