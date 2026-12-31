package app.phoneagent

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * "continue with email" (his pick: email and password, free): one screen for new and returning people.
 * Continue signs in, or makes the account if there's none yet. A new account gets a link to confirm the email,
 * because the server gives free credits only to confirmed emails (so nobody farms credits with made-up addresses).
 * "forgot password?" sends Firebase's reset email.
 */
class EmailSignInActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        setContent { PhoneAgentTheme { EmailScreen(onDone = { Account.emailDone(); finish() }, onBack = { finish() }) } }
    }
}

@Composable
private fun EmailScreen(onDone: () -> Unit, onBack: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    // Set once a new account is waiting for its email to be confirmed.
    var waiting by remember { mutableStateOf(Account.auth(ctx).currentUser?.let { !it.isAnonymous && !it.isEmailVerified } == true) }
    val auth = Account.auth(ctx)

    fun go() {
        val e = email.trim()
        if (!waiting && (!e.contains("@") || password.length < 6)) {
            note = if (!e.contains("@")) "that email doesn't look right." else "use at least 6 characters for your password."
            return
        }
        busy = true; note = ""
        scope.launch {
            try {
                if (waiting) {
                    val u = auth.currentUser
                    if (u == null) { waiting = false; return@launch }
                    u.reload().await()
                    if (auth.currentUser?.isEmailVerified == true) {
                        auth.currentUser?.getIdToken(true)?.await()   // the server reads email_verified from the token
                        AgentLog.add("TEST signed in: email (confirmed)")
                        onDone()
                    } else note = "i don't see it confirmed yet. open the link i sent to ${u.email}, then tap continue."
                    return@launch
                }
                try {
                    auth.signInWithEmailAndPassword(e, password).await()
                } catch (x: FirebaseAuthInvalidCredentialsException) {
                    // No account yet (or a wrong password: Firebase doesn't say which). Try making one.
                    try {
                        auth.createUserWithEmailAndPassword(e, password).await()
                        AgentLog.add("TEST email account made")
                    } catch (y: FirebaseAuthUserCollisionException) {
                        note = "that password doesn't match this email. try again, or reset it below."
                        return@launch
                    }
                } catch (x: FirebaseAuthInvalidUserException) {
                    auth.createUserWithEmailAndPassword(e, password).await()
                }
                val u = auth.currentUser ?: return@launch
                if (u.isEmailVerified) { AgentLog.add("TEST signed in: email"); onDone(); return@launch }
                u.sendEmailVerification().await()
                waiting = true
                note = "i sent a link to ${u.email}. open it to confirm it's you, then come back and tap continue. no mail? look in spam."
            } catch (x: FirebaseAuthWeakPasswordException) {
                note = "pick a longer password, at least 6 characters."
            } catch (x: FirebaseNetworkException) {
                note = "i can't reach the internet. check your connection and try again."
            } catch (x: Exception) {
                AgentLog.add("Email sign in failed: " + x.javaClass.simpleName + ": " + x.message)
                note = "i couldn't sign you in just now. try again in a moment."
            } finally { busy = false }
        }
    }

    fun reset() {
        val e = email.trim()
        if (!e.contains("@")) { note = "type your email first, and i'll send you a reset link."; return }
        scope.launch {
            note = try { auth.sendPasswordResetEmail(e).await(); "if there's an account for $e, i sent it a link to reset the password." }
            catch (x: Exception) { "i couldn't send the reset link just now. try again in a moment." }
        }
    }

    Column(Modifier.fillMaxSize().background(Brand.Ground).systemBarsPadding().imePadding().padding(horizontal = 28.dp)) {
        Spacer(Modifier.height(16.dp))
        Text("back", style = MaterialTheme.typography.bodyLarge, color = Brand.Ink3,
            modifier = Modifier.clickable(onClick = onBack).padding(vertical = 8.dp))
        Spacer(Modifier.height(32.dp))
        Text(if (waiting) "check your email" else "continue with email", style = MaterialTheme.typography.headlineSmall, color = Brand.Ink)
        Spacer(Modifier.height(8.dp))
        Text(if (waiting) "i sent you a link to confirm your email. after you open it, tap continue."
            else "new here? i'll make your account. been here before? i'll sign you in.",
            style = MaterialTheme.typography.bodyMedium, color = Brand.Ink3)
        Spacer(Modifier.height(28.dp))
        if (!waiting) {
            Field("email", email, { email = it }, KeyboardType.Email, ImeAction.Next, VisualTransformation.None)
            Spacer(Modifier.height(12.dp))
            Field("password", password, { password = it }, KeyboardType.Password, ImeAction.Done,
                if (show) VisualTransformation.None else PasswordVisualTransformation()) { go() }
            Text(if (show) "hide password" else "show password", style = MaterialTheme.typography.bodySmall, color = Brand.Ink3,
                modifier = Modifier.clickable { show = !show }.padding(vertical = 10.dp))
        }
        if (note.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(note.lowercase(), style = MaterialTheme.typography.bodyMedium, color = Brand.Ink2)
        }
        Spacer(Modifier.weight(1f))
        BigButton(if (busy) "one moment" else "continue", { if (!busy) go() }, color = Brand.Accent, enabled = !busy)
        Spacer(Modifier.height(8.dp))
        if (waiting) {
            // The confirmation mail can land in spam or not come at all: send it again, or start over with another email.
            QuietButton("send the link again") {
                scope.launch {
                    note = try { auth.currentUser?.sendEmailVerification()?.await(); "i sent it again. look in spam too." }
                    catch (x: FirebaseNetworkException) { "i can't reach the internet. check your connection and try again." }
                    catch (x: Exception) { AgentLog.add("Email link again failed: " + x.message); "i couldn't send it just now. wait a minute and try again." }
                }
            }
            QuietButton("use another email") { auth.signOut(); waiting = false; note = "" }
        }
        else QuietButton("forgot password?") { reset() }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit, type: KeyboardType, ime: ImeAction,
                  look: VisualTransformation, onDone: () -> Unit = {}) {
    val shape = RoundedCornerShape(10.dp)
    Box(Modifier.fillMaxWidth().height(52.dp).background(Brand.Raised, shape).border(1.dp, Brand.Line, shape)
        .padding(horizontal = 14.dp).semantics { contentDescription = label }, contentAlignment = androidx.compose.ui.Alignment.CenterStart) {
        if (value.isEmpty()) Text(label, style = MaterialTheme.typography.bodyLarge, color = Brand.Ink4)
        BasicTextField(value, onChange, singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = Brand.Ink),
            cursorBrush = SolidColor(Brand.Accent), visualTransformation = look,
            keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = ime, autoCorrectEnabled = false),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { onDone() }),
            modifier = Modifier.fillMaxWidth())
    }
}
