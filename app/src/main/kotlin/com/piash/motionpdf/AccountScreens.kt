package com.piash.motionpdf

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant

private fun needsAccount(context: android.content.Context): Boolean {
    if (Cloud.session != null) return false
    toast(context, "This needs an account. The server is not set up in this build")
    return true
}

/** The Profile tab. */
@Composable
fun ProfileScreen(app: AppState) {
    val context = LocalContext.current
    var confirmOut by remember { mutableStateOf(false) }
    val task = rememberTask() // outside the dialog, so closing it does not cancel the sign out
    val profile = remember(app.version) { cachedProfile(context) }
    val name = profile.optString("full_name").ifEmpty { app.prefs.getString("name", "Student name")!! }
    val docs = remember(app.version) { app.db.docs() }
    val marks = remember(app.version) { app.db.marks() }
    val today = app.db.today()
    val progress = if (docs.isEmpty()) 0f else docs.sumOf { it.progress.toDouble() }.toFloat() / docs.size
    fun open(page: String) = app.go(Route.Account(page))
    fun account(page: String) { if (!needsAccount(context)) open(page) }

    Screen("") {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Avatar(name, profile.optString("photo"), 66)
            Column {
                Text(name, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Muted(Cloud.session?.email ?: "Not signed in")
                if (profile.optBoolean("verified")) Text("✓ Verified", color = Success, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
        Secondary("Edit profile", Modifier.fillMaxWidth()) { open("edit") }
        Primary("App settings", Modifier.fillMaxWidth()) { app.go(Route.Settings) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Tile("${docs.size}", "PDFs", Modifier.weight(1f))
            Tile("${app.db.notes().size}", "Notes", Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Tile("${app.db.bookmarks().size}", "Bookmarks", Modifier.weight(1f))
            Tile("${marks.count { it.type == "highlight" }}", "Highlights", Modifier.weight(1f))
        }
        Group {
            ValueRow("Total study time", "${app.db.secondsSince(0) / 3600} h")
            ValueRow("Study streak", "${app.db.streak()} days")
            ValueRow("Reading progress", "${(progress * 100).toInt()}%")
            Bar(progress)
            Spacer(Modifier.height(8.dp))
        }
        Bars((6 downTo 0).map { app.db.minutes(today - it) })

        Section("My account")
        Group {
            NavRow("Edit Profile") { open("edit") }
            NavRow("Personal Information") { open("personal") }
            NavRow("Study Preferences") { open("study") }
        }
        Section("My data")
        Group {
            NavRow("Cloud Sync") { account("sync") }
            NavRow("Backup and Restore") { open("backup") }
            NavRow("Storage Usage") { open("storage") }
            NavRow("Reading Progress") { open("progress") }
        }
        Section("Security and privacy")
        Group {
            NavRow("Change Password") { account("password") }
            NavRow("Change Email") { account("email") }
            NavRow("Manage Devices") { account("devices") }
            NavRow("Privacy Settings") { open("security") }
            NavRow("Data Export") { open("backup") }
        }
        Section("Preferences")
        Group {
            NavRow("Notifications") { open("notifications") }
            NavRow("Appearance") { app.go(Route.Settings) }
            NavRow("Language") { open("language") }
            NavRow("Reading Preferences") { app.go(Route.Settings) }
        }
        Section("Support")
        Group {
            NavRow("Help Center") { open("help") }
            NavRow("Contact Support") { open("help") }
            NavRow("Send Feedback") { open("help") }
            NavRow("Subscription") { open("subscription") }
            ValueRow("About Motion Pdf", "Version ${BuildConfig.VERSION_NAME}")
        }
        if (profile.optBoolean("is_admin")) Secondary("Admin", Modifier.fillMaxWidth()) { app.go(Route.Admin("Overview")) }
        if (Cloud.session != null) DangerButton("Sign out") { confirmOut = true }
        Spacer(Modifier.height(8.dp))
    }
    if (confirmOut) Confirm("Sign out?", "Your PDFs and notes stay on this phone.", "Sign out", { confirmOut = false }) {
        task.start({ signOut(context) }) { app.tab(Route.Home) }
    }
}

@Composable
fun AccountScreen(app: AppState, page: String) {
    when (page) {
        "edit", "personal" -> EditProfile(app, readOnly = page == "personal")
        "study" -> StudyPreferences(app)
        "sync" -> CloudSync(app)
        "backup" -> BackupScreen(app)
        "storage" -> StorageScreen(app)
        "progress" -> ProgressScreen(app)
        "password" -> ChangePassword(app)
        "email" -> ChangeEmail(app)
        "devices" -> Devices(app)
        "security" -> Security(app)
        "notifications" -> Notifications(app)
        "language" -> Language()
        "help" -> Help()
        "subscription" -> Subscription()
        "delete" -> DeleteAccount(app)
    }
}

private val profileFields = listOf(
    "full_name" to "Full name", "display_name" to "Display name", "email" to "Email address", "country" to "Country",
    "education" to "Education level", "institution" to "Institution (optional)", "field" to "Field of study (optional)"
)

@Composable
private fun EditProfile(app: AppState, readOnly: Boolean) {
    val context = LocalContext.current
    val task = rememberTask()
    val profile = remember {
        cachedProfile(context).apply {
            if (!has("full_name")) put("full_name", app.prefs.getString("name", ""))
        }
    }
    val values = remember { mutableStateMapOf<String, String>().apply { profileFields.forEach { put(it.first, profile.optString(it.first)) } } }
    var photo by remember { mutableStateOf(profile.optString("photo")) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) runCatching { encodePhoto(context, uri) }.onSuccess { photo = it }
    }
    Screen(if (readOnly) "Personal information" else "Edit profile") {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Avatar(values["full_name"].orEmpty(), photo, 66)
            if (!readOnly) Secondary("Change photo") { picker.launch("image/*") }
        }
        if (readOnly) Group {
            profileFields.forEach { (key, label) -> ValueRow(label.removeSuffix(" (optional)"), values[key].orEmpty().ifEmpty { "-" }) }
        } else {
            profileFields.forEach { (key, label) ->
                // the sign-in email is changed on its own screen, where it is confirmed
                Labeled(label, values[key].orEmpty(), { values[key] = it }, enabled = key != "email")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Primary("Save changes", enabled = !task.busy) {
                    val body = JSONObject().put("photo", photo)
                    profileFields.filter { it.first != "email" }.forEach { body.put(it.first, values[it.first].orEmpty().trim()) }
                    task.start({
                        if (Cloud.session != null) {
                            Cloud.saveProfile(body)
                            cacheProfile(context, Cloud.profile())
                        } else cacheProfile(context, body)
                    }) {
                        app.changed()
                        app.back()
                        toast(context, "Profile saved")
                    }
                }
                Secondary("Cancel", onClick = app::back)
            }
        }
    }
}

@Composable
private fun StudyPreferences(app: AppState) {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    var goal by remember { mutableStateOf(app.prefs.getInt("goal", 60).toString()) }
    var pomodoro by remember { mutableStateOf(app.prefs.getInt("pomodoro", 25).toString()) }
    var reminders by remember { mutableStateOf(app.prefs.getBoolean("n_study", true)) }
    var revision by remember { mutableStateOf(app.prefs.getBoolean("n_revision", true)) }
    var weekend by remember { mutableStateOf(app.prefs.getBoolean("weekend", false)) }
    Screen("Study preferences") {
        Labeled("Daily goal, minutes", goal, { v -> goal = v.filter { it.isDigit() }.take(3) }, type = KeyboardType.Number)
        Labeled("Pomodoro length, minutes", pomodoro, { v -> pomodoro = v.filter { it.isDigit() }.take(3) }, type = KeyboardType.Number)
        Group {
            CheckRow("Study reminders", reminders) { reminders = it }
            CheckRow("Revision schedule", revision) { revision = it }
            CheckRow("Weekend study", weekend, "Reminders on Friday and Saturday") { weekend = it }
        }
        Primary("Save preferences", Modifier.fillMaxWidth()) {
            app.prefs.edit().putInt("goal", (goal.toIntOrNull() ?: 60).coerceIn(5, 600))
                .putInt("pomodoro", (pomodoro.toIntOrNull() ?: 25).coerceIn(1, 120))
                .putBoolean("n_study", reminders).putBoolean("n_revision", revision).putBoolean("weekend", weekend).apply()
            if ((reminders || revision) && Build.VERSION.SDK_INT >= 33) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            app.changed()
            toast(context, "Preferences saved")
        }
    }
}

@Composable
private fun CloudSync(app: AppState) {
    val context = LocalContext.current
    val task = rememberTask()
    var used by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(app.version) {
        used = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { Cloud.files().values.sum() }.getOrNull() }
    }
    val last = app.prefs.getLong("synced", 0)
    val pending = remember(app.version) { Sync.pending(context, app.db) }
    fun flag(key: String, fallback: Boolean) = app.prefs.getBoolean(key, fallback)
    fun set(key: String, value: Boolean) { app.prefs.edit().putBoolean(key, value).apply(); app.changed() }
    fun sync() = task.start({ Sync.run(context, app.db) }) { app.changed() }
    val version = app.version // redraw after a box changes

    Screen("Cloud sync") {
        key(version) {
            Box8 {
                val (title, color) = when {
                    Sync.step.isNotEmpty() -> "Synchronizing, ${Sync.step}" to MaterialTheme.colorScheme.primary
                    !isOnline(context) -> "Offline, waiting" to MaterialTheme.colorScheme.onSurfaceVariant
                    Sync.error.isNotEmpty() -> "Sync failed" to Danger
                    last == 0L -> "Not synced yet" to MaterialTheme.colorScheme.onSurface
                    else -> "Sync completed" to Success
                }
                Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = color)
                if (Sync.error.isNotEmpty()) Muted(Sync.error)
                if (last > 0) Muted("Last successful sync: ${date(last)}, ${java.text.SimpleDateFormat("h:mm a", java.util.Locale.US).format(last)}")
                Bar((used ?: 0L) / (1024f * 1024 * 1024))
                Muted(if (used == null) "Storage use not available" else "${mb(used!!)} of 1 GB used")
                if (pending > 0) Muted("Pending changes: $pending")
            }
            Primary(if (Sync.error.isNotEmpty()) "Retry" else "Sync now", Modifier.fillMaxWidth(), enabled = !task.busy) { sync() }
            Group { CheckRow("Automatic sync", flag("autoSync", true)) { set("autoSync", it) } }
            Muted("PDF details sync below. PDF files upload only if you turn this on.")
            Group { CheckRow("Upload PDF files", flag("uploadPdfs", false), "Uses cloud storage, up to 50 MB per file") { set("uploadPdfs", it) } }
            Group {
                syncKinds.forEach { (kind, label) -> CheckRow(label, flag("sync_$kind", true)) { set("sync_$kind", it) } }
            }
        }
    }
}

