package com.piash.motionpdf

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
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
                Text(n.body, maxLines = 2)
            }
        }
    }
}

@Composable
fun NoteEditor(app: AppState, route: Route.NoteEdit) {
    val note = remember { app.db.notes().firstOrNull { it.id == route.note } }
    var id by remember { mutableLongStateOf(route.note) }
    var title by remember { mutableStateOf(note?.title ?: "") }
    var body by remember { mutableStateOf(TextFieldValue(note?.body ?: "")) }
    var deleting by remember { mutableStateOf(false) }
    var deleted by remember { mutableStateOf(false) }
    val doc = note?.doc ?: route.doc
    val page = note?.page ?: route.page

    fun save() {
        if (deleted || (title.isBlank() && body.text.isBlank())) return
        val now = System.currentTimeMillis()
        if (id == 0L) id = app.db.insert("notes", "doc" to doc, "page" to page, "title" to title, "body" to body.text, "updated" to now)
        else app.db.update("notes", id, "title" to title, "body" to body.text, "updated" to now)
        app.changed()
    }
    // autosave, so nothing is lost if the app is closed
    LaunchedEffect(title, body.text) {
        delay(1500)
        if (title != (note?.title ?: "") || body.text != (note?.body ?: "")) save()
    }
    DisposableEffect(Unit) { onDispose { if (title != (note?.title ?: "") || body.text != (note?.body ?: "")) save() } }

    fun put(text: String) {
        val at = body.selection
        body = TextFieldValue(body.text.replaceRange(at.min, at.max, text), TextRange(at.min + text.length))
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Box(Modifier.weight(1f)) {
            Screen("Note", onBack = app::back, actions = {
                if (id != 0L) Secondary("Delete") { deleting = true }
                Primary("Done") { app.back() }
            }) {
                val source = app.db.doc(doc)
                if (source != null) Secondary("${source.name}, page ${page + 1}") { app.go(Route.Reader(doc, page)) }
                Field(title, "Title", { title = it })
                OutlinedTextField(body, { body = it }, Modifier.fillMaxWidth(), label = { Text("Note") }, minLines = 10)
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                "H" to "\n## ", "B" to "**bold**", "I" to "*italic*", "List" to "\n- ", "Check" to "\n☐ ",
                "Table" to "\n| Column | Column |\n| --- | --- |\n|  |  |\n", "Code" to "\n```\n\n```\n"
            ).forEach { (label, text) -> Secondary(label) { put(text) } }
        }
    }
    if (deleting) Confirm("Delete note?", "This cannot be undone.", "Delete", { deleting = false }) {
        deleted = true
        app.db.delete("notes", id)
        app.changed()
        app.back()
    }
}

@Composable
private fun Dot(color: Color) = Box(Modifier.size(10.dp).clip(CircleShape).background(color))

@Composable
fun BookmarksScreen(app: AppState) {
    val bookmarks = remember(app.version) { app.db.bookmarks() }
    val docs = remember(app.version) { app.db.docs().associateBy { it.id } }
    var editing by remember { mutableStateOf<Bookmark?>(null) }
    Screen("Bookmarks", onBack = app::back) {
        if (bookmarks.isEmpty()) Empty("No bookmarks", "Tap the bookmark icon while reading.")
        bookmarks.forEach { b ->
            val doc = docs[b.doc] ?: return@forEach
            Box8 {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Dot(cover(doc.id))
                    Heading(b.title)
                }
                Muted("${doc.name}, page ${b.page + 1}")
                if (b.note.isNotEmpty()) Text(b.note)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Secondary("Go to page") { app.go(Route.Reader(b.doc, b.page)) }
                    Secondary("Edit") { editing = b }
                    Secondary("Remove") { app.db.delete("bookmarks", b.id); app.changed() }
                }
            }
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
    var commenting by remember { mutableStateOf<Mark?>(null) }
    var carding by remember { mutableStateOf<Mark?>(null) }
    Screen("Highlights", onBack = app::back) {
        if (marks.isEmpty()) Empty("No highlights", "Choose the highlight tool while reading and drag over a line.")
        else Chips(listOf("By document", "By colour"), by) { by = it }
        val sorted = if (by == "By colour") marks.sortedBy { highlightColors.indexOf(it.color) } else marks
        var lastDoc = 0L
        sorted.forEach { m ->
            val doc = docs[m.doc] ?: return@forEach
            if (by == "By document" && doc.id != lastDoc) {
                Heading(doc.name)
                lastDoc = doc.id
            }
            Box8 {
                Text(m.text.ifEmpty { "Marked area on page ${m.page + 1}" }, Modifier.background(Color(m.color)).padding(2.dp), color = Color(0xFF0F172A))
                if (by == "By colour") Muted(doc.name)
                Muted(if (m.comment.isEmpty()) "No comment yet" else "My comment: ${m.comment}")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Secondary("Comment") { commenting = m }
                    Secondary("Open page ${m.page + 1}") { app.go(Route.Reader(m.doc, m.page)) }
                    Secondary("Flashcard") { carding = m }
                }
            }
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
            if (filter == "All" || filter == "Notes") app.db.notes()
                .filter { only == 0L || it.doc == only }
                .forEach { n ->
                    val s = n.title + " " + n.body
                    if (s.contains(q, true)) found += Hit(n.doc, n.page, "Note", snippet(s), n.id)
                }
            if (filter == "All" || filter == "Highlights") app.db.marks().forEach { m ->
                val s = m.text + " " + m.comment
                if (m.doc in docs && s.contains(q, true)) found += Hit(m.doc, m.page, "Highlight", snippet(s))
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
            found
        }
        busy = false
    }

    Screen("Search", onBack = app::back) {
        Field(query, "Search text, notes and highlights", { query = it })
        Chips(listOf("All", "Text", "Notes", "Highlights"), filter) { filter = it }
        if (busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); Muted("Reading PDFs. The first search takes longer.") }
        else if (query.trim().length >= 2) Muted("${hits.size} results. Scanned pages cannot be searched.")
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
        withStyle(SpanStyle(background = Color.Yellow, color = Color.Black, fontWeight = FontWeight.Bold)) {
            append(text.substring(i, i + query.length))
        }
        from = i + query.length
    }
    append(text.substring(from))
}
