package app.phoneagent

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.Crossfade
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable

/** The app's one screen host: setup steps first, then the home screen and settings. */
class MainActivity : ComponentActivity() {
    companion object {
        /** Sent by the voice dot when the microphone isn't allowed yet. */
        const val EXTRA_ASK_MIC = "ask_mic"
    }

    private val tick = mutableIntStateOf(0)
    private val askMic = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Light screens: dark status and navigation bar icons, whatever the phone's own theme.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        askMic.value = intent?.getBooleanExtra(EXTRA_ASK_MIC, false) == true
        setContent {
            PhoneAgentTheme {
                // No account, no Pilot: a signed-out phone (new, or signed out in settings) starts at welcome's sign-in.
                val signedIn = Account.signedIn(this)
                var screen by rememberSaveable {
                    mutableStateOf(if (signedIn && Prefs.setupDone(this) && !askMic.value) "home" else "setup")
                }
                var start by rememberSaveable {
                    mutableStateOf(if (!signedIn) Step.Welcome else if (askMic.value) Step.Mic else if (Prefs.setupDone(this)) Step.Access
                        else Prefs.setupStep(this).let { saved ->
                            // "Assistant" and "Try" were the last steps of an older Pilot: they now land on the mic step.
                            runCatching { Step.valueOf(saved) }.getOrDefault(if (saved == "Assistant" || saved == "Try") Step.Mic else Step.Welcome) })
                }
                if (askMic.value) { askMic.value = false; start = Step.Mic; screen = "setup" }
                BackHandler(enabled = screen == "settings") { screen = "home" }
                Crossfade(targetState = screen, label = "screen") { s ->
                    when (s) {
                        "setup" -> Onboarding(start, tick.intValue) { Prefs.setSetupDone(this, true); screen = "home" }
                        "settings" -> SettingsScreen { screen = "home" }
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
        tick.intValue++
        Server.warm(this)
        askNoticesOnce()
    }

    /**
     * Once setup is done, Pilot asks once to show notices (Android 13 and later): it's how the person hears that Pilot
     * turned itself off for a payment app, since Android drops a toast from an app that isn't in front. Test builds
     * skip the question; the tests grant it themselves.
     */
    private fun askNoticesOnce() {
        if (android.os.Build.VERSION.SDK_INT < 33 || Tests.on() || Prefs.askedNotices(this) || !Prefs.setupDone(this)) return
        if (Notice.allowed(this)) return
        Prefs.setAskedNotices(this)
        requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7)
    }

}
