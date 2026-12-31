package app.phoneagent

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.tasks.Tasks
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.util.concurrent.TimeUnit

/**
 * Signing in (spec sections 5, 6 and 11): google or email on the welcome screen, and the account rows with sign out
 * in settings. Accounts are Firebase Auth users (project pilot-fb01d). The server checks the Firebase ID token that
 * [addUser] puts on each request, and keeps each account's free credits.
 *
 * The values below are public client settings (every Firebase app ships them); there is no secret here.
 * The test build ("ci") signs in anonymously for "continue with email", so the emulator tour gets past sign-in;
 * the server takes anonymous accounts only from test phones.
 */
object Account {
    enum class Method { Google, Email }

    private const val PROJECT_ID = "pilot-fb01d"
    private const val PROJECT_NUMBER = "406096119617"
    private const val APP_ID = "1:406096119617:android:d1058bac8ac9c36c8883c0"
    private const val API_KEY = "AIzaSyB94kDL-Z2IIPHSpYT3_xoUFGqt2DoHfY0"
    /** The project's web OAuth client: google sign-in gives an ID token for it, which Firebase accepts. */
    private const val WEB_CLIENT_ID = "406096119617-cv0rcle1nt3r491fbh370tl6k87cserl.apps.googleusercontent.com"

    /** The header the server reads the Firebase ID token from (lib/core.js, USER_HEADER). */
    const val USER_HEADER = "x-pilot-user"

    @Volatile private var app: FirebaseApp? = null

    @JvmStatic
    @Synchronized
    fun auth(ctx: Context): FirebaseAuth {
        val a = app ?: (FirebaseApp.getApps(ctx).firstOrNull { it.name == "pilot" }
            ?: FirebaseApp.initializeApp(ctx.applicationContext, FirebaseOptions.Builder()
                .setProjectId(PROJECT_ID).setApplicationId(APP_ID).setApiKey(API_KEY).setGcmSenderId(PROJECT_NUMBER)
                .build(), "pilot")).also { app = it }
        return FirebaseAuth.getInstance(a)
    }

    /** Signed in for Pilot: google, the test build's account, or an email account whose address is confirmed. */
    @JvmStatic
    fun signedIn(ctx: Context): Boolean = runCatching {
        val u = auth(ctx).currentUser
        u != null && (u.isAnonymous || u.isEmailVerified || u.providerData.any { it.providerId == "google.com" })
    }.getOrDefault(false)

    @Volatile private var pendingEmail: (() -> Unit)? = null

    /** EmailSignInActivity calls this when the email account is signed in and confirmed. */
    fun emailDone() {
        val f = pendingEmail; pendingEmail = null
        AgentService.get()?.refreshDot()
        app?.applicationContext?.let { Server.warm(it) }
        f?.invoke()
    }

    private fun testBuild(ctx: Context) = ctx.resources.getBoolean(R.bool.test_build)

    /** Called by the welcome screen's two buttons. onDone runs on the main thread once an account is signed in. */
    fun signIn(activity: Activity?, method: Method, onDone: () -> Unit) {
        val act = activity as? ComponentActivity ?: return
        if (signedIn(act)) { onDone(); return }
        if (method == Method.Google && auth(act).currentUser?.let { !it.isAnonymous } == true) auth(act).signOut()   // an unconfirmed email account
        act.lifecycleScope.launch {
            try {
                when {
                    method == Method.Email && testBuild(act) -> {
                        auth(act).signInAnonymously().await()
                        AgentLog.add("TEST sign in: anonymous account for the test build")
                    }
                    method == Method.Email -> {
                        // Email and password (his pick): its own screen, which calls emailDone when it's finished.
                        pendingEmail = onDone
                        act.startActivity(Intent(act, EmailSignInActivity::class.java))
                        return@launch
                    }
                    else -> signInWithGoogle(act)
                }
                AgentLog.add("TEST signed in: " + provider(act))
                AgentService.get()?.refreshDot()
                Server.warm(act)
                onDone()
            } catch (e: GetCredentialCancellationException) {
                // They closed google's sheet: stay on the welcome screen.
            } catch (e: NoCredentialException) {
                toast(act, "i couldn't find a google account on this phone. add one in your phone's settings, then try again.")
            } catch (e: Exception) {
                AgentLog.add("Sign in failed: " + e.javaClass.simpleName + ": " + e.message)
                // A lost connection says so; anything else from google (a setup problem on google's side, an old
                // play services) points to the other way in, so a failed google sign-in never locks anyone out.
                val offline = e is com.google.firebase.FirebaseNetworkException || e is java.io.IOException
                    || (e.message ?: "").contains("network", ignoreCase = true)
                toast(act, when {
                    offline -> "i couldn't reach the internet. check your connection and try again."
                    method == Method.Google -> "google sign-in didn't work on this phone. tap continue with email instead."
                    else -> "i couldn't sign you in. try again in a moment."
                })
            }
        }
    }

