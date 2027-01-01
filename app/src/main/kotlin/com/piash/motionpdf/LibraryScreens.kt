package com.piash.motionpdf

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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

private fun recent(d: Doc) = maxOf(d.opened, d.added)

/** On a tablet a tap shows the file beside the list; on a phone it opens it. */
fun openDoc(app: AppState, d: Doc) {
    if (app.wide) app.selected = d.id else app.go(Route.Reader(d.id))
}

@Composable
fun DocRow(app: AppState, d: Doc, onMenu: (() -> Unit)? = null, picked: Boolean? = null, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .combinedClickable(onClick = { if (onClick != null) onClick() else openDoc(app, d) }, onLongClick = onMenu)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (picked != null) Checkbox(picked, { onClick?.invoke() })
        FileIcon(d.kind)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(d.fileName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Muted("${day(recent(d))}  ·  ${size(d.size)}")
        }
        if (onMenu != null && picked == null) IconButton(onMenu) { Icon(Icons.more, t("More")) }
    }
}

@Composable
private fun DocList(app: AppState, docs: List<Doc>, empty: String, onMenu: (Doc) -> Unit) {
    Panel {
        if (docs.isEmpty()) Text(t(empty), Modifier.padding(vertical = 18.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        docs.forEachIndexed { i, d ->
            if (i > 0) HorizontalDivider()
            DocRow(app, d, { onMenu(d) })
        }
    }
}

/** The file picker used by every "add" button. */
@Composable
fun rememberImport(app: AppState, folder: String = "", open: Boolean = false, types: Array<String> = openable): () -> Unit {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) app.activity.lifecycleScope.launch {
            withContext(Dispatchers.IO) { runCatching { importFile(context, app.db, uri, "", folder) } }
                .onSuccess {
                    app.changed()
                    if (open) app.go(Route.Reader(it)) else toast(context, "File added")
                }
                .onFailure { toast(context, "That file could not be added. It may be damaged or password protected") }
        }
    }
    return { picker.launch(types) }
}

private val documentKinds = listOf(Kind.Pdf, Kind.Word, Kind.Excel, Kind.Ppt)

private fun typesOf(kind: Kind) = when (kind) {
    Kind.Word -> arrayOf(mimeOf("docx"))
    Kind.Excel -> arrayOf(mimeOf("xlsx"))
    Kind.Ppt -> arrayOf(mimeOf("pptx"))
    Kind.Pdf -> arrayOf("application/pdf")
    else -> openable
}

@Composable
private fun PickDoc(app: AppState, title: String, onDismiss: () -> Unit, kind: Kind = Kind.Pdf, onPick: (Doc) -> Unit) {
    val docs = remember { app.db.docs().filter { it.kind == kind } }
    val add = rememberImport(app, types = typesOf(kind))
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(t(title)) }, confirmButton = { TextButton({ onDismiss(); add() }) { Text(t("Add file")) } },
        dismissButton = { TextButton(onDismiss) { Text(t("Cancel")) } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (docs.isEmpty()) Text(t("Add a file of this type first."))
                docs.forEach { d -> DocRow(app, d) { onDismiss(); onPick(d) } }
            }
        }
    )
}

@Composable
private fun TypeTile(kind: Kind, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Surface(
        modifier.clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick), shape = RoundedCornerShape(16.dp),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface
    ) {
        Column(Modifier.padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            FileIcon(kind, 30.dp)
            Spacer(Modifier.height(6.dp))
            Text(t(kind.label), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

@Composable
private fun Action(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    Surface(
        modifier.clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick), shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(Modifier.padding(vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(6.dp))
            Text(t(label), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, maxLines = 2)
        }
    }
}

/** The plus button: bring in a file, or start a new Word document. */
@Composable
fun AddButton(app: AppState, add: () -> Unit) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf<Kind?>(null) }
    val addFolder = rememberFolderImport(app)
    Box {
        RoundButton(Icons.plus, "Add file") { open = true }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text(t("Add file")) }, { open = false; add() })
            DropdownMenuItem({ Text(t("Add folder")) }, { open = false; addFolder() })
            documentKinds.forEach { k -> DropdownMenuItem({ Text(t(newLabel(k))) }, { open = false; naming = k }) }
        }
    }
    naming?.let { NewFile(app, it) { naming = null } }
}