@Composable
private fun BackupScreen(app: AppState) {
    val context = LocalContext.current
    var confirming by remember { mutableStateOf(false) }
    val version = app.version
    val last = remember(version) { app.prefs.getLong("backedUp", 0) }
    val size = remember(version) { app.prefs.getLong("backupSize", 0) }
    val weekly = remember(version) { app.prefs.getBoolean("weekly", false) }
    val task = rememberTask()

    fun note(uri: Uri) {
        app.prefs.edit().putLong("backedUp", System.currentTimeMillis())
            .putLong("backupSize", app.db.docs().sumOf { it.size }).putString("backupUri", uri.toString()).apply()
        app.changed()
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) {
            // keep access to this file so the weekly backup can rewrite it
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            task.start({ backup(context, app.db, uri) }) { note(uri); toast(context, "Backup saved") }
        }
    }
    val load = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) task.start({ restore(context, app.db, uri) }) { app.changed(); toast(context, "Library restored") }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) task.start({
            context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(exportData(context, app.db).toByteArray()) }
        }) { toast(context, "Data exported") }
    }

    Screen("Backup and restore") {
        Group {
            ValueRow("Last backup", if (last == 0L) "Never" else date(last).replaceFirstChar { it.uppercase() })
            ValueRow("Size", if (size == 0L) "-" else mb(size))
            CheckRow("Weekly backup", weekly) {
                if (it && app.prefs.getString("backupUri", null) == null) toast(context, "Back up once first to choose the file")
                else { app.prefs.edit().putBoolean("weekly", it).apply(); app.changed() }
            }
        }
        Primary("Back up now", Modifier.fillMaxWidth(), enabled = !task.busy) { save.launch("motionpdf-backup.zip") }
        Secondary("Restore from backup", Modifier.fillMaxWidth()) { confirming = true }
        Secondary("Export my data", Modifier.fillMaxWidth()) { export.launch("motionpdf-data.json") }
        Muted("Restoring asks you to confirm before replacing local data.")
    }
    if (confirming) Confirm("Replace local data?", "Your current library is replaced by the backup.", "Choose backup", { confirming = false }) {
        load.launch(arrayOf("application/zip"))
    }
}