    private suspend fun signInWithGoogle(act: ComponentActivity) {
        val cm = CredentialManager.create(act)
        // First the quick sheet with the google accounts already on the phone; if that finds none, google's full sign-in.
        val result = try {
            cm.getCredential(act, GetCredentialRequest.Builder().addCredentialOption(
                GetGoogleIdOption.Builder().setServerClientId(WEB_CLIENT_ID).setFilterByAuthorizedAccounts(false)
                    .setAutoSelectEnabled(true).build()).build())
        } catch (e: NoCredentialException) {
            cm.getCredential(act, GetCredentialRequest.Builder().addCredentialOption(
                GetSignInWithGoogleOption.Builder(WEB_CLIENT_ID).build()).build())
        }
        val c = result.credential
        if (c !is CustomCredential || c.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL)
            throw IllegalStateException("unexpected credential " + c.type)
        val google = GoogleIdTokenCredential.createFrom(c.data)
        auth(act).signInWithCredential(GoogleAuthProvider.getCredential(google.idToken, null)).await()
    }

    /** Test build only (TestReceiver "signin"): the anonymous test account, for runs that skip the setup tour. */
    @JvmStatic
    fun signInForTest(ctx: Context) {
        if (!testBuild(ctx)) return
        auth(ctx).signInAnonymously().addOnCompleteListener {
            AgentLog.add("TEST signed in: " + (if (it.isSuccessful) "test" else "failed " + it.exception?.message))
            AgentService.get()?.refreshDot()
        }
    }

    /** "google", "email" or "test", for the settings row. */
    fun provider(ctx: Context): String {
        val u = auth(ctx).currentUser ?: return ""
        if (u.isAnonymous) return "test"
        return if (u.providerData.any { it.providerId == "google.com" }) "google" else "email"
    }

    /**
     * Adds the signed-in account's Firebase ID token to a request's headers. Blocking (server calls run on
     * background threads). Firebase keeps the token for about an hour and refreshes it itself.
     */
    @JvmStatic
    fun addUser(ctx: Context, headers: MutableMap<String, String>) {
        val t = idToken(ctx, false)
        if (t != null) headers[USER_HEADER] = t
    }

    @JvmStatic
    fun idToken(ctx: Context, force: Boolean): String? {
        val u = runCatching { auth(ctx).currentUser }.getOrNull() ?: return null
        return try { Tasks.await(u.getIdToken(force), 15, TimeUnit.SECONDS).token }
        catch (e: Exception) { AgentLog.add("Sign-in token not ready: " + e.javaClass.simpleName); null }
    }

    /** The server said the sign-in expired: get a fresh token before the retry. */
    @JvmStatic
    fun refresh(ctx: Context) { idToken(ctx, true) }

    /** Signs out of Pilot (and of google's sheet, so the next sign-in can pick another account), then shows welcome. */
    fun signOut(ctx: Context) {
        AgentLog.add("TEST signed out")
        auth(ctx).signOut()
        AgentService.get()?.stopTask("signed out")
        AgentService.get()?.refreshDot()
        (ctx as? ComponentActivity)?.lifecycleScope?.launch {
            runCatching { CredentialManager.create(ctx).clearCredentialState(ClearCredentialStateRequest()) }
        }
        Prefs.setSetupStep(ctx, Step.Welcome.name)
        ctx.startActivity(Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }

    private fun toast(ctx: Context, text: String) = Toast.makeText(ctx, Style.low(text), Toast.LENGTH_LONG).show()

    /** Settings rows: who is signed in and how, and sign out. */
    @Composable
    fun rows(ctx: Context) {
        val u = runCatching { auth(ctx).currentUser }.getOrNull() ?: return
        SectionLabel("account")
        val who = u.email?.takeIf { it.isNotBlank() } ?: if (u.isAnonymous) "test account" else "signed in"
        Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(R.drawable.g_user, 20.dp, Brand.Ink2)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(who.lowercase(), style = MaterialTheme.typography.bodyLarge, color = Brand.Ink)
                Text("signed in with ${provider(ctx)}", style = MaterialTheme.typography.bodySmall, color = Brand.Ink3)
            }
        }
        Row(Modifier.fillMaxWidth().height(44.dp).clickable(role = Role.Button) { signOut(ctx) },
            verticalAlignment = Alignment.CenterVertically) {
            Glyph(R.drawable.g_out, 20.dp, Brand.Ink2)
            Spacer(Modifier.width(12.dp))
            Text("sign out", style = MaterialTheme.typography.bodyLarge, color = Brand.Ink)
        }
    }
}
