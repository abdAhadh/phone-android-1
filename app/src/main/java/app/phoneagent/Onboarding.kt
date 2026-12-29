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
import androidx.compose.material3.Text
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

enum class Step { Welcome, Access, Mic, Assistant, Try }

private const val TOTAL = 4

/** One setup step per screen, with a progress bar. Each step checks itself when the person comes back. */
@Composable
fun Onboarding(start: Step, tick: Int, onDone: () -> Unit) {
    var step by rememberSaveable { mutableStateOf(start) }
    // Saved, so the person lands back on this step even if Android restarted the app while they were in Settings.
    val ctx = LocalContext.current
    LaunchedEffect(step) { Prefs.setSetupStep(ctx, step.name) }
    val next: () -> Unit = {
        step = when (step) {
            Step.Welcome -> Step.Access
            Step.Access -> Step.Mic
            Step.Mic -> Step.Assistant
            Step.Assistant -> Step.Try
            Step.Try -> { onDone(); Step.Try }
        }
    }
    Column(Modifier.fillMaxSize().background(Brand.Dawn).systemBarsPadding().padding(horizontal = 24.dp)) {
        if (step != Step.Welcome) {
            Header(step.ordinal, onBack = {
                step = when (step) { Step.Mic -> Step.Access; Step.Assistant -> Step.Mic; Step.Try -> Step.Assistant; else -> Step.Welcome }
            })
        }
        AnimatedContent(
            targetState = step, modifier = Modifier.weight(1f), label = "step",
            transitionSpec = {
                val fwd = targetState.ordinal > initialState.ordinal
                (slideInHorizontally(tween(320)) { if (fwd) it / 3 else -it / 3 } + fadeIn(tween(320))) togetherWith
                    (slideOutHorizontally(tween(260)) { if (fwd) -it / 3 else it / 3 } + fadeOut(tween(200)))
            }
        ) { s ->
            when (s) {
                Step.Welcome -> Welcome(next)
                Step.Access -> AccessStep(tick, next)
                Step.Mic -> MicStep(tick, next)
                Step.Assistant -> AssistantStep(tick, next)
                Step.Try -> TryStep(onDone)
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
            Text("Your phone,\non autopilot.", style = MaterialTheme.typography.displaySmall, color = Brand.Ink)
            Spacer(Modifier.height(28.dp))
            Feature(Icons.Rounded.Mic, "Say any task")
            Feature(Icons.Rounded.TouchApp, "It taps through your apps for you")
            Feature(Icons.Rounded.Shield, "It asks before it sends, pays or deletes")
        }
        Column(Modifier.padding(bottom = 16.dp)) {
            BigButton("Get started", next)
            Spacer(Modifier.height(10.dp))
            Text("4 quick steps", style = MaterialTheme.typography.bodySmall, color = Brand.InkSoft,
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

    if (on) { Done("Screen access is on", next); return }
    val blocked = restricted || showRestricted
    if (blocked) {
        StepPage(
            hero = { Hero(Icons.Rounded.Shield, Brand.Sunset, Brand.SunsetSoft) },
            title = "First, allow restricted settings",
            lines = listOf(
                "Tap **Open app info**",
                "Tap **⋮** at the top right",
                "Tap **Allow restricted settings**",
                "Come back here",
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
        title = "Turn on screen access",
        lines = listOf(
            "Tap **Open settings**",
            "Tap **Pilot**, turn it on",
            "Tap **Allow**",
            "Come back here",
        ),
        note = "Pilot reads what's on screen only while it does a task for you, and the names of your installed apps, so it knows what it can open.",
        issue = if (tried) {
            {
                IssueCard(
                    "Screen access is still off",
                    if (Build.VERSION.SDK_INT >= 33) listOf("Switch greyed out? Tap **Switch was greyed out** below")
                    else listOf("Turn on **Pilot**, then tap **Allow**")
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

    if (on) { Done("Microphone is on", next); return }
    StepPage(
        hero = { Hero(Icons.Rounded.Mic) },
        title = "Allow the microphone",
        lines = if (blockedForGood) listOf(
            "Tap **Open app info**",
            "Tap **Permissions**, then **Microphone**",
            "Choose **Allow only while using the app**",
            "Come back here",
        ) else listOf(
            "Tap **Allow microphone**",
            "Choose **While using the app**",
        ),
        issue = if (denied) { { IssueCard("Microphone is still off", emptyList()) } } else null,
        buttons = {
            if (blockedForGood) BigButton("Open app info", { Setup.openAppInfo(ctx) }, icon = Icons.Rounded.OpenInNew)
            else BigButton("Allow microphone", { ask.launch(Manifest.permission.RECORD_AUDIO) }, icon = Icons.Rounded.Mic)
            QuietButton("Skip for now", onClick = next)
        }
    )
}

/** Optional: Pilot as the phone's digital assistant, so a long-press of the side button starts it. */
@Composable
private fun AssistantStep(tick: Int, next: () -> Unit) {
    val ctx = LocalContext.current
    var on by remember { mutableStateOf(AgentService.isAssistant(ctx)) }
    var tried by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(tick) {
        while (true) { on = AgentService.isAssistant(ctx); if (on) break; delay(700) }
    }
    LaunchedEffect(on) { if (on) { AgentLog.add("TEST setup: Pilot is the digital assistant"); delay(800); next() } }

    if (on) { Done("Side button is set", next); return }
    StepPage(
        hero = { Hero(Icons.Rounded.TouchApp) },
        title = "Start Pilot from the side button",
        lines = listOf(
            "Tap **Open assistant settings**",
            "Tap **Default digital assistant app**",
            "Choose **Pilot**",
            "Come back here",
        ),
        note = "Pilot reads what's on screen only while it does a task for you, and the names of your installed apps, so it knows what it can open.",
        issue = if (tried) { { IssueCard("Pilot isn't the assistant yet", listOf("On Samsung, also set **Side button** > **Press and hold** to **Digital assistant**")) } } else null,
        buttons = {
            BigButton("Open assistant settings", { tried = true; AgentLog.add("TEST setup: opened assistant settings"); openAssistantSettings(ctx) }, icon = Icons.Rounded.OpenInNew)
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
        title = "Tap the dot and talk",
        lines = listOf(
            "**Tap** the dot",
            "**Say** a task, like “Set a timer”",
            "**Tap** it again to stop listening",
        ),
        issue = if (!dotOn) { { IssueCard("The dot shows once screen access is on", emptyList()) } } else null,
        buttons = { BigButton("Finish setup", onDone) }
    )
}