@Composable
fun HomeScreen(app: AppState) {
    val docs = remember(app.version) { app.db.docs() }
    var filter by remember { mutableStateOf(Kind.All) }
    var held by remember { mutableStateOf<Doc?>(null) }
    var picking by remember { mutableStateOf("") }
    val add = rememberImport(app)
    val open = rememberImport(app, open = true)
    var creating by remember { mutableStateOf<Kind?>(null) }
    val openTyped = rememberImport(app, open = true, types = typesOf(filter))
    val hour = LocalTime.now().hour
    val greeting = if (hour < 12) "Good morning" else if (hour < 17) "Good afternoon" else "Good evening"
    val saved = app.prefs.getString("name", "").orEmpty()
    val name = if (saved.isBlank() || saved == "Student name") t("Reader") else saved.substringBefore(' ')
    val dark = MaterialTheme.colorScheme.background.red < 0.5f
    val shown = docs.filter { onHomeList(app, it) && (filter == Kind.All || it.kind == filter) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp), Arrangement.spacedBy(14.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(t(greeting), fontSize = 16.sp)
                Text(name, fontSize = 28.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            AddButton(app, add)
            Spacer(Modifier.width(8.dp))
            RoundButton(Icons.sun, "Theme") {
                val next = if (dark) "Light" else "Dark"
                app.theme = next
                app.prefs.edit().putString("theme", next).apply()
            }
        }
        Surface(Modifier.fillMaxWidth().clip(CircleShape).clickable { app.go(Route.Find) }, shape = CircleShape, color = MaterialTheme.colorScheme.surface) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.search, null)
                Spacer(Modifier.width(10.dp))
                Muted(t("Search your documents..."))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(Kind.All, Kind.Pdf, Kind.Word, Kind.Excel, Kind.Ppt).forEach { k ->
                TypeTile(k, filter == k, Modifier.weight(1f)) { filter = k }
            }
        }
        Surface(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).clickable { app.go(Route.Recent()) }, shape = RoundedCornerShape(22.dp), color = brand()) {
            Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(t("Recently Added"), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(t("View your latest files in one place"), color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp)
                }
                Icon(Icons.next, null, tint = Color.White)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Heading("All Documents") }
            TextButton({ app.tab(Route.Library) }) { Text(t("See all")) }
        }
        if (filter != Kind.All) Primary(newLabel(filter), Modifier.fillMaxWidth()) { creating = filter }
        if (docs.isEmpty()) Panel {
            Empty("No documents yet", "Add a PDF, Word, Excel, PowerPoint or picture file.", "Add file", add)
        } else DocList(app, shown.take(6), "Nothing of this type yet") { held = it }

        Heading("Quick actions")
        if (filter == Kind.Word || filter == Kind.Excel || filter == Kind.Ppt) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Action(Icons.file, "Open", Modifier.weight(1f), openTyped)
            Action(Icons.edit, "Edit", Modifier.weight(1f)) { picking = "type" }
            Action(Icons.rotate, "To PDF", Modifier.weight(1f)) { picking = "convert" }
        } else {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Action(Icons.file, "Open PDF", Modifier.weight(1f), if (filter == Kind.Pdf) openTyped else open)
            Action(Icons.edit, "Edit PDF", Modifier.weight(1f)) { picking = "edit" }
            Action(Icons.scan, "Scan", Modifier.weight(1f)) { app.go(Route.Scan) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Action(Icons.rotate, "Convert", Modifier.weight(1f)) { app.go(Route.Convert()) }
            Action(Icons.pages, "Merge", Modifier.weight(1f)) { app.go(Route.Merge) }
            Action(Icons.scroll, "Compress", Modifier.weight(1f)) { picking = "compress" }
        }
        }
        Heading("Categories")
        Panel {
            listOf(Kind.Pdf to "PDF files", Kind.Word to "Word documents", Kind.Excel to "Excel files", Kind.Ppt to "PowerPoint", Kind.Image to "Images")
                .forEach { (kind, label) ->
                    Setting(label, "${docs.count { it.kind == kind }}") { app.go(Route.Recent(kind.name)) }
                }
            Setting("Recently edited", "${docs.count { it.opened > 0 }}") { app.go(Route.Recent("Edited")) }
            Setting("Favorites", "${docs.count { it.favorite }}") { app.tab(Route.Favorites) }
        }
        Heading("Storage")
        Panel {
            Setting("Documents", "${docs.size}  ·  ${size(docs.sumOf { it.size })}") { app.tab(Route.Library) }
            Setting("Recent activity", date(docs.maxOfOrNull { recent(it) } ?: 0L).replaceFirstChar { it.uppercase() }) { app.go(Route.Recent()) }
        }
        Spacer(Modifier.height(8.dp))
    }
    held?.let { FileMenu(app, it, onHome = true) { held = null } }
    creating?.let { NewFile(app, it) { creating = null } }
    if (picking.isNotEmpty()) {
        val what = picking
        val kind = if (what == "edit" || what == "compress") Kind.Pdf else filter
        PickDoc(app, if (kind == Kind.Pdf) "Choose a PDF" else "Choose a file", { picking = "" }, kind) {
            app.go(
                when {
                    what == "edit" -> Route.Reader(it.id)
                    what == "compress" -> Route.Tools(it.id)
                    what == "convert" -> Route.Convert(kind.name, it.id)
                    kind == Kind.Word -> Route.WordEdit(it.id)
                    kind == Kind.Excel -> Route.SheetEdit(it.id)
                    else -> Route.SlidesEdit(it.id)
                }
            )
        }
    }
}

