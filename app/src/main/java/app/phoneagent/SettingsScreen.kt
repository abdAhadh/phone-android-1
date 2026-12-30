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

/**
 * Settings, kept to what a person needs (his ask): the floating voice dot, the side button, and the version.
 * Everything else works on its own.
 */
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var dot by remember { mutableStateOf(Prefs.voiceDot(ctx)) }
    var side by remember { mutableStateOf(Prefs.sideButton(ctx)) }
    // The side button turns on when my setup task finishes: check again while this screen shows.
    LaunchedEffect(Unit) { while (true) { side = Prefs.sideButton(ctx); kotlinx.coroutines.delay(1500) } }

    Column(Modifier.fillMaxSize().background(Brand.Cloud).systemBarsPadding()
        .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = Brand.Ink) }
            Text("Settings", style = MaterialTheme.typography.headlineSmall, color = Brand.Ink)
        }
        Spacer(Modifier.height(12.dp))
        Column(Modifier.fillMaxWidth().background(Brand.Card, RoundedCornerShape(22.dp)).padding(horizontal = 16.dp, vertical = 8.dp)) {
            SwitchRow("Floating voice dot", "Tap me on any screen and talk", dot) {
                dot = it; Prefs.setVoiceDot(ctx, it); AgentService.get()?.refreshDot()
            }
            Divider()
            SwitchRow("Side button",
                if (side) "${SideButton.how().replaceFirstChar { it.uppercase() }} and talk to me"
                else "Turn it on and I'll set it up for you", side) { on ->
                if (on) {
                    val svc = AgentService.get()
                    if (svc != null) { AgentLog.add("TEST settings: side button on"); svc.setUpSideButton() } else Setup.openAccessibility(ctx)
                } else { AgentLog.add("TEST settings: side button off"); SideButton.turnOff(ctx); side = false }
            }
            Divider()
            Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Version", style = MaterialTheme.typography.titleSmall, color = Brand.Ink, modifier = Modifier.weight(1f))
                Text(BuildInfo.VERSION, style = MaterialTheme.typography.bodyMedium, color = Brand.InkSoft)
            }
        }
    }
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
