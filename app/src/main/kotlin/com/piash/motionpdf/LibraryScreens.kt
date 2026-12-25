package com.piash.motionpdf

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.LocalTime

fun date(time: Long): String = if (time == 0L) "Never" else
    DateTimeFormatter.ofPattern("d MMM").format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()))

fun mb(bytes: Long) = if (bytes < 1_000_000) "${bytes / 1000} KB" else "${bytes / 1_000_000} MB"

private fun details(d: Doc) = "${d.pages} pages, ${mb(d.size)}, ${date(maxOf(d.opened, d.added))}"

@Composable
fun HomeScreen(app: AppState) {
    val docs = remember(app.version) { app.db.docs() }
    val goal = app.prefs.getInt("goal", 60)
    val minutes = app.db.minutes(app.db.today())
    val hour = LocalTime.now().hour
    val greeting = if (hour < 12) "Good morning" else if (hour < 17) "Good afternoon" else "Good evening"
    Screen(greeting, actions = { Secondary("Search") { app.go(Route.Search()) } }) {
        val last = docs.filter { it.opened > 0 }.maxByOrNull { it.opened }
        if (last != null) {
            Heading("Continue reading")
            Box8 {
                BookRow(cover(last.id), last.name, "Page ${last.lastPage + 1} of ${last.pages}", last.progress) { app.go(Route.Reader(last.id)) }
                Primary("Continue reading", Modifier.fillMaxWidth()) { app.go(Route.Reader(last.id)) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Secondary("Highlights", Modifier.weight(1f)) { app.go(Route.Highlights) }
            Secondary("Bookmarks", Modifier.weight(1f)) { app.go(Route.Bookmarks) }
        }
        Secondary("Flashcards", Modifier.fillMaxWidth()) { app.go(Route.Flashcards) }
        Heading("Today")
        Muted("$minutes of $goal minutes, ${app.db.pagesSince(app.db.today())} pages read")
        Bar(minutes.toFloat() / goal)
        if (docs.isEmpty()) Empty("No PDFs yet", "Add your first textbook to start reading.", "Add PDF") { app.tab(Route.Library) }
        else {
            Heading("Recent documents")
            docs.take(4).forEach { d ->
                BookRow(cover(d.id), d.name, if (d.opened == 0L) "Not opened yet" else "Opened ${date(d.opened)}", d.progress) {
                    app.go(Route.Reader(d.id))
                }
            }
        }
    }
}

@Composable
fun LibraryScreen(app: AppState) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("All") }
    var sort by remember { mutableStateOf(app.prefs.getString("sort", "Recent")!!) }
    var grid by remember { mutableStateOf(app.prefs.getBoolean("grid", false)) }
    var adding by remember { mutableStateOf(false) }
    var sorting by remember { mutableStateOf(false) }
    val docs = remember(app.version) { app.db.docs() }
    var shown = docs.filter { it.name.contains(query, true) || it.subject.contains(query, true) }
    if (filter == "Favorites") shown = shown.filter { it.favorite }
    shown = when (sort) {
        "Name" -> shown.sortedBy { it.name.lowercase() }
        "Size" -> shown.sortedByDescending { it.size }
        else -> shown
    }

    Screen("Library", actions = {
        Secondary(if (grid) "List" else "Grid") { grid = !grid; app.prefs.edit().putBoolean("grid", grid).apply() }
        Primary("Add PDF") { adding = true }
    }) {
        if (docs.isEmpty()) {
            Empty("No PDFs yet", "Add your first textbook to start reading.", "Add PDF") { adding = true }
            return@Screen
        }
        Field(query, "Search your PDFs", { query = it })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("All", "Favorites").forEach { if (filter == it) Primary(it) { filter = it } else Secondary(it) { filter = it } }
            Secondary("Folders") { app.go(Route.Folders) }
            Secondary("Sort: ${sort.lowercase()}") { sorting = true }
        }
        if (grid) shown.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { d ->
                    Column(Modifier.weight(1f).clickable { app.go(Route.Details(d.id)) }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.fillMaxWidth().aspectRatio(0.75f).clip(RoundedCornerShape(8.dp)).background(cover(d.id)))
                        Text(d.name, maxLines = 2, fontWeight = FontWeight.SemiBold)
                        Bar(d.progress)
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        } else shown.forEach { d -> BookRow(cover(d.id), d.name, details(d), d.progress) { app.go(Route.Details(d.id)) } }
    }
    if (sorting) Choose("Sort by", listOf("Recent", "Name", "Size"), { sorting = false }) {
        sort = it
        app.prefs.edit().putString("sort", it).apply()
    }
    if (adding) ImportSheet(app) { adding = false }
}