/** A readable copy of the person's data (not the PDF files). */
private fun exportData(context: android.content.Context, db: Db): String {
    val docs = db.docs().associateBy { it.id }
    fun doc(id: Long) = docs[id]?.name ?: ""
    return JSONObject()
        .put("profile", cachedProfile(context).apply { remove("photo") })
        .put("documents", JSONArray(docs.values.map {
            JSONObject().put("name", it.name).put("pages", it.pages).put("subject", it.subject).put("lastPage", it.lastPage + 1)
        }))
        .put("notes", JSONArray(db.notes().map {
            JSONObject().put("title", it.title).put("body", it.body).put("document", doc(it.doc)).put("page", it.page + 1)
        }))
        .put("highlights", JSONArray(db.marks().filter { it.text.isNotEmpty() || it.comment.isNotEmpty() }.map {
            JSONObject().put("document", doc(it.doc)).put("page", it.page + 1).put("text", it.text).put("comment", it.comment)
        }))
        .put("bookmarks", JSONArray(db.bookmarks().map {
            JSONObject().put("document", doc(it.doc)).put("page", it.page + 1).put("title", it.title).put("note", it.note)
        }))
        .put("flashcards", JSONArray(db.cards().map {
            JSONObject().put("deck", it.deck).put("question", it.front).put("answer", it.back)
        }))
        .put("studySeconds", db.secondsSince(0))
        .toString(2)
}

