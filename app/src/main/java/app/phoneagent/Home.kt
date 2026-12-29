package app.phoneagent

import android.content.Context
import android.content.Intent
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun Home(tick: Int, onSettings: () -> Unit, onFix: (Step) -> Unit) {
    val ctx = LocalContext.current
    var task by rememberSaveable { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    var access by remember { mutableStateOf(Setup.accessibilityOn(ctx)) }
    var mic by remember { mutableStateOf(Setup.micOn(ctx)) }
    var running by remember { mutableStateOf(false) }
    var usage by remember { mutableStateOf("") }
    var recent by remember { mutableStateOf(Prefs.recent(ctx)) }
    var last by remember { mutableStateOf(Prefs.lastResult(ctx)) }

    LaunchedEffect(tick) {
        access = Setup.accessibilityOn(ctx)
        mic = Setup.micOn(ctx)
        recent = Prefs.recent(ctx)
        last = Prefs.lastResult(ctx)
        val s = withContext(Dispatchers.IO) { Server.check(ctx) }
        usage = Regex("used (\\d+) of (\\d+)").find(s)?.let { "${it.groupValues[1]}/${it.groupValues[2]}" } ?: ""
    }
    LaunchedEffect(tick) {
        while (true) {
            running = AgentService.get()?.isRunning() == true
            delay(600)
        }
    }

    Column(
        Modifier.fillMaxSize().background(Brand.Dawn).systemBarsPadding().imePadding()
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
            FixBanner("Screen access is off", "Pilot can't tap for you until it's on.") { onFix(Step.Access) }
            Spacer(Modifier.height(14.dp))
        } else if (!mic && Prefs.voiceDot(ctx)) {
            FixBanner("Microphone is off", "The dot needs it to hear you.") { onFix(Step.Mic) }
            Spacer(Modifier.height(14.dp))
        }

        BoardingPass(ready = access, running = running, usage = usage,
            voice = "Gemini live",
            mode = if (Prefs.fast(ctx)) "Quickest" else "Balanced")
        Spacer(Modifier.height(22.dp))

        FieldLabel("How to use")
        Spacer(Modifier.height(8.dp))
        Column(Modifier.fillMaxWidth().background(Brand.Card, RoundedCornerShape(22.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Tap the dot on your screen and say what you need. Pilot keeps listening until you tap it again.",
                style = MaterialTheme.typography.bodyMedium, color = Brand.Ink)
            Text("Or long-press the side button and just talk.", style = MaterialTheme.typography.bodyMedium, color = Brand.InkSoft)
            Text("Say \"show me how\" and Pilot points at what to tap instead.", style = MaterialTheme.typography.bodyMedium, color = Brand.InkSoft)
        }
        if (last.isNotBlank()) {
            Spacer(Modifier.height(22.dp))
            FieldLabel("Last result")
            Spacer(Modifier.height(8.dp))
            Text(last, Modifier.fillMaxWidth().background(Brand.Card, RoundedCornerShape(22.dp)).padding(16.dp),
                style = MaterialTheme.typography.bodyMedium, color = Brand.Ink)
        }
        Spacer(Modifier.height(28.dp))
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

/** The status card, styled like a boarding pass. */
@Composable
private fun BoardingPass(ready: Boolean, running: Boolean, usage: String, voice: String, mode: String) {
    val white70 = Color.White.copy(alpha = 0.72f)
    Column(Modifier.fillMaxWidth().background(Brand.Night, RoundedCornerShape(28.dp)).padding(22.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FieldLabel("Status", white70)
            Spacer(Modifier.weight(1f))
            Box(Modifier.size(9.dp).background(
                when { running -> Brand.Sunset; ready -> Color(0xFF4ADE80); else -> Color(0xFFF87171) }, CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(when { running -> "Working"; ready -> "Ready"; else -> "Not set up" },
                style = MaterialTheme.typography.labelMedium, color = Color.White)
        }
        Spacer(Modifier.height(10.dp))
        Text(
            when { running -> "On it…"; ready -> "Ready for takeoff"; else -> "Finish setup to start" },
            style = MaterialTheme.typography.headlineMedium, color = Color.White
        )
        Spacer(Modifier.height(4.dp))
        Text(
            if (running) "Tap the dot to stop." else "Tap the dot on any screen to talk.",
            style = MaterialTheme.typography.bodyMedium, color = white70
        )
        Spacer(Modifier.height(18.dp))
        Canvas(Modifier.fillMaxWidth().height(1.dp)) {
            drawLine(Color.White.copy(alpha = 0.35f), Offset(0f, 0f), Offset(size.width, 0f), strokeWidth = 2f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 10f)))
        }
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth()) {
            PassField("Voice", voice, Modifier.weight(1f))
            PassField("Thinking", mode, Modifier.weight(1f))
            PassField("Steps today", usage.ifEmpty { "–" }, Modifier.weight(1f))
        }
    }
}

@Composable
private fun PassField(label: String, value: String, modifier: Modifier) {
    Column(modifier) {
        FieldLabel(label, Color.White.copy(alpha = 0.6f))
        Spacer(Modifier.height(4.dp))
        Text(value, style = MaterialTheme.typography.titleMedium, color = Color.White)
    }
}