@Composable
private fun ImportSheet(app: AppState, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var subject by remember { mutableStateOf("") }
    var folder by remember { mutableStateOf("") }
    var picking by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { importPdf(context, app.db, uri, subject.trim(), folder) }
                .onSuccess { app.changed() }
                .onFailure { toast(context, "This PDF could not be imported. It may be damaged or password protected") }
            onDismiss()
        }
    }
    ModalBottomSheet(onDismiss) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Import PDF", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Field(subject, "Subject (optional)", { subject = it })
            Setting("Folder", folder.ifEmpty { "None" }) { picking = true }
            Primary("Choose from device or cloud", Modifier.fillMaxWidth()) { picker.launch(arrayOf("application/pdf")) }
            Secondary("Cancel", Modifier.fillMaxWidth(), onDismiss)
        }
    }
    if (picking) Choose("Folder", listOf("None") + app.db.folders(), { picking = false }) { folder = if (it == "None") "" else it }
}

@Composable
fun FoldersScreen(app: AppState) {
    var current by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    val docs = remember(app.version) { app.db.docs() }
    val folders = remember(app.version) { app.db.folders() }
    Screen("Folders", onBack = { if (current.isEmpty()) app.back() else current = "" }) {
        if (current.isEmpty()) {
            Primary("New folder", Modifier.fillMaxWidth()) { creating = true }
            if (folders.isEmpty()) Muted("No folders yet. Create one, then use Move on a document.")
            folders.forEach { f -> Setting(f, "${docs.count { it.folder == f }} files") { current = f } }
        } else {
            Muted("Library / $current")
            val inside = docs.filter { it.folder == current }
            if (inside.isEmpty()) Muted("This folder is empty.")
            inside.forEach { d -> BookRow(cover(d.id), d.name, details(d), d.progress) { app.go(Route.Details(d.id)) } }
        }
    }
    if (creating) Ask("New folder", listOf("Name"), onDismiss = { creating = false }) {
        if (it[0].isNotEmpty()) { app.db.addFolder(it[0]); app.changed() }
    }
}

@Composable
fun DetailsScreen(app: AppState, id: Long) {
    val context = LocalContext.current
    val d = remember(app.version) { app.db.doc(id) } ?: return
    var moving by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    Screen("Document details", onBack = app::back) {
        Box(Modifier.align(Alignment.CenterHorizontally).size(120.dp, 160.dp).clip(RoundedCornerShape(8.dp)).background(cover(d.id)))
        Text(d.name, Modifier.align(Alignment.CenterHorizontally), fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Box8 {
            Setting("Pages", "${d.pages}")
            Setting("File size", mb(d.size))
            Setting("Subject", d.subject.ifEmpty { "None" }) { editing = true }
            Setting("Folder", d.folder.ifEmpty { "None" }) { moving = true }
            Setting("Last opened", date(d.opened))
            Setting("Highlights", "${app.db.marks(d.id).count { it.type == "highlight" }}")
        }
        Primary("Continue reading", Modifier.fillMaxWidth()) { app.go(Route.Reader(d.id)) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Secondary(if (d.favorite) "Unfavorite" else "Favorite", Modifier.weight(1f)) {
                app.db.update("docs", d.id, "favorite" to !d.favorite); app.changed()
            }
            Secondary("Move", Modifier.weight(1f)) { moving = true }
            Secondary("Delete", Modifier.weight(1f)) { deleting = true }
        }
    }
    if (editing) Ask("Edit document", listOf("Name", "Subject"), listOf(d.name, d.subject), { editing = false }) {
        app.db.update("docs", d.id, "name" to it[0].ifEmpty { d.name }, "subject" to it[1]); app.changed()
    }
    if (moving) Choose("Move to", listOf("None") + app.db.folders(), { moving = false }) {
        app.db.update("docs", d.id, "folder" to if (it == "None") "" else it); app.changed()
    }
    if (deleting) Confirm("Delete this PDF?", "Its highlights and bookmarks are removed too. Your original file stays.", "Delete", { deleting = false }) {
        File(pdfDir(context), d.file).delete()
        app.db.deleteDoc(d.id)
        app.back()
        app.changed()
    }
}
