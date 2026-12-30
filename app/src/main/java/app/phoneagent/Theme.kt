package app.phoneagent

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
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

/**
 * Pilot's light look, matched to Linear's light app (the redesign canvas): grays carry everything, one indigo
 * accent, Inter. The same values as Tokens.java, which the overlays use.
 */
object Brand {
    val Ground = Color(0xFFFDFDFD)      // app background
    val Raised = Color(0xFFFFFFFF)      // dot, bubble, island, cards
    val Sheet = Color(0xFFFBF9FB)       // bottom sheets
    val Fill = Color(0xFFF1EFF2)        // buttons
    val Chip = Color(0xFFF4F2F5)        // chips, key hints
    val Line = Color(0xFFEAE9EB)        // hairlines
    val Ink = Color(0xFF1B1A1D)         // titles, rows
    val Ink2 = Color(0xFF3D3C3F)        // secondary rows
    val Ink3 = Color(0xFF8F8D92)        // labels, hints, meta
    val Ink4 = Color(0xFFBCBBBF)        // chevrons, disabled
    val Accent = Color(0xFF5E6AD2)      // listening, working, switches, done
    val AccentSoft = Color(0x295E6AD2)
    val Good = Color(0xFF4CB782)
    val Bad = Color(0xFFEB5757)
    val Off = Color(0xFFE4E3E7)         // switch off track

    // Older names, kept so every screen builds while each is rebuilt from the redesign.
    val Sky = Accent
    val SkySoft = AccentSoft
    val Sunset = Accent
    val SunsetSoft = AccentSoft
    val Cloud = Ground
    val Card = Raised
    val InkSoft = Ink3
    val Navy = Ink
    val NavyMid = Ink2
    val GoodSoft = Color(0x1F4CB782)
    val BadSoft = Color(0x1FEB5757)
    val Night = Brush.verticalGradient(listOf(Raised, Raised))
    val Dawn = Brush.verticalGradient(listOf(Ground, Ground))
}

@OptIn(ExperimentalTextApi::class)
private fun inter(w: Int) = Font(
    R.font.inter, weight = FontWeight(w),
    variationSettings = FontVariation.Settings(FontVariation.weight(w))
)

val Inter = FontFamily(inter(400), inter(450), inter(500), inter(520), inter(600), inter(650), inter(700))

/** Inter with cv01 and ss03, as on linear.app. Sizes measured on Linear's phone screens, in dp. */
private fun style(size: Int, line: Int, weight: Int, spacing: Double = 0.0) = TextStyle(
    fontFamily = Inter, fontWeight = FontWeight(weight), fontSize = size.sp, lineHeight = line.sp,
    letterSpacing = spacing.sp, fontFeatureSettings = "cv01, ss03"
)

private val type = Typography(
    displaySmall = style(26, 32, 650, -0.4),     // name, on welcome
    headlineMedium = style(24, 30, 600, -0.3),   // screen titles
    headlineSmall = style(24, 30, 600, -0.3),
    titleLarge = style(17, 22, 600, -0.2),
    titleMedium = style(17, 22, 500, -0.2),
    titleSmall = style(15, 20, 500, -0.1),
    bodyLarge = style(17, 22, 400, -0.2),
    bodyMedium = style(15, 21, 450, -0.15),      // the bubble's size
    bodySmall = style(13, 18, 450),              // meta
    labelLarge = style(17, 22, 500, -0.2),       // buttons
    labelMedium = style(13, 18, 520),            // island, chips
    labelSmall = style(13, 18, 500),             // section labels
)

private val colors = lightColorScheme(
    primary = Brand.Accent,
    onPrimary = Color.White,
    primaryContainer = Brand.AccentSoft,
    onPrimaryContainer = Brand.Ink,
    secondary = Brand.Ink2,
    onSecondary = Color.White,
    secondaryContainer = Brand.Fill,
    onSecondaryContainer = Brand.Ink,
    tertiary = Brand.Ink3,
    background = Brand.Ground,
    onBackground = Brand.Ink,
    surface = Brand.Raised,
    onSurface = Brand.Ink,
    surfaceVariant = Brand.Fill,
    onSurfaceVariant = Brand.Ink3,
    surfaceContainerLowest = Brand.Raised,
    surfaceContainerLow = Brand.Sheet,
    surfaceContainer = Brand.Sheet,
    surfaceContainerHigh = Brand.Fill,
    surfaceContainerHighest = Brand.Chip,
    outline = Brand.Line,
    outlineVariant = Brand.Line,
    error = Brand.Bad,
    errorContainer = Brand.BadSoft,
)

/** Small, quiet corners: key hint 6, button 10, bubble and cards 16, chips and the island full. */
private val shapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(16.dp),
)

@Composable
fun PhoneAgentTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, typography = type, shapes = shapes, content = content)
}