@Composable
private fun StorageScreen(app: AppState) {
    val context = LocalContext.current
    val docs = remember(app.version) { app.db.docs().sortedByDescending { it.size } }
    val database = context.getDatabasePath(Db.NAME).length()
    Screen("Storage usage") {
        Group {
            ValueRow("PDF files", mb(docs.sumOf { it.size }))
            ValueRow("Notes and study data", mb(database))
            ValueRow("Temporary files", mb(context.cacheDir.walk().filter { it.isFile }.sumOf { it.length() }))
        }
        Secondary("Clear temporary files", Modifier.fillMaxWidth()) {
            context.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
            app.changed()
            toast(context, "Temporary files cleared")
        }
        if (docs.isNotEmpty()) Group { docs.forEach { d -> ValueRow(d.name, mb(d.size)) { app.go(Route.Details(d.id)) } } }
    }
}

@Composable
private fun ProgressScreen(app: AppState) {
    val docs = remember(app.version) { app.db.docs() }
    Screen("Reading progress") {
        if (docs.isEmpty()) Muted("No PDFs yet.")
        docs.forEach { d ->
            BookRow(cover(d.id), d.name, "${(d.progress * 100).toInt()}%, page ${if (d.opened == 0L) 0 else d.lastPage + 1} of ${d.pages}", d.progress) {
                app.go(Route.Reader(d.id))
            }
        }
    }
}

