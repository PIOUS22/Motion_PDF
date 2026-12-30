package com.piash.motionpdf

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.json.JSONObject

@Composable
private fun Mark3(size: Int) {
    Box(Modifier.size(size.dp).clip(RoundedCornerShape((size / 5).dp)).background(brand()), Alignment.Center) {
        Box(Modifier.fillMaxWidth().height((size / 6).dp).background(Color(0xFFFDE047)))
    }
}

@Composable
private fun Page(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), content = content
    )
}

@Composable
private fun Title(text: String) = Text(text, fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold)

private fun strength(p: String): Pair<Float, String> {
    var score = 0
    if (p.length >= 8) score++
    if (p.length >= 12) score++
    if (p.any { it.isDigit() }) score++
    if (p.any { it.isUpperCase() } && p.any { it.isLowerCase() }) score++
    if (p.any { !it.isLetterOrDigit() }) score++
    return when {
        p.length < 8 -> 0.2f to "too short"
        score <= 2 -> 0.45f to "weak"
        score <= 3 -> 0.75f to "good"
        else -> 1f to "strong"
    }
}

/** Six boxes backed by one hidden field, so typing and pasting both work. */
@Composable
fun CodeBoxes(code: String, onChange: (String) -> Unit) {
    BasicTextField(
        code, { v -> onChange(v.filter { it.isDigit() }.take(6)) }, Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), textStyle = TextStyle(color = Color.Transparent),
        decorationBox = {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                repeat(6) { i ->
                    Box(
                        Modifier.weight(1f).padding(horizontal = 4.dp).height(60.dp).clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .border(1.dp, if (i == code.length) brand() else MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp)),
                        Alignment.Center
                    ) { Text(code.getOrNull(i)?.toString() ?: "", fontSize = 22.sp, fontWeight = FontWeight.Bold) }
                }
            }
        }
    )
}

val privacyText = """
Motion Pdf keeps your PDFs, notes and study data on this phone.

If you create an account, your name, email, profile and the data you choose under Cloud Sync are stored on the app's Supabase server. PDF files are uploaded only if you turn on Upload PDF files.

The app records the days you use it so the owner can count active users. Feature counts and crash reports are sent only if you turn them on.

The study assistant sends the page text you ask about to Anthropic, using your own API key, only when AI data is on.

The owner can see account details (name, email, plan, join date) and feedback you send, but the app gives no way to read your notes or files. You can export your data or delete your account at any time.
""".trim()

val termsText = """
Use Motion Pdf for your own study. Only upload PDF files you have the right to use.

Accounts that misuse the service may be suspended. The app is provided as it is, without a warranty; keep your own backups of important work.

Deleting your account removes your profile, synced data and uploaded files from the server.
""".trim()

@Composable
fun Legal(title: String, text: String, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose, title = { Text(title) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(text) } },
        confirmButton = { TextButton(onClose) { Text("Close") } }
    )
}

