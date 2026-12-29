package com.piash.motionpdf

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** today, yesterday, Tuesday, or 12 Dec. */
fun date(time: Long): String {
    if (time == 0L) return "never"
    val day = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()
    val ago = LocalDate.now().toEpochDay() - day.toEpochDay()
    return when {
        ago == 0L -> "today"
        ago == 1L -> "yesterday"
        ago in 2..6 -> day.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
        else -> DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH).format(day)
    }
}

fun mb(bytes: Long) = if (bytes < 1_000_000) "${bytes / 1000} KB" else "${bytes / 1_000_000} MB"

private fun details(d: Doc) = "${d.pages} pages, ${mb(d.size)}, ${date(maxOf(d.opened, d.added))}"

@Composable
fun HomeScreen(app: AppState) {
    val docs = remember(app.version) { app.db.docs() }
    val goal = app.prefs.getInt("goal", 60)
    val minutes = app.db.minutes(app.db.today())
    val hour = LocalTime.now().hour
    val greeting = if (hour < 12) "Good morning" else if (hour < 17) "Good afternoon" else "Good evening"
    var held by remember { mutableStateOf<Doc?>(null) }
    val listed = docs.filter { onHomeList(app, it) }
    Screen(greeting, actions = {
        Secondary("Search") { app.go(Route.Search()) }
        IconButton({ app.go(Route.Settings) }) { Icon(Icons.sliders, "App settings") }
    }) {
        val last = listed.filter { it.opened > 0 }.maxByOrNull { it.opened }
        if (last != null) {
            Heading("Continue reading")
            Box8 {
                BookRow(
                    cover(last.id), last.name, "Page ${last.lastPage + 1} of ${last.pages}", last.progress,
                    onLongClick = { held = last }
                ) { app.go(Route.Reader(last.id)) }
                Primary("Continue reading", Modifier.fillMaxWidth()) { app.go(Route.Reader(last.id)) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Highlights" to Route.Highlights, "Bookmarks" to Route.Bookmarks, "Flashcards" to Route.Flashcards)
                .forEach { (label, route) -> Secondary(label, Modifier.weight(1f)) { app.go(route) } }
        }
        // a simple suggestion from the person's own reading, only if they ask for it
        val almost = docs.filter { it.id != last?.id && it.progress > 0f && it.progress < 1f }.maxByOrNull { it.progress }
        if (app.prefs.getBoolean("recommend", false) && almost != null) Box8(onClick = { app.go(Route.Reader(almost.id)) }) {
            Muted("Suggested for you")
            Text("Finish ${almost.name}, ${(almost.progress * 100).toInt()}% read")
        }
        Heading("Today")
        Muted("$minutes of $goal minutes, ${app.db.pagesSince(app.db.today())} pages read")
        Bar(minutes.toFloat() / goal)
        if (docs.isEmpty()) Empty("No PDFs yet", "Add your first textbook to start reading.", "Add PDF") { app.tab(Route.Library) }
        else {
            Heading("Recent documents")
            listed.filter { it.id != last?.id }.take(4).forEach { d ->
                BookRow(
                    cover(d.id), d.name, if (d.opened == 0L) "Not opened yet" else "Opened ${date(d.opened)}", d.progress,
                    onLongClick = { held = d }
                ) {
                    app.go(Route.Reader(d.id))
                }
            }
        }
    }
    held?.let { FileMenu(app, it, onHome = true) { held = null } }
}

/** Grey shapes shown while the library loads. */
@Composable
private fun Skeleton() {
    val grey = MaterialTheme.colorScheme.surfaceVariant
    Box(Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(4.dp)).background(grey))
    repeat(6) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(40.dp, 54.dp).clip(RoundedCornerShape(4.dp)).background(grey))
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 8.dp)) {
                Box(Modifier.fillMaxWidth(0.75f).height(12.dp).clip(RoundedCornerShape(4.dp)).background(grey))
                Box(Modifier.fillMaxWidth(0.45f).height(10.dp).clip(RoundedCornerShape(4.dp)).background(grey))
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
    var loaded by remember { mutableStateOf<List<Doc>?>(null) }
    var held by remember { mutableStateOf<Doc?>(null) }
    LaunchedEffect(app.version) { loaded = withContext(Dispatchers.IO) { app.db.docs() } }
    val docs = loaded
    var shown = docs.orEmpty().filter { it.name.contains(query, true) || it.subject.contains(query, true) }
    if (filter == "Favorites") shown = shown.filter { it.favorite }
    shown = when (sort) {
        "Name" -> shown.sortedBy { it.name.lowercase() }
        "Size" -> shown.sortedByDescending { it.size }
        else -> shown
    }

    Screen("Library", scroll = docs?.isEmpty() != true, actions = {
        if (!docs.isNullOrEmpty()) {
            Secondary(if (grid) "List view" else "Grid view") { grid = !grid; app.prefs.edit().putBoolean("grid", grid).apply() }
            Primary("Add PDF") { adding = true }
        }
    }) {
        when {
            docs == null -> Skeleton()
            docs.isEmpty() -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                Empty("No PDFs yet", "Add your first textbook to start reading.", "Add PDF") { adding = true }
            }
            else -> {
                Field(query, "Search your PDFs", { query = it })
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("All", "Favorites").forEach { if (filter == it) Primary(it) { filter = it } else Secondary(it) { filter = it } }
                    Secondary("Folders") { app.go(Route.Folders) }
                    Secondary("Sort: ${sort.lowercase()}") { sorting = true }
                }
                if (grid) shown.chunked(2).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { d ->
                            Column(Modifier.weight(1f).combinedClickable(onClick = { app.go(Route.Details(d.id)) }, onLongClick = { held = d }), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Box(Modifier.fillMaxWidth().aspectRatio(0.75f).clip(RoundedCornerShape(8.dp)).background(cover(d.id)))
                                Text(d.name, maxLines = 2, fontWeight = FontWeight.SemiBold)
                                Bar(d.progress)
                            }
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                } else shown.forEach { d ->
                    BookRow(cover(d.id), d.name, details(d), d.progress, onLongClick = { held = d }) { app.go(Route.Details(d.id)) }
                }
                Muted("Press and hold a file for more options.")
            }
        }
    }
    if (sorting) Choose("Sort by", listOf("Recent", "Name", "Size"), { sorting = false }) {
        sort = it
        app.prefs.edit().putString("sort", it).apply()
    }
    if (adding) ImportSheet(app) { adding = false }
    held?.let { FileMenu(app, it, onHome = false) { held = null } }
}

