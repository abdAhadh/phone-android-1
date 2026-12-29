package app.phoneagent

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.Crossfade
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

/** The app's one screen host: setup steps first, then the home screen and settings. */
class MainActivity : ComponentActivity(), AgentLog.Listener {
    companion object {
        /** Sent by the voice dot when the microphone isn't allowed yet. */
        const val EXTRA_ASK_MIC = "ask_mic"
    }

    private val tick = mutableIntStateOf(0)
    private val log = mutableStateOf("")
    private val askMic = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        askMic.value = intent?.getBooleanExtra(EXTRA_ASK_MIC, false) == true
        setContent {
            PhoneAgentTheme {
                var screen by rememberSaveable {
                    mutableStateOf(if (Prefs.setupDone(this) && !askMic.value) "home" else "setup")
                }
                var start by rememberSaveable {
                    mutableStateOf(if (askMic.value) Step.Mic else if (Prefs.setupDone(this)) Step.Access
                        else runCatching { Step.valueOf(Prefs.setupStep(this)) }.getOrDefault(Step.Welcome))
                }
                if (askMic.value) { askMic.value = false; start = Step.Mic; screen = "setup" }
                BackHandler(enabled = screen == "settings") { screen = "home" }
                Crossfade(targetState = screen, label = "screen") { s ->
                    when (s) {
                        "setup" -> Onboarding(start, tick.intValue) { Prefs.setSetupDone(this, true); screen = "home" }
                        "settings" -> SettingsScreen(log.value) { screen = "home" }
                        else -> Home(tick.intValue, onSettings = { screen = "settings" }, onFix = { st -> start = st; screen = "setup" })
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_ASK_MIC, false)) askMic.value = true
    }

    override fun onResume() {
        super.onResume()
        AgentLog.addListener(this)
        log.value = AgentLog.text()
        tick.intValue++
        Server.warm(this)
    }

    override fun onPause() {
        AgentLog.removeListener(this)
        super.onPause()
    }

    override fun onLogChanged() {
        runOnUiThread { log.value = AgentLog.text() }
    }
}
