package app.phoneagent

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import android.Manifest
import android.app.Activity
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * Setup order (his ask): restricted settings first (on Android 13 and up the screen access switch is almost always
 * greyed out until they're allowed), then screen access, then the microphone. The side button is the last step,
 * done by Pilot itself after it says hi on the dot, so it isn't a screen here. Each step moves on by itself once
 * Android reports it's on (the redesign spec, section 5). Assistant and Try stay only so a step saved by an older
 * Pilot still opens.
 */
enum class Step { Welcome, Restricted, Access, Mic, Assistant, Try }

private val needsRestricted = Build.VERSION.SDK_INT >= 33
private val TOTAL = if (needsRestricted) 3 else 2
private fun number(s: Step) = when (s) {
    Step.Welcome -> 0
    Step.Restricted -> 1
    Step.Access -> if (needsRestricted) 2 else 1
    Step.Mic -> if (needsRestricted) 3 else 2
    else -> TOTAL + 1
}

/** One setup step per screen. Each step checks itself when the person comes back from Android's settings. */
@Composable
fun Onboarding(start: Step, tick: Int, onDone: () -> Unit) {
    var step by rememberSaveable { mutableStateOf(if (start == Step.Assistant || start == Step.Try) Step.Mic else start) }
    // Saved, so the person lands back on this step even if Android restarted the app while they were in Settings.
    val ctx = LocalContext.current
    LaunchedEffect(step) { Prefs.setSetupStep(ctx, step.name); AgentLog.add("TEST setup step: ${step.name}") }
    val next: () -> Unit = {
        when (step) {
            Step.Welcome -> step = if (needsRestricted && !Setup.accessibilityOn(ctx)) Step.Restricted else Step.Access
            Step.Restricted -> step = Step.Access
            Step.Access -> step = Step.Mic
            else -> onDone()   // after the mic, home: I say hi from the dot and offer the side button there
        }
    }
    val back: () -> Unit = {
        step = when (step) {
            Step.Access -> if (needsRestricted) Step.Restricted else Step.Welcome
            Step.Mic -> Step.Access
            else -> Step.Welcome
        }
    }
    Box(Modifier.fillMaxSize().background(Brand.Ground)) {
        AnimatedContent(
            targetState = step, modifier = Modifier.fillMaxSize(), label = "step",
            transitionSpec = {
                val fwd = number(targetState) > number(initialState)
                (slideInHorizontally(tween(320)) { if (fwd) it / 4 else -it / 4 } + fadeIn(tween(320))) togetherWith
                    (slideOutHorizontally(tween(260)) { if (fwd) -it / 4 else it / 4 } + fadeOut(tween(200)))
            }
        ) { s ->
            when (s) {
                Step.Welcome -> Welcome(next)
                Step.Restricted -> RestrictedStep(tick, next, back)
                Step.Access -> AccessStep(tick, next, back)
                else -> MicStep(tick, next, back)
            }
        }
    }
}

// ---------------------------------------------------------------- the common setup page (spec section 8)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupPage(
    index: Int, onBack: () -> Unit, icon: Int, title: String, lead: String, chips: List<Pair<Int, String>>,
    previewHeight: Int, preview: @Composable BoxScope.() -> Unit, steps: List<String>, note: String? = null,
    buttons: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onBack), contentAlignment = Alignment.Center) {
                Glyph(R.drawable.g_back, 20.dp, Brand.Ink)
            }
            Spacer(Modifier.weight(1f))
            Box(Modifier.padding(end = 8.dp).height(26.dp).background(Brand.Chip, CircleShape).padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center) {
                Text("$index of $TOTAL", style = MaterialTheme.typography.bodySmall, color = Brand.Ink2)
            }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Spacer(Modifier.height(20.dp))
            Box(Modifier.size(40.dp).background(Brand.Chip, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                Glyph(icon, 20.dp, Brand.Accent)
            }
            Spacer(Modifier.height(16.dp))
            Text(title, style = MaterialTheme.typography.headlineMedium, color = Brand.Ink)
            Spacer(Modifier.height(6.dp))
            Text(lead, style = MaterialTheme.typography.bodyLarge, color = Brand.Ink3)
            if (chips.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    chips.forEach { (ic, t) ->
                        Row(Modifier.height(30.dp).background(Brand.Chip, CircleShape).padding(horizontal = 11.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Glyph(ic, 14.dp, Brand.Accent)
                            Spacer(Modifier.width(6.dp))
                            Text(t, style = MaterialTheme.typography.bodySmall, color = Brand.Ink2)
                        }
                    }
                }
            }
            Spacer(Modifier.height(28.dp))
            // "On your phone": a picture of Android's own screen, so it can't be mistaken for one of mine (his note on images 3 and 5).
            Row(verticalAlignment = Alignment.CenterVertically) {
                Glyph(R.drawable.g_phone, 14.dp, Brand.Ink3)
                Spacer(Modifier.width(6.dp))
                Text("on your phone", style = MaterialTheme.typography.bodySmall, color = Brand.Ink3)
            }
            Spacer(Modifier.height(14.dp))
            PhonePreview(previewHeight, preview)
            Spacer(Modifier.height(36.dp))
            Text("how to turn me on", style = MaterialTheme.typography.bodySmall, color = Brand.Ink3)
            Spacer(Modifier.height(12.dp))
            Stepper(steps)
            if (note != null) {
                Spacer(Modifier.height(16.dp))
                Text(note, style = MaterialTheme.typography.bodySmall, color = Brand.Ink3)
            }
            Spacer(Modifier.height(20.dp))
        }
        Column(Modifier.fillMaxWidth().padding(start = 36.dp, end = 36.dp, bottom = 16.dp, top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp), content = buttons)
    }
}