@Composable
private fun ImportSheet(app: AppState, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var subject by remember { mutableStateOf("") }
    var folder by remember { mutableStateOf("") }
    var picking by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { importPdf(context, app.db, uri, subject, folder) }
                .onSuccess { app.changed() }
                .onFailure { toast(context, "This PDF could not be imported. It may be damaged or password protected") }
            onDismiss()
        }
    }
    ModalBottomSheet(onDismiss) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Import PDF", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Primary("Choose from device", Modifier.fillMaxWidth()) { picker.launch(arrayOf("application/pdf")) }
            // the system file picker lists Drive and other cloud apps
            Secondary("Choose from cloud storage", Modifier.fillMaxWidth()) { picker.launch(arrayOf("application/pdf")) }
            Setting("Subject", subject.ifEmpty { "None" }) { naming = true }
            Setting("Folder", folder.ifEmpty { "None" }) { picking = true }
            Secondary("Cancel", Modifier.fillMaxWidth(), onDismiss)
        }
    }
    if (naming) Ask("Subject", listOf("Subject"), listOf(subject), { naming = false }) { subject = it[0] }
    if (picking) Choose("Folder", listOf("None") + app.db.folders(), { picking = false }) { folder = if (it == "None") "" else it }
}

/** Folders are stored as paths such as "Computing/Programming". */
@Composable
fun FoldersScreen(app: AppState) {
    var current by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf("") }
    var held by remember { mutableStateOf<Doc?>(null) }
    val docs = remember(app.version) { app.db.docs() }
    val folders = remember(app.version) { app.db.folders() }
    fun up() { current = current.substringBeforeLast('/', "") }
    BackHandler(current.isNotEmpty()) { up() }

    Screen("Folders", onBack = { if (current.isEmpty()) app.back() else up() }) {
        Muted(("Library/$current").trimEnd('/').replace("/", " / "))
        Primary("New folder", Modifier.fillMaxWidth()) { creating = true }
        val children = folders.filter { it.substringBeforeLast('/', "") == current }
        if (children.isNotEmpty()) Box8 {
            children.forEach { f ->
                val count = docs.count { it.folder == f || it.folder.startsWith("$f/") }
                Column(Modifier.fillMaxWidth().combinedClickable(onClick = { current = f }, onLongClick = { removing = f })) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
                        Text(f.substringAfterLast('/'), Modifier.weight(1f))
                        Muted("$count files")
                    }
                    HorizontalDivider()
                }
            }
        }
        val inside = docs.filter { it.folder == current && current.isNotEmpty() }
        if (current.isNotEmpty()) {
            Heading("Files here")
            if (inside.isEmpty()) Muted("No files. Use Move on a document to put it here.")
            inside.forEach { d ->
                BookRow(cover(d.id), d.name, "${d.pages} pages, ${mb(d.size)}", d.progress, onLongClick = { held = d }) {
                    app.go(Route.Details(d.id))
                }
            }
        } else if (children.isEmpty()) Muted("No folders yet.")
    }
    held?.let { FileMenu(app, it, onHome = false) { held = null } }
    if (creating) Ask("New folder", listOf("Name"), onDismiss = { creating = false }) {
        val name = it[0].replace("/", " ").trim()
        if (name.isNotEmpty()) { app.db.addFolder(if (current.isEmpty()) name else "$current/$name"); app.changed() }
    }
    if (removing.isNotEmpty()) Confirm(
        "Delete folder?", "The folders inside it go too. Your PDFs stay in the library.", "Delete", { removing = "" }
    ) {
        val path = removing
        docs.filter { it.folder == path || it.folder.startsWith("$path/") }.forEach { app.db.update("docs", it.id, "folder" to "") }
        folders.filter { it == path || it.startsWith("$path/") }.forEach {
            app.db.writableDatabase.execSQL("DELETE FROM folders WHERE name=?", arrayOf(it))
        }
        app.changed()
    }
}

@Composable
fun DetailsScreen(app: AppState, id: Long) {
    val context = LocalContext.current
    val d = remember(app.version) { app.db.doc(id) } ?: return
    var moving by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val export = rememberExport(app, d)
    Screen("Document details", onBack = app::back) {
        Box(Modifier.align(Alignment.CenterHorizontally).size(140.dp, 186.dp).clip(RoundedCornerShape(4.dp)).background(cover(d.id)))
        Text(d.name, Modifier.align(Alignment.CenterHorizontally).clickable { editing = true }, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Box8 {
            Setting("Pages", "${d.pages}")
            Setting("File size", mb(d.size))
            Setting("Subject", d.subject.ifEmpty { "None" }) { editing = true }
            Setting("Last opened", date(d.opened).replaceFirstChar { it.uppercase() })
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
        Primary("Document tools", Modifier.fillMaxWidth()) { app.go(Route.Tools(d.id)) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Secondary("Edit pages", Modifier.weight(1f)) { app.go(Route.Pages(d.id)) }
            Secondary("Save with marks", Modifier.weight(1f)) { export() }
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
        app.tab(Route.Library)
        app.changed()
    }
}
