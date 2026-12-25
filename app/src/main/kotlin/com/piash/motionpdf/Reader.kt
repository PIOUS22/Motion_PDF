package com.piash.motionpdf

import android.graphics.Bitmap
import androidx.compose.foundation.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class Tool(val label: String, val icon: ImageVector) {
    Select("Select", Icons.select), Highlight("Highlight", Icons.highlight), Underline("Underline", Icons.underline),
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

@Composable
fun ReaderScreen(app: AppState, id: Long, startPage: Int) {
    val context = LocalContext.current
    val doc = remember(app.version) { app.db.doc(id) }
    val file = remember { File(pdfDir(context), doc?.file ?: "missing") }
    val pdf = remember { runCatching { Pdf(file) }.getOrNull() }
    DisposableEffect(Unit) { onDispose { pdf?.close() } }

    if (doc == null || pdf == null || pdf.pages == 0) {
        Screen(doc?.name ?: "PDF", onBack = app::back) {
            Empty("This PDF could not be opened", "The file may be damaged or password protected. Import it again to continue.", "Back to Library") {
                app.tab(Route.Library)
            }
        }
        return
    }

    val scope = rememberCoroutineScope()
    val first = remember { (if (startPage >= 0) startPage else doc.lastPage).coerceIn(0, pdf.pages - 1) }
    var continuous by remember { mutableStateOf(app.prefs.getBoolean("continuous", true)) }
    var tint by remember { mutableStateOf(app.prefs.getString("tint", "White")!!) }
    var page by remember { mutableIntStateOf(first) }
    val list = rememberLazyListState(first)
    var zoom by remember { mutableFloatStateOf(1f) }
    var controls by remember { mutableStateOf(true) }
    var sheet by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var jumping by remember { mutableStateOf(false) }
    val style = remember {
        Style().apply { lineColor = app.prefs.getInt("color", highlightColors[0]) }
    }
    val marks = remember(app.version) { app.db.marks(id) }
    val bookmark = remember(app.version, page) { app.db.bookmarks().firstOrNull { it.doc == id && it.page == page } }

    fun show(target: Int) {
        val p = target.coerceIn(0, pdf.pages - 1)
        page = p
        if (continuous) scope.launch { list.scrollToItem(p) }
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
            if (controls) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(app::back) { Icon(Icons.back, "Back") }
                    Column(Modifier.weight(1f)) {
                        Text(doc.name, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Muted("Page ${page + 1} of ${pdf.pages}")
                    }
                    IconButton({ app.go(Route.Search(id)) }) { Icon(Icons.search, "Search") }
                    IconButton({
                        if (bookmark == null) app.db.insert("bookmarks", "doc" to id, "page" to page, "title" to "Page ${page + 1}", "note" to "")
                        else app.db.delete("bookmarks", bookmark.id)
                        app.changed()
                    }) {
                        Icon(Icons.bookmark, "Bookmark", tint = if (bookmark != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    }
                    Box {
                        IconButton({ menu = true }) { Icon(Icons.more, "More") }
                        DropdownMenu(menu, { menu = false }) {
                            fun item(text: String, action: () -> Unit): Pair<String, () -> Unit> = text to action
                            listOf(
                                item("Focus mode") { controls = false; style.tool = Tool.Select },
                                item(if (continuous) "Single page" else "Continuous scroll") {
                                    continuous = !continuous
                                    app.prefs.edit().putBoolean("continuous", continuous).apply()
                                    if (continuous) scope.launch { list.scrollToItem(page) }
                                },
                                item("White paper") { tint = "White" }, item("Sepia paper") { tint = "Sepia" },
                                item("Night paper") { tint = "Night" }
                            ).forEach { (text, action) ->
                                DropdownMenuItem({ Text(text) }, {
                                    menu = false
                                    action()
                                    app.prefs.edit().putString("tint", tint).apply()
                                })
                            }
                        }
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp)) {
                    Tool.entries.forEach { t ->
                        val on = style.tool == t
                        IconButton(
                            { if (on && t != Tool.Select && t != Tool.Eraser) sheet = "style" else style.tool = t },
                            Modifier.clip(RoundedCornerShape(8.dp)).background(if (on) MaterialTheme.colorScheme.primary else Color.Transparent)
                        ) { Icon(t.icon, t.label, tint = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface) }
                    }
                }
                if (style.tool != Tool.Select) Muted(
                    if (style.tool == Tool.Eraser) "Eraser: tap a mark to remove it" else "${style.tool.label}: tap its icon again for colour and size",
                    Modifier.padding(horizontal = 16.dp)
                )
            }
            Row(Modifier.weight(1f)) {
                BoxWithConstraints(
                    Modifier.weight(1f).fillMaxHeight().pointerInput(Unit) {
                        // two-finger pinch zooms; one finger still scrolls
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            do {
                                val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                                if (event.changes.count { it.pressed } > 1) {
                                    zoom = (zoom * event.calculateZoom()).coerceIn(1f, 4f)
                                    event.changes.forEach { it.consume() }
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    }
                ) {
                    val width = maxWidth * zoom
                    val px = with(LocalDensity.current) { width.toPx() }.toInt().coerceIn(1, 2200)
                    val free = style.tool == Tool.Select
                    val view: @Composable (Int) -> Unit = { i -> PageView(app, pdf, file, id, i, px, tint, marks.filter { it.page == i }, style) }
                    Box(Modifier.fillMaxSize().horizontalScroll(rememberScrollState(), enabled = free)) {
                        if (continuous) LazyColumn(
                            Modifier.width(width).fillMaxHeight(), state = list, userScrollEnabled = free,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) { items(pdf.pages) { view(it) } }
                        else {
                            val scroll = rememberScrollState()
                            LaunchedEffect(page) { scroll.scrollTo(0) }
                            Column(Modifier.width(width).fillMaxHeight().verticalScroll(scroll, enabled = free)) {
                                key(page) { view(page) }
                            }
                        }
                    }
                }
                if (wide && controls) NotesPanel(app, id, page)
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ show(page - 1) }, enabled = page > 0) { Icon(Icons.back, "Previous page") }
                Secondary("${page + 1} / ${pdf.pages}") { jumping = true }
                IconButton({ show(page + 1) }, enabled = page < pdf.pages - 1) { Icon(Icons.next, "Next page") }
                Spacer(Modifier.weight(1f))
                if (controls) {
                    TextButton({ zoom = (zoom - 0.25f).coerceAtLeast(1f) }) { Text("−", fontSize = 20.sp) }
                    Muted("${(zoom * 100).toInt()}%")
                    TextButton({ zoom = (zoom + 0.25f).coerceAtMost(4f) }) { Text("+", fontSize = 20.sp) }
                    IconButton({ sheet = "navigate" }) { Icon(Icons.pages, "Navigate") }
                } else Secondary("Show controls") { controls = true }
            }
        }
    }

    if (sheet == "style") ModalBottomSheet({ sheet = "" }) { StyleSheet(app, style) { sheet = "" } }
    if (sheet == "navigate") ModalBottomSheet({ sheet = "" }) {
        Navigate(app, id, file, pdf.pages, page, marks) { sheet = ""; show(it) }
    }
    if (jumping) Ask("Go to page", listOf("Page number"), onDismiss = { jumping = false }) {
        it[0].toIntOrNull()?.let { n -> show(n - 1) }
    }
}

private fun tintFilter(tint: String): ColorFilter? = when (tint) {
    "Sepia" -> ColorFilter.tint(Color(0xFFF4ECD8), BlendMode.Multiply)
    "Night" -> ColorFilter.colorMatrix(
        ColorMatrix(floatArrayOf(-0.85f, 0f, 0f, 0f, 235f, 0f, -0.85f, 0f, 0f, 238f, 0f, 0f, -0.85f, 0f, 248f, 0f, 0f, 0f, 1f, 0f))
    )
    else -> null
}

@Composable
private fun PageView(
    app: AppState, pdf: Pdf, file: File, doc: Long, index: Int, px: Int, tint: String, marks: List<Mark>, style: Style
) {
    val scope = rememberCoroutineScope()
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    val ratio = remember(index) { pdf.ratio(index) }
    LaunchedEffect(index, px) { bitmap = withContext(Dispatchers.IO) { pdf.render(index, px) } }
    var draft by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var tapped by remember { mutableStateOf<Offset?>(null) }
    var opened by remember { mutableStateOf<Mark?>(null) }
    val measurer = rememberTextMeasurer()
    val tool = style.tool

    fun add(type: String, color: Int, points: List<Pair<Float, Float>>, width: Float = 0f, text: String = "") {
        app.db.addMark(Mark(0, doc, index, type, color, width, points, text, ""))
        app.changed()
    }

    Box(Modifier.fillMaxWidth().aspectRatio(1f / ratio).background(Color.White)) {
        bitmap?.let {
            Image(it.asImageBitmap(), "Page ${index + 1}", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds, colorFilter = tintFilter(tint))
        }
        Canvas(
            Modifier.fillMaxSize()
                .pointerInput(tool, marks) {
                    detectTapGestures { at ->
                        val x = at.x / size.width
                        val y = at.y / size.height
                        val hit = marks.lastOrNull { touches(it, x, y) }
                        when {
                            tool == Tool.Eraser -> hit?.let { app.db.delete("marks", it.id); app.changed() }
                            tool == Tool.Text || tool == Tool.Note -> tapped = Offset(x, y)
                            tool == Tool.Select -> opened = hit
                        }
                    }
                }
                .pointerInput(tool) {
                    if (tool in listOf(Tool.Select, Tool.Eraser, Tool.Text, Tool.Note)) return@pointerInput
                    detectDragGestures(
                        onDragStart = { draft = listOf(it) },
                        onDragCancel = { draft = emptyList() },
                        onDragEnd = {
                            val pts = draft.map { (it.x / size.width).coerceIn(0f, 1f) to (it.y / size.height).coerceIn(0f, 1f) }
                            draft = emptyList()
                            if (pts.size < 2) return@detectDragGestures
                            val a = pts.first()
                            val b = pts.last()
                            val rect = listOf(minOf(a.first, b.first) to minOf(a.second, b.second), maxOf(a.first, b.first) to maxOf(a.second, b.second))
                            val thick = style.width / 600f
                            val alpha = (style.opacity * 255).toInt()
                            val pen = (style.penColor and 0x00FFFFFF) or (alpha shl 24)
                            when (tool) {
                                Tool.Pen -> add("pen", pen, pts, thick)
                                Tool.Marker -> add("pen", (style.lineColor and 0x00FFFFFF) or (0x66 shl 24), pts, thick * 4)
                                Tool.Shape -> add("shape", pen, rect, thick)
                                else -> {
                                    val type = tool.name.lowercase()
                                    val color = style.lineColor
                                    scope.launch {
                                        val words = withContext(Dispatchers.IO) {
                                            runCatching { textIn(file, index, rect[0].first, rect[0].second, rect[1].first, rect[1].second) }.getOrDefault("")
                                        }
                                        add(type, color, rect, text = words)
                                    }
                                }
                            }
                        }
                    ) { change, _ ->
                        change.consume()
                        draft = draft + change.position
                    }
                }
        ) {
            marks.forEach { drawMark(it, measurer) }
            if (draft.size > 1) {
                if (tool == Tool.Pen || tool == Tool.Marker) stroke(
                    draft, Color(if (tool == Tool.Pen) style.penColor else style.lineColor).copy(alpha = if (tool == Tool.Pen) style.opacity else 0.4f),
                    size.width * style.width / 600f * (if (tool == Tool.Marker) 4 else 1)
                )
                else {
                    val a = draft.first()
                    val b = draft.last()
                    drawRect(
                        Color(0x554F46E5), Offset(minOf(a.x, b.x), minOf(a.y, b.y)),
                        Size(kotlin.math.abs(a.x - b.x), kotlin.math.abs(a.y - b.y))
                    )
                }
            }
        }
    }

    tapped?.let { at ->
        val isNote = tool == Tool.Note
        Ask(if (isNote) "Note for page ${index + 1}" else "Add text", listOf(if (isNote) "Note" else "Text"), onDismiss = { tapped = null }) {
            if (it[0].isNotEmpty()) {
                add(if (isNote) "sticky" else "text", if (isNote) highlightColors[0] else style.penColor, listOf(at.x to at.y), text = it[0])
                if (isNote) app.db.insert(
                    "notes", "doc" to doc, "page" to index, "title" to it[0].take(40), "body" to it[0],
                    "updated" to System.currentTimeMillis()
                )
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
            dismissButton = { TextButton({ app.db.delete("marks", m.id); app.changed(); opened = null }) { Text("Delete mark") } }
        )
    }
}

private fun touches(m: Mark, x: Float, y: Float): Boolean {
    val xs = m.points.map { it.first }
    val ys = m.points.map { it.second }
    if (xs.isEmpty()) return false
    val pad = 0.02f
    return when (m.type) {
        "pen" -> m.points.any { kotlin.math.abs(it.first - x) < 0.04f && kotlin.math.abs(it.second - y) < 0.03f }
        "text" -> x >= xs[0] - pad && x <= xs[0] + 0.4f && kotlin.math.abs(y - ys[0]) < 0.04f
        "sticky" -> kotlin.math.abs(xs[0] - x) < 0.05f && kotlin.math.abs(ys[0] - y) < 0.04f
        else -> x >= xs.min() - pad && x <= xs.max() + pad && y >= ys.min() - pad && y <= ys.max() + pad
    }
}

private fun DrawScope.stroke(points: List<Offset>, color: Color, width: Float) {
    val path = Path()
    path.moveTo(points[0].x, points[0].y)
    points.drop(1).forEach { path.lineTo(it.x, it.y) }
    drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private fun DrawScope.drawMark(m: Mark, measurer: TextMeasurer) {
    val p = m.points.map { Offset(it.first * size.width, it.second * size.height) }
    if (p.isEmpty()) return
    val color = Color(m.color)
    val a = p.first()
    val b = p.last()
    val line = size.width / 300f
    when (m.type) {
        "highlight" -> drawRect(color.copy(alpha = 0.45f), a, Size(b.x - a.x, b.y - a.y), blendMode = BlendMode.Multiply)
        "underline" -> drawLine(color, Offset(a.x, b.y), b, line * 1.5f)
        "strike" -> drawLine(color, Offset(a.x, (a.y + b.y) / 2), Offset(b.x, (a.y + b.y) / 2), line * 1.5f)
        "shape" -> drawRect(color, a, Size(b.x - a.x, b.y - a.y), style = Stroke(m.width * size.width))
        "pen" -> if (p.size > 1) stroke(p, color, m.width * size.width)
        "sticky" -> {
            drawCircle(color, size.width / 40f, a)
            drawCircle(Color(0xFF0F172A), size.width / 40f, a, style = Stroke(line))
        }
        "text" -> if (a.x < size.width - 20 && a.y < size.height - 20) drawText(
            measurer, m.text, a, TextStyle(color = color, fontSize = (size.width * 0.035f).toSp()),
            size = Size(size.width - a.x, size.height - a.y)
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
                Box(
                    Modifier.size(48.dp).clip(CircleShape).background(Color(c))
                        .border(if (on) 4.dp else 0.dp, if (on) MaterialTheme.colorScheme.onSurfaceVariant else Color.Transparent, CircleShape)
                        .clickable {
                            if (pen) style.penColor = c
                            else {
                                style.lineColor = c
                                app.prefs.edit().putInt("color", c).apply()
                            }
                        }
                )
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
private fun Navigate(app: AppState, id: Long, file: File, pages: Int, page: Int, marks: List<Mark>, go: (Int) -> Unit) {
    var tab by remember { mutableStateOf("Contents") }
    var contents by remember { mutableStateOf<List<Pair<String, Int>>?>(null) }
    LaunchedEffect(Unit) { contents = withContext(Dispatchers.IO) { runCatching { outline(file) }.getOrDefault(emptyList()) } }
    Column(Modifier.padding(16.dp).heightIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Navigate", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Chips(listOf("Contents", "Pages", "Bookmarks", "Highlights", "Notes"), tab) { tab = it }
        val rows: List<Pair<String, Int>> = when (tab) {
            "Contents" -> contents.orEmpty()
            "Pages" -> List(pages) { "Page ${it + 1}" + (if (it == page) " (current)" else "") to it }
            "Bookmarks" -> app.db.bookmarks().filter { it.doc == id }.map { it.title to it.page }
            "Highlights" -> marks.filter { it.type == "highlight" }.map { it.text.ifEmpty { "Marked area" }.take(60) to it.page }
            else -> app.db.notes().filter { it.doc == id }.map { it.title to it.page }
        }
        if (rows.isEmpty()) Muted(if (tab == "Contents" && contents == null) "Loading…" else "Nothing here yet")
        LazyColumn { items(rows.size) { i -> Setting(rows[i].first, "${rows[i].second + 1}") { go(rows[i].second) } } }
    }
}

/** Shown beside the page on tablets. */
@Composable
private fun NotesPanel(app: AppState, id: Long, page: Int) {
    var text by remember(page) { mutableStateOf("") }
    val notes = remember(app.version, page) { app.db.notes().filter { it.doc == id && it.page == page } }
    Column(
        Modifier.width(320.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Heading("Page ${page + 1} notes")
        notes.forEach { n -> Box8(onClick = { app.go(Route.NoteEdit(n.id)) }) { Text(n.body) } }
        Field(text, "Add a note", { text = it }, lines = 4)
        Primary("Save note", enabled = text.isNotBlank()) {
            app.db.insert("notes", "doc" to id, "page" to page, "title" to text.take(40), "body" to text, "updated" to System.currentTimeMillis())
            text = ""
            app.changed()
        }
    }
}
