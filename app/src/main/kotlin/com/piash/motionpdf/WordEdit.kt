package com.piash.motionpdf

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.Date
import java.text.SimpleDateFormat
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.delay
import androidx.lifecycle.lifecycleScope
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.clickable
import java.util.UUID

/** A paragraph or table on screen. key stays the same while it is edited. */
private data class WordItem(val key: Int, val part: DocPart)

private var keys = 0
private fun wordItem(part: DocPart) = WordItem(keys++, part)

private val styles = listOf("Normal" to "", "Title" to "Title", "Heading 1" to "Heading1", "Heading 2" to "Heading2")
private val fonts = listOf("Roboto", "Arial", "Calibri", "Times New Roman", "Courier New")
private val textColors = listOf("", "C2410C", "DC2626", "2563EB", "15803D", "7C3AED", "64748B")
private val highlights = listOf(
    "" to 0x00000000L, "yellow" to 0xFFFDE68A, "green" to 0xFFBBF7D0, "cyan" to 0xFFA5F3FC, "magenta" to 0xFFF5D0FE, "lightGray" to 0xFFE2E8F0
)

private val ink = Color(0xFF17302D)
private val mint = Color(0xFFA9D5CC)
private val desk = Color(0xFFE9E6E1)
private val sheet = Color(0xFFFBFAF8)
private val chip = Color(0xFFEDEAE3)

/** Makes an empty Word file and opens it for typing. */
fun createWord(app: AppState, context: android.content.Context, name: String) {
    runCatching {
        val file = File(pdfDir(context), "${UUID.randomUUID()}.docx")
        newDocx(file)
        val id = addDocument(app.db, name.ifBlank { "New document" }, file, 1)
        app.changed()
        app.go(Route.WordEdit(id))
    }.onFailure { toast(context, "Could not create the document: ${it.message}") }
}

private fun points(look: DocLook) = when {
    look.size > 0 -> look.size
    look.style == "Title" -> 22
    look.style.startsWith("Heading1") -> 15
    look.style.startsWith("Heading") -> 13
    else -> 11
}

private fun textStyle(look: DocLook): TextStyle {
    val size = points(look) * 1.2f
    val heading = look.style == "Title" || look.style.startsWith("Heading")
    val rgb = look.color.toLongOrNull(16)
    return TextStyle(
        color = if (rgb != null) Color(0xFF000000 or rgb) else Color(0xFF111111),
        background = highlights.firstOrNull { it.first == look.highlight }?.let { Color(it.second) } ?: Color.Transparent,
        fontSize = size.sp, lineHeight = (size * 1.5f * (if (look.line == 0) 1f else look.line / 100f)).sp,
        fontFamily = if ("Times" in look.font) FontFamily.Serif else if ("Courier" in look.font) FontFamily.Monospace else FontFamily.Default,
        fontWeight = if (look.bold || heading) FontWeight.Bold else FontWeight.Normal,
        fontStyle = if (look.italic) FontStyle.Italic else FontStyle.Normal,
        textDecoration = if (look.underline) TextDecoration.Underline else TextDecoration.None,
        textAlign = when (look.align) {
            "center" -> TextAlign.Center
            "right" -> TextAlign.Right
            "both" -> TextAlign.Justify
            else -> TextAlign.Left
        }
    )
}

private fun listKind(look: DocLook) = look.list.ifEmpty {
    if (look.style.startsWith("ListBullet")) "bullet" else if (look.style.startsWith("ListNumber")) "number" else ""
}

private val tableText = TextStyle(color = Color(0xFF111111), fontSize = 13.sp, lineHeight = 18.sp)

/** Where an item falls on the pages. before is the empty space left on the page it did not fit on. */
private data class PageSpot(val page: Int, val newPage: Boolean, val before: Dp, val after: Dp, val label: String)

