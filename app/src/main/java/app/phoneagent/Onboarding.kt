package app.phoneagent

import android.Manifest
import android.app.Activity
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * Setup order (his ask): restricted settings first (on Android 13 and up the screen access switch is almost always
 * greyed out until they're allowed), then screen access, then the microphone. The side button is the last step,
 * done by Pilot itself after it says hi on the dot, so it isn't a screen here. Assistant stays only so a step saved
 * by an older Pilot still opens.
 */
enum class Step { Welcome, Restricted, Access, Mic, Assistant, Try }

private val needsRestricted = Build.VERSION.SDK_INT >= 33
private val TOTAL = if (needsRestricted) 4 else 3
private fun number(s: Step) = when (s) {
    Step.Welcome -> 0
    Step.Restricted -> 1
    Step.Access -> if (needsRestricted) 2 else 1
    Step.Mic -> if (needsRestricted) 3 else 2
    else -> TOTAL
}

/** One setup step per screen, with a progress bar. Each step checks itself when the person comes back. */
@Composable
fun Onboarding(start: Step, tick: Int, onDone: () -> Unit) {
    var step by rememberSaveable { mutableStateOf(if (start == Step.Assistant) Step.Try else start) }
    // Saved, so the person lands back on this step even if Android restarted the app while they were in Settings.
    val ctx = LocalContext.current
    LaunchedEffect(step) { Prefs.setSetupStep(ctx, step.name); AgentLog.add("TEST setup step: ${step.name}") }
    val next: () -> Unit = {
        step = when (step) {
            Step.Welcome -> if (needsRestricted && !Setup.accessibilityOn(ctx)) Step.Restricted else Step.Access
            Step.Restricted -> Step.Access
            Step.Access -> Step.Mic
            Step.Mic, Step.Assistant -> Step.Try
            Step.Try -> { onDone(); Step.Try }
        }
    }
    Column(Modifier.fillMaxSize().background(Brand.Dawn).systemBarsPadding().padding(horizontal = 24.dp)) {
        if (step != Step.Welcome) {
            Header(number(step), onBack = {
                step = when (step) {
                    Step.Access -> if (needsRestricted) Step.Restricted else Step.Welcome
                    Step.Mic -> Step.Access
                    Step.Assistant, Step.Try -> Step.Mic
                    else -> Step.Welcome
                }
            })
        }
        AnimatedContent(
            targetState = step, modifier = Modifier.weight(1f), label = "step",
            transitionSpec = {
                val fwd = number(targetState) > number(initialState)
                (slideInHorizontally(tween(320)) { if (fwd) it / 3 else -it / 3 } + fadeIn(tween(320))) togetherWith
                    (slideOutHorizontally(tween(260)) { if (fwd) -it / 3 else it / 3 } + fadeOut(tween(200)))
            }
        ) { s ->
            when (s) {
                Step.Welcome -> Welcome(next)
                Step.Restricted -> RestrictedStep(tick, next)
                Step.Access -> AccessStep(tick, next)
                Step.Mic -> MicStep(tick, next)
                Step.Assistant, Step.Try -> TryStep(onDone)
            }
        }
    }
}

@Composable
private fun Header(index: Int, onBack: () -> Unit) {
    val p by animateFloatAsState(index / TOTAL.toFloat(), tween(500), label = "progress")
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, modifier = Modifier.size(40.dp)) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = Brand.Ink)
            }
            Spacer(Modifier.weight(1f))
            FieldLabel("Step $index of $TOTAL", Brand.Sky)
        }
        Spacer(Modifier.height(10.dp))
        LinearProgressIndicator(
            progress = { p },
            modifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape),
            color = Brand.Sky, trackColor = Brand.SkySoft, strokeCap = StrokeCap.Round, gapSize = 0.dp,
            drawStopIndicator = {}
        )
    }
}

