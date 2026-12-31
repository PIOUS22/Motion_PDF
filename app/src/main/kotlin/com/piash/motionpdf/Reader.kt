package com.piash.motionpdf

import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.drag
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.Job
import kotlin.math.roundToInt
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
    Strike("Strike", Icons.strike), Pen("Draw", Icons.pen), Marker("Marker", Icons.marker),
    Eraser("Eraser", Icons.eraser), Shape("Shape", Icons.shape), Text("Text", Icons.text), Note("Note", Icons.note),
    Stamp("Stamp", Icons.stamp), Measure("Measure", Icons.measure), Comment("Comment", Icons.addText),
    Arrow("Arrow", Icons.arrow), Image("Image", Icons.image), Move("Move", Icons.move), Box("Text box", Icons.textBox),
    Table("Table", Icons.table)
}

/** The tools of the Annotate screen, in the order of the design. */
private val annotations = listOf(
    Tool.Move, Tool.Highlight, Tool.Underline, Tool.Strike, Tool.Pen, Tool.Shape, Tool.Arrow, Tool.Stamp,
    Tool.Box, Tool.Table, Tool.Text, Tool.Note, Tool.Comment, Tool.Marker, Tool.Measure, Tool.Eraser
)


private class Style {
    var tool by mutableStateOf(Tool.Select)
    var lineColor by mutableIntStateOf(highlightColors[0])
    var penColor by mutableIntStateOf(penColors[1])
    var width by mutableFloatStateOf(3f)
    var opacity by mutableFloatStateOf(1f)
    var stamp by mutableStateOf(builtStamps.first())
    var stampSize by mutableFloatStateOf(1f)
    var stampDate by mutableStateOf(false)
    var shape by mutableStateOf("rectangle")
    var filled by mutableStateOf(false)
    var arrow by mutableStateOf("open")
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
    var edit by remember { mutableStateOf<LineEdit?>(null) }
    var placing by remember { mutableStateOf(false) } // the next tap adds new text
    var annotating by remember { mutableStateOf(false) }
    var choosingTool by remember { mutableStateOf(false) } // the Edit Tools sheet
    var picture by remember { mutableStateOf<Long?>(null) } // the chosen picture
    var finding by remember { mutableStateOf(false) }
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
    // replaced, not scrolled, after a zoom: a new one can start further than the old page width allowed
    var sideways by remember { mutableStateOf(ScrollState(0)) }
    var upDown by remember { mutableStateOf(ScrollState(0)) } // used in single page mode
    val pinch = remember { Pinch() }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var zoomJob by remember { mutableStateOf<Job?>(null) }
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
        edit = null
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
    fun rewrite(change: Mark, look: EditStyle = EditStyle()) {
        if (busy) return
        busy = true
        selection = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { editPdfText(context, app, doc, history, change, look) } }
            busy = false
            result.onSuccess {
                if (it == Rewrite.NothingFound) {
                    val boxes = if (change.points.size == 2) rows(change.points, pdf.ratio(change.page)) else change.points
                    val color = if (change.color == 0) 0xFF0F172A.toInt() else change.color
                    history.add(app.db, change.copy(points = boxes, color = color))
                    if (look.underline) history.add(app.db, Mark(0, id, change.page, "underline", color, 0f, boxes, "", ""))
                    if (look.strike) history.add(app.db, Mark(0, id, change.page, "strike", color, 0f, boxes, "", ""))
                    toast(context, "No real text here, so it was covered and written over")
                } else {
                    attempt++ // open the changed file
                    if (it == Rewrite.SimilarFont && look.family == 0) toast(context, "A similar font was used")
                }
            }.onFailure { toast(context, "Could not change the text: ${it.message}") }
            app.changed()
        }
    }
    /** Keeps the current line unless it has changes that would be lost. */
    fun pick(next: LineEdit) {
        if (edit?.changed == true) toast(context, "Tap Apply or Cancel first")
        else {
            edit = next
            placing = false
        }
    }
    fun applyEdit() {
        val e = edit ?: return
        if (busy) return
        val weight = if (e.isBold) -e.scale else e.scale
        when {
            e.adding -> if (e.text.isNotBlank()) {
                val color = if (e.color != 0) e.color else 0xFF0F172A.toInt()
                history.add(app.db, Mark(0, id, e.page, "text", color, weight, e.corners, e.text.trim(), ""))
                app.changed()
            }
            e.rewrites -> rewrite(
                Mark(0, id, e.page, "replace", e.color, weight, e.corners, e.text.trim(), ""), e.style()
            )
            else -> { // only a line under or through it: the words stay as they are
                val color = e.look?.color?.let { it or (0xFF shl 24) } ?: 0xFF0F172A.toInt()
                if (e.underline) history.add(app.db, Mark(0, id, e.page, "underline", color, 0f, e.corners, e.old, ""))
                if (e.strike) history.add(app.db, Mark(0, id, e.page, "strike", color, 0f, e.corners, e.old, ""))
                app.changed()
            }
        }
        edit = null
    }
    fun undo() {
        edit = null
        if (history.undo(app.db)) { fileChanged(context, app, id); attempt++ }
        app.changed()
    }
    fun redo() {
        edit = null
        if (history.redo(app.db)) { fileChanged(context, app, id); attempt++ }
        app.changed()
    }
    fun closeEditing() {
        edit = null
        placing = false
        picture = null
        annotating = false
        style.tool = Tool.Select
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
    val editing = style.tool == Tool.EditText
    val imaging = style.tool == Tool.Image
    val working = editing || imaging || annotating
    BackHandler(enabled = working) { closeEditing() }
    // the size and font of the chosen line are read from the file
    LaunchedEffect(edit, edit?.corners, attempt) {
        val e = edit ?: return@LaunchedEffect
        e.look = if (e.adding) TextLook(0.035f * pdf.width(e.page), "", 0)
        else withContext(Dispatchers.IO) { runCatching { styleAt(file, e.page, e.corners) }.getOrNull() }
    }
    // a phone lying sideways has little height, so the bars are joined together there
    val compact = LocalConfiguration.current.screenHeightDp < 500

    fun choose(t: Tool) {
        selection = null
        edit = null
        placing = false
        picture = null
        if (style.tool == t && t in listOf(Tool.Highlight, Tool.Underline, Tool.Strike, Tool.Pen, Tool.Shape, Tool.Marker, Tool.Text, Tool.Stamp, Tool.Arrow, Tool.Comment))
            sheet = "style"
        else {
            style.tool = t
            // these have kinds to pick from, so show them straight away
            if (t == Tool.Shape || t == Tool.Arrow || t == Tool.Stamp) sheet = "style"
        }
    }

    /** Scrolls so that the chosen line stays in view above the keyboard. */
    fun reveal(e: LineEdit) {
        if (!continuous) return
        val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == e.page } ?: return
        val from = item.offset + e.corners.first().second * item.size - viewport.height * 0.2f
        scope.launch { list.animateScrollBy(from) }
    }

    LaunchedEffect(edit, edit?.typing) {
        val e = edit ?: return@LaunchedEffect
        if (e.adding) return@LaunchedEffect
        delay(350) // wait for the edit bar and keyboard to take their space
        reveal(e)
    }

    /** Goes to the line before or after the chosen one on the same page. */
    fun step(by: Int) {
        val e = edit ?: return
        if (e.changed) return toast(context, "Tap Apply or Cancel first")
        scope.launch {
            val lines = withContext(Dispatchers.IO) { runCatching { linesOf(words.words(e.page)) }.getOrDefault(emptyList()) }
            val (x, y) = e.corners.first()
            val now = lines.indices.minByOrNull { abs(lines[it].second[0].second - y) * 4 + abs(lines[it].second[0].first - x) }
            val next = now?.let { lines.getOrNull(it + by) }
            if (next == null) toast(context, "No more lines on this page")
            else edit = LineEdit(e.page, next.second, next.first)
        }
    }

    @Composable
    fun UndoButtons() {
        IconButton(::undo, enabled = history.canUndo) { Icon(Icons.undo, "Undo") }
        IconButton(::redo, enabled = history.canRedo) { Icon(Icons.redo, "Redo") }
        TextButton({ saving = "choose" }, enabled = !busy) { Text(t("Save"), fontWeight = FontWeight.Bold) }
    }

    @Composable
    fun More() {
        Box {
            IconButton({ menu = true }) { Icon(Icons.more, "More") }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text(t("Edit tools")) }, { menu = false; choosingTool = true })
                if (controls) DropdownMenuItem({ Text(t("Full screen")) }, { menu = false; controls = false })
                DropdownMenuItem({ Text(t("Rotate screen")) }, { menu = false; turnScreen() })
                DropdownMenuItem({ Text(t(if (bookmark == null) "Bookmark this page" else "Remove bookmark")) }, {
                    menu = false
                    if (bookmark == null) app.db.insert("bookmarks", "doc" to id, "page" to page, "title" to "Page ${page + 1}", "note" to "")
                    else app.db.delete("bookmarks", bookmark.id)
                    app.changed()
                })
                DropdownMenuItem({ Text(t("Recognize text (OCR)")) }, { menu = false; app.go(Route.Ocr(id)) })
                DropdownMenuItem({ Text(t("Study assistant")) }, { menu = false; app.go(Route.Assistant(id, page)) })
                DropdownMenuItem({ Text(t("Manage pages")) }, { menu = false; app.go(Route.Pages(id)) })
                DropdownMenuItem({ Text(t("More PDF tools")) }, { menu = false; app.go(Route.Tools(id)) })
                DropdownMenuItem({ Text(t("Save or export")) }, { menu = false; saving = "choose" })
                DropdownMenuItem({ Text(t("Properties")) }, { menu = false; app.go(Route.Details(id)) })
            }
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            delay(15000)
            if (app.activity.hasWindowFocus()) app.db.addStudy(15)
        }
    }

    /** Lays the pages out at the size the fingers left them, keeping the same spot on screen. */
    fun settleZoom() {
        val scale = pinch.scale
        if (scale == 1f && pinch.x == 0f && pinch.y == 0f) return
        val across = (sideways.value * scale - pinch.x).roundToInt().coerceAtLeast(0)
        if (continuous) {
            val top = (list.firstVisibleItemScrollOffset * scale - pinch.y).roundToInt()
            list.requestScrollToItem(list.firstVisibleItemIndex, top)
        } else {
            upDown = ScrollState((upDown.value * scale - pinch.y).roundToInt().coerceAtLeast(0))
        }
        sideways = ScrollState(across)
        zoom = (zoom * scale).coerceIn(1f, 4f)
        pinch.reset()
    }

    /** The + and - buttons: glide to the new size. */
    fun zoomTo(target: Float) {
        if (zoomJob?.isActive == true) return
        val end = target.coerceIn(1f, 4f) / zoom
        if (end == 1f) return
        zoomJob = scope.launch {
            val center = Offset(viewport.width / 2f, viewport.height / 2f)
            animate(1f, end, animationSpec = tween(180)) { value, _ ->
                pinch.change(value / pinch.scale, center, Offset.Zero, zoom, sideways.value, viewport.width)
            }
            settleZoom()
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 840.dp && !compact
        Column {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (working) Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(::closeEditing) { Icon(Icons.close, "Close") }
                Text(
                    t(if (annotating) "Annotate" else if (editing) "Edit text" else "Edit image"), Modifier.weight(1f),
                    fontWeight = FontWeight.Bold, fontSize = 18.sp, maxLines = 1
                )
                if (!editing) UndoButtons()
                IconButton(::turnScreen) { Icon(Icons.rotate, "Rotate screen") }
                More()
            } else if (controls) Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                RoundButton(Icons.back, "Back", app::back)
                Text(
                    doc.fileName, Modifier.weight(1f).padding(horizontal = 8.dp), fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                RoundButton(Icons.search, "Search") { app.go(Route.Search(id)) }
                IconButton({ controls = false }) { Icon(Icons.fullScreen, "Full screen") }
                More()
            }
            val hint = when (style.tool) {
                Tool.Stamp -> "Tap to place ${style.stamp.label}. Drag a stamp to move it. Tap the stamp tool again for more."
                Tool.Measure -> "Drag between two points to measure on the page."
                Tool.Comment -> "Drag over words to comment on them."
                Tool.Arrow -> "Drag from the start to the point of the arrow."
                Tool.Image -> "Tap a picture to choose it. Drag to move it, or drag its corner to resize."
                Tool.Move -> "Tap a shape, arrow, stamp, signature or box. Drag to move it, or drag a round handle to resize."
                Tool.Box -> "Drag on the page to draw a text box."
                Tool.Table -> "Drag on the page to draw a table. Tap a table to type in it."
                else -> ""
            }
            if (hint.isNotEmpty()) Muted(hint, Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
            selection?.let { s ->
                Row(
                    Modifier.fillMaxWidth().padding(8.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF111827))
                        .horizontalScroll(rememberScrollState())
                ) {
                    listOf<Pair<String, () -> Unit>>(
                        "Edit text" to { selection = null; style.tool = Tool.EditText; pick(LineEdit(s.page, s.corners, s.text)) },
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
            Row(Modifier.weight(1f)) {
                BoxWithConstraints(
                    Modifier.weight(1f).fillMaxHeight().clipToBounds().onSizeChanged { viewport = it }.pointerInput(Unit) {
                        // two fingers zoom and move the page with any tool; one finger scrolls or draws
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var spread = 1f
                            var zooming = false
                            try {
                                do {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    if (event.changes.count { it.pressed } > 1) {
                                        val factor = event.calculateZoom()
                                        val pan = event.calculatePan()
                                        spread *= factor
                                        if (!zooming && abs(spread - 1f) > 0.04f) {
                                            zooming = true
                                            zoomJob?.cancel()
                                        }
                                        if (zooming) {
                                            val center = event.calculateCentroid(useCurrent = false)
                                            if (center != Offset.Unspecified) {
                                                pinch.change(factor, center, pan, zoom, sideways.value, size.width)
                                            }
                                        } else {
                                            // two fingers moving together: scroll as usual
                                            sideways.dispatchRawDelta(-pan.x)
                                            if (continuous) list.dispatchRawDelta(-pan.y) else upDown.dispatchRawDelta(-pan.y)
                                        }
                                        event.changes.forEach { it.consume() }
                                    }
                                } while (event.changes.any { it.pressed })
                            } finally {
                                if (zooming) settleZoom()
                            }
                        }
                    }
                ) {
                    val width = maxWidth * zoom
                    val px = with(LocalDensity.current) { width.toPx() }.toInt().coerceIn(1, 2200)
                    val free = style.tool in listOf(Tool.Select, Tool.EditText, Tool.Move) // one finger scrolls
                    val view: @Composable (Int) -> Unit = { i ->
                        PageView(
                            app, pdf, file, words, history, id, i, px, tint, marks.filter { it.page == i }, style,
                            selection?.takeIf { it.page == i }, edit, placing, picture,
                            { selection = it }, { draft = it }, { pick(it) }, { picture = it }
                        )
                    }
                    Box(
                        Modifier.fillMaxSize().graphicsLayer {
                            transformOrigin = TransformOrigin(0f, 0f)
                            scaleX = pinch.scale
                            scaleY = pinch.scale
                            translationX = pinch.x
                            translationY = pinch.y
                        }.horizontalScroll(sideways, enabled = free)
                    ) {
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
                if (wide && controls && !working) NotesPanel(app, id, page)
            }
            if (editing) EditBar(
                edit, placing, history.canUndo, history.canRedo, ::undo, ::redo,
                onAdd = {
                    if (edit?.changed == true) toast(context, "Tap Apply or Cancel first")
                    else {
                        edit = null
                        placing = !placing
                    }
                },
                onApply = ::applyEdit,
                onDelete = {
                    edit?.let { e -> rewrite(Mark(0, id, e.page, "replace", 0, 1f, e.corners, "", "")) }
                    edit = null
                },
                onCancel = { edit = null },
                onClose = ::closeEditing,
                onFind = { finding = true },
                onStep = ::step
            ) else if (imaging) ImageBar(app, pdf, history, id, page, marks.firstOrNull { it.id == picture }) { picture = it }
            else if (annotating) Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
                HorizontalDivider()
                if (style.tool == Tool.Move) ObjectBar(app, history, marks.firstOrNull { it.id == picture }) { picture = it }
                @Composable
                fun Item(item: Tool, modifier: Modifier) {
                    val on = style.tool == item
                    val color = if (on) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface
                    Column(
                        modifier.clip(RoundedCornerShape(12.dp))
                            .background(if (on) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                            .clickable { choose(item) }.padding(vertical = 6.dp, horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(item.icon, item.label, tint = color)
                        Text(t(item.label), fontSize = 11.sp, color = color, maxLines = 1)
                    }
                }
                if (compact) Row(Modifier.horizontalScroll(rememberScrollState())) {
                    annotations.forEach { Item(it, Modifier.widthIn(min = 64.dp)) }
                } else annotations.chunked(6).forEach { row ->
                    Row(Modifier.padding(horizontal = 8.dp, vertical = 2.dp)) {
                        row.forEach { Item(it, Modifier.weight(1f)) }
                        repeat(6 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            } else {
                Panel(Modifier.padding(horizontal = 10.dp, vertical = 4.dp)) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                        IconButton({ show(page - 1) }, enabled = page > 0) { Icon(Icons.back, "Previous page") }
                        IconButton({ show(page + 1) }, enabled = page < pdf.pages - 1) { Icon(Icons.next, "Next page") }
                        TextButton({ zoomTo(zoom - 0.25f) }) { Text("−", fontSize = 22.sp) }
                        TextButton({ zoomTo(zoom + 0.25f) }) { Text("+", fontSize = 22.sp) }
                        IconButton({ choosingTool = true }) { Icon(Icons.pen, "Edit tools") }
                        TextButton({ jumping = true }) { Text("${page + 1} / ${pdf.pages}", fontWeight = FontWeight.Bold) }
                        IconButton({ sheet = "navigate" }) { Icon(Icons.pages, "Contents and pages") }
                        IconButton({ setContinuous(!continuous) }) { Icon(if (continuous) Icons.scroll else Icons.single, "Page layout") }
                        IconButton({ sheet = "reading" }) { Icon(Icons.sliders, "Reading settings") }
                        if (!controls) {
                            IconButton(::turnScreen) { Icon(Icons.rotate, "Rotate screen") }
                            TextButton({ controls = true }) { Text(t("Exit"), fontWeight = FontWeight.Bold) }
                        }
                    }
                }
                if (controls && selection == null && !compact && !wide) BottomBar(app)
            }
        }
    }

    if (choosingTool) ModalBottomSheet({ choosingTool = false }) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Heading("Edit Tools")
            val items = listOf<Triple<String, ImageVector, () -> Unit>>(
                Triple("Annotate", Icons.pen, { annotating = true; style.tool = Tool.Highlight }),
                Triple("Text", Icons.text, { style.tool = Tool.EditText }),
                Triple("Image", Icons.image, { style.tool = Tool.Image }),
                Triple("Move", Icons.move, { annotating = true; style.tool = Tool.Move }),
                Triple("Text box", Icons.textBox, { annotating = true; style.tool = Tool.Box }),
                Triple("Table", Icons.table, { annotating = true; style.tool = Tool.Table }),
                Triple("Undo", Icons.undo, { undo() }),
                Triple("Signature", Icons.edit, { app.go(Route.Sign(id, page)) }),
                Triple("Pages", Icons.pages, { app.go(Route.Pages(id)) }),
                Triple("Save", Icons.file, { saving = "choose" }),
                Triple("More", Icons.more, { app.go(Route.Tools(id)) })
            )
            items.chunked(4).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { (label, icon, action) ->
                        Surface(
                            Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).clickable {
                                choosingTool = false
                                selection = null
                                edit = null
                                annotating = false
                                style.tool = Tool.Select
                                action()
                            },
                            shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Column(Modifier.padding(vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(icon, null)
                                Text(t(label), fontSize = 12.sp, maxLines = 1)
                            }
                        }
                    }
                    repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
    if (finding) Ask("Find and replace", listOf("Find", "Replace with"), onDismiss = { finding = false }) { (find, with) ->
        if (find.isNotEmpty() && !busy) {
            busy = true
            edit = null
            scope.launch {
                val result = withContext(Dispatchers.IO) { runCatching { replaceAllText(context, app, doc, history, find, with) } }
                busy = false
                result.onSuccess {
                    if (it > 0) attempt++
                    toast(context, if (it == 0) "Not found in the PDF's text" else "Changed $it lines")
                }.onFailure { toast(context, "Could not replace: ${it.message}") }
                app.changed()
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
    tint: String, marks: List<Mark>, style: Style, selection: Selection?, edit: LineEdit?, placing: Boolean, picture: Long?,
    onSelect: (Selection?) -> Unit, onNote: (Draft) -> Unit, onEdit: (LineEdit) -> Unit, onPicture: (Long?) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    val ratio = remember(pdf, index) { pdf.ratio(index) }
    LaunchedEffect(pdf, index, px) {
        // after a zoom the old picture stays, stretched, while the sharp one is drawn
        if (bitmap != null) delay(120)
        bitmap = withContext(Dispatchers.IO) { pdf.render(index, px) }
    }
    var line by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var from by remember { mutableStateOf<Offset?>(null) }
    var to by remember { mutableStateOf<Offset?>(null) }
    var press by remember { mutableIntStateOf(0) }
    var typing by remember { mutableStateOf<Offset?>(null) }
    var opened by remember { mutableStateOf<Mark?>(null) }
    var editing by remember { mutableStateOf<Mark?>(null) } // text the person added or covered earlier
    var moving by remember { mutableStateOf<Pair<Mark, Offset>?>(null) } // a mark being dragged, and how far
    var began by remember { mutableStateOf(Offset.Zero) }
    var handle by remember { mutableIntStateOf(-1) } // which end of the chosen line is being dragged
    // the gesture code below must see the newest values without restarting
    val current by rememberUpdatedState(edit?.takeIf { it.page == index })
    val adding by rememberUpdatedState(placing)
    val pick by rememberUpdatedState(onEdit)
    val measurer = rememberTextMeasurer()
    val chosenPicture by rememberUpdatedState(picture)
    val choosePicture by rememberUpdatedState(onPicture)
    var stretching by remember { mutableStateOf(false) }
    var grabbed by remember { mutableIntStateOf(-1) } // the handle of the object being resized
    var boxed by remember { mutableStateOf<Mark?>(null) } // a text box or table being typed in
    var newTable by remember { mutableStateOf<List<Pair<Float, Float>>?>(null) }
    var commenting by remember { mutableStateOf<Pair<List<Pair<Float, Float>>, String>?>(null) }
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

    // thin boxes show which lines can be tapped
    var editable by remember { mutableStateOf<List<Pair<String, List<Pair<Float, Float>>>>>(emptyList()) }
    LaunchedEffect(tool == Tool.EditText, words, index) {
        editable = if (tool != Tool.EditText) emptyList()
        else withContext(Dispatchers.IO) { runCatching { linesOf(words.words(index)) }.getOrDefault(emptyList()) }
    }

    // shows the change on the page before it is applied
    val preview = current?.let { e ->
        if (e.adding || !(e.text != e.old || e.color != 0 || e.scale != 1f || e.isBold)) null
        else remember(e.text, e.color, e.scale, e.isBold, e.corners) {
            val color = if (e.color != 0) e.color else (e.look?.color ?: 0) or (0xFF shl 24)
            val shown = Mark(0, doc, index, "replace", color, if (e.isBold) -e.scale else e.scale, e.corners, e.text, "")
            if (e.text == e.old && e.color == 0 && e.scale == 1f && e.bold == null) null
            else patchBitmap(shown, ratio)?.let { shown to it.asImageBitmap() }
        }
    }

    fun add(type: String, color: Int, points: List<Pair<Float, Float>>, width: Float = 0f, text: String = "") {
        history.add(app.db, Mark(0, doc, index, type, color, width, points, text, ""))
        app.changed()
    }

    /** A mark as it looks while it is dragged, in fractions of the page. */
    fun dragged(m: Mark, dx: Float, dy: Float): Mark {
        if (!stretching || m.type != "image" || m.points.size < 2) return m.copy(points = m.points.map { it.first + dx to it.second + dy })
        val (a, b) = m.points[0] to m.points[1]
        val grow = ((b.first - a.first + dx) / (b.first - a.first)).coerceIn(0.2f, 5f)
        return m.copy(points = listOf(a, a.first + (b.first - a.first) * grow to a.second + (b.second - a.second) * grow))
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
                        if (tool == Tool.Move) {
                            val own = marks.lastOrNull { movable(it) && touches(it, x, y) }
                            // a second tap on a box or table opens it
                            if (own != null && own.id == chosenPicture && (own.type == "box" || own.type == "table")) boxed = own
                            choosePicture(own?.id)
                            return@detectTapGestures
                        }
                        if (tool == Tool.Table || tool == Tool.Box) {
                            val own = marks.lastOrNull { it.type == (if (tool == Tool.Box) "box" else "table") && touches(it, x, y) }
                            if (own != null) boxed = own
                            return@detectTapGestures
                        }
                        when (tool) {
                            Tool.Eraser -> if (hit != null) { history.remove(app.db, hit); app.changed() }
                            Tool.Text -> typing = Offset(x, y)
                            Tool.Note -> onNote(Draft(index, x, y, null))
                            Tool.Select -> opened = hit
                            Tool.Image -> choosePicture(marks.lastOrNull { it.type == "image" && touches(it, x, y) }?.id)
                            Tool.Stamp -> if (hit?.type != "stamp") {
                                val stamp = style.stamp
                                val label = if (!style.stampDate) stamp.label else stamp.label + "  " +
                                    java.text.SimpleDateFormat("dd/MM/yyyy", java.util.Locale.US).format(java.util.Date())
                                val tall = if (stamp.shape == 3) 1.4f else 1f // an oval needs more room
                                val w = ((label.length * 0.024f + 0.03f) * style.stampSize * tall).coerceAtMost(0.95f)
                                val h = (0.055f / ratio * style.stampSize * tall).coerceAtMost(0.5f)
                                val left = (x - w / 2).coerceIn(0f, 1f - w)
                                val top = (y - h / 2).coerceIn(0f, 1f - h)
                                add("stamp", stamp.color, listOf(left to top, left + w to top + h), -1f - stamp.shape, label)
                            }
                            Tool.EditText -> {
                                val own = marks.lastOrNull { (it.type == "replace" || it.type == "text") && touches(it, x, y) }
                                if (adding) pick(LineEdit(index, listOf(x to y), "", adding = true))
                                else if (own != null) editing = own
                                else scope.launch {
                                    val found = withContext(Dispatchers.IO) { runCatching { words.words(index) }.getOrDefault(emptyList()) }
                                    val row = lineAt(found, x, y)
                                    if (row != null) pick(LineEdit(index, row.second, row.first))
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
                .pointerInput(tool, marks) {
                    if (tool != Tool.Move) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        fun near(p: Pair<Float, Float>) =
                            (Offset(p.first * size.width, p.second * size.height) - down.position).getDistance() < 28.dp.toPx()
                        val x = down.position.x / size.width
                        val y = down.position.y / size.height
                        val own = marks.firstOrNull { it.id == chosenPicture }
                        val end = if (own == null) -1 else handles(own).indexOfFirst { near(it) }
                        val hit = if (end >= 0) own else marks.lastOrNull { movable(it) && touches(it, x, y) }
                        if (hit == null) return@awaitEachGesture // nothing here, so the page scrolls
                        began = down.position
                        grabbed = end
                        var moved = false
                        val finished = drag(down.id) { change ->
                            if (!moved && (change.position - down.position).getDistance() < viewConfiguration.touchSlop) return@drag
                            change.consume()
                            if (!moved) choosePicture(hit.id)
                            moved = true
                            moving = hit to (change.position - began)
                        }
                        val held = moving
                        moving = null
                        if (held != null && finished) {
                            val (m, by) = held
                            val changed = shifted(m, grabbed, by.x / size.width, by.y / size.height)
                            choosePicture(history.swap(app.db, m, changed))
                            app.changed()
                        }
                        grabbed = -1
                    }
                }
                .pointerInput(tool, words) {
                    // press and hold, then drag, to choose any area, even on a scanned page
                    if (tool != Tool.EditText) return@pointerInput
                    fun part(at: Offset) = (at.x / size.width).coerceIn(0f, 1f) to (at.y / size.height).coerceIn(0f, 1f)
                    detectDragGesturesAfterLongPress(
                        onDragStart = { line = listOf(it) },
                        onDragCancel = { line = emptyList() },
                        onDragEnd = {
                            val pts = line.map { part(it) }
                            line = emptyList()
                            if (pts.size < 2) return@detectDragGesturesAfterLongPress
                            val a = pts.first()
                            val b = pts.last()
                            val rect = listOf(minOf(a.first, b.first) to minOf(a.second, b.second), maxOf(a.first, b.first) to maxOf(a.second, b.second))
                            scope.launch {
                                val found = withContext(Dispatchers.IO) {
                                    runCatching { textIn(file, index, rect[0].first, rect[0].second, rect[1].first, rect[1].second) }.getOrDefault("")
                                }
                                pick(LineEdit(index, rect, found.trim().replace(Regex("\\s+"), " ")))
                            }
                        }
                    ) { change, _ ->
                        change.consume()
                        line = line + change.position
                    }
                }
                .pointerInput(tool, marks) {
                    // drags that start on a handle, on added text or on a stamp; any other drag scrolls
                    if (tool != Tool.EditText && tool != Tool.Stamp) return@pointerInput
                    fun part(at: Offset) = (at.x / size.width).coerceIn(0f, 1f) to (at.y / size.height).coerceIn(0f, 1f)
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val ends = current?.takeIf { !it.adding }?.corners
                        handle = if (ends == null) -1 else listOf(ends.first(), ends.last()).indexOfFirst {
                            (Offset(it.first * size.width, it.second * size.height) - down.position).getDistance() < 32.dp.toPx()
                        }
                        val at = part(down.position)
                        val hit = if (handle >= 0) null else marks.lastOrNull {
                            (it.type == "stamp" || (tool == Tool.EditText && it.type == "text")) && touches(it, at.first, at.second)
                        }
                        if (handle < 0 && hit == null) return@awaitEachGesture
                        began = down.position
                        stretching = false
                        var moved = false
                        val finished = drag(down.id) { change ->
                            // a shaky tap is still a tap
                            if (!moved && (change.position - down.position).getDistance() < viewConfiguration.touchSlop) return@drag
                            change.consume()
                            moved = true
                            val chosen = current
                            if (handle >= 0 && chosen != null) {
                                val (x, y) = part(change.position)
                                var (left, top) = chosen.corners.first()
                                var (right, bottom) = chosen.corners.last()
                                if (handle == 0) { left = minOf(x, right - 0.02f); top = minOf(y, bottom - 0.005f) }
                                else { right = maxOf(x, left + 0.02f); bottom = maxOf(y, top + 0.005f) }
                                chosen.corners = listOf(left to top, right to bottom)
                            } else if (hit != null) moving = hit to (change.position - began)
                        }
                        val held = moving
                        val chosen = current
                        moving = null
                        if (handle >= 0 && chosen != null && moved) {
                            val (a, b) = chosen.corners.first() to chosen.corners.last()
                            scope.launch {
                                val found = withContext(Dispatchers.IO) {
                                    runCatching { textIn(file, index, a.first, a.second, b.first, b.second) }.getOrDefault("")
                                }.trim().replace(Regex("\\s+"), " ")
                                // words typed by the person are kept
                                if (chosen.text == chosen.old) chosen.text = found
                                chosen.old = found
                            }
                        } else if (held != null && finished) {
                            val (m, by) = held
                            val dx = by.x / size.width
                            val dy = by.y / size.height
                            history.swap(app.db, m, m.copy(points = m.points.map { it.first + dx to it.second + dy }))
                            app.changed()
                        }
                        handle = -1
                    }
                }
                .pointerInput(tool, words, marks) {
                    if (tool in listOf(Tool.Select, Tool.EditText, Tool.Eraser, Tool.Text, Tool.Note, Tool.Stamp, Tool.Image, Tool.Move)) return@pointerInput
                    fun part(at: Offset) = (at.x / size.width).coerceIn(0f, 1f) to (at.y / size.height).coerceIn(0f, 1f)
                    fun read(a: Pair<Float, Float>, b: Pair<Float, Float>, then: (String) -> Unit) = scope.launch {
                        val text = withContext(Dispatchers.IO) {
                            runCatching { textIn(file, index, a.first, a.second, b.first, b.second) }.getOrDefault("")
                        }
                        then(text.trim().replace(Regex("\\s+"), " "))
                    }
                    detectDragGestures(
                        onDragStart = { at ->
                            line = listOf(at)
                        },
                        onDragCancel = { line = emptyList() },
                        onDragEnd = {
                            val pts = line.map { part(it) }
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
                                Tool.Shape -> add("shape", pen, rect, thick, style.shape + if (style.filled) " fill" else "")
                                Tool.Arrow -> add("arrow", pen, listOf(a, b), thick, style.arrow)
                                Tool.Comment -> read(rect[0], rect[1]) { commenting = rect to it }
                                Tool.Box, Tool.Table -> {
                                    // never too small to hold a word
                                    val (from, to) = rect[0] to rect[1]
                                    val wide = maxOf(to.first - from.first, 0.2f)
                                    val high = maxOf(to.second - from.second, (if (tool == Tool.Table) 0.12f else 0.05f) / ratio)
                                    val left = from.first.coerceAtMost(1f - wide)
                                    val top = from.second.coerceAtMost((1f - high).coerceAtLeast(0f))
                                    val box = listOf(left to top, left + wide to top + high)
                                    if (tool == Tool.Table) newTable = box
                                    else boxed = Mark(0, doc, index, "box", 0xFF0F172A.toInt(), 1f, box, TextBoxData(true, 0, "").encode(), "")
                                }
                                Tool.Measure -> {
                                    // page sizes are in points, 72 to an inch
                                    val wide = pdf.width(index)
                                    val cm = kotlin.math.hypot((b.first - a.first) * wide, (b.second - a.second) * wide * ratio) / 72f * 2.54f
                                    add("measure", style.penColor, listOf(a, b), text = String.format(java.util.Locale.US, "%.1f cm", cm))
                                }
                                else -> {
                                    val type = tool.name.lowercase()
                                    val color = style.lineColor
                                    read(rect[0], rect[1]) { add(type, color, rect, text = it) }
                                }
                            }
                        }
                    ) { change, _ ->
                        change.consume()
                        line = line + change.position
                    }
                }
                .pointerInput(tool, marks) {
                    if (tool != Tool.Image) return@pointerInput
                    detectDragGestures(
                        onDragStart = { at ->
                            val own = marks.firstOrNull { it.id == chosenPicture && it.type == "image" }
                            val corner = own?.points?.getOrNull(1)
                            stretching = corner != null &&
                                (Offset(corner.first * size.width, corner.second * size.height) - at).getDistance() < 32.dp.toPx()
                            val hit = if (stretching) own
                            else marks.lastOrNull { it.type == "image" && touches(it, at.x / size.width, at.y / size.height) }
                            if (hit != null) {
                                began = at
                                moving = hit to Offset.Zero
                                choosePicture(hit.id)
                            }
                        },
                        onDragCancel = { moving = null },
                        onDragEnd = {
                            moving?.let { (m, by) ->
                                moving = null
                                choosePicture(history.swap(app.db, m, dragged(m, by.x / size.width, by.y / size.height)))
                                app.changed()
                            }
                        }
                    ) { change, _ ->
                        change.consume()
                        moving = moving?.let { it.first to (change.position - began) }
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
            marks.filter { it.type != "replace" }.forEach { m ->
                val held = moving
                if (held == null || held.first.id != m.id) drawMark(m, measurer)
                else drawMark(
                    if (tool == Tool.Move) shifted(m, grabbed, held.second.x / size.width, held.second.y / size.height)
                    else dragged(m, held.second.x / size.width, held.second.y / size.height), measurer
                )
            }
            if (tool == Tool.Image) marks.firstOrNull { it.id == picture && it.points.size > 1 }?.let { m ->
                val held = moving
                val shown = if (held != null && held.first.id == m.id) dragged(m, held.second.x / size.width, held.second.y / size.height) else m
                val a = Offset(shown.points[0].first * size.width, shown.points[0].second * size.height)
                val b = Offset(shown.points[1].first * size.width, shown.points[1].second * size.height)
                drawRect(
                    Color(0xFF00838F), a, Size(b.x - a.x, b.y - a.y),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(
                        2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f))
                    )
                )
                drawCircle(Color(0xFF00838F), 8.dp.toPx(), b)
            }
            if (tool == Tool.Move) marks.firstOrNull { it.id == picture }?.let { m ->
                val held = moving
                val shown = if (held != null && held.first.id == m.id) shifted(m, grabbed, held.second.x / size.width, held.second.y / size.height) else m
                val (a, b) = area(shown, ratio)
                drawRect(
                    Color(0xFF00838F), Offset(a.first * size.width, a.second * size.height),
                    Size((b.first - a.first) * size.width, (b.second - a.second) * size.height),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(
                        2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f))
                    )
                )
                handles(shown).forEach { drawCircle(Color(0xFF00838F), 8.dp.toPx(), Offset(it.first * size.width, it.second * size.height)) }
            }
            preview?.let { (m, picture) ->
                val (a, b) = bounds(m) ?: return@let
                drawImage(
                    picture, dstOffset = IntOffset((a.first * size.width).toInt(), (a.second * size.height).toInt()),
                    dstSize = IntSize(((b.first - a.first) * size.width).toInt(), ((b.second - a.second) * size.height).toInt()),
                    colorFilter = tintFilter(tint)
                )
            }
            current?.let { e ->
                fun at(p: Pair<Float, Float>) = Offset(p.first * size.width, p.second * size.height)
                if (e.adding) {
                    drawCircle(Color(0xFF2563EB), 6.dp.toPx(), at(e.corners.first()))
                    if (e.text.isNotEmpty()) drawMark(
                        Mark(0, doc, index, "text", if (e.color != 0) e.color else 0xFF0F172A.toInt(),
                            if (e.isBold) -e.scale else e.scale, e.corners, e.text, ""), measurer
                    )
                } else {
                    e.corners.chunked(2).filter { it.size == 2 }.forEach { (a, b) ->
                        val box = Size(at(b).x - at(a).x, at(b).y - at(a).y)
                        if (preview == null) drawRect(Color(0x4D3B82F6), at(a), box)
                        if (e.underline) drawLine(Color(0xFF2563EB), Offset(at(a).x, at(b).y), at(b), 2.dp.toPx())
                        if (e.strike) drawLine(
                            Color(0xFF2563EB), Offset(at(a).x, (at(a).y + at(b).y) / 2), Offset(at(b).x, (at(a).y + at(b).y) / 2), 2.dp.toPx()
                        )
                    }
                    val start = at(e.corners.first())
                    val end = at(e.corners.last())
                    // selection handles, one above the start and one below the end
                    listOf(start to -1f, end to 1f).forEach { (p, way) ->
                        val x = p.x
                        val y1 = if (way < 0) start.y else end.y
                        val tip = Offset(x, y1 + way * 8.dp.toPx())
                        drawLine(Color(0xFF2563EB), Offset(x, y1), tip, 2.dp.toPx())
                        drawCircle(Color(0xFF2563EB), 7.dp.toPx(), tip)
                    }
                }
            }
            if (tool == Tool.EditText) editable.forEach { (_, corners) ->
                val (a, b) = corners.first() to corners.last()
                drawRect(
                    Color(0x802563EB), Offset(a.first * size.width, a.second * size.height),
                    Size((b.first - a.first) * size.width, (b.second - a.second) * size.height),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(
                        1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))
                    )
                )
            }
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
                else if (tool == Tool.Arrow || tool == Tool.Shape) {
                    val a = line.first()
                    val b = line.last()
                    val wide = size.width * style.width / 600f
                    drawOutlines(
                        if (tool == Tool.Arrow) arrowOutlines(style.arrow, a.x, a.y, b.x, b.y, size.width / 40f + wide)
                        else shapeOutlines(style.shape + if (style.filled) " fill" else "", a.x, a.y, b.x, b.y),
                        Color(style.penColor).copy(alpha = style.opacity), wide
                    )
                }
                else if (tool == Tool.Measure) drawLine(
                    Color(style.penColor), line.first(), line.last(), 2.dp.toPx()
                )
                else {
                    val a = line.first()
                    val b = line.last()
                    drawRect(Color(0x554F46E5), Offset(minOf(a.x, b.x), minOf(a.y, b.y)), Size(abs(a.x - b.x), abs(a.y - b.y)))
                }
            }
        }
    }

    commenting?.let { (rect, words) ->
        Ask("Comment", listOf("Comment"), onDismiss = { commenting = null }) {
            if (it[0].isNotEmpty()) {
                history.add(app.db, Mark(0, doc, index, "highlight", style.lineColor, 0f, rect, words, it[0]))
                app.changed()
            }
        }
    }
    boxed?.let { m ->
        fun keep(changed: Mark) {
            if (m.id == 0L) choosePicture(history.add(app.db, changed)) else choosePicture(history.swap(app.db, m, changed))
            app.changed()
        }
        if (m.type == "table") TableDialog(m, { boxed = null }, ::keep) else TextBoxDialog(m, { boxed = null }, ::keep)
    }
    newTable?.let { box ->
        Ask("New table", listOf("Rows", "Columns"), listOf("3", "3"), onDismiss = { newTable = null }) {
            val rows = it[0].toIntOrNull()?.coerceIn(1, 40)
            val columns = it[1].toIntOrNull()?.coerceIn(1, 10)
            if (rows == null || columns == null) toast(context, "Type numbers for rows and columns")
            else boxed = Mark(0, doc, index, "table", 0xFF0F172A.toInt(), 1f, box, TableData(rows, columns, emptyList()).encode(), "")
        }
    }
    typing?.let { at ->
        Ask("Add text", listOf("Text"), onDismiss = { typing = null }) {
            if (it[0].isNotEmpty()) add("text", style.penColor, listOf(at.x to at.y), text = it[0])
        }
    }
    editing?.let { m ->
        TextEditor(m, { editing = null }) { changed ->
            history.swap(app.db, m, changed)
            app.changed()
        }
    }
    opened?.let { m ->
        AlertDialog(
            onDismissRequest = { opened = null },
            title = { Text("Page ${index + 1}") },
            text = { Text(listOf(when (m.type) { "shape", "arrow", "table" -> m.type.replaceFirstChar { it.uppercase() }; "box" -> textBoxData(m.text).words; else -> m.text }, m.comment).filter { it.isNotEmpty() }.joinToString("\n\n").ifEmpty { "Mark" }) },
            confirmButton = { TextButton({ opened = null }) { Text("Close") } },
            dismissButton = { TextButton({ history.remove(app.db, m); app.changed(); opened = null }) { Text("Delete mark") } }
        )
    }
}

@Composable
private fun StyleSheet(app: AppState, style: Style, done: () -> Unit) {
    val pen = style.tool == Tool.Pen || style.tool == Tool.Shape || style.tool == Tool.Text || style.tool == Tool.Arrow
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("${style.tool.label} settings", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        if (style.tool == Tool.Stamp) {
            Text("Size: ${(style.stampSize * 100).toInt()}%")
            Slider(style.stampSize, { style.stampSize = it }, valueRange = 0.6f..2.5f)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(style.stampDate, { style.stampDate = it })
                Text("Add today's date")
            }
            StampPicker(app.prefs, style.stamp) { style.stamp = it; done() }
            return@Column
        }
        if (style.tool == Tool.Shape) {
            KindPicker(shapeKinds, style.shape, arrow = false) { style.shape = it }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(style.filled, { style.filled = it })
                Text("Fill inside")
            }
        }
        if (style.tool == Tool.Arrow) KindPicker(arrowKinds, style.arrow, arrow = true) { style.arrow = it }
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
        if (style.tool == Tool.Pen || style.tool == Tool.Shape || style.tool == Tool.Marker || style.tool == Tool.Arrow) {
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