/** Numbered circles joined by a 2 dp line, 48 dp apart; the words to tap in bold ink. */
@Composable
private fun Stepper(lines: List<String>) {
    Column {
        lines.forEachIndexed { i, line ->
            Row(Modifier.height(if (i < lines.size - 1) 48.dp else 28.dp)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(24.dp).background(Brand.Raised, CircleShape).border(1.5.dp, Brand.Line, CircleShape),
                        contentAlignment = Alignment.Center) {
                        Text("${i + 1}", style = TextStyle(fontFamily = MaterialTheme.typography.bodySmall.fontFamily,
                            fontSize = 12.sp, fontWeight = FontWeight(600)), color = Brand.Ink2)
                    }
                    if (i < lines.size - 1) Box(Modifier.width(2.dp).weight(1f).background(Brand.Line))
                }
                Spacer(Modifier.width(14.dp))
                Text(bold(line), style = MaterialTheme.typography.bodyLarge, color = Brand.Ink2, modifier = Modifier.padding(top = 1.dp))
            }
        }
    }
}

// ---------------------------------------------------------------- Android's own look, inside a small phone

private val AndroidBg = Color(0xFFF0F4F9)
private val AndroidBlue = Color(0xFF0B57D0)
private val AndroidChip = Color(0xFFD3E3FD)
private val AndroidInk = Color(0xFF1F1F1F)
private val AndroidSub = Color(0xFF444746)
private val roboto = TextStyle(fontFamily = FontFamily.SansSerif, fontFeatureSettings = "normal", letterSpacing = 0.sp)
private fun aText(size: Int, w: Int = 400) = roboto.copy(fontSize = size.sp, lineHeight = (size * 1.35f).sp, fontWeight = FontWeight(w))

/**
 * A phone 252 dp wide with a dark bezel and a punch hole. Its bottom is cut off and fades into the page, so it reads
 * as a picture of the phone and not as part of my screen. Android's own words are drawn in the system font, not
 * mine, and lowercase like every word in the app (his rule).
 */
@Composable
private fun PhonePreview(height: Int, content: @Composable BoxScope.() -> Unit) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Box(
            Modifier.width(252.dp).height(height.dp)
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawRect(Brush.verticalGradient(0.8f to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
                }
        ) {
            Box(Modifier.fillMaxWidth().height(400.dp).shadow(10.dp, RoundedCornerShape(30.dp))
                .background(Color(0xFF1B1A1D), RoundedCornerShape(30.dp)).padding(7.dp)) {
                Box(Modifier.fillMaxSize().clip(RoundedCornerShape(24.dp)).background(AndroidBg)) {
                    Box(Modifier.align(Alignment.TopCenter).padding(top = 8.dp).size(9.dp).background(Color(0xFF1B1A1D), CircleShape))
                    content()
                }
            }
        }
    }
}