@Composable
private fun ChangePassword(app: AppState) {
    val context = LocalContext.current
    val task = rememberTask()
    val google = Cloud.session?.google == true
    var old by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    Screen("Change password") {
        if (!google) Labeled("Current password", old, { old = it }, password = true)
        Labeled("New password", new, { new = it }, password = true)
        Labeled("Confirm new password", confirm, { confirm = it }, password = true)
        Muted("At least 8 characters.")
        Primary("Change password", Modifier.fillMaxWidth(), enabled = new.length >= 8 && new == confirm && !task.busy) {
            task.start({
                if (!google) Cloud.passwordSignIn(Cloud.session!!.email, old) // proves the current password
                Cloud.changePassword(new)
            }) {
                toast(context, "Password changed")
                app.back()
            }
        }
    }
}

@Composable
private fun ChangeEmail(app: AppState) {
    val context = LocalContext.current
    val task = rememberTask()
    var email by remember { mutableStateOf("") }
    Screen("Change email") {
        Muted("Now: ${Cloud.session?.email}")
        Labeled("New email address", email, { email = it.trim() }, type = KeyboardType.Email)
        Primary("Send confirmation", Modifier.fillMaxWidth(), enabled = email.contains('@') && !task.busy) {
            task.start({ Cloud.changeEmail(email) }) {
                toast(context, "Check your email and open the link to confirm")
                app.back()
            }
        }
    }
}

private fun ago(iso: String): String = runCatching {
    date(java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli())
}.getOrDefault("")

