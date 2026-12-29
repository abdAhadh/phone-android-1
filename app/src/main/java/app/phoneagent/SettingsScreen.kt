package app.phoneagent

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(log: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var dot by remember { mutableStateOf(Prefs.voiceDot(ctx)) }
    var fast by remember { mutableStateOf(Prefs.fast(ctx)) }
    var serverStatus by remember { mutableStateOf("Checking…") }
    var showLog by remember { mutableStateOf(false) }
    var early by remember { mutableStateOf(Prefs.earlyStart(ctx)) }
    var assistant by remember { mutableStateOf(AgentService.isAssistant(ctx)) }
    var memFiles by remember { mutableStateOf(Memory.list(ctx)) }
    var openFile by remember { mutableStateOf<String?>(null) }

    // The assistant setting changes in Android's own settings screen; check again while this screen shows.
    LaunchedEffect(Unit) {
        while (true) { assistant = AgentService.isAssistant(ctx); memFiles = Memory.list(ctx); kotlinx.coroutines.delay(1500) }
    }

    LaunchedEffect(Unit) {
        serverStatus = withContext(Dispatchers.IO) { Server.check(ctx) }
    }

    Column(Modifier.fillMaxSize().background(Brand.Cloud).systemBarsPadding().imePadding()
        .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = Brand.Ink) }
            Text("Settings", style = MaterialTheme.typography.headlineSmall, color = Brand.Ink)
        }
        Spacer(Modifier.height(12.dp))

        Section("Voice") {
            SwitchRow("Floating voice dot", "Tap it on any screen to talk", dot) {
                dot = it; Prefs.setVoiceDot(ctx, it); AgentService.get()?.refreshDot()
            }
            Divider()
            SwitchRow("Start while I speak", "Opens the app you need before you finish", early) {
                early = it; Prefs.setEarlyStart(ctx, it)
            }
        }
        Section("Side button") {
            Text(if (assistant) "On. Long-press the side button to talk." else "Set Pilot as the default assistant app.",
                style = MaterialTheme.typography.bodyMedium, color = Brand.InkSoft, modifier = Modifier.padding(vertical = 6.dp))
            if (!assistant) {
                PillButton("Open assistant settings", Modifier.padding(top = 4.dp, bottom = 10.dp)) { openAssistantSettings(ctx) }
            }
        }
        Section("Memory") {
            Text(if (memFiles.isEmpty()) "Nothing saved yet. Notes stay on this phone." else "Saved on this phone only.",
                style = MaterialTheme.typography.bodyMedium, color = Brand.InkSoft, modifier = Modifier.padding(vertical = 6.dp))
            memFiles.forEach { f ->
                Divider()
                Row(Modifier.fillMaxWidth().clickable { openFile = if (openFile == f) null else f }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(f, style = MaterialTheme.typography.titleSmall, color = Brand.Ink, modifier = Modifier.weight(1f))
                    PillButton("Delete") { Memory.delete(ctx, f); memFiles = Memory.list(ctx); if (openFile == f) openFile = null }
                }
                if (openFile == f) {
                    Text(Memory.read(ctx, f) ?: "", style = MaterialTheme.typography.bodySmall, color = Brand.Ink,
                        modifier = Modifier.fillMaxWidth().background(Brand.Cloud, RoundedCornerShape(14.dp)).padding(12.dp))
                }
            }
            if (memFiles.isNotEmpty()) {
                Divider()
                PillButton("Wipe all memory", Modifier.padding(vertical = 10.dp), color = Brand.Bad) { Memory.wipe(ctx); memFiles = Memory.list(ctx); openFile = null }
            }
        }
        Section("Speed") {
            SwitchRow("Quickest thinking", "Faster steps, a little less careful", fast) { fast = it; Prefs.setFast(ctx, it) }
        }
        Section("Server") {
            Text(serverStatus, style = MaterialTheme.typography.bodyMedium, color = Brand.InkSoft, modifier = Modifier.padding(vertical = 6.dp))
        }
        Section("Activity log") {
            Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(if (showLog) "Hide" else "Show") { showLog = !showLog }
                PillButton("Copy") { copy(ctx, log) }
                PillButton("Clear") { AgentLog.clear() }
            }
            if (showLog) {
                Text(
                    log.ifEmpty { "Nothing yet." },
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp).background(Brand.Cloud, RoundedCornerShape(14.dp))
                        .verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(12.dp),
                    fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = Brand.Ink,
                )
            }
        }
        Text("Pilot ${BuildInfo.VERSION}", style = MaterialTheme.typography.bodySmall, color = Brand.InkSoft,
            modifier = Modifier.padding(vertical = 20.dp))
    }
}

internal fun openAssistantSettings(c: Context) {
    val tries = listOf(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS, android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS,
        android.provider.Settings.ACTION_SETTINGS)
    for (a in tries) {
        try { c.startActivity(android.content.Intent(a).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (e: Exception) { }
    }
}

private fun copy(c: Context, text: String) {
    val cm = c.getSystemService(ClipboardManager::class.java)
    cm.setPrimaryClip(ClipData.newPlainText("Pilot log", text))
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    FieldLabel(title)
    Spacer(Modifier.height(8.dp))
    Column(Modifier.fillMaxWidth().background(Brand.Card, RoundedCornerShape(22.dp)).padding(horizontal = 16.dp, vertical = 8.dp), content = content)
    Spacer(Modifier.height(20.dp))
}

@Composable
private fun Divider() {
    Spacer(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(Brand.Line))
}

@Composable
private fun SwitchRow(title: String, sub: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!on) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = Brand.Ink)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = Brand.InkSoft)
        }
        Spacer(Modifier.width(12.dp))
        Switch(on, onChange, colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White, checkedTrackColor = Brand.Sky, checkedBorderColor = Brand.Sky,
            uncheckedThumbColor = Brand.InkSoft, uncheckedTrackColor = Brand.Card, uncheckedBorderColor = Brand.Line))
    }
}