/** The accent ring that pulses on the thing to tap. */
@Composable
private fun TapRing(modifier: Modifier) {
    val t = rememberInfiniteTransition(label = "tap")
    val p by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "p")
    Canvas(modifier.size(36.dp)) {
        val r = size.minDimension / 2
        drawCircle(Brand.Accent.copy(alpha = 0.18f * (1 - p)), r * (0.6f + 0.4f * p))
        drawCircle(Brand.Accent, r * 0.42f, style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
    }
}

@Composable
private fun ARow(title: String, sub: String? = null, modifier: Modifier = Modifier, trailing: @Composable () -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = aText(12, 500), color = AndroidInk)
            if (sub != null) Text(sub, style = aText(10), color = AndroidSub)
        }
        trailing()
    }
}

@Composable
private fun AToggle(on: Boolean) {
    Box(Modifier.width(30.dp).height(18.dp).background(if (on) AndroidBlue else Color(0xFF747775), CircleShape)) {
        Box(Modifier.align(if (on) Alignment.CenterEnd else Alignment.CenterStart).padding(3.dp).size(12.dp).background(Color.White, CircleShape))
    }
}

/** App info, with the ⋮ menu open and "Allow restricted settings" ringed. */
@Composable
private fun BoxScope.AppInfoPreview() {
    Column(Modifier.fillMaxSize().padding(top = 30.dp)) {
        Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("←", style = aText(14), color = AndroidInk)
            Spacer(Modifier.weight(1f))
            Text("⋮", style = aText(16, 700), color = AndroidInk)
        }
        Spacer(Modifier.height(10.dp))
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(Color.White), contentAlignment = Alignment.Center) {
                Image(painterResource(R.drawable.ic_launcher_fg), null, Modifier.size(52.dp))
            }
            Spacer(Modifier.height(6.dp))
            Text("Pilot", style = aText(13, 500), color = AndroidInk)
        }
        Spacer(Modifier.height(10.dp))
        Column(Modifier.padding(horizontal = 10.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color.White)) {
            ARow("Notifications", "~0 notifications per week")
            ARow("Permissions", "Microphone")
        }
        Spacer(Modifier.height(6.dp))
        Column(Modifier.padding(horizontal = 10.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color.White)) {
            ARow("Storage & cache", "24 MB used in internal storage")
            ARow("Mobile data & Wi-Fi", "No data used")
            ARow("Battery", "0% use since last full charge")
        }
    }
    // The open ⋮ menu
    Box(Modifier.align(Alignment.TopEnd).padding(top = 30.dp, end = 8.dp).width(168.dp).shadow(6.dp, RoundedCornerShape(10.dp))
        .background(Color(0xFFF8FAFD), RoundedCornerShape(10.dp)).padding(vertical = 6.dp)) {
        Column {
            Text("Uninstall", style = aText(11), color = AndroidInk, modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp))
            Row(Modifier.fillMaxWidth().background(Color(0xFFE8EEF7)).padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Allow restricted settings", style = aText(11, 500), color = AndroidInk, modifier = Modifier.weight(1f))
            }
        }
    }
    TapRing(Modifier.align(Alignment.TopEnd).offset(x = (-14).dp, y = 52.dp))
}

/** Android's accessibility page for Pilot, "Use Pilot" switched on and ringed. */
@Composable
private fun BoxScope.AccessibilityPreview() {
    Column(Modifier.fillMaxSize().padding(top = 30.dp)) {
        Text("←", style = aText(14), color = AndroidInk, modifier = Modifier.padding(horizontal = 14.dp))
        Spacer(Modifier.height(8.dp))
        Text("Pilot", style = aText(20), color = AndroidInk, modifier = Modifier.padding(horizontal = 14.dp))
        Spacer(Modifier.height(12.dp))
        Column(Modifier.padding(horizontal = 10.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color.White)) {
            ARow("Use Pilot", trailing = { AToggle(true) })
        }
        Spacer(Modifier.height(6.dp))
        Column(Modifier.padding(horizontal = 10.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color.White)) {
            ARow("Pilot shortcut", "Off", trailing = { AToggle(false) })
            ARow("Settings")
        }
        Spacer(Modifier.height(12.dp))
        Text("Pilot reads your screen and taps for you when you ask it to do a task.", style = aText(10), color = AndroidSub,
            modifier = Modifier.padding(horizontal = 16.dp))
    }
    TapRing(Modifier.align(Alignment.TopEnd).offset(x = (-12).dp, y = 76.dp))
}

