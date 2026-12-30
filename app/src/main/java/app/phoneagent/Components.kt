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
        if (i % 2 == 1) withStyle(SpanStyle(fontWeight = FontWeight(600), color = Brand.Ink)) { append(p) } else append(p)
    }
}

/** Pressed: the button sinks a little (a quick spring). */
@Composable
private fun pressScale(source: MutableInteractionSource): Float {
    val pressed by source.collectIsPressedAsState()
    val s by animateFloatAsState(if (pressed) 0.98f else 1f, spring(dampingRatio = 0.7f, stiffness = 700f), label = "press")
    return s
}

/** The main button: a quiet gray fill, 52 dp tall, corners of 10, as Linear's "Get started". No glass, no gloss. */
@Composable
fun BigButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null,
              enabled: Boolean = true, color: Color = Brand.Fill) {
    val shape = RoundedCornerShape(10.dp)
    val source = remember { MutableInteractionSource() }
    val ink = if (color == Brand.Accent) Color.White else Brand.Ink
    Row(
        modifier.fillMaxWidth().height(52.dp).scale(pressScale(source)).alpha(if (enabled) 1f else 0.45f).clip(shape)
            .background(color)
            .clickable(source, ripple(color = Brand.Ink), enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Icon(icon, null, Modifier.size(18.dp), tint = ink); Spacer(Modifier.width(8.dp)) }
        Text(text, style = MaterialTheme.typography.labelLarge, color = ink)
    }
}

@Composable
fun QuietButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier.fillMaxWidth().height(48.dp).scale(pressScale(source)).clip(RoundedCornerShape(10.dp))
            .clickable(source, ripple(color = Brand.Ink), role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.titleSmall, color = Brand.Ink3)
    }
}

/** A small button inside a card or row. */
@Composable
fun PillButton(text: String, modifier: Modifier = Modifier, color: Color = Brand.Ink, onClick: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    val source = remember { MutableInteractionSource() }
    Box(
        modifier.height(32.dp).scale(pressScale(source)).clip(shape).background(Brand.Fill)
            .clickable(source, ripple(color = Brand.Ink), role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelMedium, color = color)
    }
}

/** Numbered steps, one short line each, joined by a thin line. */
@Composable
fun Pointers(lines: List<String>, modifier: Modifier = Modifier) {
    Column(modifier) {
        lines.forEachIndexed { i, line ->
            Row(verticalAlignment = Alignment.Top) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.size(24.dp).background(Brand.Raised, CircleShape).border(1.dp, Brand.Line, CircleShape),
                        contentAlignment = Alignment.Center
                    ) { Text("${i + 1}", style = MaterialTheme.typography.bodySmall, color = Brand.Ink2) }
                    if (i < lines.size - 1) Box(Modifier.width(1.dp).height(20.dp).background(Brand.Line))
                }
                Spacer(Modifier.width(14.dp))
                Text(bold(line), style = MaterialTheme.typography.bodyLarge, color = Brand.Ink2, modifier = Modifier.padding(top = 1.dp))
            }
        }
    }
}

/** The small icon tile at the top of each setup screen. */
@Composable
fun Hero(icon: ImageVector, tint: Color = Brand.Accent, ring: Color = Brand.Chip, pulse: Boolean = false) {
    Box(Modifier.size(56.dp).background(ring, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(24.dp))
    }
}

/** Shown on the same screen when a check fails. */
@Composable
fun IssueCard(title: String, lines: List<String>) {
    Column(
        Modifier.fillMaxWidth().background(Brand.Raised, RoundedCornerShape(12.dp))
            .border(1.dp, Brand.Line, RoundedCornerShape(12.dp)).padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.ErrorOutline, null, tint = Brand.Bad, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(title, style = MaterialTheme.typography.titleSmall, color = Brand.Ink)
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

/** A section label: small, gray, lowercase like every word. */
@Composable
fun FieldLabel(text: String, color: Color = Brand.Ink3) {
    Text(text, style = MaterialTheme.typography.labelSmall, color = color)
}