/** Everything before the person is signed in. */
@Composable
fun AuthFlow(app: AppState) {
    val context = LocalContext.current
    val task = rememberTask()
    var step by remember { mutableStateOf("welcome") }
    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf(app.prefs.getString("lastEmail", "")!!) }
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    var accept by remember { mutableStateOf(false) }
    var remember_ by remember { mutableStateOf(true) }
    var legal by remember { mutableStateOf("") }
    var wait by remember { mutableIntStateOf(0) }
    var pending by remember { mutableStateOf<Pair<String, String>?>(null) } // two-step: factor, token

    BackHandler(step != "welcome") {
        step = when (step) { "verify" -> "create"; "forgot", "sent", "totp" -> "signin"; else -> "welcome" }
    }
    LaunchedEffect(wait) { if (wait > 0) { delay(1000); wait-- } }

    fun go(next: String) {
        password = ""
        confirm = ""
        code = ""
        show = false
        step = next
    }
    fun emailOk() = email.contains('@') && email.substringAfter('@').contains('.')
    fun finish(session: Session) {
        app.prefs.edit().putString("lastEmail", session.email).apply()
        Cloud.use(session, remember_)
        app.signedIn()
    }

    when (step) {
        "welcome" -> Column(Modifier.fillMaxSize().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.weight(1f), Arrangement.Center, Alignment.CenterHorizontally) {
                Mark3(84)
                Spacer(Modifier.height(20.dp))
                Text("Motion Pdf", fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                Muted("Read, mark and revise")
            }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Primary("Create account", Modifier.fillMaxWidth()) { go("create") }
                Secondary("Sign in", Modifier.fillMaxWidth()) { go("signin") }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Secondary("Privacy Policy") { legal = "Privacy Policy" }
                    Secondary("Terms and Conditions") { legal = "Terms and Conditions" }
                }
            }
        }
        "create" -> Page {
            Title("Create account")
            Labeled("Full name", name, { name = it })
            Labeled("Email address", email, { email = it.trim() }, type = KeyboardType.Email)
            Labeled("Password", password, { password = it }, password = true, show = show)
            Secondary(if (show) "Hide password" else "Show password") { show = !show }
            val (level, label) = strength(password)
            Bar(if (password.isEmpty()) 0f else level)
            Muted("Password strength: ${if (password.isEmpty()) "-" else label}")
            Labeled("Confirm password", confirm, { confirm = it }, password = true, show = show)
            Group { CheckRow("I accept the Terms", accept) { accept = it } }
            Primary("Create account", Modifier.fillMaxWidth(), enabled = !task.busy) {
                task.error = when {
                    name.isBlank() -> "Write your name"
                    !emailOk() -> "Check the email address"
                    password.length < 8 -> "Use at least 8 characters"
                    password != confirm -> "The two passwords do not match"
                    !accept -> "Accept the Terms to continue"
                    else -> ""
                }
                if (task.error.isEmpty()) task.start({ Cloud.signUp(name.trim(), email, password) }) { reply ->
                    // with email confirmation off the server signs in straight away
                    if (reply.has("access_token")) finish(Cloud.parse(reply))
                    else { wait = 30; go("verify") }
                }
            }
            Secondary("Have an account? Sign in", Modifier.fillMaxWidth()) { go("signin") }
        }
        "signin" -> Page {
            Box(Modifier.align(Alignment.CenterHorizontally)) { Mark3(84) }
            Title("Welcome back")
            Labeled("Email address", email, { email = it.trim() }, type = KeyboardType.Email)
            Labeled("Password", password, { password = it }, password = true, show = show)
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                Secondary(if (show) "Hide password" else "Show password") { show = !show }
                Secondary("Forgot password?") { go("forgot") }
            }
            Group { CheckRow("Remember me", remember_) { remember_ = it } }
            Primary("Sign in", Modifier.fillMaxWidth(), enabled = !task.busy) {
                task.start({
                    try {
                        val reply = Cloud.passwordSignIn(email, password)
                        val session = Cloud.parse(reply)
                        val factor = Cloud.totpFactor(Cloud.user(session.access))
                        Triple(session, factor, false)
                    } catch (e: CloudError) {
                        if (e.message?.contains("not confirmed", true) != true) throw e
                        Cloud.resend(email)
                        Triple(null, null, true)
                    }
                }) { (session, factor, unverified) ->
                    if (unverified) { wait = 30; go("verify") }
                    else if (factor != null) { pending = factor to session!!.access; go("totp") }
                    else finish(session!!)
                }
            }
            Secondary("Continue with Google", Modifier.fillMaxWidth()) {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Cloud.googleUrl)))
            }
            Secondary("New here? Create account", Modifier.fillMaxWidth()) { go("create") }
        }
        "totp" -> Page {
            Title("Two-step verification")
            Muted("Enter the 6-digit code from your authenticator app.")
            CodeBoxes(code) { code = it }
            Primary("Verify", Modifier.fillMaxWidth(), enabled = code.length == 6 && !task.busy) {
                val (factor, token) = pending!!
                task.start({ Cloud.checkCode(factor, code, token) }) { finish(it) }
            }
            Secondary("Back to sign in", Modifier.fillMaxWidth()) { go("signin") }
        }
        "verify" -> Page {
            Title("Check your email")
            Muted("Enter the 6-digit code sent to $email.")
            CodeBoxes(code) { code = it }
            Primary("Verify email", Modifier.fillMaxWidth(), enabled = code.length == 6 && !task.busy) {
                task.start({ Cloud.verifyEmail(email, code) }) { finish(it) }
            }
            Secondary(if (wait > 0) "Resend code in 0:%02d".format(wait) else "Resend code", Modifier.fillMaxWidth()) {
                if (wait == 0) task.start({ Cloud.resend(email) }) { wait = 30; toast(context, "Code sent") }
            }
            Secondary("Change email", Modifier.fillMaxWidth()) { go("create") }
        }
        "forgot" -> Page {
            Title("Forgot password")
            Muted("We will send a reset link to your email.")
            Labeled("Email address", email, { email = it.trim() }, type = KeyboardType.Email)
            Primary("Send reset link", Modifier.fillMaxWidth(), enabled = emailOk() && !task.busy) {
                task.start({ Cloud.recover(email) }) { go("sent") }
            }
            Secondary("Back to sign in", Modifier.fillMaxWidth()) { go("signin") }
        }
        else -> Column(
            Modifier.fillMaxSize().padding(20.dp), Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            Alignment.CenterHorizontally
        ) {
            Mark3(84)
            Text("Reset link sent", fontWeight = FontWeight.Bold)
            Muted("Check your inbox at $email.")
            Primary("Back to sign in", Modifier.fillMaxWidth()) { go("signin") }
            Secondary("Send again", Modifier.fillMaxWidth()) {
                task.start({ Cloud.recover(email) }) { toast(context, "Link sent") }
            }
        }
    }
    if (legal.isNotEmpty()) Legal(legal, if (legal == "Privacy Policy") privacyText else termsText) { legal = "" }
}