@Composable
private fun Devices(app: AppState) {
    val task = rememberTask()
    var devices by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    fun load() = task.start({ Cloud.devices() }) { devices = it }
    LaunchedEffect(Unit) { load() }
    Screen("Manage devices") {
        if (task.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        devices.sortedBy { it.getString("device_id") != Cloud.deviceId }.forEach { d ->
            val here = d.getString("device_id") == Cloud.deviceId
            Group {
                Row2(d.optString("name"), "${d.optString("kind")}, ${if (here) "active now" else ago(d.optString("last_seen"))}") {
                    if (here) Muted("This device")
                    else Secondary("Sign out") {
                        task.start({ Cloud.setRevoked(d.getString("device_id"), true) }) { devices = devices - d }
                    }
                }
            }
        }
        DangerButton("Sign out from all other devices") {
            task.start({
                Cloud.logout("others")
                devices.filter { it.getString("device_id") != Cloud.deviceId }.forEach { Cloud.setRevoked(it.getString("device_id"), true) }
                Cloud.devices()
            }) { devices = it }
        }
    }
}

@Composable
private fun Security(app: AppState) {
    val context = LocalContext.current
    val task = rememberTask()
    var factor by remember { mutableStateOf<String?>(null) }
    var devices by remember { mutableStateOf<Int?>(null) }
    var setup by remember { mutableStateOf<Triple<String, String, String>?>(null) }
    var turningOff by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    val version = app.version
    LaunchedEffect(Unit) {
        if (Cloud.session != null) task.start({ Cloud.totpFactor(Cloud.user(Cloud.token())) to Cloud.devices().size }) {
            factor = it.first
            devices = it.second
        }
    }
    fun flag(key: String, fallback: Boolean = false) = app.prefs.getBoolean(key, fallback)
    fun set(key: String, value: Boolean) { app.prefs.edit().putBoolean(key, value).apply(); app.changed() }
    fun account(page: String) { if (!needsAccount(context)) app.go(Route.Account(page)) }

    Screen("Security and privacy") {
        Group {
            NavRow("Change password") { account("password") }
            ValueRow("Email verification", if (cachedProfile(context).optBoolean("verified")) "Verified" else "Not verified")
            ValueRow("Two-step verification", if (factor == null) "Off" else "On") {
                if (!needsAccount(context)) {
                    if (factor == null) task.start({ Cloud.startTotp() }) { code = ""; setup = it } else turningOff = true
                }
            }
            ValueRow("Active sessions", devices?.toString() ?: "-") { account("devices") }
            ValueRow("Connected devices", devices?.toString() ?: "-") { account("devices") }
            NavRow("Data export") { app.go(Route.Account("backup")) }
            NavRow("Change email") { account("email") }
        }
        key(version) {
            Group { CheckRow("Login notifications", flag("n_security", true), "Alert me about new sign-ins") { set("n_security", it) } }
            Section("Privacy controls")
            Group {
                CheckRow("Analytics", flag("analytics"), "Anonymous counts of feature use") { set("analytics", it) }
                CheckRow("Diagnostic data", flag("diagnostics"), "Crash reports, optional") { set("diagnostics", it) }
                CheckRow("Recommendations", flag("recommend"), "Suggestions from your reading") { set("recommend", it) }
                CheckRow("AI data", flag("aiData"), "Let AI read pages you ask about") { set("aiData", it) }
            }
        }
        if (Cloud.session != null) DangerButton("Delete account") { app.go(Route.Account("delete")) }
    }
    setup?.let { (id, secret, uri) ->
        AlertDialog(
            onDismissRequest = { setup = null }, title = { Text("Turn on two-step verification") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Add this key to an authenticator app such as Google Authenticator, then type the 6-digit code.")
                    Text(secret, fontWeight = FontWeight.Bold)
                    Secondary("Copy key") {
                        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("key", secret))
                    }
                    Secondary("Open authenticator app") {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri))) }
                            .onFailure { toast(context, "No authenticator app found") }
                    }
                    CodeBoxes(code) { code = it }
                }
            },
            confirmButton = {
                TextButton({
                    task.start({ Cloud.use(Cloud.checkCode(id, code, Cloud.token())) }) {
                        factor = id
                        setup = null
                        toast(context, "Two-step verification is on")
                    }
                }, enabled = code.length == 6) { Text("Turn on") }
            },
            dismissButton = { TextButton({ setup = null }) { Text("Cancel") } }
        )
    }
    if (turningOff) Confirm("Turn off two-step verification?", "Signing in will need only your password.", "Turn off", { turningOff = false }) {
        task.start({ Cloud.removeTotp(factor!!) }) { factor = null }
    }
}

@Composable
private fun Notifications(app: AppState) {
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val version = app.version
    val rows = listOf(
        Triple("n_study", "Study reminders", true), Triple("n_goal", "Reading goals", true),
        Triple("n_revision", "Revision reminders", true), Triple("n_security", "Security alerts", true),
        Triple("n_sync", "Cloud sync updates", false), Triple("n_news", "Product announcements", false)
    )
    Screen("Notifications") {
        key(version) {
            Group {
                rows.forEach { (key, label, fallback) ->
                    CheckRow(label, app.prefs.getBoolean(key, fallback)) {
                        app.prefs.edit().putBoolean(key, it).apply()
                        if (it && Build.VERSION.SDK_INT >= 33) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        app.changed()
                    }
                }
            }
        }
    }
}

@Composable
private fun Language() {
    Screen("Language") {
        Group {
            ValueRow("English", "Selected")
            ValueRow("বাংলা", "Not available yet")
        }
        Muted("Bangla PDFs and notes already work. The app's own menus are in English for now.")
    }
}

