package app.phoneagent

import android.content.Context
import android.content.Intent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun Home(tick: Int, onSettings: () -> Unit, onFix: (Step) -> Unit) {
    val ctx = LocalContext.current
    var access by remember { mutableStateOf(Setup.accessibilityOn(ctx)) }
    var mic by remember { mutableStateOf(Setup.micOn(ctx)) }
    var used by remember { mutableStateOf(-1) }
    var limit by remember { mutableStateOf(0) }
    var known by remember { mutableStateOf(MemorySummary.cached(ctx)) }

    LaunchedEffect(tick) {
        access = Setup.accessibilityOn(ctx)
        mic = Setup.micOn(ctx)
        known = MemorySummary.cached(ctx)
        val s = withContext(Dispatchers.IO) { Server.check(ctx) }
        Regex("used (\\d+) of (\\d+)").find(s)?.let { used = it.groupValues[1].toInt(); limit = it.groupValues[2].toInt() }
        withContext(Dispatchers.IO) { MemorySummary.refresh(ctx) }
        known = MemorySummary.cached(ctx)
    }

    Column(
        Modifier.fillMaxSize().background(Brand.Dawn).systemBarsPadding()
            .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)
    ) {
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            BrandMark(38)
            Spacer(Modifier.width(10.dp))
            Text("Pilot", style = MaterialTheme.typography.titleLarge, color = Brand.Ink)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onSettings) { Icon(Icons.Rounded.Settings, "Settings", tint = Brand.Ink) }
        }
        Spacer(Modifier.height(16.dp))

        if (!access) {
            FixBanner("I can't see your screen", "Turn on screen access so I can tap for you.") { onFix(Step.Access) }
            Spacer(Modifier.height(14.dp))
        } else if (!mic && Prefs.voiceDot(ctx)) {
            FixBanner("I can't hear you", "Allow the microphone so I can hear what you need.") { onFix(Step.Mic) }
            Spacer(Modifier.height(14.dp))
        }

        UsageCard(used, limit)
        Spacer(Modifier.height(22.dp))

        FieldLabel("What I know about you")
        Spacer(Modifier.height(8.dp))
        Column(Modifier.fillMaxWidth().background(Brand.Card, RoundedCornerShape(22.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val k = known
            if (k.isNullOrEmpty()) {
                Text("Nothing yet. As you ask me for things, I remember what helps, like who's who in your contacts.",
                    style = MaterialTheme.typography.bodyMedium, color = Brand.InkSoft)
            } else {
                k.forEach { p ->
                    Row {
                        Text("•", style = MaterialTheme.typography.bodyMedium, color = Brand.Sky, modifier = Modifier.width(18.dp))
                        Column(Modifier.weight(1f)) {
                            Text(p.text, style = MaterialTheme.typography.bodyMedium, color = Brand.Ink)
                            p.sub.forEach { x ->
                                Row(Modifier.padding(top = 4.dp)) {
                                    Text("–", style = MaterialTheme.typography.bodySmall, color = Brand.InkSoft, modifier = Modifier.width(16.dp))
                                    Text(x, style = MaterialTheme.typography.bodySmall, color = Brand.InkSoft, modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
                Text("It stays on this phone. Say \"forget\" and what to forget, and I will.",
                    style = MaterialTheme.typography.bodySmall, color = Brand.InkSoft)
            }
        }
        Spacer(Modifier.height(28.dp))
    }
}

/** How much of today's use is left, as a ring, with the numbers beside it. */
@Composable
private fun UsageCard(used: Int, limit: Int) {
    val known = used >= 0 && limit > 0
    val left = if (known) (limit - used).coerceAtLeast(0) else 0
    val frac by animateFloatAsState(if (known) left / limit.toFloat() else 0f, tween(700), label = "usage")
    val resets = remember {
        val z = java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC).toLocalDate().plusDays(1).atStartOfDay(java.time.ZoneOffset.UTC)
        z.withZoneSameInstant(java.time.ZoneId.systemDefault()).toLocalTime()
            .format(java.time.format.DateTimeFormatter.ofPattern("h:mm a", java.util.Locale.US))
    }
    Row(Modifier.fillMaxWidth().background(Brand.Night, RoundedCornerShape(28.dp)).padding(20.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(104.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val w = 10.dp.toPx()
                val inset = w / 2
                val sz = androidx.compose.ui.geometry.Size(size.width - w, size.height - w)
                val tl = Offset(inset, inset)
                drawArc(Color.White.copy(alpha = 0.14f), -90f, 360f, false, tl, sz,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(w, cap = StrokeCap.Round))
                if (frac > 0f) drawArc(Brand.Sky, -90f, 360f * frac, false, tl, sz,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(w, cap = StrokeCap.Round))
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (known) "${(frac * 100).roundToInt()}%" else "–", style = MaterialTheme.typography.titleLarge, color = Color.White)
                Text("left", style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.7f))
            }
        }
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            FieldLabel("Today", Color.White.copy(alpha = 0.6f))
            Spacer(Modifier.height(4.dp))
            Text(if (known) "$left steps left" else "Checking…", style = MaterialTheme.typography.titleMedium, color = Color.White)
            Spacer(Modifier.height(2.dp))
            Text(if (known) "Used $used of $limit. Resets at $resets." else "I'm checking how much you have left.",
                style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.7f))
        }
    }
}

@Composable
private fun Chip(text: String, onClick: () -> Unit) {
    Text(
        text, style = MaterialTheme.typography.bodyMedium, color = Brand.Ink,
        modifier = Modifier.background(Brand.Card, RoundedCornerShape(18.dp))
            .border(1.dp, Brand.Line, RoundedCornerShape(18.dp)).clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp)
    )
}

@Composable
private fun FixBanner(title: String, line: String, onFix: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Brand.BadSoft, RoundedCornerShape(20.dp)).padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Rounded.ErrorOutline, null, tint = Brand.Bad)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = Brand.Ink)
            Text(line, style = MaterialTheme.typography.bodySmall, color = Brand.InkSoft)
        }
        PillButton("Fix", color = Brand.Bad, onClick = onFix)
    }
}
