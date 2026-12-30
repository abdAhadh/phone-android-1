package app.phoneagent

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * Settings (his ask): the floating voice dot, the side button and the version, as plain rows on the page
 * (the redesign spec, section 11). Account rows join once sign-in is in.
 */
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var dot by remember { mutableStateOf(Prefs.voiceDot(ctx)) }
    var side by remember { mutableStateOf(Prefs.sideButton(ctx)) }
    // The side button turns on when my setup task finishes: check again while this screen shows.
    LaunchedEffect(Unit) { while (true) { side = Prefs.sideButton(ctx); kotlinx.coroutines.delay(1500) } }

    Column(Modifier.fillMaxSize().background(Brand.Ground).statusBarsPadding()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Spacer(Modifier.height(24.dp))
            Text("settings", style = MaterialTheme.typography.titleLarge, color = Brand.Ink)
            Spacer(Modifier.height(16.dp))
            SwitchRow(R.drawable.g_plane, "floating voice dot", "tap me on any screen to talk", dot) {
                dot = it; Prefs.setVoiceDot(ctx, it); AgentService.get()?.refreshDot()
            }
            SwitchRow(R.drawable.g_side, "side button",
                if (side) "${SideButton.how()} to talk to me" else "turn it on and i'll set it up for you", side) { on ->
                if (on) {
                    val svc = AgentService.get()
                    if (svc != null) { AgentLog.add("TEST settings: side button on"); svc.setUpSideButton() } else Setup.openAccessibility(ctx)
                } else { AgentLog.add("TEST settings: side button off"); SideButton.turnOff(ctx); side = false }
            }
            Account.rows(ctx)
            SectionLabel("about")
            Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
                Glyph(R.drawable.g_log, 20.dp, Brand.Ink2)
                Spacer(Modifier.width(12.dp))
                Text("version", style = MaterialTheme.typography.bodyLarge, color = Brand.Ink, modifier = Modifier.weight(1f))
                Text(BuildInfo.VERSION, style = MaterialTheme.typography.bodyLarge, color = Brand.Ink3)
            }
        }
        TabBar(home = false, onHome = onBack, onSettings = {})
    }
}

@Composable
fun SectionLabel(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = Brand.Ink3,
        modifier = Modifier.padding(top = 24.dp, bottom = 6.dp))
}

@Composable
private fun SwitchRow(icon: Int, title: String, sub: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().height(56.dp).clickable(role = Role.Switch) { onChange(!on) }, verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, 20.dp, Brand.Ink2)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = Brand.Ink)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = Brand.Ink3)
        }
        Spacer(Modifier.width(12.dp))
        PilotSwitch(on)
    }
}

/** The spec's switch: 40 x 24, a 20 dp knob, accent when on, the off gray when off. */
@Composable
fun PilotSwitch(on: Boolean) {
    val track by animateColorAsState(if (on) Brand.Accent else Brand.Off, label = "track")
    val x by animateDpAsState(if (on) 18.dp else 2.dp, spring(dampingRatio = 0.7f, stiffness = 1500f), label = "knob")
    Box(Modifier.width(40.dp).height(24.dp).background(track, CircleShape)) {
        Box(Modifier.offset(x = x, y = 2.dp).size(20.dp).background(Color.White, CircleShape))
    }
}

/** Two solid glyphs at 1/4 and 3/4 of the width, no labels (spec section 10.5). */
@Composable
fun TabBar(home: Boolean, onHome: () -> Unit, onSettings: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(Brand.Ground).navigationBarsPadding()) {
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(Brand.Line))
        Row(Modifier.fillMaxWidth().height(56.dp).padding(bottom = 0.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).fillMaxSize().semantics { contentDescription = "home" }.clickable(role = Role.Tab, onClick = onHome), contentAlignment = Alignment.Center) {
                Glyph(R.drawable.g_home, 22.dp, if (home) Brand.Ink else Brand.Ink3)
            }
            Box(Modifier.weight(1f).fillMaxSize().semantics { contentDescription = "settings" }.clickable(role = Role.Tab, onClick = onSettings), contentAlignment = Alignment.Center) {
                Glyph(R.drawable.g_gear, 22.dp, if (home) Brand.Ink3 else Brand.Ink)
            }
        }
    }
}
