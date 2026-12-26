package com.piash.motionpdf

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun NotesScreen(app: AppState) {
    val notes = remember(app.version) { app.db.notes() }
    val docs = remember(app.version) { app.db.docs() }
    Screen("Notes", actions = { Primary("New note") { app.go(Route.NoteEdit(0)) } }) {
        if (notes.isEmpty()) Empty("No notes yet", "Write here, or add a note while reading.")
        notes.forEach { n ->
            Box8(onClick = { app.go(Route.NoteEdit(n.id)) }) {
                Heading(n.title.ifEmpty { "Untitled" })
                Muted(docs.firstOrNull { it.id == n.doc }?.let { "${it.name}, page ${n.page + 1}" } ?: date(n.updated))
                Text(if (n.body.isBlank() && n.drawing.isNotEmpty()) "Handwritten note" else n.body, maxLines = 2)
            }
        }
    }
}

/** **bold** and *italic* inside a line. */
private fun inline(line: String): AnnotatedString = buildAnnotatedString {
    var last = 0
    Regex("\\*\\*(.+?)\\*\\*|\\*(.+?)\\*").findAll(line).forEach { m ->
        append(line.substring(last, m.range.first))
        val bold = m.groups[1]?.value
        if (bold != null) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(bold) }
        else withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(m.groups[2]!!.value) }
        last = m.range.last + 1
    }
    append(line.substring(last))
}

/** Shows a note the way it was designed. Tapping a box ticks it. */
@Composable
private fun Rendered(body: String, onToggle: (Int) -> Unit) {
    val lines = body.lines()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val at = i
        when {
            line.startsWith("```") -> {
                val code = lines.drop(i + 1).takeWhile { !it.startsWith("```") }
                Text(
                    code.joinToString("\n"),
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color(0xFF0F172A))
                        .horizontalScroll(rememberScrollState()).padding(14.dp),
                    color = Color(0xFFF1F5F9), fontFamily = FontFamily.Monospace, fontSize = 13.sp
                )
                i += code.size + 1
            }
            line.startsWith("|") -> {
                val rows = lines.drop(i).takeWhile { it.startsWith("|") }
                Column {
                    rows.filter { r -> !r.all { it in "|-: " } }.forEachIndexed { n, r ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            r.trim().removePrefix("|").removeSuffix("|").split('|').forEach {
                                Text(inline(it.trim()), Modifier.weight(1f), fontWeight = if (n == 0) FontWeight.Bold else null)
                            }
                        }
                        HorizontalDivider()
                    }
                }
                i += rows.size - 1
            }
            line.startsWith("#") -> Heading(line.trimStart('#').trim())
            line.startsWith("☐") || line.startsWith("☑") -> Text(line, Modifier.fillMaxWidth().clickable { onToggle(at) })
            line.startsWith("- ") -> Text(inline("•  " + line.drop(2)))
            line.isNotBlank() -> Text(inline(line))
        }
        i++
    }
}

@Composable
fun NoteEditor(app: AppState, route: Route.NoteEdit) {
    val note = remember { app.db.notes().firstOrNull { it.id == route.note } }
    var id by remember { mutableLongStateOf(route.note) }
    var title by remember { mutableStateOf(note?.title ?: "") }
    var body by remember { mutableStateOf(TextFieldValue(note?.body ?: route.text)) }
    var drawing by remember { mutableStateOf(note?.drawing ?: "") }
    var pad by remember { mutableStateOf(route.draw) }
    var editing by remember { mutableStateOf(note == null) }
    var deleting by remember { mutableStateOf(false) }
    var deleted by remember { mutableStateOf(false) }
    var listing by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(Triple(note?.title ?: "", note?.body ?: "", note?.drawing ?: "")) }
    val doc = note?.doc ?: route.doc
    val page = note?.page ?: route.page

    fun save() {
        val now = Triple(title, body.text, drawing)
        if (deleted || now == saved || (id == 0L && title.isBlank() && body.text.isBlank() && drawing.isEmpty())) return
        val time = System.currentTimeMillis()
        if (id == 0L) id = app.db.insert("notes", "doc" to doc, "page" to page, "title" to title, "body" to body.text, "drawing" to drawing, "updated" to time)
        else app.db.update("notes", id, "title" to title, "body" to body.text, "drawing" to drawing, "updated" to time)
        saved = now
        app.changed()
    }
    // autosave, so nothing is lost if the app is closed
    LaunchedEffect(title, body.text, drawing) {
        delay(1500)
        save()
    }
    DisposableEffect(Unit) { onDispose { save() } }

    fun put(text: String) {
        editing = true
        val at = body.selection
        body = TextFieldValue(body.text.replaceRange(at.min, at.max, text), TextRange(at.min + text.length))
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Secondary("Back", onClick = app::back)
                Spacer(Modifier.weight(1f))
                if (editing) {
                    if (id != 0L) Secondary("Delete") { deleting = true }
                    Primary("Done") { save(); editing = false }
                } else Primary("Edit") { editing = true }
            }
            val heading = MaterialTheme.typography.bodyLarge.copy(
                fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground
            )
            BasicTextField(
                title, { title = it }, Modifier.fillMaxWidth(), readOnly = !editing, textStyle = heading,
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                decorationBox = { field ->
                    if (title.isEmpty()) Muted("Title")
                    field()
                }
            )
            val source = remember { app.db.doc(doc) }
            if (source != null) Secondary("${source.name}, page ${page + 1}") { app.go(Route.Reader(doc, page)) }
            if (editing) BasicTextField(
                body, { body = it }, Modifier.fillMaxWidth().heightIn(min = 240.dp),
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onBackground),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                decorationBox = { field ->
                    if (body.text.isEmpty()) Muted("Write your note")
                    field()
                }
            ) else Rendered(body.text) { index ->
                val lines = body.text.lines().toMutableList()
                val box = if (lines[index].startsWith("☐")) "☑" else "☐"
                lines[index] = box + lines[index].drop(1)
                body = TextFieldValue(lines.joinToString("\n"))
            }
            if (pad || drawing.isNotEmpty()) HandwritingPad(drawing, editing) { drawing = it }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf<Pair<String, () -> Unit>>(
                "H" to { put("\n## ") }, "B" to { put("**bold**") }, "I" to { put("*italic*") }, "List" to { listing = true },
                "Table" to { put("\n| Column | Column |\n| --- | --- |\n|  |  |\n") }, "Code" to { put("\n```\n\n```\n") },
                "Draw" to { pad = true; editing = true }
            ).forEach { (label, action) ->
                Box8Button(label, Modifier.width(52.dp), action)
            }
        }
    }
    if (listing) Choose("List", listOf("Bullets", "Numbered", "Checklist"), { listing = false }) {
        put(if (it == "Bullets") "\n- " else if (it == "Numbered") "\n1. " else "\n☐ ")
    }
    if (deleting) Confirm("Delete note?", "This cannot be undone.", "Delete", { deleting = false }) {
        deleted = true
        app.db.delete("notes", id)
        app.changed()
        app.back()
    }
}