/** The common layout: picture, title, pointers, a problem if any, then the buttons at the bottom. */
@Composable
private fun StepPage(
    hero: @Composable () -> Unit, title: String, lines: List<String>,
    issue: (@Composable () -> Unit)? = null, note: String? = null, buttons: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            hero()
            Spacer(Modifier.height(20.dp))
            Text(title, style = MaterialTheme.typography.headlineMedium, color = Brand.Ink, textAlign = TextAlign.Center)
            if (lines.isNotEmpty()) {
                Spacer(Modifier.height(24.dp))
                Pointers(lines, Modifier.fillMaxWidth().background(Brand.Card, RoundedCornerShape(24.dp))
                    .padding(horizontal = 20.dp, vertical = 20.dp))
            }
            if (note != null) {
                Spacer(Modifier.height(14.dp))
                Text(note, style = MaterialTheme.typography.bodySmall, color = Brand.InkSoft, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 12.dp))
            }
            if (issue != null) { Spacer(Modifier.height(20.dp)); issue() }
            Spacer(Modifier.height(16.dp))
        }
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp), content = buttons)
    }
}

@Composable
fun BrandMark(size: Int = 88) {
    Box(
        Modifier.size(size.dp).clip(RoundedCornerShape((size * 0.3f).dp)).background(Brand.Night),
        contentAlignment = Alignment.Center
    ) {
        Image(painterResource(R.drawable.ic_launcher_fg), null, Modifier.size((size * 1.5f).dp))
    }
}

@Composable
private fun Welcome(next: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 48.dp)) {
            BrandMark()
            Spacer(Modifier.height(28.dp))
            Text("Hi, I'm Pilot.\nI use your phone for you.", style = MaterialTheme.typography.displaySmall, color = Brand.Ink)
            Spacer(Modifier.height(28.dp))
            Feature(Icons.Rounded.Mic, "Tell me any task")
            Feature(Icons.Rounded.TouchApp, "I tap through your apps for you")
            Feature(Icons.Rounded.Shield, "I ask before I send, pay or delete anything")
        }
        Column(Modifier.padding(bottom = 16.dp)) {
            BigButton("Let's set me up", next)
            Spacer(Modifier.height(10.dp))
            Text("$TOTAL quick steps", style = MaterialTheme.typography.bodySmall, color = Brand.InkSoft,
                modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun Feature(icon: ImageVector, text: String) {
    Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).background(Brand.Card, RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Brand.Sky, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(14.dp))
        Text(text, style = MaterialTheme.typography.titleMedium, color = Brand.Ink)
    }
}

@Composable
private fun Done(title: String, next: () -> Unit) {
    StepPage(
        hero = { Hero(Icons.Rounded.Check, Brand.Good, Brand.GoodSoft, pulse = false) },
        title = title, lines = emptyList(),
        buttons = { BigButton("Continue", next) }
    )
}

/**
 * Step 1 on Android 13 and up: allow restricted settings, so the screen access switch isn't greyed out. Android
 * doesn't reliably say whether it's allowed, so this step always shows; screen access already on skips it.
 */
@Composable
private fun RestrictedStep(tick: Int, next: () -> Unit) {
    val ctx = LocalContext.current
    var tried by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(tick) { if (Setup.accessibilityOn(ctx)) next() }
    StepPage(
        hero = { Hero(Icons.Rounded.Shield, Brand.Sunset, Brand.SunsetSoft) },
        title = "First, let me past Android's lock",
        lines = listOf(
            "Tap **Open app info**",
            "Tap **⋮** at the top right",
            "Tap **Allow restricted settings**",
            "Come back to me here",
        ),
        note = "Android asks this for apps from a website, like me. Without it, the switch in the next step stays greyed out.",
        buttons = {
            BigButton(if (tried) "Done, next" else "Open app info", {
                if (tried) { AgentLog.add("TEST setup: restricted settings step done"); next() }
                else { tried = true; AgentLog.add("TEST setup: opened app info for restricted settings"); Setup.openAppInfo(ctx) }
            }, icon = if (tried) null else Icons.Rounded.OpenInNew)
            QuietButton(if (tried) "Open app info again" else "It's already allowed") {
                if (tried) Setup.openAppInfo(ctx) else next()
            }
        }
    )
}