/** Shown once after the reset link in the email brings the person back. */
@Composable
fun NewPassword(app: AppState) {
    val context = LocalContext.current
    val task = rememberTask()
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    Page {
        Title("Choose a new password")
        Labeled("New password", password, { password = it }, password = true)
        Labeled("Confirm password", confirm, { confirm = it }, password = true)
        Primary("Save password", Modifier.fillMaxWidth(), enabled = password.length >= 8 && password == confirm && !task.busy) {
            task.start({ Cloud.changePassword(password) }) {
                toast(context, "Password changed")
                app.resetting = false
            }
        }
        Muted("At least 8 characters.")
    }
}

@Composable
fun SetupProfile(app: AppState, profile: JSONObject, done: () -> Unit) {
    val context = LocalContext.current
    val task = rememberTask()
    var photo by remember { mutableStateOf(profile.optString("photo")) }
    var name by remember { mutableStateOf(profile.optString("display_name")) }
    var education by remember { mutableStateOf(profile.optString("education")) }
    var field by remember { mutableStateOf(profile.optString("field")) }
    var goal by remember { mutableStateOf(app.prefs.getInt("goal", 60).toString()) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) runCatching { encodePhoto(context, uri) }.onSuccess { photo = it }
    }
    fun save(values: JSONObject) = task.start({
        Cloud.saveProfile(values.put("setup_done", true))
        cacheProfile(context, Cloud.profile())
    }) { done() }

    Page {
        Title("Set up your profile")
        Muted("Step 1 of 1. You can change this later.")
        if (photo.isNotEmpty()) Box(Modifier.align(Alignment.CenterHorizontally)) { Avatar(name, photo, 80) }
        Secondary("Add profile photo", Modifier.fillMaxWidth()) { picker.launch("image/*") }
        Labeled("Display name", name, { name = it })
        Labeled("Education level", education, { education = it })
        Labeled("Field of study (optional)", field, { field = it })
        Labeled("Daily study goal, minutes", goal, { v -> goal = v.filter { it.isDigit() }.take(3) }, type = KeyboardType.Number)
        Primary("Finish setup", Modifier.fillMaxWidth(), enabled = !task.busy) {
            app.prefs.edit().putInt("goal", goal.toIntOrNull()?.coerceAtLeast(5) ?: 60).apply()
            save(JSONObject().put("display_name", name.trim()).put("education", education.trim()).put("field", field.trim()).put("photo", photo))
        }
        Secondary("Skip for now", Modifier.fillMaxWidth()) { save(JSONObject()) }
    }
}