/** A narrow toolbar button; the row scrolls on narrow phones. */
@Composable
private fun Box8Button(label: String, modifier: Modifier, onClick: () -> Unit) {
    Surface(
        modifier.height(44.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick), shape = RoundedCornerShape(8.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) { Box(contentAlignment = Alignment.Center) { Text(label, fontWeight = FontWeight.SemiBold, maxLines = 1) } }
}

@Composable
private fun Dot(color: Color) = Box(Modifier.size(10.dp).clip(CircleShape).background(color))

@Composable
fun BookmarksScreen(app: AppState) {
    val bookmarks = remember(app.version) { app.db.bookmarks() }
    val docs = remember(app.version) { app.db.docs().associateBy { it.id } }
    var by by remember { mutableStateOf("All") }
    var choosing by remember { mutableStateOf<Bookmark?>(null) }
    var editing by remember { mutableStateOf<Bookmark?>(null) }
    Screen("Bookmarks", onBack = app::back) {
        if (bookmarks.isEmpty()) Empty("No bookmarks", "Tap the bookmark icon while reading.")
        else Chips(listOf("All", "By book", "By colour"), by) { by = it }
        val sorted = when (by) {
            "By book" -> bookmarks.sortedBy { docs[it.doc]?.name }
            "By colour" -> bookmarks.sortedBy { cover(it.doc).value }
            else -> bookmarks.sortedByDescending { it.id }
        }
        var lastDoc = 0L
        sorted.forEach { b ->
            val doc = docs[b.doc] ?: return@forEach
            if (by == "By book" && doc.id != lastDoc) {
                Heading(doc.name)
                lastDoc = doc.id
            }
            Box8(onLongClick = { choosing = b }) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Dot(cover(doc.id))
                    Heading(b.title)
                }
                Muted("${doc.name}, page ${b.page + 1}")
                if (b.note.isNotEmpty()) Text(b.note)
                Secondary("Go to page") { app.go(Route.Reader(b.doc, b.page)) }
            }
        }
        if (bookmarks.isNotEmpty()) Muted("Press and hold a bookmark to edit or remove it.")
    }
    choosing?.let { b ->
        Choose(b.title, listOf("Edit", "Remove"), { choosing = null }) {
            if (it == "Edit") editing = b else { app.db.delete("bookmarks", b.id); app.changed() }
        }
    }
    editing?.let { b ->
        Ask("Bookmark", listOf("Title", "Note"), listOf(b.title, b.note), { editing = null }) {
            app.db.update("bookmarks", b.id, "title" to it[0], "note" to it[1]); app.changed()
        }
    }
}

