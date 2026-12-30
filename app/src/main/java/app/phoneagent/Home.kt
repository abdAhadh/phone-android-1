package app.phoneagent

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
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

    // Spec section 10: a title, the credits row, then my memory of you. One clear order, nothing in the corners.
    Column(Modifier.fillMaxSize().background(Brand.Ground).statusBarsPadding()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Spacer(Modifier.height(24.dp))
            Text("home", style = MaterialTheme.typography.titleLarge, color = Brand.Ink)
            Spacer(Modifier.height(16.dp))
            if (!access) {
                FixBanner("i can't see your screen", "turn on screen access so i can tap for you.") { onFix(Step.Access) }
                Spacer(Modifier.height(12.dp))
            } else if (!mic && Prefs.voiceDot(ctx)) {
                FixBanner("i can't hear you", "allow the microphone so i can hear what you need.") { onFix(Step.Mic) }
                Spacer(Modifier.height(12.dp))
            }
            UsageCard(used, limit)
            Spacer(Modifier.height(32.dp))
            MemorySection(known)
            Spacer(Modifier.height(28.dp))
        }
        TabBar(home = true, onHome = {}, onSettings = onSettings)
    }
}

/** What's left to use (his ask): a circle at the top with the credits left, and buying more under it (it costs money, so it says buy). */
@Composable
private fun UsageCard(used: Int, limit: Int) {
    val ctx = LocalContext.current
    val known = used >= 0 && limit > 0
    val left = if (known) (limit - used).coerceAtLeast(0) else 0
    val frac by animateFloatAsState(if (known) left / limit.toFloat() else 0f, tween(700), label = "usage")
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.fillMaxWidth().background(Brand.Sheet, shape).border(1.dp, Brand.Line, shape).padding(vertical = 20.dp, horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(132.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val w = 8.dp.toPx()
                val sz = androidx.compose.ui.geometry.Size(size.width - w, size.height - w)
                val tl = Offset(w / 2, w / 2)
                drawArc(Brand.Off, -90f, 360f, false, tl, sz, style = androidx.compose.ui.graphics.drawscope.Stroke(w))
                if (frac > 0f) drawArc(Brand.Accent, -90f, 360f * frac, false, tl, sz,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(w, cap = StrokeCap.Round))
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (known) "$left" else "–", style = MaterialTheme.typography.headlineMedium, color = Brand.Ink)
                Text("credits left", style = MaterialTheme.typography.bodySmall, color = Brand.Ink3)
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(if (known) "of $limit free credits today" else "i'm checking what you have left",
            style = MaterialTheme.typography.bodySmall, color = Brand.Ink3)
        Spacer(Modifier.height(14.dp))
        Box(Modifier.height(36.dp).clip(RoundedCornerShape(50)).background(Brand.Ink).clickable {
            AgentLog.add("TEST home: buy credits")
            android.widget.Toast.makeText(ctx, "buying credits comes soon. for now you get $limit free credits every day.", android.widget.Toast.LENGTH_LONG).show()
        }.padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
            Text("buy credits", style = MaterialTheme.typography.labelMedium, color = Color.White)
        }
    }
}

/** "my memory of you": a header that says what it is, then the points in groups, then how to make me forget. */
@Composable
private fun MemorySection(known: List<MemorySummary.Point>?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(32.dp).background(Brand.Chip, RoundedCornerShape(9.dp)), contentAlignment = Alignment.Center) {
            Glyph(R.drawable.g_memory, 16.dp, Brand.Accent)
        }
        Spacer(Modifier.width(12.dp))
        Column {
            Text("my memory of you", style = MaterialTheme.typography.titleMedium, color = Brand.Ink)
            Text("what i've learned from our chats", style = MaterialTheme.typography.bodySmall, color = Brand.Ink3)
        }
    }
    Spacer(Modifier.height(12.dp))
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.fillMaxWidth().shadow(4.dp, shape, ambientColor = Brand.Ink.copy(alpha = 0.06f), spotColor = Brand.Ink.copy(alpha = 0.08f))
        .background(Brand.Raised, shape).border(1.dp, Brand.Line, shape).clip(shape)) {
        val k = known
        if (k.isNullOrEmpty()) {
            Text("nothing yet. as you ask me for things, i'll remember what helps, like who's who in your contacts.",
                style = MaterialTheme.typography.bodyMedium, color = Brand.Ink2, modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp))
        } else {
            k.forEachIndexed { i, g ->
                if (i > 0) Spacer(Modifier.fillMaxWidth().height(1.dp).background(Brand.Line))
                Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Glyph(groupIcon(g.text), 13.dp, Brand.Ink3)
                        Spacer(Modifier.width(6.dp))
                        Text(g.text, style = MaterialTheme.typography.bodySmall, color = Brand.Ink3)
                    }
                    g.sub.forEach { p ->
                        Row(Modifier.padding(top = 6.dp)) {
                            Box(Modifier.padding(top = 8.dp).size(4.dp).background(Brand.Accent, CircleShape))
                            Spacer(Modifier.width(10.dp))
                            Text(p, style = MaterialTheme.typography.bodyMedium, color = Brand.Ink, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().background(Brand.Sheet).padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(R.drawable.g_mic, 13.dp, Brand.Ink3)
            Spacer(Modifier.width(6.dp))
            Text("say \u201cforget that\u201d and i'll remove it.", style = MaterialTheme.typography.bodySmall, color = Brand.Ink3)
        }
    }
}

private fun groupIcon(group: String): Int = when {
    group.contains("routine") -> R.drawable.g_clock
    group.contains("like") -> R.drawable.g_heart
    group.contains("people") -> R.drawable.g_users
    group.contains("app") -> R.drawable.g_phone
    else -> R.drawable.g_user
}

@Composable
private fun FixBanner(title: String, line: String, onFix: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Brand.Raised, RoundedCornerShape(16.dp)).border(1.dp, Brand.Line, RoundedCornerShape(16.dp))
            .padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(8.dp).background(Brand.Bad, CircleShape))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = Brand.Ink)
            Text(line, style = MaterialTheme.typography.bodySmall, color = Brand.Ink3)
        }
        PillButton("fix", onClick = onFix)
    }
}