@Composable
private fun AccessStep(tick: Int, next: () -> Unit) {
    val ctx = LocalContext.current
    var on by remember { mutableStateOf(Setup.accessibilityOn(ctx)) }
    var restricted by remember { mutableStateOf(Setup.restricted(ctx)) }
    var tried by rememberSaveable { mutableStateOf(false) }
    var showRestricted by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(tick) {
        // Keeps checking while this screen shows: the service can take a moment to connect after the switch is on.
        while (true) {
            on = Setup.accessibilityOn(ctx)
            restricted = Setup.restricted(ctx)
            if (on) break
            delay(500)
        }
    }
    LaunchedEffect(on) { if (on) { delay(900); next() } }

    if (on) { Done("I can see your screen now", next); return }
    val blocked = restricted || showRestricted
    if (blocked) {
        StepPage(
            hero = { Hero(Icons.Rounded.Shield, Brand.Sunset, Brand.SunsetSoft) },
            title = "First, let me past Android's lock",
            lines = listOf(
                "Tap **Open app info**",
                "Tap **⋮** at the top right",
                "Tap **Allow restricted settings**",
                "Come back to me here",
            ),
            buttons = {
                BigButton("Open app info", { tried = true; Setup.openAppInfo(ctx) }, icon = Icons.Rounded.OpenInNew)
                QuietButton("Done, turn on screen access") { showRestricted = false; tried = true; Setup.openAccessibility(ctx) }
            }
        )
        return
    }
    StepPage(
        hero = { Hero(Icons.Rounded.TouchApp) },
        title = "Let me see your screen",
        lines = listOf(
            "Tap **Open settings**",
            "Tap **Pilot**, turn me on",
            "Tap **Allow**",
            "Come back to me here",
        ),
        note = "I only read your screen while I do a task for you. I also read the names of your apps, so I know what I can open.",
        issue = if (tried) {
            {
                IssueCard(
                    "I still can't see your screen",
                    if (Build.VERSION.SDK_INT >= 33) listOf("Switch greyed out? Tap **Switch was greyed out** below")
                    else listOf("Turn me on under **Pilot**, then tap **Allow**")
                )
            }
        } else null,
        buttons = {
            BigButton("Open settings", { tried = true; Setup.openAccessibility(ctx) }, icon = Icons.Rounded.OpenInNew)
            if (tried && Build.VERSION.SDK_INT >= 33) QuietButton("Switch was greyed out") { showRestricted = true }
        }
    )
}

@Composable
private fun MicStep(tick: Int, next: () -> Unit) {
    val ctx = LocalContext.current
    val activity = ctx as? Activity
    var on by remember { mutableStateOf(Setup.micOn(ctx)) }
    var denied by rememberSaveable { mutableStateOf(false) }
    var blockedForGood by rememberSaveable { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        on = granted
        denied = !granted
        blockedForGood = !granted && activity?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) == false
    }
    LaunchedEffect(tick) {
        while (true) { on = Setup.micOn(ctx); if (on) break; delay(700) }
    }
    LaunchedEffect(on) { if (on) { delay(800); next() } }

    if (on) { Done("I can hear you now", next); return }
    StepPage(
        hero = { Hero(Icons.Rounded.Mic) },
        title = "Let me hear you",
        lines = if (blockedForGood) listOf(
            "Tap **Open app info**",
            "Tap **Permissions**, then **Microphone**",
            "Choose **Allow only while using the app**",
            "Come back to me here",
        ) else listOf(
            "Tap **Allow microphone**",
            "Choose **While using the app**",
        ),
        issue = if (denied) { { IssueCard("I still can't hear you", emptyList()) } } else null,
        buttons = {
            if (blockedForGood) BigButton("Open app info", { Setup.openAppInfo(ctx) }, icon = Icons.Rounded.OpenInNew)
            else BigButton("Allow microphone", { ask.launch(Manifest.permission.RECORD_AUDIO) }, icon = Icons.Rounded.Mic)
            QuietButton("Skip for now", onClick = next)
        }
    )
}

@Composable
private fun TryStep(onDone: () -> Unit) {
    val ctx = LocalContext.current
    val dotOn = Setup.accessibilityOn(ctx) && Prefs.voiceDot(ctx)
    StepPage(
        hero = { Hero(Icons.Rounded.Mic) },
        title = "Nice to meet you",
        lines = listOf(
            "Tap **Finish setup**",
            "I'll say hi from the dot",
            "Say **yes** and I'll set up your side button, or **no** to skip",
            "Then **tap** me and tell me a task",
        ),
        issue = if (!dotOn) { { IssueCard("My dot shows once I can see your screen", emptyList()) } } else null,
        buttons = { BigButton("Finish setup", onDone) }
    )
}