/** The Files tab: folders, sorting, grid view and selecting several files. */
@Composable
fun LibraryScreen(app: AppState) {
    val context = LocalContext.current
    var current by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(app.prefs.getString("sort", "Date")!!) }
    var grid by remember { mutableStateOf(app.prefs.getBoolean("grid", false)) }
    var selecting by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf(setOf<Long>()) }
    var creating by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var folderHeld by remember { mutableStateOf("") }
    var renamingFolder by remember { mutableStateOf("") }
    var removing by remember { mutableStateOf("") }
    var held by remember { mutableStateOf<Doc?>(null) }
    var menu by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf<Kind?>(null) }
    var busy by remember { mutableStateOf(false) }
    val docs = remember(app.version) { app.db.docs() }
    val folders = remember(app.version) { app.db.folders() }
    val add = rememberImport(app, current)
    val addFolder = rememberFolderImport(app, current)
    fun up() { current = current.substringBeforeLast('/', "") }
    BackHandler(current.isNotEmpty() || selecting) {
        if (selecting) { selecting = false; picked = emptySet() } else up()
    }
    var shown = if (current.isEmpty()) docs else docs.filter { it.folder == current }
    shown = when (sort) {
        "Name" -> shown.sortedBy { it.name.lowercase() }
        "Type" -> shown.sortedBy { it.extension }
        "Size" -> shown.sortedByDescending { it.size }
        else -> shown.sortedByDescending { it.added }
    }
    val chosen = docs.filter { it.id in picked }
    fun done() { selecting = false; picked = emptySet() }

    Screen(
        if (current.isEmpty()) "Files" else current.substringAfterLast('/'),
        onBack = if (current.isEmpty()) null else ::up,
        actions = {
            Box {
                RoundButton(Icons.more, "More") { menu = true }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text(t("Add file")) }, { menu = false; add() })
                    DropdownMenuItem({ Text(t("Add folder")) }, { menu = false; addFolder() })
                    DropdownMenuItem({ Text(t("Sync folders now")) }, { menu = false; app.activity.lifecycleScope.launch { syncFolders(app, say = true) } })
                    documentKinds.forEach { k -> DropdownMenuItem({ Text(t(newLabel(k))) }, { menu = false; naming = k }) }
                    DropdownMenuItem({ Text(t("Recent")) }, { menu = false; app.go(Route.Recent()) })
                    DropdownMenuItem({ Text(t("Search")) }, { menu = false; app.go(Route.Find) })
                }
            }
        }
    ) {
        naming?.let { NewFile(app, it) { naming = null } }
        if (current.isEmpty() && !selecting) Primary("Phone storage (file manager)", Modifier.fillMaxWidth()) { app.go(Route.Storage) }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Name", "Date", "Type", "Size").forEach {
                val choose = { sort = it; app.prefs.edit().putString("sort", it).apply() }
                if (sort == it) Primary(it, onClick = choose) else Secondary(it, onClick = choose)
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Secondary("New folder") { creating = true }
            Secondary("Add folder", onClick = addFolder)
            Secondary(if (grid) "List view" else "Grid view") { grid = !grid; app.prefs.edit().putBoolean("grid", grid).apply() }
            Secondary(if (selecting) "Cancel" else "Select") { if (selecting) done() else selecting = true }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (selecting) Panel {
            Text("${picked.size} ${t("selected")}", Modifier.padding(vertical = 8.dp), fontWeight = FontWeight.Bold)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton({ picked = if (picked.size == shown.size) emptySet() else shown.map { it.id }.toSet() }) { Text(t("All")) }
                TextButton({ shareDocs(app, context, chosen) }, enabled = chosen.isNotEmpty()) { Text(t("Share")) }
                TextButton({ moving = true }, enabled = chosen.isNotEmpty()) { Text(t("Move")) }
                TextButton({ deleting = true }, enabled = chosen.isNotEmpty()) { Text(t("Delete")) }
                TextButton({
                    busy = true
                    app.activity.lifecycleScope.launch {
                        withContext(Dispatchers.IO) { runCatching { mergeDocs(context, app, chosen) } }
                            .onSuccess { toast(context, "Merged into $it"); app.changed(); done() }
                            .onFailure { toast(context, "Could not merge: ${it.message}") }
                        busy = false
                    }
                }, enabled = chosen.size > 1 && chosen.all { it.kind == Kind.Pdf } && !busy) { Text(t("Merge")) }
            }
        }
        val favorite = app.prefs.getStringSet("favFolders", emptySet()).orEmpty()
        val children = folders.filter { it.substringBeforeLast('/', "") == current }
        if (children.isNotEmpty()) Panel {
            children.forEach { f ->
                val count = docs.count { it.folder == f || it.folder.startsWith("$f/") }
                Row(
                    Modifier.fillMaxWidth().combinedClickable(onClick = { current = f }, onLongClick = { folderHeld = f }).padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.folder, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(14.dp))
                    Text(f.substringAfterLast('/'), Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                    if (f in favorite) Icon(Icons.star, null, Modifier.padding(end = 8.dp))
                    Muted("$count ${t("files")}")
                }
            }
        }
        when {
            shown.isEmpty() -> Panel { Empty("No files here", "Add a file, or use Move on a file to put it here.", "Add file", add) }
            grid -> shown.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { d ->
                        val on = d.id in picked
                        Surface(
                            Modifier.weight(1f).combinedClickable(
                                onClick = { if (selecting) picked = if (on) picked - d.id else picked + d.id else openDoc(app, d) },
                                onLongClick = { held = d }
                            ),
                            shape = RoundedCornerShape(16.dp),
                            color = if (on) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface
                        ) {
                            Column(Modifier.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                FileIcon(d.kind, 52.dp)
                                Spacer(Modifier.height(8.dp))
                                Text(d.fileName, fontSize = 12.sp, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                            }
                        }
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            else -> Panel {
                shown.forEachIndexed { i, d ->
                    if (i > 0) HorizontalDivider()
                    if (selecting) DocRow(app, d, picked = d.id in picked) { picked = if (d.id in picked) picked - d.id else picked + d.id }
                    else DocRow(app, d, { held = d })
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
    held?.let { FileMenu(app, it, onHome = false) { held = null } }
    if (creating) Ask("New folder", listOf("Name"), onDismiss = { creating = false }) {
        val name = it[0].replace("/", " ").trim()
        if (name.isNotEmpty()) { app.db.addFolder(if (current.isEmpty()) name else "$current/$name"); app.changed() }
    }
    if (moving) Choose("Move to", listOf("None") + folders, { moving = false }) { to ->
        chosen.forEach { app.db.update("docs", it.id, "folder" to if (to == "None") "" else to) }
        app.changed()
        done()
    }
    if (deleting) Confirm(
        "Remove from storage?", "This deletes the app's copies. The files you imported them from stay on your phone.",
        "Delete", { deleting = false }
    ) {
        chosen.forEach { File(pdfDir(context), it.file).delete(); app.db.deleteDoc(it.id) }
        app.changed()
        done()
    }
    if (folderHeld.isNotEmpty()) {
        val path = folderHeld
        val favorite = app.prefs.getStringSet("favFolders", emptySet()).orEmpty()
        val options = listOfNotNull(
            if (path in favorite) "Remove from favorites" else "Add to favorites",
            if (path in linkedFolders(app)) "Stop syncing with phone" else null,
            "Rename folder",
            "Delete folder"
        )
        Choose(path.substringAfterLast('/'), options, { folderHeld = "" }) {
            if (it == "Delete folder") removing = path
            else if (it == "Rename folder") renamingFolder = path
            else if (it == "Stop syncing with phone") {
                stopSyncing(app, path)
                toast(context, "The files stay here and no longer follow the phone")
            }
            else {
                app.prefs.edit().putStringSet("favFolders", if (path in favorite) favorite - path else favorite + path).apply()
                app.changed()
            }
        }
    }
    if (renamingFolder.isNotEmpty()) {
        val path = renamingFolder
        Ask("Rename folder", listOf("Name"), listOf(path.substringAfterLast('/')), onDismiss = { renamingFolder = "" }) {
            val name = it[0].replace("/", " ").trim()
            val parent = path.substringBeforeLast('/', "")
            val to = if (parent.isEmpty()) name else "$parent/$name"
            if (name.isEmpty() || to == path) return@Ask
            if (to in folders) return@Ask toast(context, "That name is taken")
            // the next sync would bring the old name back
            if (linkedFolders(app).any { path.startsWith("$it/") }) return@Ask toast(context, "This folder follows the phone. Rename it on the phone")
            renameFolder(app, path, to)
        }
    }
    if (removing.isNotEmpty()) {
        // kept here because the dialog clears "removing" before the delete runs
        val path = removing
        Confirm("Delete folder?", "The folders inside it go too. Your files stay in Files.", "Delete", { removing = "" }) {
            // the next sync would bring a folder inside a linked one back
            if (linkedFolders(app).any { path.startsWith("$it/") }) toast(context, "This folder follows the phone. Delete it on the phone")
            else {
                docs.filter { it.folder == path || it.folder.startsWith("$path/") }.forEach { app.db.update("docs", it.id, "folder" to "") }
                folders.filter { it == path || it.startsWith("$path/") }.forEach {
                    app.db.writableDatabase.execSQL("DELETE FROM folders WHERE name=?", arrayOf(it))
                }
                app.changed()
                toast(context, "Folder deleted")
            }
        }
    }
}

/** Joins the chosen PDFs, in the order listed, into a new one. */
fun mergeDocs(context: android.content.Context, app: AppState, docs: List<Doc>): String {
    val target = File(pdfDir(context), "${java.util.UUID.randomUUID()}.pdf")
    try {
        val plan = docs.flatMap { d -> (0 until d.pages).map { PagePlan(File(pdfDir(context), d.file), it) } }
        buildPdf(plan, target)
        val name = "${docs.first().name} (merged)"
        addDocument(app.db, name, target, plan.size)
        return name
    } catch (e: Exception) {
        target.delete()
        throw e
    }
}

@Composable
fun RecentScreen(app: AppState, only: String) {
    var chip by remember { mutableStateOf("All") }
    var held by remember { mutableStateOf<Doc?>(null) }
    val docs = remember(app.version) { app.db.docs() }
    val midnight = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    var shown = docs.sortedByDescending { recent(it) }
    if (only == "Edited") shown = shown.filter { it.opened > 0 }
    else if (only.isNotEmpty()) shown = shown.filter { it.kind.name == only }
    if (chip == "Today") shown = shown.filter { recent(it) >= midnight }
    if (chip == "This week") shown = shown.filter { recent(it) >= midnight - 6 * 86_400_000L }
    val title = when (only) { "" -> "Recent"; "Edited" -> "Recently edited"; else -> Kind.valueOf(only).label }
    Screen(title, onBack = app::back) {
        Chips(listOf("All", "Today", "This week"), chip) { chip = it }
        DocList(app, shown, "No files here") { held = it }
    }
    held?.let { FileMenu(app, it, onHome = false) { held = null } }
}

@Composable
fun FavoritesScreen(app: AppState) {
    var chip by remember { mutableStateOf("All") }
    var held by remember { mutableStateOf<Doc?>(null) }
    val docs = remember(app.version) { app.db.docs().filter { it.favorite } }
    val folders = remember(app.version) { app.prefs.getStringSet("favFolders", emptySet()).orEmpty().filter { it in app.db.folders() }.sorted() }
    Screen("Favorites") {
        Chips(listOf("All", "Documents", "Folders"), chip) { chip = it }
        if (chip != "Documents" && folders.isNotEmpty()) Panel {
            folders.forEach { f -> Setting(f.substringAfterLast('/'), "Folder") { app.tab(Route.Library) } }
        }
        if (chip != "Folders") DocList(app, docs, "Press and hold a file and choose Add to favorites.") { held = it }
        if (chip == "Folders" && folders.isEmpty()) Muted(t("Press and hold a folder in Files to add it here."))
    }
    held?.let { FileMenu(app, it, onHome = false) { held = null } }
}

@Composable
fun FindScreen(app: AppState) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("All") }
    var held by remember { mutableStateOf<Doc?>(null) }
    val docs = remember(app.version) { app.db.docs() }
    val shown = docs.filter {
        (filter == "All" || it.kind.label == filter) && (it.fileName.contains(query, true) || it.subject.contains(query, true))
    }
    Screen("Search", onBack = app::back) {
        Field(query, t("Search documents"), { query = it })
        Chips(listOf("All", "PDF", "Word", "Excel", "PPT"), filter) { filter = it }
        if (query.isNotBlank()) Muted("${shown.size} ${t("results for")} “$query”")
        DocList(app, shown, "Nothing found") { held = it }
        Secondary("Search inside PDFs", Modifier.fillMaxWidth()) { app.go(Route.Search()) }
    }
    held?.let { FileMenu(app, it, onHome = false) { held = null } }
}

/** Properties of one file. */
@Composable
fun DetailsScreen(app: AppState, id: Long) {
    val context = LocalContext.current
    val d = remember(app.version) { app.db.doc(id) } ?: return
    var editing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val info by produceState<PdfInfo?>(null, id, app.version) {
        value = if (d.kind != Kind.Pdf) null
        else withContext(Dispatchers.IO) { runCatching { pdfInfo(File(pdfDir(context), d.file)) }.getOrNull() }
    }
    Screen("Properties", onBack = app::back) {
        Box(Modifier.align(Alignment.CenterHorizontally)) { FileIcon(d.kind, 72.dp) }
        Panel {
            Setting("Name", d.fileName) { editing = true }
            Setting("Type", d.extension.uppercase())
            Setting("Size", size(d.size))
            Setting("Pages", "${d.pages}")
            Setting("Created", day(d.added))
            if (d.kind == Kind.Pdf) {
                Setting("Author", info?.author?.ifEmpty { "Not set" } ?: "…")
                Setting("Digital signature", info?.let { if (it.signed) "Signed" else "None" } ?: "…")
                Setting("Protection", info?.let { if (it.locked) "Password" else "None" } ?: "…")
            }
        }
        Primary("Open", Modifier.fillMaxWidth()) { app.go(Route.Reader(d.id)) }
        if (d.kind == Kind.Pdf) Secondary("Edit metadata", Modifier.fillMaxWidth()) { app.go(Route.Tools(d.id)) }
        Secondary("Share", Modifier.fillMaxWidth()) { shareDocs(app, context, listOf(d)) }
        Secondary("Secure delete", Modifier.fillMaxWidth()) { deleting = true }
    }
    if (editing) Ask("Rename", listOf("Name"), listOf(d.name), { editing = false }) {
        app.db.update("docs", d.id, "name" to it[0].ifEmpty { d.name }); app.changed()
    }
    if (deleting) Confirm(
        "Secure delete?",
        "The app's copy is written over with zeros and then deleted. Phone storage may still keep old traces, and the file you imported from stays.",
        "Delete", { deleting = false }
    ) {
        val file = File(pdfDir(context), d.file)
        app.db.deleteDoc(d.id)
        app.back()
        app.changed()
        app.activity.lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                java.io.RandomAccessFile(file, "rws").use { out ->
                    val zeros = ByteArray(64 * 1024)
                    var left = out.length()
                    while (left > 0) {
                        val n = minOf(left, zeros.size.toLong()).toInt()
                        out.write(zeros, 0, n)
                        left -= n
                    }
                }
            }
            file.delete()
        }
    }
}