/** Android's microphone question over a dimmed screen, "While using the app" ringed. */
@Composable
private fun BoxScope.MicPreview() {
    // Pilot's setup page behind the dialog, dimmed, as Android shows it.
    Column(Modifier.fillMaxSize().padding(top = 34.dp, start = 14.dp, end = 14.dp)) {
        Box(Modifier.size(26.dp).background(Brand.Chip, RoundedCornerShape(8.dp)))
        Spacer(Modifier.height(10.dp))
        Box(Modifier.width(110.dp).height(12.dp).background(Color(0xFFDADCE0), CircleShape))
        Spacer(Modifier.height(8.dp))
        Box(Modifier.width(170.dp).height(8.dp).background(Color(0xFFE3E5E8), CircleShape))
        Spacer(Modifier.height(220.dp))
        Box(Modifier.fillMaxWidth().height(30.dp).background(Brand.Fill, RoundedCornerShape(8.dp)))
    }
    Box(Modifier.fillMaxSize().background(Color(0x66000000)))
    Column(Modifier.align(Alignment.TopCenter).padding(top = 70.dp).width(210.dp).clip(RoundedCornerShape(20.dp)).background(AndroidBg)
        .padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Glyph(R.drawable.g_mic, 18.dp, AndroidBlue)
        Spacer(Modifier.height(8.dp))
        Text("Allow Pilot to record audio?", style = aText(13, 400), color = AndroidInk, textAlign = TextAlign.Center)
        Spacer(Modifier.height(10.dp))
        listOf("While using the app", "Only this time", "Don't allow").forEachIndexed { i, t ->
            Box(Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(RoundedCornerShape(16.dp)).background(if (i == 0) AndroidChip else Color.White)
                .padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                Text(t, style = aText(11, 500), color = Color(0xFF041E49))
            }
        }
    }
    TapRing(Modifier.align(Alignment.TopCenter).offset(x = 80.dp, y = 126.dp))
}

// ---------------------------------------------------------------- the steps

@Composable
private fun RestrictedStep(tick: Int, next: () -> Unit, back: () -> Unit) {
    val ctx = LocalContext.current
    var tried by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(tick) { if (Setup.accessibilityOn(ctx)) next() }
    SetupPage(
        number(Step.Restricted), back, R.drawable.g_shield,
        "allow restricted settings",
        "android blocks apps from outside the play store. this lets you turn me on.",
        emptyList(), 232, { AppInfoPreview() },
        listOf("tap **open app info**", "tap **⋮ at the top right**", "tap **allow restricted settings**", "come **back here**"),
    ) {
        BigButton(if (tried) "next" else "open app info", {
            if (tried) { AgentLog.add("TEST setup: restricted settings step done"); next() }
            else { tried = true; AgentLog.add("TEST setup: opened app info for restricted settings"); Setup.openAppInfo(ctx) }
        })
        QuietButton(if (tried) "open app info again" else "it's already allowed") { if (tried) Setup.openAppInfo(ctx) else next() }
    }
}

@Composable
private fun AccessStep(tick: Int, next: () -> Unit, back: () -> Unit) {
    val ctx = LocalContext.current
    var on by remember { mutableStateOf(Setup.accessibilityOn(ctx)) }
    var tried by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(tick) {
        // Keeps checking while this screen shows: the service can take a moment to connect after the switch is on.
        while (true) { on = Setup.accessibilityOn(ctx); if (on) break; delay(500) }
    }
    LaunchedEffect(on) { if (on) { delay(300); next() } }
    SetupPage(
        number(Step.Access), back, R.drawable.g_screen,
        "screen access",
        "i see your screen and tap for you, only when you ask.",
        listOf(R.drawable.g_screen to "i read the screen", R.drawable.g_tap to "i tap and type", R.drawable.g_lock to "i ask before i send"),
        200, { AccessibilityPreview() },
        listOf("tap **open settings**", "tap **pilot**", "turn on **use pilot**"),
        note = if (tried && needsRestricted && Setup.restricted(ctx)) "the switch is gray? go back one step and allow restricted settings first." else null,
    ) {
        BigButton("open settings", { tried = true; Setup.openAccessibility(ctx) })
    }
}