private val answers = listOf(
    "How do I add a PDF?" to "Open Library and tap Add PDF.",
    "How do I highlight text?" to "Press and hold a word, drag to the end, then tap Highlight.",
    "Can other apps see my highlights?" to "Use Save PDF with marks in the reader menu.",
    "How do I move to a new phone?" to "Use Cloud Sync, or make a backup and restore it on the new phone.",
    "Why is a scanned page not searchable?" to "Scanned pages are pictures and have no text."
)

@Composable
private fun Help() {
    val context = LocalContext.current
    val task = rememberTask()
    var query by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf("support") }
    var message by remember { mutableStateOf("") }
    var center by remember { mutableStateOf(false) }
    Screen("Help and support") {
        Labeled("Search help", query, { query = it })
        val found = answers.filter { query.isNotBlank() && (it.first + it.second).contains(query, true) }
        if (query.isNotBlank() && found.isEmpty()) Muted("No answer found. Send us a message below.")
        found.forEach { Box8 { Heading(it.first); Text(it.second) } }
        Group {
            NavRow("Help Center") { center = !center }
            NavRow("Contact Support") { kind = "support"; toast(context, "Write your message below") }
            NavRow("Send Feedback") { kind = "feedback"; toast(context, "Write your feedback below") }
            ValueRow("About Motion Pdf", "Version ${BuildConfig.VERSION_NAME}")
        }
        if (center) answers.forEach { Box8 { Heading(it.first); Text(it.second) } }
        Chips(listOf("support", "feedback", "bug", "feature"), kind) { kind = it }
        Labeled("Your message", message, { message = it }, lines = 3)
        Primary("Send message", Modifier.fillMaxWidth(), enabled = message.isNotBlank() && !task.busy) {
            if (!needsAccount(context)) task.start({ Cloud.feedback(kind, message.lineSequence().first(), message) }) {
                message = ""
                toast(context, "Message sent")
            }
        }
    }
}

@Composable
private fun Subscription() {
    val context = LocalContext.current
    val premium = cachedProfile(context).optString("plan") == "premium"
    Screen("Subscription") {
        Box8 {
            Heading(if (premium) "Free" else "Free, current plan")
            Muted("PDF reading, local notes, bookmarks, highlights, basic study statistics")
        }
        Box8 {
            Text(if (premium) "Premium, current plan" else "Premium", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            Text("Price coming soon", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Muted("More cloud storage, advanced analytics, more AI features, advanced backup")
            if (!premium) Primary("Upgrade plan", Modifier.fillMaxWidth()) { toast(context, "Coming soon") }
        }
        Section("Compare")
        Group {
            ValueRow("Cloud storage", "Basic / Expanded")
            ValueRow("Analytics", "Basic / Advanced")
            ValueRow("AI features", "Basic / More")
            ValueRow("Backup", "Basic / Advanced")
        }
        Section("Subscription history")
        Muted("No purchases yet.")
    }
}

@Composable
private fun DeleteAccount(app: AppState) {
    val context = LocalContext.current
    val task = rememberTask()
    val google = Cloud.session?.google == true
    var word by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    Screen("Delete account") {
        Box8 {
            Text("This cannot be undone", color = Danger, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Muted("Your profile, synced notes and backups will be removed.")
        }
        Labeled("Type DELETE to confirm", word, { word = it })
        if (!google) Labeled("Password", password, { password = it }, password = true)
        DangerButton("Delete my account") {
            if (word != "DELETE" || (!google && password.isEmpty())) toast(context, "Type DELETE and your password")
            else task.start({
                if (!google) Cloud.passwordSignIn(Cloud.session!!.email, password)
                Cloud.deleteAccount()
                context.getSharedPreferences("prefs", 0).edit().remove("profile").remove("synced").remove("owner").apply()
            }) {
                toast(context, "Account deleted")
                app.tab(Route.Home)
            }
        }
        Primary("Keep my account", Modifier.fillMaxWidth(), onClick = app::back)
    }
}
