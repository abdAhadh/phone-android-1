package app.phoneagent

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.ripple
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.sp
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/** "Tap **Open settings**" -> the words between ** in bold. */
fun bold(text: String): AnnotatedString = buildAnnotatedString {
    val parts = text.split("**")
    parts.forEachIndexed { i, p ->
        if (i % 2 == 1) withStyle(SpanStyle(fontWeight = FontWeight(800), color = Brand.Ink)) { append(p) } else append(p)
    }
}

/** The dark glass of the dot and the bubble, for buttons: a deep blue gradient with a thin light rim. */
private val GlassTop = Color(0xFF22377A)
private val GlassBottom = Color(0xFF0F1B44)
private val GlassRim = Color(0x598CB4FF)

/** Pressed: the button sinks a little (a quick spring), like iOS. */
@Composable
private fun pressScale(source: MutableInteractionSource): Float {
    val pressed by source.collectIsPressedAsState()
    val s by animateFloatAsState(if (pressed) 0.97f else 1f, spring(dampingRatio = 0.7f, stiffness = 700f), label = "press")
    return s
}

@Composable
fun BigButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null,
              enabled: Boolean = true, color: Color = Brand.Sky) {
    val shape = RoundedCornerShape(28.dp)
    val source = remember { MutableInteractionSource() }
    Row(
        modifier.fillMaxWidth().height(56.dp).scale(pressScale(source)).alpha(if (enabled) 1f else 0.45f).clip(shape)
            .background(Brush.verticalGradient(listOf(GlassTop, GlassBottom)))
            .border(1.dp, if (color == Brand.Sky) GlassRim else color.copy(alpha = 0.5f), shape)
            .clickable(source, ripple(color = Color.White), enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Icon(icon, null, Modifier.size(20.dp), tint = Brand.Ink); Spacer(Modifier.width(10.dp)) }
        Text(text, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight(700), fontSize = 16.sp), color = Brand.Ink)
    }
}

@Composable
fun QuietButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier.fillMaxWidth().height(48.dp).scale(pressScale(source)).clip(RoundedCornerShape(24.dp))
            .clickable(source, ripple(color = Brand.Ink), role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp), color = Brand.InkSoft)
    }
}

/** A small glass pill for actions inside a card (Copy, Delete, Fix). */
@Composable
fun PillButton(text: String, modifier: Modifier = Modifier, color: Color = Brand.Ink, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    val source = remember { MutableInteractionSource() }
    Box(
        modifier.height(36.dp).scale(pressScale(source)).clip(shape)
            .background(Brush.verticalGradient(listOf(GlassTop.copy(alpha = 0.7f), GlassBottom.copy(alpha = 0.7f))))
            .border(1.dp, GlassRim, shape)
            .clickable(source, ripple(color = Color.White), role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp, fontWeight = FontWeight(600)), color = color)
    }
}

/** Numbered pointers, one short line each. */
@Composable
fun Pointers(lines: List<String>, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        lines.forEachIndexed { i, line ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(30.dp).background(Brand.SkySoft, CircleShape),
                    contentAlignment = Alignment.Center
                ) { Text("${i + 1}", style = MaterialTheme.typography.titleSmall, color = Brand.Sky) }
                Spacer(Modifier.width(14.dp))
                Text(bold(line), style = MaterialTheme.typography.bodyLarge, color = Brand.InkSoft)
            }
        }
    }
}

/** A big icon in soft rings, the picture at the top of each setup screen. */
@Composable
fun Hero(icon: ImageVector, tint: Color = Brand.Sky, ring: Color = Brand.SkySoft, pulse: Boolean = true) {
    val t = rememberInfiniteTransition(label = "hero")
    val s by t.animateFloat(1f, if (pulse) 1.06f else 1f, infiniteRepeatable(tween(1400), RepeatMode.Reverse), label = "s")
    Box(Modifier.size(168.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(168.dp).scale(s).background(ring.copy(alpha = 0.55f), CircleShape))
        Box(Modifier.size(120.dp).background(ring, CircleShape))
        Box(Modifier.size(78.dp).background(tint, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(38.dp))
        }
    }
}

/** Shown on the same screen when a check fails. */
@Composable
fun IssueCard(title: String, lines: List<String>) {
    Column(
        Modifier.fillMaxWidth().background(Brand.BadSoft, RoundedCornerShape(20.dp))
            .border(1.dp, Brand.Bad.copy(alpha = 0.18f), RoundedCornerShape(20.dp)).padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.ErrorOutline, null, tint = Brand.Bad, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(title, style = MaterialTheme.typography.titleSmall, color = Brand.Bad)
        }
        if (lines.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            lines.forEach { l ->
                Row { Text("•  ", color = Brand.InkSoft); Text(bold(l), style = MaterialTheme.typography.bodyMedium, color = Brand.InkSoft) }
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}

/** Small uppercase label, like the field names on a boarding pass. */
@Composable
fun FieldLabel(text: String, color: Color = Brand.InkSoft) {
    Text(text.uppercase(), style = MaterialTheme.typography.labelSmall, color = color)
}