@Composable
private fun MicStep(tick: Int, next: () -> Unit, back: () -> Unit) {
    val ctx = LocalContext.current
    val activity = ctx as? Activity
    var on by remember { mutableStateOf(Setup.micOn(ctx)) }
    var blockedForGood by rememberSaveable { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        on = granted
        blockedForGood = !granted && activity?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) == false
    }
    LaunchedEffect(tick) { while (true) { on = Setup.micOn(ctx); if (on) break; delay(700) } }
    LaunchedEffect(on) { if (on) { delay(300); next() } }
    SetupPage(
        number(Step.Mic), back, R.drawable.g_mic,
        "microphone",
        "talk to me instead of typing.",
        listOf(R.drawable.g_voice to "i listen after you tap me", R.drawable.g_spark to "i show your words"),
        212, { MicPreview() },
        if (blockedForGood) listOf("tap **open app info**", "tap **permissions**, then **microphone**", "choose **allow only while using the app**")
        else listOf("tap **allow microphone**", "choose **while using the app**"),
    ) {
        if (blockedForGood) BigButton("open app info", { Setup.openAppInfo(ctx) })
        else BigButton("allow microphone", { ask.launch(Manifest.permission.RECORD_AUDIO) })
        QuietButton("skip for now", onClick = next)
    }
}

// ---------------------------------------------------------------- welcome (spec section 6)

@Composable
fun BrandMark(size: Int = 64) {
    Box(
        Modifier.size(size.dp).shadow(2.dp, RoundedCornerShape((size * 0.28f).dp)).clip(RoundedCornerShape((size * 0.28f).dp))
            .background(Brand.Raised).border(1.dp, Brand.Line, RoundedCornerShape((size * 0.28f).dp)),
        contentAlignment = Alignment.Center
    ) {
        Glyph(R.drawable.g_plane, (size * 0.42f).dp, Brand.Ink)
    }
}

/** The typing script: what's typed, the pauses, and one line taken back. Times in ms. */
private sealed class Beat { class Type(val s: String, val ms: Long) : Beat(); class Erase(val ms: Long) : Beat(); class Pause(val ms: Long) : Beat(); object Line : Beat() }
private val SCRIPT = listOf(
    Beat.Pause(600), Beat.Type("hey, i\u2019m pilot.", 55), Beat.Pause(900), Beat.Line,
    Beat.Type("i know everything about phones.", 45), Beat.Pause(900), Beat.Erase(24), Beat.Pause(350),
    Beat.Type("okay, not everything.", 50), Beat.Pause(600),
    Beat.Type(" but tell me what you need, and i\u2019ll do the tapping.", 40),
)
// The spec's script (his ask): a boast typed, taken back, then the humble line.
private const val FINAL = "hey, i\u2019m pilot.\nokay, not everything. but tell me what you need, and i\u2019ll do the tapping."

