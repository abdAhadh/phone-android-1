package app.phoneagent

import android.app.Activity
import android.content.Context
import androidx.compose.runtime.Composable

/**
 * Signing in (spec sections 5, 6 and 11): google or email on the welcome screen, and the account rows with sign out
 * in settings. The Firebase sign-in work fills these in when it's merged; until then signing in goes straight on.
 */
object Account {
    enum class Method { Google, Email }

    fun signIn(activity: Activity?, method: Method, onDone: () -> Unit) {
        AgentLog.add("TEST sign in: ${method.name.lowercase()}")
        onDone()
    }

    @Composable
    fun rows(ctx: Context) { }
}
