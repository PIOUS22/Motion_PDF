package com.piash.motionpdf

import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowCompat
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.activity.compose.BackHandler
import android.content.res.Configuration
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

private enum class Tool(val label: String, val icon: ImageVector) {
    Select("Select", Icons.select), EditText("Edit text", Icons.edit), Highlight("Highlight", Icons.highlight), Underline("Underline", Icons.underline),
    Strike("Strikeout", Icons.strike), Pen("Pen", Icons.pen), Marker("Marker", Icons.marker),
    Eraser("Eraser", Icons.eraser), Shape("Shape", Icons.shape), Text("Text", Icons.text), Note("Note", Icons.note)
}

private class Style {
    var tool by mutableStateOf(Tool.Select)
    var lineColor by mutableIntStateOf(highlightColors[0])
    var penColor by mutableIntStateOf(penColors[1])
    var width by mutableFloatStateOf(3f)
    var opacity by mutableFloatStateOf(1f)
}

/** Text picked with a long press: one pair of corners per line. */
private data class Selection(val page: Int, val text: String, val corners: List<Pair<Float, Float>>)

/** Where a new note goes, and the text it is about. */
private data class Draft(val page: Int, val x: Float, val y: Float, val selection: Selection?)

@Composable
fun ReaderScreen(app: AppState, id: Long, startPage: Int) {
    val context = LocalContext.current
    val doc = remember(app.version) { app.db.doc(id) }
    var attempt by remember { mutableIntStateOf(0) }
    val file = remember { File(pdfDir(context), doc?.file ?: "missing") }
    val pdf = remember(attempt) { runCatching { Pdf(file) }.getOrNull() }
    DisposableEffect(attempt) { onDispose { pdf?.close() } }
    val again = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && doc != null) {
            runCatching { replacePdf(context, uri, doc.file) }
                .onSuccess { attempt++ }
                .onFailure { toast(context, "That file could not be opened either") }
        }
    }

    if (doc == null || pdf == null || pdf.pages == 0) {
        ErrorView(app, doc?.name ?: "PDF") { again.launch(arrayOf("application/pdf")) }
        return
    }

    val scope = rememberCoroutineScope()
    val export = rememberExport(app, doc)
    var saving by remember { mutableStateOf("") } // "", "choose" or "confirm"
    var busy by remember { mutableStateOf(false) }
    var replacing by remember { mutableStateOf<Selection?>(null) }
    val clipboard = LocalClipboardManager.current
    val words = remember(attempt) { PageWords(file) }
    DisposableEffect(words) { onDispose { words.close() } }
    val history = remember { app.history(id) }
    LaunchedEffect(Unit) { track(context, "PDF reader") }
    val first = remember { (if (startPage >= 0) startPage else doc.lastPage).coerceIn(0, pdf.pages - 1) }
    var continuous by remember { mutableStateOf(app.prefs.getBoolean("continuous", true)) }
    var tint by remember { mutableStateOf(app.prefs.getString("tint", "White")!!) }
    var page by remember { mutableIntStateOf(first) }
    val list = rememberLazyListState(first)
    var zoom by remember { mutableFloatStateOf(1f) }
    val sideways = rememberScrollState()
    val upDown = rememberScrollState() // used in single page mode
    var controls by remember { mutableStateOf(true) } // false = full screen

    // full screen also hides the phone's status and navigation bars; a swipe from the edge peeks at them
    val window = LocalView.current
    DisposableEffect(controls) {
        val bars = WindowCompat.getInsetsController(app.activity.window, window)
        if (!controls) {
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { bars.show(WindowInsetsCompat.Type.systemBars()) }
    }
    BackHandler(enabled = !controls) { controls = true }
    // leaving the reader gives the screen back to the phone's own rotation setting
    DisposableEffect(Unit) {
        onDispose { app.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    fun turnScreen() {
        app.activity.requestedOrientation =
            if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }
    var sheet by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var jumping by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf<Selection?>(null) }
    var draft by remember { mutableStateOf<Draft?>(null) }
    val style = remember { Style().apply { lineColor = app.prefs.getInt("color", highlightColors[0]) } }
    val marks = remember(app.version) { app.db.marks(id) }
    val bookmark = remember(app.version, page) { app.db.bookmarks().firstOrNull { it.doc == id && it.page == page } }

    fun show(target: Int) {
        val p = target.coerceIn(0, pdf.pages - 1)
        page = p
        selection = null
        if (continuous) scope.launch { list.scrollToItem(p) }
    }
    fun setContinuous(value: Boolean) {
        continuous = value
        app.prefs.edit().putBoolean("continuous", value).apply()
        if (value) scope.launch { list.scrollToItem(page) }
    }
    fun runSave(done: String, work: () -> Unit) {
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching(work) }
            busy = false
            result.onSuccess { toast(context, done) }.onFailure { toast(context, "Could not save: ${it.message}") }
            app.changed()
        }
    }
    /** Changes the PDF's own words. A scanned page has none, so there the area is covered instead. */
    fun rewrite(edit: Mark) {
        if (busy) return
        busy = true
        selection = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { editPdfText(context, app, doc, history, edit) } }
            busy = false
            result.onSuccess {
                if (it == Rewrite.NothingFound) {
                    val boxes = if (edit.points.size == 2) rows(edit.points, pdf.ratio(edit.page)) else edit.points
                    history.add(app.db, edit.copy(points = boxes, color = if (edit.color == 0) 0xFF0F172A.toInt() else edit.color))
                    toast(context, "No real text here, so it was covered and written over")
                } else {
                    attempt++ // open the changed file
                    if (it == Rewrite.SimilarFont) toast(context, "The PDF's font lacks some letters, so a similar font was used")
                }
            }.onFailure { toast(context, "Could not change the text: ${it.message}") }
            app.changed()
        }
    }
    fun markSelection(s: Selection, type: String, color: Int, comment: String = "") {
        track(context, "Highlights")
        history.add(app.db, Mark(0, id, s.page, type, color, 0f, s.corners, s.text, comment))
        app.changed()
        selection = null
    }
    if (continuous) LaunchedEffect(list) { snapshotFlow { list.firstVisibleItemIndex }.collect { page = it } }
    LaunchedEffect(page) {
        app.db.update("docs", id, "lastPage" to page, "opened" to System.currentTimeMillis())
        delay(3000) // count a page as read only if it stays on screen
        app.db.addRead(id, page)
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(15000)
            if (app.activity.hasWindowFocus()) app.db.addStudy(15)
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 840.dp
        Column {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (controls) {
                Row(Modifier.background(MaterialTheme.colorScheme.surface), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(app::back) { Icon(Icons.back, "Back") }
                    Icon(Icons.file, null, Modifier.padding(end = 10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(doc.name, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Muted("Page ${page + 1} of ${pdf.pages}")
                    }
                    IconButton(::turnScreen) { Icon(Icons.rotate, "Rotate screen") }
                    IconButton({ controls = false; style.tool = Tool.Select }) { Icon(Icons.fullScreen, "Full screen") }
                    IconButton({ app.go(Route.Search(id)) }) { Icon(Icons.search, "Search") }
                    IconButton({
                        if (bookmark == null) app.db.insert("bookmarks", "doc" to id, "page" to page, "title" to "Page ${page + 1}", "note" to "")
                        else app.db.delete("bookmarks", bookmark.id)
                        app.changed()
                    }) {
                        Icon(
                            Icons.bookmark, "Bookmark",
                            tint = if (bookmark != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Box {
                        IconButton({ menu = true }) { Icon(Icons.more, "More") }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text("Full screen") }, { menu = false; controls = false; style.tool = Tool.Select })
                            DropdownMenuItem({ Text("Study assistant") }, { menu = false; app.go(Route.Assistant(id, page)) })
                            DropdownMenuItem({ Text("Edit pages") }, { menu = false; app.go(Route.Pages(id)) })
                            DropdownMenuItem({ Text("Document tools") }, { menu = false; app.go(Route.Tools(id)) })
                            DropdownMenuItem({ Text("Save or export") }, { menu = false; saving = "choose" })
                            DropdownMenuItem({ Text("Document details") }, { menu = false; app.go(Route.Details(id)) })
                        }
                    }
                }
                HorizontalDivider()
                Row(Modifier.background(MaterialTheme.colorScheme.surface), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp)) {
                        Tool.entries.forEach { t ->
                            val on = style.tool == t
                            IconButton(
                                {
                                    selection = null
                                    if (on && t != Tool.Select && t != Tool.Eraser && t != Tool.Note && t != Tool.EditText) sheet = "style" else style.tool = t
                                },
                                Modifier.clip(RoundedCornerShape(8.dp))
                                    .background(if (on) MaterialTheme.colorScheme.primary else Color.Transparent)
                            ) { Icon(t.icon, t.label, tint = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface) }
                        }
                    }
                    VerticalDivider(Modifier.height(28.dp))
                    IconButton({ if (history.undo(app.db)) { fileChanged(context, app, id); attempt++ }; app.changed() }, enabled = history.canUndo) { Icon(Icons.undo, "Undo") }
                    IconButton({ if (history.redo(app.db)) { fileChanged(context, app, id); attempt++ }; app.changed() }, enabled = history.canRedo) { Icon(Icons.redo, "Redo") }
                    TextButton({ saving = "choose" }, enabled = !busy) { Text("Save", fontWeight = FontWeight.Bold) }
                }
                HorizontalDivider()
                if (style.tool == Tool.EditText) Muted(
                    "Tap a line to edit it, or drag a box over any area. Scroll with two fingers.",
                    Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
                selection?.let { s ->
                    Row(
                        Modifier.fillMaxWidth().padding(8.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF111827))
                            .horizontalScroll(rememberScrollState())
                    ) {
                        listOf<Pair<String, () -> Unit>>(
                            "Edit text" to { replacing = s },
                            "Remove text" to { rewrite(Mark(0, id, s.page, "replace", 0, 1f, s.corners, "", "")) },
                            "Highlight" to { markSelection(s, "highlight", style.lineColor) },
                            "Underline" to { markSelection(s, "underline", style.lineColor) },
                            "Copy" to { clipboard.setText(AnnotatedString(s.text)); selection = null },
                            "Add note" to { draft = Draft(s.page, s.corners[0].first, s.corners[0].second, s) },
                            "AI Explain" to { selection = null; app.go(Route.Assistant(id, s.page, "Explain this: ${s.text}")) }
                        ).forEach { (label, action) ->
                            TextButton(action) { Text(label, color = Color.White, fontWeight = FontWeight.SemiBold) }
                        }
                    }
                }
            } else Muted(
                "${doc.name}, ${page + 1} / ${pdf.pages}",
                Modifier.align(Alignment.CenterHorizontally).padding(10.dp)
            )
            Row(Modifier.weight(1f)) {
                BoxWithConstraints(
                    Modifier.weight(1f).fillMaxHeight().pointerInput(Unit) {
                        // two fingers zoom and move the page with any tool; one finger scrolls or draws
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (event.changes.count { it.pressed } > 1) {
                                    zoom = (zoom * event.calculateZoom()).coerceIn(1f, 4f)
                                    val pan = event.calculatePan()
                                    sideways.dispatchRawDelta(-pan.x)
                                    if (continuous) list.dispatchRawDelta(-pan.y) else upDown.dispatchRawDelta(-pan.y)
                                    event.changes.forEach { it.consume() }
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    }
                ) {
                    val width = maxWidth * zoom
                    val px = with(LocalDensity.current) { width.toPx() }.toInt().coerceIn(1, 2200)
                    val free = style.tool == Tool.Select
                    val view: @Composable (Int) -> Unit = { i ->
                        PageView(
                            app, pdf, file, words, history, id, i, px, tint, marks.filter { it.page == i }, style,
                            selection?.takeIf { it.page == i }, { selection = it }, { draft = it }, { rewrite(it) }
                        )
                    }
                    Box(Modifier.fillMaxSize().horizontalScroll(sideways, enabled = free)) {
                        if (continuous) LazyColumn(
                            Modifier.width(width).fillMaxHeight(), state = list, userScrollEnabled = free,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) { items(pdf.pages) { view(it) } }
                        else {
                            LaunchedEffect(page) { upDown.scrollTo(0) }
                            Column(Modifier.width(width).fillMaxHeight().verticalScroll(upDown, enabled = free)) {
                                key(page) { view(page) }
                            }
                        }
                    }
                }
                if (wide && controls) NotesPanel(app, id, page)
            }
            if (controls) {
                HorizontalDivider()
                Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton({ show(page - 1) }, enabled = page > 0) { Icon(Icons.back, "Previous page") }
                        Surface(
                            Modifier.clickable { jumping = true }, shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) { Text("${page + 1}", Modifier.padding(horizontal = 18.dp, vertical = 8.dp), fontWeight = FontWeight.SemiBold) }
                        Muted(" / ${pdf.pages}")
                        IconButton({ show(page + 1) }, enabled = page < pdf.pages - 1) { Icon(Icons.next, "Next page") }
                        Spacer(Modifier.weight(1f))
                        IconButton({ sheet = "navigate" }) { Icon(Icons.pages, "Contents and pages") }
                        IconButton({ setContinuous(!continuous) }) { Icon(if (continuous) Icons.scroll else Icons.single, "Page layout") }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton({ zoom = (zoom - 0.25f).coerceAtLeast(1f) }) { Text("−", fontSize = 22.sp) }
                        Muted("${(zoom * 100).toInt()}%")
                        TextButton({ zoom = (zoom + 0.25f).coerceAtMost(4f) }) { Text("+", fontSize = 22.sp) }
                        Spacer(Modifier.weight(1f))
                        IconButton({ sheet = "reading" }) { Icon(Icons.sliders, "Reading settings") }
                    }
                }
                if (selection == null) BottomBar(app)
            } else Row(Modifier.fillMaxWidth().padding(8.dp), Arrangement.Center, Alignment.CenterVertically) {
                IconButton({ show(page - 1) }, enabled = page > 0) { Icon(Icons.back, "Previous page") }
                Secondary("Exit full screen") { controls = true }
                IconButton(::turnScreen) { Icon(Icons.rotate, "Rotate screen") }
                IconButton({ show(page + 1) }, enabled = page < pdf.pages - 1) { Icon(Icons.next, "Next page") }
            }
        }
    }

    if (saving == "choose") Choose(
        "Save your edits", listOf("Save", "Save as copy", "Export to phone"), { if (saving == "choose") saving = "" }
    ) {
        when (it) {
            "Save" -> if (marks.isEmpty()) toast(context, "There are no new edits to save") else saving = "confirm"
            "Save as copy" -> runSave("Copy added to your library") { saveCopy(context, app, doc) }
            else -> export()
        }
    }
    if (saving == "confirm") Confirm(
        "Save into this PDF?",
        "Your edits become part of the pages. You cannot undo or erase them afterwards. Use Save as copy to keep them editable.",
        "Save", { saving = "" }
    ) {
        runSave("Saved") {
            saveIntoDocument(context, app, doc)
            history.clear()
            attempt++ // open the new file
        }
    }
    replacing?.let { s ->
        TextEditor(Mark(0, id, s.page, "replace", 0, 1f, s.corners, s.text, ""), { replacing = null }) { rewrite(it) }
    }
    if (sheet == "style") ModalBottomSheet({ sheet = "" }) { StyleSheet(app, style) { sheet = "" } }
    if (sheet == "navigate") ModalBottomSheet({ sheet = "" }) {
        Navigate(app, id, pdf, file, page, marks) { sheet = ""; show(it) }
    }
    if (sheet == "reading") ModalBottomSheet({ sheet = "" }) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Reading settings", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Heading("Paper")
            Chips(listOf("White", "Sepia", "Night"), tint) { tint = it; app.prefs.edit().putString("tint", it).apply() }
            Heading("Opening mode")
            Chips(listOf("Continuous", "Single page"), if (continuous) "Continuous" else "Single page") {
                setContinuous(it == "Continuous")
            }
            Primary("Done", Modifier.fillMaxWidth()) { sheet = "" }
        }
    }
    if (jumping) Ask("Go to page", listOf("Page number"), onDismiss = { jumping = false }) {
        it[0].toIntOrNull()?.let { n -> show(n - 1) }
    }
    draft?.let { d ->
        var text by remember(d) { mutableStateOf("") }
        ModalBottomSheet({ draft = null }) {
            Column(Modifier.padding(16.dp).imePadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Note for page ${d.page + 1}", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                d.selection?.let { Muted("“${it.text.take(200)}”") }
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), placeholder = { Text("Write a quick note") }, minLines = 5)
                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Secondary("Handwrite") {
                        app.go(Route.NoteEdit(0, id, d.page, draw = true, text = text))
                        draft = null
                        selection = null
                    }
                    Primary("Save and return", enabled = text.isNotBlank()) {
                        if (d.selection != null) markSelection(d.selection, "highlight", highlightColors[2], text)
                        else history.add(app.db, Mark(0, id, d.page, "sticky", highlightColors[0], 0f, listOf(d.x to d.y), text, ""))
                        app.db.insert(
                            "notes", "doc" to id, "page" to d.page, "title" to text.take(40), "body" to text,
                            "updated" to System.currentTimeMillis()
                        )
                        app.changed()
                        draft = null
                    }
                }
            }
        }
    }
}

