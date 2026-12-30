package com.piash.motionpdf

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(app: AppState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var choosing by remember { mutableStateOf("") }
    var privacy by remember { mutableStateOf(false) }
    var backupMenu by remember { mutableStateOf(false) }
    var ai by remember { mutableStateOf(false) }
    val version = app.version // reload values after a change
    val goal = remember(version) { app.prefs.getInt("goal", 60) }
    val notifications = remember(version) { app.prefs.getBoolean("notifications", true) }
    val continuous = remember(version) { app.prefs.getBoolean("continuous", true) }
    val color = remember(version) { app.prefs.getInt("color", highlightColors[0]) }
    val colorNames = listOf("Yellow", "Green", "Blue", "Pink", "Orange")
    val storage = remember(version) { pdfDir(context).listFiles()?.sumOf { it.length() } ?: 0L }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) runCatching { backup(context, app.db, uri) }
            .onSuccess {
                app.prefs.edit().putLong("backedUp", System.currentTimeMillis()).apply()
                app.changed()
                toast(context, "Backup saved")
            }
            .onFailure { toast(context, "Backup failed") }
    }
    val load = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runCatching { restore(context, app.db, uri) }
            .onSuccess { app.changed(); toast(context, "Library restored") }
            .onFailure { toast(context, "Restore failed: ${it.message}") }
    }

    val tab = app.stack.getOrNull(app.stack.size - 1) == Route.Settings && app.stack.size <= 2
    Screen("Settings", onBack = if (tab) null else app::back) {
        val night = remember(version) { app.prefs.getString("tint", "White") == "Night" }
        val toPhone = remember(version) { app.prefs.getBoolean("toPhone", false) }
        val cache = remember(version) { context.cacheDir.walkBottomUp().filter { it.isFile }.sumOf { it.length() } }
        Panel {
            Setting("Theme", app.theme) { choosing = "theme" }
            Setting("Language", "English / বাংলা  ·  ${if (Lang.bangla) "বাংলা" else "English"}") {
                Lang.bangla = !Lang.bangla
                app.prefs.edit().putBoolean("bangla", Lang.bangla).apply()
            }
            Setting("Default view", if (continuous) "Continuous" else "Single page") {
                app.prefs.edit().putBoolean("continuous", !continuous).apply(); app.changed()
            }
            Setting("Night reading", if (night) "On" else "Off") {
                app.prefs.edit().putString("tint", if (night) "White" else "Night").apply(); app.changed()
            }
            Setting("Converted files go to", if (toPhone) "Phone" else "Files in this app") {
                app.prefs.edit().putBoolean("toPhone", !toPhone).apply(); app.changed()
            }
            Setting("Autosave", "Always on") { toast(context, "Highlights, notes and edits are saved as you make them") }
            Setting("Cache", "Clear  ·  ${size(cache)}") {
                app.forgetHistories() // undo copies live in the cache
                context.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
                app.changed()
                toast(context, "Cache cleared")
            }
            Setting("About MOTION PDF", BuildConfig.VERSION_NAME) { privacy = true }
        }
        Heading("Study and more")
        Panel {
            Setting("Account") { app.go(Route.Profile) }
            Setting("Notes") { app.go(Route.Notes) }
            Setting("Study") { app.go(Route.Study) }
            Setting("Flashcards") { app.go(Route.Flashcards) }
            Setting("Bookmarks") { app.go(Route.Bookmarks) }
            Setting("Highlights") { app.go(Route.Highlights) }
        }
        Heading("Reading")
        Panel {
            Setting("Font", app.font) { choosing = "font" }
            Setting("Highlight colour", colorNames.getOrElse(highlightColors.indexOf(color)) { "Yellow" }) { choosing = "color" }
            Setting("Daily goal", "$goal minutes") { choosing = "goal" }
            Setting("Notifications", if (notifications) "On" else "Off") {
                app.prefs.edit().putBoolean("notifications", !notifications).apply(); app.changed()
                if (!notifications && Build.VERSION.SDK_INT >= 33) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        Heading("Data")
        Panel {
            Setting("Storage used", mb(storage))
            val backedUp = remember(version) { app.prefs.getLong("backedUp", 0) }
            Setting("Backup and restore", if (backedUp == 0L) "Not set up" else "Saved ${date(backedUp)}") { backupMenu = true }
            val confirm = remember(version) { app.prefs.getBoolean("aiConfirm", true) }
            Setting("AI settings", if (confirm) "Ask before sending" else "Send directly") { ai = true }
            Setting("Privacy", "") { privacy = true }
            Setting("Check for updates", "") { scope.launch { Updater.check(context, manual = true) } }
        }
        Spacer(Modifier.height(8.dp))
    }
    if (choosing == "theme") Choose("Theme", listOf("Light", "Dark", "System"), { choosing = "" }) {
        app.theme = it
        app.prefs.edit().putString("theme", it).apply()
    }
    if (choosing == "goal") Choose("Daily goal (minutes)", listOf("15", "30", "45", "60", "90", "120"), { choosing = "" }) {
        app.prefs.edit().putInt("goal", it.toInt()).apply(); app.changed()
    }
    if (choosing == "font") Choose("App font", listOf("Inter", "System"), { choosing = "" }) {
        app.font = it
        app.prefs.edit().putString("font", it).apply()
    }
    if (ai) AiSettings(app) { ai = false }
    if (choosing == "color") Choose("Highlight colour", colorNames, { choosing = "" }) {
        app.prefs.edit().putInt("color", highlightColors[colorNames.indexOf(it)]).apply(); app.changed()
    }
    if (backupMenu) Choose("Backup and restore", listOf("Save a backup", "Restore (replaces current library)"), { backupMenu = false }) {
        if (it.startsWith("Save")) save.launch("motionpdf-backup.zip") else load.launch(arrayOf("application/zip"))
    }
    if (privacy) AlertDialog(
        onDismissRequest = { privacy = false }, title = { Text("Privacy") },
        text = { Text("Your files, notes and study data stay on this phone unless you sign in and turn on cloud sync. The app also uses the internet to check GitHub for updates, to download an OCR language file, to run Google's document scanner component, and to send text to Anthropic when you use the study assistant.") },
        confirmButton = { TextButton({ privacy = false }) { Text("Close") } }
    )
}