/** Types into Word files on pages. What is not shown here, such as pictures and headers, is kept. */
@Composable
fun WordEditScreen(app: AppState, id: Long) {
    val context = LocalContext.current
    val d = remember(app.version) { app.db.doc(id) } ?: return
    var word by remember { mutableStateOf<WordFile?>(null) }
    var failed by remember { mutableStateOf("") }
    val items = remember { mutableStateListOf<WordItem>() }
    val undo = remember { mutableStateListOf<List<WordItem>>() }
    val redo = remember { mutableStateListOf<List<WordItem>>() }
    var lastMark by remember { mutableStateOf("" to 0L) }
    var changes by remember { mutableIntStateOf(0) }
    var dirty by remember { mutableStateOf(false) }
    var broken by remember { mutableStateOf(false) } // the last save failed
    var wrote by remember { mutableStateOf(false) }
    val lock = remember { Mutex() }
    var current by remember { mutableIntStateOf(-1) } // the key of the paragraph or table being typed in
    var cell by remember { mutableStateOf(0 to 0) }
    var wanted by remember { mutableIntStateOf(-1) } // the key that should get the keyboard next
    var tab by remember { mutableStateOf("Text") }
    var picking by remember { mutableStateOf("") } // "color" or "highlight"
    var menu by remember { mutableStateOf(false) }
    var fontMenu by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var comments by remember { mutableStateOf(false) }
    var commenting by remember { mutableIntStateOf(-1) }
    var issued by remember { mutableIntStateOf(-1) }
    var reverting by remember { mutableStateOf(false) }
    var stuck by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    // the file as it was when opened, so that everything can be taken back
    val before = remember { File(context.cacheDir, "word-before-$id.docx") }

    suspend fun load() {
        runCatching { withContext(Dispatchers.IO) { WordFile.open(File(pdfDir(context), d.file)) } }
            .onSuccess { opened ->
                word = opened
                items.clear()
                items.addAll(opened.parts.map(::wordItem))
                if (items.isEmpty()) items.add(wordItem(DocPara("")))
                undo.clear()
                redo.clear()
                current = -1
                dirty = false
            }
            .onFailure { failed = it.message ?: "It may be damaged or password protected." }
    }
    LaunchedEffect(id) {
        app.db.update("docs", id, "opened" to System.currentTimeMillis())
        withContext(Dispatchers.IO) { runCatching { File(pdfDir(context), d.file).copyTo(before, overwrite = true) } }
        load()
    }

    /** Writes the document. It runs on the activity so that leaving the screen does not stop it. */
    fun save(copy: Boolean = false, onFail: () -> Unit = {}, then: () -> Unit = {}) {
        val open = word ?: return
        val parts = items.map { it.part }
        val at = changes
        app.activity.lifecycleScope.launch {
            runCatching {
                lock.withLock {
                    withContext(Dispatchers.IO) {
                        if (copy) {
                            val file = File(pdfDir(context), "${UUID.randomUUID()}.docx")
                            open.save(parts, file)
                            addDocument(app.db, "${d.name} copy", file, 1, d.subject, d.folder)
                        } else open.save(parts, File(pdfDir(context), d.file))
                    }
                }
            }.onSuccess {
                broken = false
                if (copy) {
                    app.changed()
                    toast(context, "Copy added to your library")
                } else {
                    wrote = true
                    if (changes == at) dirty = false
                }
                then()
            }.onFailure {
                broken = true
                toast(context, "Could not save: ${it.message}")
                onFail()
            }
        }
    }
    // saves by itself shortly after typing stops
    LaunchedEffect(changes) {
        if (dirty) {
            delay(1500)
            save()
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            if (wrote) {
                fileChanged(context, app, id)
                app.changed()
            }
        }
    }
    fun leave() {
        if (dirty) save(onFail = { stuck = true }) { app.back() } else app.back()
    }
    BackHandler(enabled = dirty) { leave() }

    fun touched() {
        dirty = true
        changes++
    }
    /** Remembers the document before a change. Typing in one place counts as one step. */
    fun mark(what: String) {
        val now = System.currentTimeMillis()
        if (what.isEmpty() || what != lastMark.first || now - lastMark.second > 1500) {
            undo.add(items.toList())
            if (undo.size > 100) undo.removeAt(0)
            redo.clear()
        }
        lastMark = what to now
    }
    fun step(from: MutableList<List<WordItem>>, to: MutableList<List<WordItem>>) {
        if (from.isEmpty()) return
        to.add(items.toList())
        val back = from.removeAt(from.lastIndex)
        items.clear()
        items.addAll(back)
        lastMark = "" to 0L
        touched()
    }

    fun index() = items.indexOfFirst { it.key == current }
    fun change(at: Int, part: DocPart, typing: String = "") {
        mark(typing)
        items[at] = items[at].copy(part = part)
        touched()
    }
    /** Changes the look of the paragraph being typed in. */
    fun dress(how: (DocLook) -> DocLook) {
        val at = index()
        val p = items.getOrNull(at)?.part as? DocPara ?: return toast(context, "Tap a paragraph first")
        change(at, p.copy(look = how(p.look)))
    }
    /** Puts a new part after the one being typed in, or at the end. */
    fun insert(part: DocPart) {
        val made = wordItem(part)
        val at = index()
        items.add(if (at < 0) items.size else at + 1, made)
        current = made.key
        wanted = made.key
        touched()
    }
    fun addPart(part: DocPart) {
        mark("")
        insert(part)
    }
    fun remove() {
        val at = index()
        if (at < 0) return toast(context, "Tap what you want to delete first")
        mark("")
        items.removeAt(at)
        current = -1
        if (items.isEmpty()) items.add(wordItem(DocPara("")))
        touched()
    }
    fun table(how: (List<DocRow>, Int, Int) -> List<DocRow>) {
        val at = index()
        val t = items.getOrNull(at)?.part as? DocTable ?: return
        val row = cell.first.coerceIn(0, t.rows.lastIndex)
        val rows = how(t.rows, row, cell.second.coerceIn(0, t.rows[row].cells.lastIndex))
        if (rows.isEmpty() || rows.any { it.cells.isEmpty() }) return toast(context, "A table needs at least one cell")
        change(at, t.copy(rows = rows))
    }

    Column(Modifier.fillMaxSize().background(desk)) {
        // the top bar
        Row(Modifier.fillMaxWidth().background(ink).padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(::leave) { Icon(Icons.back, "Back", tint = Color.White) }
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(d.fileName, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Motion PDF · " + if (broken) "Not saved" else if (dirty) "Saving…" else "Saved ✓", color = mint, fontSize = 12.sp)
            }
            IconButton({ comments = true }) { Icon(Icons.comment, "Comments", tint = Color.White) }
            IconButton({ if (dirty) save { shareDocs(app, context, listOf(d)) } else shareDocs(app, context, listOf(d)) }) {
                Icon(Icons.share, "Share", tint = Color.White)
            }
            Box {
                IconButton({ menu = true }) { Icon(Icons.more, "More", tint = Color.White) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text(t("Save as copy")) }, { menu = false; save(copy = true) })
                    DropdownMenuItem({ Text(t("Convert to PDF")) }, {
                        menu = false
                        val go = { app.go(Route.Convert(d.kind.name, d.id)) }
                        if (dirty) save { go() } else go()
                    })
                    DropdownMenuItem({ Text("Undo all changes since opening") }, { menu = false; reverting = true })
                    DropdownMenuItem({ Text(t("Properties")) }, {
                        menu = false
                        if (dirty) save { app.go(Route.Details(d.id)) } else app.go(Route.Details(d.id))
                    })
                }
            }
        }
        if (word == null && failed.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (failed.isNotEmpty()) Empty("This file could not be opened for editing", failed)

        // the pages
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val pageWidth = maxWidth - 28.dp
            val pageHeight = pageWidth * 1.414f
            val margin = pageWidth * 0.09f
            val space = pageHeight - margin * 2
            val density = LocalDensity.current
            val measurer = rememberTextMeasurer()
            // heights are worked out from the text, and a paragraph is never split between two pages
            val places by remember(pageWidth, density) {
                derivedStateOf {
                    fun height(text: String, style: TextStyle, width: Dp): Dp = with(density) {
                        measurer.measure(text.ifEmpty { " " }, style, constraints = Constraints(maxWidth = width.roundToPx().coerceAtLeast(1)))
                            .size.height.toDp()
                    }
                    var used = 0.dp
                    var page = 1
                    var count = 0
                    val out = mutableListOf<PageSpot>()
                    items.forEach { entry ->
                        var label = ""
                        var forced = false
                        val tall = when (val part = entry.part) {
                            is DocPara -> {
                                val kind = listKind(part.look)
                                count = if (kind == "number") count + 1 else 0
                                label = if (kind == "number") "$count." else if (kind == "bullet") "•" else ""
                                forced = part.look.breakBefore
                                val inside = pageWidth - margin * 2 - (24 * part.look.indent).dp - (if (label.isEmpty()) 0.dp else 24.dp)
                                height(part.text, textStyle(part.look), inside) + 8.dp
                            }
                            is DocTable -> {
                                count = 0
                                var sum = 8.dp
                                part.rows.forEach { row ->
                                    val each = (pageWidth - margin * 2) / row.cells.size.coerceAtLeast(1) - 12.dp
                                    sum += (row.cells.maxOfOrNull { height(it.text, tableText, each) } ?: 18.dp) + 12.dp
                                }
                                sum
                            }
                        }
                        val next = out.isNotEmpty() && (forced || used + tall > space)
                        val left = if (next) (space - used).coerceAtLeast(0.dp) else 0.dp
                        if (next) {
                            page++
                            used = 0.dp
                        }
                        used += tall
                        out.add(PageSpot(page, next, left, 0.dp, label))
                    }
                    if (out.isNotEmpty()) out[out.lastIndex] = out.last().copy(after = (space - used).coerceAtLeast(0.dp))
                    out
                }
            }

            @Composable
            fun Paper(height: Dp, number: Int = 0) {
                Box(Modifier.fillMaxWidth().height(height).background(Color.White)) {
                    if (number > 0) Text("$number", Modifier.align(Alignment.BottomEnd).padding(end = margin / 2, bottom = 10.dp), color = Color(0xFF555555), fontSize = 11.sp)
                }
            }

            LazyColumn(state = list, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp)) {
                items(items.size, key = { items[it].key }) { at ->
                    val entry = items[at]
                    val place = places.getOrNull(at) ?: return@items
                    val focus = remember { FocusRequester() }
                    LaunchedEffect(wanted) {
                        if (wanted == entry.key) {
                            runCatching { focus.requestFocus() }
                            wanted = -1
                        }
                    }
                    Column(Modifier.fillMaxWidth()) {
                        if (place.newPage) {
                            Paper(place.before + margin, place.page - 1)
                            Spacer(Modifier.height(14.dp))
                        }
                        if (at == 0 || place.newPage) Paper(margin)
                        Box(Modifier.fillMaxWidth().background(Color.White).padding(horizontal = margin).padding(bottom = 8.dp)) {
                            when (val part = entry.part) {
                                is DocPara -> Row(
                                    Modifier.fillMaxWidth().padding(start = (24 * part.look.indent).dp)
                                        .background(if (part.comments.isEmpty()) Color.Transparent else Color(0x22F59E0B))
                                ) {
                                    if (place.label.isNotEmpty()) Text(place.label, Modifier.width(24.dp), style = textStyle(part.look).copy(background = Color.Transparent, textAlign = TextAlign.Left))
                                    BasicTextField(
                                        part.text,
                                        { typed ->
                                            val now = items.indexOfFirst { it.key == entry.key }
                                            val p = items.getOrNull(now)?.part as? DocPara ?: return@BasicTextField
                                            // one new line break from the keyboard starts a new paragraph
                                            var cut = 0
                                            while (cut < p.text.length && cut < typed.length && p.text[cut] == typed[cut]) cut++
                                            if (typed.length == p.text.length + 1 && typed.getOrNull(cut) == '\n' &&
                                                typed.substring(cut + 1) == p.text.substring(cut)
                                            ) {
                                                current = entry.key
                                                // Enter on an empty list line ends the list
                                                if (p.text.isEmpty() && p.look.list.isNotEmpty()) change(now, p.copy(look = p.look.copy(list = "")))
                                                else {
                                                    change(now, p.copy(text = typed.substring(0, cut)))
                                                    val heading = p.look.style.startsWith("Heading") || p.look.style == "Title"
                                                    insert(DocPara(typed.substring(cut + 1), if (heading) DocLook() else p.look.copy(breakBefore = false)))
                                                }
                                            } else if (typed != p.text) change(now, p.copy(text = typed), "type${entry.key}")
                                        },
                                        Modifier.weight(1f).focusRequester(focus).onFocusChanged { if (it.isFocused) current = entry.key },
                                        textStyle = textStyle(part.look),
                                        cursorBrush = SolidColor(ink)
                                    )
                                }
                                is DocTable -> Column(Modifier.fillMaxWidth()) {
                                    part.rows.forEachIndexed { r, row ->
                                        Row(Modifier.height(IntrinsicSize.Min)) {
                                            row.cells.forEachIndexed { c, value ->
                                                BasicTextField(
                                                    value.text,
                                                    { typed ->
                                                        val now = items.indexOfFirst { it.key == entry.key }
                                                        val t = items.getOrNull(now)?.part as? DocTable ?: return@BasicTextField
                                                        if (typed != value.text) change(now, t.copy(rows = t.rows.mapIndexed { i, line ->
                                                            if (i != r) line
                                                            else line.copy(cells = line.cells.mapIndexed { j, old -> if (j == c) old.copy(text = typed) else old })
                                                        }), "cell${entry.key}-$r-$c")
                                                    },
                                                    Modifier.weight(1f).fillMaxHeight()
                                                        .border(1.dp, if (current == entry.key && cell == r to c) ink else Color(0xFF94A3B8))
                                                        .padding(6.dp)
                                                        .then(if (r == 0 && c == 0) Modifier.focusRequester(focus) else Modifier)
                                                        .onFocusChanged { if (it.isFocused) { current = entry.key; cell = r to c } },
                                                    textStyle = tableText
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (at == items.lastIndex) Paper(place.after + margin, place.page)
                    }
                }
            }
        }

        // the bottom panel
        val part = items.getOrNull(index())?.part
        val look = (part as? DocPara)?.look ?: DocLook()
        val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0

        @Composable
        fun Choice(label: String, on: Boolean = false, modifier: Modifier = Modifier, style: TextStyle = TextStyle.Default, click: () -> Unit) {
            Box(
                modifier.heightIn(min = 44.dp).clip(CircleShape).background(if (on) mint else Color.Transparent).clickable(onClick = click)
                    .padding(horizontal = 14.dp),
                Alignment.Center
            ) { Text(label, style = style.merge(TextStyle(color = ink, fontSize = 15.sp)), maxLines = 1) }
        }
        @Composable
        fun Line(content: @Composable RowScope.() -> Unit) =
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp), Alignment.CenterVertically, content)
        @Composable
        fun Letters(modifier: Modifier) {
            Choice("B", look.bold, modifier, TextStyle(fontWeight = FontWeight.ExtraBold)) { dress { it.copy(bold = !it.bold) } }
            Choice("I", look.italic, modifier, TextStyle(fontStyle = FontStyle.Italic, fontWeight = FontWeight.Bold)) { dress { it.copy(italic = !it.italic) } }
            Choice("U", look.underline, modifier, TextStyle(textDecoration = TextDecoration.Underline)) { dress { it.copy(underline = !it.underline) } }
        }
        @Composable
        fun Size() {
            Choice("−") { dress { it.copy(size = (points(it) - 1).coerceAtLeast(6)) } }
            Text("${points(look)}", color = ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Choice("+") { dress { it.copy(size = (points(it) + 1).coerceAtMost(72)) } }
        }

        Surface(color = sheet, shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp), shadowElevation = 8.dp) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    listOf("Text", "Paragraph", "Insert").forEach { name ->
                        Box(
                            Modifier.heightIn(min = 40.dp).clip(CircleShape).background(if (tab == name) ink else Color.Transparent)
                                // tapping the open tab again closes it, to see more of the page
                                .clickable { tab = if (tab == name) "" else name; picking = "" }.padding(horizontal = 14.dp),
                            Alignment.Center
                        ) { Text(name, color = if (tab == name) Color.White else ink, fontSize = 14.sp) }
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton({ step(undo, redo) }, enabled = undo.isNotEmpty()) { Icon(Icons.undo, "Undo", tint = if (undo.isEmpty()) Color.LightGray else ink) }
                    IconButton({ step(redo, undo) }, enabled = redo.isNotEmpty()) { Icon(Icons.redo, "Redo", tint = if (redo.isEmpty()) Color.LightGray else ink) }
                }
                if (tab.isNotEmpty()) HorizontalDivider(color = chip)
                if (picking.isNotEmpty()) Line {
                    val color = picking == "color"
                    val choices: List<Pair<String, Color>> = if (color) textColors.map { it to Color(0xFF000000 or (it.toLongOrNull(16) ?: 0x111111)) }
                    else highlights.map { it.first to Color(it.second) }
                    choices.forEach { (value, shade) ->
                        Box(
                            Modifier.size(38.dp).clip(CircleShape).background(if (!color && value.isEmpty()) chip else shade)
                                .border(if ((if (color) look.color else look.highlight) == value) 3.dp else 1.dp, ink, CircleShape)
                                .clickable {
                                    dress { if (color) it.copy(color = value) else it.copy(highlight = value) }
                                    picking = ""
                                },
                            Alignment.Center
                        ) { if (!color && value.isEmpty()) Text("✕", color = ink) }
                    }
                }
                when {
                    tab == "Text" && typing -> Line {
                        Letters(Modifier)
                        Size()
                        Choice("A colour") { picking = if (picking == "color") "" else "color" }
                        Choice("Highlight") { picking = if (picking == "highlight") "" else "highlight" }
                    }
                    tab == "Text" -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box {
                                Box(Modifier.heightIn(min = 44.dp).clip(CircleShape).background(chip).clickable { fontMenu = true }.padding(horizontal = 16.dp), Alignment.Center) {
                                    Text(look.font.ifEmpty { "Roboto" } + " ▾", color = ink)
                                }
                                DropdownMenu(fontMenu, { fontMenu = false }) {
                                    fonts.forEach { name -> DropdownMenuItem({ Text(name) }, { fontMenu = false; dress { it.copy(font = name) } }) }
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            Size()
                        }
                        Row { Letters(Modifier.weight(1f)) }
                        Row {
                            Row(
                                Modifier.weight(1f).heightIn(min = 44.dp).clip(CircleShape).clickable { picking = if (picking == "color") "" else "color" },
                                Arrangement.Center, Alignment.CenterVertically
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("A", color = ink)
                                    Box(Modifier.size(14.dp, 3.dp).background(Color(0xFF000000 or (look.color.toLongOrNull(16) ?: 0xC2410CL))))
                                }
                                Text("  Text colour", color = ink)
                            }
                            Row(
                                Modifier.weight(1f).heightIn(min = 44.dp).clip(CircleShape).clickable { picking = if (picking == "highlight") "" else "highlight" },
                                Arrangement.Center, Alignment.CenterVertically
                            ) {
                                Text("A", Modifier.background(Color(0xFFFDE68A)).padding(horizontal = 6.dp), color = ink)
                                Text("  Highlight", color = ink)
                            }
                        }
                    }
                    tab == "Paragraph" -> {
                        Line { styles.forEach { (label, style) -> Choice(label, look.style == style) { dress { it.copy(style = style, size = 0) } } } }
                        Line {
                            listOf("Left" to "left", "Center" to "center", "Right" to "right", "Justify" to "both").forEach { (label, value) ->
                                Choice(label, look.align == value || (value == "left" && look.align.isEmpty())) { dress { it.copy(align = value) } }
                            }
                        }
                        if (!typing) {
                            Line {
                                Choice("• Bullets", look.list == "bullet") { dress { it.copy(list = if (it.list == "bullet") "" else "bullet") } }
                                Choice("1. Numbers", look.list == "number") { dress { it.copy(list = if (it.list == "number") "" else "number") } }
                                Choice("Indent −") { dress { it.copy(indent = (it.indent - 1).coerceAtLeast(0)) } }
                                Choice("Indent +") { dress { it.copy(indent = (it.indent + 1).coerceAtMost(6)) } }
                            }
                            Line {
                                Text("Line spacing", color = ink, fontSize = 13.sp)
                                listOf("1.0" to 100, "1.15" to 115, "1.5" to 150, "2.0" to 200).forEach { (label, value) ->
                                    Choice(label, look.line == value) { dress { it.copy(line = value) } }
                                }
                            }
                        }
                    }
                    tab == "Insert" -> {
                        Line {
                            Choice("Paragraph") { addPart(DocPara("")) }
                            Choice("Table") { adding = true }
                            Choice("Page break") { addPart(DocPara("", DocLook(breakBefore = true))) }
                            Choice("Comment") {
                                if (part is DocPara) commenting = current else toast(context, "Tap a paragraph first")
                            }
                            Choice("Date") { addPart(DocPara(SimpleDateFormat("d MMMM yyyy", Locale.getDefault()).format(Date()))) }
                        }
                        Line {
                            if (part is DocTable) {
                                Choice("+ Row") {
                                    table { rows, r, _ -> rows.toMutableList().apply { add(r + 1, DocRow(rows[r].cells.map { DocCell("") })) } }
                                }
                                Choice("+ Column") {
                                    table { rows, _, c -> rows.map { it.copy(cells = it.cells.toMutableList().apply { add(minOf(c + 1, size), DocCell("")) }) } }
                                }
                                Choice("− Row") { table { rows, r, _ -> rows.filterIndexed { i, _ -> i != r } } }
                                Choice("− Column") { table { rows, _, c -> rows.map { it.copy(cells = it.cells.filterIndexed { i, _ -> i != c }) } } }
                            }
                            Choice(if (part is DocTable) "Delete table" else "Delete paragraph") { remove() }
                        }
                    }
                }
            }
        }
    }

    if (comments) ModalBottomSheet({ comments = false }) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 20.dp).heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
            Text("Comments", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            val noted = items.filter { (it.part as? DocPara)?.comments?.isNotEmpty() == true }
            if (noted.isEmpty()) Muted("No comments yet", Modifier.padding(vertical = 12.dp))
            noted.forEach { entry ->
                val p = entry.part as DocPara
                p.comments.forEach { comment ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        Muted("On: ${p.text.take(60).ifEmpty { "an empty line" }}")
                        Text(comment.text)
                        TextButton({
                            val at = items.indexOfFirst { it.key == entry.key }
                            if (at >= 0) change(at, p.copy(comments = p.comments - comment))
                        }) { Text("Delete") }
                        HorizontalDivider()
                    }
                }
            }
            Primary("Comment on this paragraph", Modifier.fillMaxWidth()) {
                if (items.getOrNull(index())?.part is DocPara) {
                    comments = false
                    commenting = current
                } else toast(context, "Tap a paragraph first")
            }
        }
    }
    if (commenting >= 0) {
        val key = commenting
        Ask("Comment", listOf("Comment"), onDismiss = { commenting = -1 }) {
            val at = items.indexOfFirst { item -> item.key == key }
            val p = items.getOrNull(at)?.part as? DocPara
            if (p != null && it[0].isNotEmpty()) {
                val used = items.flatMap { item -> (item.part as? DocPara)?.comments.orEmpty() }.maxOfOrNull { c -> c.id } ?: -1
                issued = maxOf(issued + 1, used + 1, word?.nextComment ?: 0)
                change(at, p.copy(comments = p.comments + DocComment(issued, it[0])))
            }
        }
    }
    if (adding) Ask("New table", listOf("Rows", "Columns"), listOf("3", "3"), onDismiss = { adding = false }) {
        val rows = it[0].toIntOrNull()?.coerceIn(1, 50)
        val columns = it[1].toIntOrNull()?.coerceIn(1, 8)
        if (rows == null || columns == null) toast(context, "Type numbers for rows and columns")
        else {
            cell = 0 to 0
            addPart(DocTable(List(rows) { DocRow(List(columns) { DocCell("") }) }))
        }
    }
    if (reverting) Confirm(
        "Undo all changes?", "The document goes back to how it was when you opened it this time.", "Undo all", { reverting = false }
    ) {
        app.activity.lifecycleScope.launch {
            dirty = false
            changes++
            lock.withLock { withContext(Dispatchers.IO) { runCatching { before.copyTo(File(pdfDir(context), d.file), overwrite = true) } } }
                .onSuccess { wrote = true; load() }
                .onFailure { toast(context, "Could not undo: ${it.message}") }
        }
    }
    if (stuck) Confirm("Could not save", "Leave anyway? The last changes will be lost.", "Leave", { stuck = false }) { app.back() }
}