@Composable
private fun Welcome(next: () -> Unit) {
    var line1 by remember { mutableStateOf("") }
    var line2 by remember { mutableStateOf("") }
    var onLine2 by remember { mutableStateOf(false) }
    var showButtons by remember { mutableStateOf(false) }
    val still = reducedMotion()
    LaunchedEffect(Unit) {
        if (Tests.on() || still) { line1 = "hey, i\u2019m pilot."; line2 = FINAL.substringAfter('\n'); onLine2 = true; showButtons = true; return@LaunchedEffect }
        for (b in SCRIPT) when (b) {
            is Beat.Pause -> delay(b.ms)
            is Beat.Line -> onLine2 = true
            is Beat.Type -> for (ch in b.s) { if (onLine2) line2 += ch else line1 += ch; delay(b.ms) }
            is Beat.Erase -> while (line2.isNotEmpty()) { line2 = line2.dropLast(1); delay(b.ms) }
        }
        delay(350); showButtons = true
    }
    val blink = rememberInfiniteTransition(label = "cursor")
    val cur by blink.animateFloat(1f, 0f, infiniteRepeatable(tween(500, easing = { if (it < 0.5f) 0f else 1f }), RepeatMode.Reverse), label = "c")
    Box(Modifier.fillMaxSize()) {
        DotField(Modifier.fillMaxSize())
        Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 28.dp)) {
            Spacer(Modifier.weight(0.32f))
            BrandMark(64)
            Spacer(Modifier.height(32.dp))
            // The words as they type, and the full sentence for screen readers at once.
            Box(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = FINAL }) {
                Column {
                    TypedLine(line1, !onLine2, cur, MaterialTheme.typography.displaySmall)
                    Spacer(Modifier.height(8.dp))
                    if (onLine2) TypedLine(line2, true, cur, MaterialTheme.typography.headlineSmall.copy(color = Brand.Ink2))
                }
            }
            Spacer(Modifier.weight(0.68f))
            // Sign in first (spec section 5): google, or email. Then the setup steps.
            val act = LocalContext.current as? Activity
            Column(Modifier.fillMaxWidth().padding(bottom = 16.dp).alpha(if (showButtons) 1f else 0f)) {
                RiseIn(showButtons, 0) {
                    OutlineButton("continue with google", R.drawable.g_google) { Account.signIn(act, Account.Method.Google, next) }
                }
                Spacer(Modifier.height(12.dp))
                RiseIn(showButtons, 80) {
                    BigButton("continue with email", { Account.signIn(act, Account.Method.Email, next) }, icon = null)
                }
                Spacer(Modifier.height(14.dp))
                Text("by continuing you agree to the terms and privacy policy", style = MaterialTheme.typography.bodySmall, color = Brand.Ink3,
                    modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun TypedLine(text: String, cursor: Boolean, blink: Float, style: TextStyle) {
    Text(
        androidx.compose.ui.text.buildAnnotatedString {
            append(text)
            if (cursor) {
                pushStyle(androidx.compose.ui.text.SpanStyle(color = Brand.Accent.copy(alpha = blink), fontWeight = FontWeight(300)))
                append("|")
                pop()
            }
        },
        style = style, color = style.color.takeOrElse { Brand.Ink }
    )
}

private fun Color.takeOrElse(f: () -> Color) = if (this == Color.Unspecified) f() else this

@Composable
private fun reducedMotion(): Boolean {
    val ctx = LocalContext.current
    return remember { android.provider.Settings.Global.getFloat(ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
}

/** The white sign-in button with a 1 dp outline and a brand mark (spec: "continue with google"). */
@Composable
private fun OutlineButton(text: String, mark: Int, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Row(Modifier.fillMaxWidth().height(52.dp).clip(shape).background(Brand.Raised).border(1.dp, Color(0xFFDCDBE0), shape)
        .clickable(onClick = onClick), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(mark), null, Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = Brand.Ink)
    }
}

/** The buttons rise in: from 18 dp lower, a little smaller, transparent, on the bubble's spring. */
@Composable
private fun RiseIn(shown: Boolean, delayMs: Int, content: @Composable () -> Unit) {
    var go by remember { mutableStateOf(false) }
    LaunchedEffect(shown) { if (shown) { delay(delayMs.toLong()); go = true } }
    val p by androidx.compose.animation.core.animateFloatAsState(if (go) 1f else 0f,
        androidx.compose.animation.core.spring(dampingRatio = 0.82f, stiffness = 160f), label = "rise")
    Box(Modifier.graphicsLayer { translationY = (1 - p) * 18.dp.toPx(); scaleX = 0.96f + 0.04f * p; scaleY = scaleX; alpha = p }) { content() }
}

/**
 * The welcome background (spec section 6, "dot field"): gray dots on a 16 dp grid; a soft accent spot of 420 dp
 * drifts corner to corner over 7 s and back, lighting the dots it passes. The bottom fades to the plain ground so the
 * button sits on a clean area. Drawn on the canvas, so it works on every Android version.
 */
@Composable
private fun DotField(modifier: Modifier) {
    val t = rememberInfiniteTransition(label = "field")
    val p by t.animateFloat(0f, 1f, infiniteRepeatable(tween(7000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "spot")
    Canvas(modifier) {
        val step = 16.dp.toPx(); val r = 1.1.dp.toPx()
        val spot = Offset(size.width * (0.1f + 0.8f * p), size.height * (0.12f + 0.42f * p))
        val spotR = 210.dp.toPx()
        val gray = Color(0xFFD6D5DA)
        var y = step / 2
        while (y < size.height) {
            var x = step / 2
            val fadeBottom = ((size.height * 0.56f - y) / (size.height * 0.44f) + 1f).coerceIn(0f, 1f).let { if (y < size.height * 0.56f) 1f else it }
            while (x < size.width) {
                val d = (Offset(x, y) - spot).getDistance() / spotR
                val glow = (1f - d * d).coerceIn(0f, 1f)
                drawCircle(androidx.compose.ui.graphics.lerp(gray, Brand.Accent, glow).copy(alpha = fadeBottom), r, Offset(x, y))
                x += step
            }
            y += step
        }
    }
}