@Composable
private fun ErrorView(app: AppState, title: String, importAgain: () -> Unit) {
    Screen(title, onBack = app::back, scroll = false) {
        Column(
            Modifier.fillMaxSize(), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally
        ) {
            Text("This PDF could not be opened", fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Text(
                "The file may have been moved or damaged. Import it again to continue.",
                textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Primary("Import again", Modifier.fillMaxWidth(), onClick = importAgain)
            Secondary("Back to Library", Modifier.fillMaxWidth()) { app.tab(Route.Library) }
        }
    }
}

private fun tintFilter(tint: String): ColorFilter? = when (tint) {
    "Sepia" -> ColorFilter.tint(Color(0xFFF4ECD8), BlendMode.Multiply)
    "Night" -> ColorFilter.colorMatrix(
        ColorMatrix(floatArrayOf(-0.85f, 0f, 0f, 0f, 235f, 0f, -0.85f, 0f, 0f, 238f, 0f, 0f, -0.85f, 0f, 248f, 0f, 0f, 0f, 1f, 0f))
    )
    else -> null
}

private fun distance(w: Word, at: Offset): Float {
    val dx = maxOf(w.left - at.x, 0f, at.x - w.right)
    val dy = maxOf(w.top - at.y, 0f, at.y - w.bottom)
    return dx * dx + dy * dy * 9 // prefer words on the same line
}

private fun select(page: Int, words: List<Word>, from: Offset, to: Offset): Selection? {
    if (words.isEmpty()) return null
    val a = words.indices.minBy { distance(words[it], from) }
    val b = words.indices.minBy { distance(words[it], to) }
    val picked = words.subList(minOf(a, b), maxOf(a, b) + 1)
    val lines = mutableListOf<MutableList<Word>>()
    picked.forEach { w ->
        val line = lines.lastOrNull()
        if (line != null && abs(line.last().bottom - w.bottom) < (w.bottom - w.top) / 2) line.add(w)
        else lines.add(mutableListOf(w))
    }
    val corners = lines.flatMap { line ->
        listOf(line.minOf { it.left } to line.minOf { it.top }, line.maxOf { it.right } to line.maxOf { it.bottom })
    }
    return Selection(page, picked.joinToString(" ") { it.text }, corners)
}

@Composable
private fun PageView(
    app: AppState, pdf: Pdf, file: File, words: PageWords, history: History, doc: Long, index: Int, px: Int,
    tint: String, marks: List<Mark>, style: Style, selection: Selection?,
    onSelect: (Selection?) -> Unit, onNote: (Draft) -> Unit, onRewrite: (Mark) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    val ratio = remember(pdf, index) { pdf.ratio(index) }
    LaunchedEffect(pdf, index, px) { bitmap = withContext(Dispatchers.IO) { pdf.render(index, px) } }
    var line by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var from by remember { mutableStateOf<Offset?>(null) }
    var to by remember { mutableStateOf<Offset?>(null) }
    var press by remember { mutableIntStateOf(0) }
    var typing by remember { mutableStateOf<Offset?>(null) }
    var opened by remember { mutableStateOf<Mark?>(null) }
    var editing by remember { mutableStateOf<Mark?>(null) } // id 0 = a line not changed before
    val measurer = rememberTextMeasurer()
    val patches = remember(marks, ratio) {
        marks.filter { it.type == "replace" }.mapNotNull { m -> patchBitmap(m, ratio)?.let { m to it.asImageBitmap() } }
    }
    val tool = style.tool

    LaunchedEffect(press, from, to) {
        val a = from ?: return@LaunchedEffect
        val b = to ?: return@LaunchedEffect
        val found = withContext(Dispatchers.IO) { runCatching { words.words(index) }.getOrDefault(emptyList()) }
        if (found.isEmpty()) toast(context, "This page has no selectable text")
        onSelect(select(index, found, a, b))
    }

    fun add(type: String, color: Int, points: List<Pair<Float, Float>>, width: Float = 0f, text: String = "") {
        history.add(app.db, Mark(0, doc, index, type, color, width, points, text, ""))
        app.changed()
    }

    Box(
        Modifier.padding(horizontal = 10.dp, vertical = 4.dp).fillMaxWidth().aspectRatio(1f / ratio)
            .shadow(3.dp).background(Color.White)
    ) {
        bitmap?.let {
            Image(it.asImageBitmap(), "Page ${index + 1}", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds, colorFilter = tintFilter(tint))
        }
        Canvas(
            Modifier.fillMaxSize()
                .pointerInput(tool, marks, words) {
                    detectTapGestures { at ->
                        val x = at.x / size.width
                        val y = at.y / size.height
                        val hit = marks.lastOrNull { touches(it, x, y) }
                        onSelect(null)
                        when (tool) {
                            Tool.Eraser -> if (hit != null) { history.remove(app.db, hit); app.changed() }
                            Tool.Text -> typing = Offset(x, y)
                            Tool.Note -> onNote(Draft(index, x, y, null))
                            Tool.Select -> opened = hit
                            Tool.EditText -> {
                                val own = marks.lastOrNull { (it.type == "replace" || it.type == "text") && touches(it, x, y) }
                                if (own != null) editing = own
                                else scope.launch {
                                    val found = withContext(Dispatchers.IO) { runCatching { words.words(index) }.getOrDefault(emptyList()) }
                                    val line = lineAt(found, x, y)
                                    if (line != null) editing =
                                        Mark(0, doc, index, "replace", 0, 1f, line.second, line.first, "")
                                    else toast(
                                        context,
                                        if (found.isEmpty()) "No text found on this page. Drag a box over the words instead"
                                        else "Tap closer to a line, or drag a box over the words"
                                    )
                                }
                            }
                            else -> {}
                        }
                    }
                }
                .pointerInput(tool) {
                    if (tool != Tool.Select) return@pointerInput
                    detectDragGesturesAfterLongPress(
                        onDragStart = {
                            val at = Offset(it.x / size.width, it.y / size.height)
                            from = at
                            to = at
                            press++
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            to = Offset(change.position.x / size.width, change.position.y / size.height)
                        }
                    )
                }
                .pointerInput(tool, words) {
                    if (tool in listOf(Tool.Select, Tool.Eraser, Tool.Text, Tool.Note)) return@pointerInput
                    detectDragGestures(
                        onDragStart = { line = listOf(it) },
                        onDragCancel = { line = emptyList() },
                        onDragEnd = {
                            val pts = line.map { (it.x / size.width).coerceIn(0f, 1f) to (it.y / size.height).coerceIn(0f, 1f) }
                            line = emptyList()
                            if (pts.size < 2) return@detectDragGestures
                            val a = pts.first()
                            val b = pts.last()
                            val rect = listOf(minOf(a.first, b.first) to minOf(a.second, b.second), maxOf(a.first, b.first) to maxOf(a.second, b.second))
                            val thick = style.width / 600f
                            val pen = (style.penColor and 0x00FFFFFF) or ((style.opacity * 255).toInt() shl 24)
                            when (tool) {
                                Tool.Pen -> add("pen", pen, pts, thick)
                                Tool.Marker -> add("pen", (style.lineColor and 0x00FFFFFF) or (0x66 shl 24), pts, thick * 4)
                                Tool.Shape -> add("shape", pen, rect, thick)
                                // any area can be covered and typed over, even on a scanned page
                                Tool.EditText -> scope.launch {
                                    val old = withContext(Dispatchers.IO) {
                                        runCatching { textIn(file, index, rect[0].first, rect[0].second, rect[1].first, rect[1].second) }.getOrDefault("")
                                    }
                                    editing = Mark(
                                        0, doc, index, "replace", 0, 1f, rect,
                                        old.trim().replace(Regex("\\s+"), " "), ""
                                    )
                                }
                                else -> {
                                    val type = tool.name.lowercase()
                                    val color = style.lineColor
                                    scope.launch {
                                        val text = withContext(Dispatchers.IO) {
                                            runCatching { textIn(file, index, rect[0].first, rect[0].second, rect[1].first, rect[1].second) }.getOrDefault("")
                                        }
                                        add(type, color, rect, text = text)
                                    }
                                }
                            }
                        }
                    ) { change, _ ->
                        change.consume()
                        line = line + change.position
                    }
                }
        ) {
            patches.forEach { (m, picture) ->
                val (a, b) = bounds(m) ?: return@forEach
                drawImage(
                    picture, dstOffset = IntOffset((a.first * size.width).toInt(), (a.second * size.height).toInt()),
                    dstSize = IntSize(((b.first - a.first) * size.width).toInt(), ((b.second - a.second) * size.height).toInt()),
                    colorFilter = tintFilter(tint)
                )
            }
            marks.filter { it.type != "replace" }.forEach { drawMark(it, measurer) }
            selection?.corners?.chunked(2)?.forEach { (a, b) ->
                drawRect(
                    Color(0x6693C5FD), Offset(a.first * size.width, a.second * size.height),
                    Size((b.first - a.first) * size.width, (b.second - a.second) * size.height)
                )
            }
            if (line.size > 1) {
                if (tool == Tool.Pen || tool == Tool.Marker) stroke(
                    line, Color(if (tool == Tool.Pen) style.penColor else style.lineColor).copy(alpha = if (tool == Tool.Pen) style.opacity else 0.4f),
                    size.width * style.width / 600f * (if (tool == Tool.Marker) 4 else 1)
                )
                else {
                    val a = line.first()
                    val b = line.last()
                    drawRect(Color(0x554F46E5), Offset(minOf(a.x, b.x), minOf(a.y, b.y)), Size(abs(a.x - b.x), abs(a.y - b.y)))
                }
            }
        }
    }

    typing?.let { at ->
        Ask("Add text", listOf("Text"), onDismiss = { typing = null }) {
            if (it[0].isNotEmpty()) add("text", style.penColor, listOf(at.x to at.y), text = it[0])
        }
    }
    editing?.let { m ->
        TextEditor(m, { editing = null }) { changed ->
            if (m.id == 0L) onRewrite(changed)
            else {
                history.swap(app.db, m, changed)
                app.changed()
            }
        }
    }
    opened?.let { m ->
        AlertDialog(
            onDismissRequest = { opened = null },
            title = { Text("Page ${index + 1}") },
            text = { Text(listOf(m.text, m.comment).filter { it.isNotEmpty() }.joinToString("\n\n").ifEmpty { "Mark" }) },
            confirmButton = { TextButton({ opened = null }) { Text("Close") } },
            dismissButton = { TextButton({ history.remove(app.db, m); app.changed(); opened = null }) { Text("Delete mark") } }
        )
    }
}

@Composable
private fun StyleSheet(app: AppState, style: Style, done: () -> Unit) {
    val pen = style.tool == Tool.Pen || style.tool == Tool.Shape || style.tool == Tool.Text
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("${style.tool.label} settings", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            (if (pen) penColors else highlightColors).forEach { c ->
                val on = c == (if (pen) style.penColor else style.lineColor)
                var circle = Modifier.size(48.dp).clip(CircleShape).background(Color(c))
                if (on) circle = circle.border(4.dp, MaterialTheme.colorScheme.onSurfaceVariant, CircleShape)
                Box(circle.clickable {
                    if (pen) style.penColor = c
                    else {
                        style.lineColor = c
                        app.prefs.edit().putInt("color", c).apply()
                    }
                })
            }
        }
        if (style.tool == Tool.Pen || style.tool == Tool.Shape || style.tool == Tool.Marker) {
            Text("Brush size: ${style.width.toInt()} pt")
            Slider(style.width, { style.width = it }, valueRange = 1f..10f)
        }
        if (style.tool == Tool.Pen || style.tool == Tool.Shape) {
            Text("Opacity: ${(style.opacity * 100).toInt()}%")
            Slider(style.opacity, { style.opacity = it }, valueRange = 0.2f..1f)
        }
        Primary("Done", Modifier.fillMaxWidth(), onClick = done)
    }
}

@Composable
private fun Navigate(app: AppState, id: Long, pdf: Pdf, file: File, page: Int, marks: List<Mark>, go: (Int) -> Unit) {
    var tab by remember { mutableStateOf("Contents") }
    var contents by remember { mutableStateOf<List<Pair<String, Int>>?>(null) }
    LaunchedEffect(Unit) { contents = withContext(Dispatchers.IO) { runCatching { outline(file) }.getOrDefault(emptyList()) } }
    Column(Modifier.padding(16.dp).heightIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Navigate", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Chips(listOf("Contents", "Pages", "Bookmarks", "Highlights", "Notes"), tab) { tab = it }
        if (tab == "Pages") {
            LazyVerticalGrid(
                GridCells.Adaptive(90.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(pdf.pages) { i ->
                    var thumb by remember { mutableStateOf<Bitmap?>(null) }
                    LaunchedEffect(i) { thumb = withContext(Dispatchers.IO) { pdf.render(i, 220) } }
                    Column(Modifier.clickable { go(i) }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            Modifier.fillMaxWidth().aspectRatio(0.72f).background(Color.White).border(
                                if (i == page) 2.dp else 1.dp,
                                if (i == page) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                            )
                        ) { thumb?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize()) } }
                        Muted("${i + 1}")
                    }
                }
            }
        } else {
            val rows: List<Pair<String, Int>> = when (tab) {
                "Contents" -> contents.orEmpty()
                "Bookmarks" -> app.db.bookmarks().filter { it.doc == id }.map { it.title to it.page }
                "Highlights" -> marks.filter { it.type == "highlight" }.map { it.text.ifEmpty { "Marked area" }.take(60) to it.page }
                else -> app.db.notes().filter { it.doc == id }.map { it.title to it.page }
            }
            if (rows.isEmpty()) Muted(if (tab == "Contents" && contents == null) "Loading…" else "Nothing here yet")
            LazyColumn { items(rows.size) { i -> Setting(rows[i].first, "${rows[i].second + 1}") { go(rows[i].second) } } }
        }
    }
}

/** Shown beside the page on tablets. */
@Composable
private fun NotesPanel(app: AppState, id: Long, page: Int) {
    var text by remember(page) { mutableStateOf("") }
    val notes = remember(app.version, page) { app.db.notes().filter { it.doc == id && it.page == page } }
    Column(
        Modifier.width(320.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surface)
            .verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("Page ${page + 1} notes", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        notes.forEach { n -> Text(n.body, Modifier.clickable { app.go(Route.NoteEdit(n.id)) }) }
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), placeholder = { Text("Add to this note") }, minLines = 8)
        Primary("Save note", enabled = text.isNotBlank()) {
            app.db.insert("notes", "doc" to id, "page" to page, "title" to text.take(40), "body" to text, "updated" to System.currentTimeMillis())
            text = ""
            app.changed()
        }
    }
}