@Composable
fun HighlightsScreen(app: AppState) {
    val context = LocalContext.current
    val marks = remember(app.version) { app.db.marks().filter { it.type == "highlight" || it.type == "underline" } }
    val docs = remember(app.version) { app.db.docs().associateBy { it.id } }
    var by by remember { mutableStateOf("By document") }
    var choosing by remember { mutableStateOf<Mark?>(null) }
    var commenting by remember { mutableStateOf<Mark?>(null) }
    var carding by remember { mutableStateOf<Mark?>(null) }
    Screen("Highlights", onBack = app::back) {
        if (marks.isEmpty()) Empty("No highlights", "Press and hold a word while reading, then tap Highlight.")
        else Chips(listOf("By document", "By colour"), by) { by = it }
        val sorted = if (by == "By colour") marks.sortedBy { highlightColors.indexOf(it.color) } else marks
        var lastDoc = 0L
        sorted.forEach { m ->
            val doc = docs[m.doc] ?: return@forEach
            if (by == "By document" && doc.id != lastDoc) {
                Heading(doc.name)
                lastDoc = doc.id
            }
            Box8(onLongClick = { choosing = m }) {
                Text(m.text.ifEmpty { "Marked area on page ${m.page + 1}" }, Modifier.background(Color(m.color)).padding(2.dp), color = Color(0xFF0F172A))
                if (by == "By colour") Muted(doc.name)
                Muted(if (m.comment.isEmpty()) "No comment yet" else "My comment: ${m.comment}")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Secondary("Comment") { commenting = m }
                    Secondary("Open page ${m.page + 1}") { app.go(Route.Reader(m.doc, m.page)) }
                }
            }
        }
        if (marks.isNotEmpty()) Muted("Press and hold a highlight to make a flashcard or delete it.")
    }
    choosing?.let { m ->
        Choose("Highlight", listOf("Make flashcard", "Delete"), { choosing = null }) {
            if (it == "Delete") { app.db.delete("marks", m.id); app.changed() } else carding = m
        }
    }
    commenting?.let { m ->
        Ask("Comment", listOf("Comment"), listOf(m.comment), { commenting = null }) {
            app.db.update("marks", m.id, "comment" to it[0]); app.changed()
        }
    }
    carding?.let { m ->
        Ask("New flashcard", listOf("Deck", "Question", "Answer"), listOf(docs[m.doc]?.name ?: "", "", m.text), { carding = null }) {
            if (it[1].isNotEmpty()) {
                addCard(app, it[0], it[1], it[2], m.doc, m.page)
                toast(context, "Flashcard added")
            }
        }
    }
}

private data class Hit(val doc: Long, val page: Int, val where: String, val text: String, val note: Long = 0)

@Composable
fun SearchScreen(app: AppState, only: Long) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("All") }
    var hits by remember { mutableStateOf<List<Hit>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(query, filter) {
        hits = emptyList()
        if (query.trim().length < 2) return@LaunchedEffect
        delay(400)
        busy = true
        val q = query.trim()
        hits = withContext(Dispatchers.IO) {
            val docs = app.db.docs().filter { only == 0L || it.id == only }.associateBy { it.id }
            val found = mutableListOf<Hit>()
            fun snippet(s: String): String {
                val i = s.indexOf(q, ignoreCase = true)
                return s.substring((i - 40).coerceAtLeast(0), (i + q.length + 60).coerceAtMost(s.length)).replace('\n', ' ')
            }
            if (filter == "All" || filter == "Text") for (d in docs.values) {
                var pages = app.db.cachedText(d.id)
                if (pages.isEmpty()) runCatching { pageTexts(File(pdfDir(context), d.file)) }.onSuccess {
                    app.db.cacheText(d.id, it)
                    pages = it.indices.associateWith { i -> it[i] }
                }
                pages.toSortedMap().forEach { (page, s) ->
                    if (found.size < 200 && s.contains(q, true)) found += Hit(d.id, page, d.name, snippet(s))
                }
            }
            if (filter == "All" || filter == "Highlights") app.db.marks().forEach { m ->
                val s = m.text + " " + m.comment
                if (m.doc in docs && s.contains(q, true)) found += Hit(m.doc, m.page, if (m.type == "replace") "Edited text" else "Highlight", snippet(s))
            }
            if (filter == "All" || filter == "Notes") app.db.notes()
                .filter { only == 0L || it.doc == only }
                .forEach { n ->
                    val s = n.title + " " + n.body
                    if (s.contains(q, true)) found += Hit(n.doc, n.page, "Note", snippet(s), n.id)
                }
            found
        }
        busy = false
    }

    Screen("Search", onBack = app::back) {
        Field(query, "Search text, notes and highlights", { query = it })
        Chips(listOf("All", "Text", "Notes", "Highlights"), filter) { filter = it }
        if (busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); Muted("Reading PDFs. The first search takes longer.") }
        else if (query.trim().length >= 2) Muted("${hits.size} results")
        hits.forEach { h ->
            Box8(onClick = { app.go(if (h.note != 0L) Route.NoteEdit(h.note) else Route.Reader(h.doc, h.page)) }) {
                Muted("${h.where}, page ${h.page + 1}")
                Text(marked(h.text, query.trim()))
            }
        }
    }
}

private fun marked(text: String, query: String): AnnotatedString = buildAnnotatedString {
    var from = 0
    while (query.isNotEmpty()) {
        val i = text.indexOf(query, from, ignoreCase = true)
        if (i < 0) break
        append(text.substring(from, i))
        withStyle(SpanStyle(background = Color.Yellow, color = Color.Black)) { append(text.substring(i, i + query.length)) }
        from = i + query.length
    }
    append(text.substring(from))
}
