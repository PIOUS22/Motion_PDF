package com.piash.motionpdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** Draws typed text with Android, which handles Bangla and other scripts. */
private fun textBitmap(m: Mark): Bitmap? {
    if (m.text.isBlank()) return null
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 48f
        color = m.color
        if (m.width < 0f) typeface = android.graphics.Typeface.DEFAULT_BOLD
    }
    val lines = m.text.lines()
    val metrics = paint.fontMetrics
    val line = metrics.descent - metrics.ascent
    val width = lines.maxOf { paint.measureText(it) }.toInt() + 2
    val bitmap = Bitmap.createBitmap(width, (line * lines.size).toInt() + 2, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    lines.forEachIndexed { i, text -> canvas.drawText(text, 0f, i * line - metrics.ascent, paint) }
    return bitmap
}

/** Writes the document with its marks drawn into the pages. */
fun writeMarked(context: Context, app: AppState, doc: Doc, out: java.io.OutputStream) {
    val source = File(pdfDir(context), doc.file)
    val pages = Pdf(source)
    try {
        exportPdf(source, app.db.marks(doc.id), out) { pdf, mark ->
            val picture = if (mark.type == "replace") patchBitmap(mark, pages.ratio(mark.page)) else textBitmap(mark)
            picture?.let { LosslessFactory.createFromImage(pdf, it) }
        }
    } finally {
        pages.close()
    }
}

private fun exportTo(context: Context, app: AppState, doc: Doc, target: Uri) {
    val temp = File(context.cacheDir, "export.pdf")
    try {
        temp.outputStream().use { writeMarked(context, app, doc, it) }
        context.contentResolver.openOutputStream(target, "wt")!!.use { out -> temp.inputStream().use { it.copyTo(out) } }
    } finally {
        temp.delete()
    }
}

private fun newUid() = UUID.randomUUID().toString().replace("-", "")

/** Tells search and cloud sync that the PDF behind a document is different now. */
fun fileChanged(context: Context, app: AppState, id: Long) {
    val db = app.db
    val doc = db.doc(id) ?: return
    val now = System.currentTimeMillis()
    val old = db.uid("docs", id)
    if (old.isNotEmpty()) {
        db.setTombstone("doc", old, now)
        db.setDocUid(id, newUid())
    }
    db.update("docs", id, "size" to File(pdfDir(context), doc.file).length(), "updated" to now)
    db.marks(id).forEach { db.update("marks", it.id, "updated" to now) }
    db.bookmarks().filter { it.doc == id }.forEach { db.update("bookmarks", it.id, "updated" to now) }
    db.clearText(id)
}

/** Text drawn by Android, which shapes Bangla correctly. */
private fun drawnText(
    pdf: com.tom_roush.pdfbox.pdmodel.PDDocument, text: String, color: Int, bold: Boolean, italic: Boolean, serif: Boolean
): Drawn {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 100f
        if (italic) textSkewX = -0.2f
        this.color = color or (0xFF shl 24)
        typeface = android.graphics.Typeface.create(
            if (serif) android.graphics.Typeface.SERIF else android.graphics.Typeface.SANS_SERIF,
            if (bold) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL
        )
    }
    val metrics = paint.fontMetrics
    val bitmap = Bitmap.createBitmap(
        paint.measureText(text).toInt().coerceAtLeast(1), (metrics.descent - metrics.ascent).toInt() + 1, Bitmap.Config.ARGB_8888
    )
    Canvas(bitmap).drawText(text, 0f, -metrics.ascent, paint)
    return Drawn(LosslessFactory.createFromImage(pdf, bitmap), bitmap.width / 100f, -metrics.ascent / 100f, metrics.descent / 100f)
}

/**
 * Changes the words in the PDF itself. edit holds the page, the boxes, the new text, the colour
 * and style says how the new words should look. Returns NothingFound if the page has no
 * letters there.
 */
fun editPdfText(context: Context, app: AppState, doc: Doc, history: History, edit: Mark, style: EditStyle): Rewrite {
    val file = File(pdfDir(context), doc.file)
    val folder = File(context.cacheDir, "undo").apply { mkdirs() }
    val before = File(folder, "${UUID.randomUUID()}.pdf")
    val after = File(folder, "${UUID.randomUUID()}.pdf")
    val result = rewriteText(file, after, edit.page, edit.points, edit.text, style, ::drawnText)
    if (result == Rewrite.NothingFound) return result
    Pdf(after).close() // make sure it opens before the old one is replaced
    file.copyTo(before)
    after.copyTo(file, overwrite = true)
    history.changedFile(file, before, after)
    fileChanged(context, app, doc.id)
    return result
}

/**
 * Save: makes the edits part of this PDF. The new file is written and checked first,
 * so a failure leaves the old one as it was.
 */
fun saveIntoDocument(context: Context, app: AppState, doc: Doc) {
    val db = app.db
    val marks = db.marks(doc.id)
    val file = File(pdfDir(context), doc.file)
    val temp = File(pdfDir(context), "${doc.file}.tmp")
    try {
        temp.outputStream().use { writeMarked(context, app, doc, it) }
        Pdf(temp).close()
        check(temp.renameTo(file)) { "The file could not be replaced" }
    } finally {
        temp.delete()
    }
    val now = System.currentTimeMillis()
    val old = db.uid("docs", doc.id)
    val markIds = marks.map { db.uid("marks", it.id) }
    marks.forEach { db.delete("marks", it.id) }
    // other phones still hold the old file, so they must keep these marks
    db.forgetTombstones("highlights", markIds)
    if (old.isNotEmpty()) {
        // the changed file is a new file to cloud sync, and the old one must not come back here
        db.setTombstone("doc", old, now)
        db.setDocUid(doc.id, newUid())
    }
    db.update("docs", doc.id, "size" to file.length(), "updated" to now)
    db.clearText(doc.id)
    db.bookmarks().filter { it.doc == doc.id }.forEach { db.update("bookmarks", it.id, "updated" to now) }
}

/** Save as copy: a second document with the same edits, which can still be changed. */
fun saveCopy(context: Context, app: AppState, doc: Doc): String {
    val db = app.db
    val target = File(pdfDir(context), "${UUID.randomUUID()}.pdf")
    File(pdfDir(context), doc.file).copyTo(target)
    val name = "${doc.name} (copy)"
    val id = db.insert(
        "docs", "name" to name, "file" to target.name, "pages" to doc.pages, "size" to target.length(),
        "subject" to doc.subject, "folder" to doc.folder, "added" to System.currentTimeMillis(), "uid" to newUid()
    )
    db.marks(doc.id).forEach { db.addMark(it.copy(doc = id)) }
    db.bookmarks().filter { it.doc == doc.id }.forEach {
        db.insert("bookmarks", "doc" to id, "page" to it.page, "title" to it.title, "note" to it.note)
    }
    return name
}

/** A button that saves a copy of the PDF with all marks written into it. */
@Composable
fun rememberExport(app: AppState, doc: Doc): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) scope.launch {
            toast(context, "Saving the PDF…")
            withContext(Dispatchers.IO) { runCatching { exportTo(context, app, doc, uri) } }
                .onSuccess { toast(context, "PDF saved") }
                .onFailure { toast(context, "Could not save: ${it.message}") }
        }
    }
    return { save.launch("${doc.name} (edited).pdf") }
}

/** Saves the planned pages as a new document and carries over marks and bookmarks. */
private fun saveAsDocument(context: Context, app: AppState, source: Doc, plan: List<PagePlan>, name: String): Long {
    val original = File(pdfDir(context), source.file)
    val target = File(pdfDir(context), "${UUID.randomUUID()}.pdf")
    try {
        buildPdf(plan, target)
    } catch (e: Exception) {
        target.delete()
        throw e
    }
    val id = app.db.insert(
        "docs", "name" to name, "file" to target.name, "pages" to plan.size, "size" to target.length(),
        "subject" to source.subject, "folder" to source.folder, "added" to System.currentTimeMillis()
    )
    val marks = app.db.marks(source.id).groupBy { it.page }
    val bookmarks = app.db.bookmarks().filter { it.doc == source.id }.groupBy { it.page }
    plan.forEachIndexed { index, item ->
        if (item.file != original) return@forEachIndexed
        marks[item.page].orEmpty().forEach { app.db.addMark(turned(it, item.turn).copy(doc = id, page = index)) }
        bookmarks[item.page].orEmpty().forEach {
            app.db.insert("bookmarks", "doc" to id, "page" to index, "title" to it.title, "note" to it.note)
        }
    }
    return id
}

private data class Item(val key: Int, val plan: PagePlan)

@Composable
fun PagesScreen(app: AppState, id: Long) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val doc = remember { app.db.doc(id) } ?: return
    val original = remember { File(pdfDir(context), doc.file) }
    val pages = remember { mutableStateListOf<Item>().apply { repeat(doc.pages) { add(Item(it, PagePlan(original, it))) } } }
    var nextKey by remember { mutableIntStateOf(doc.pages) }
    var selected by remember { mutableStateOf(setOf<Int>()) }
    var changed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    val readers = remember { HashMap<File, Pdf>() }
    val added = remember { mutableListOf<File>() }
    DisposableEffect(Unit) {
        onDispose {
            readers.values.forEach { it.close() }
            added.forEach { it.delete() }
        }
    }
    fun reader(file: File) = readers.getOrPut(file) { Pdf(file) }

    val merge = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runCatching {
            val copy = File(context.cacheDir, "merge-${UUID.randomUUID()}.pdf")
            added += copy
            context.contentResolver.openInputStream(uri)!!.use { input -> copy.outputStream().use { input.copyTo(it) } }
            repeat(reader(copy).pages) { pages.add(Item(nextKey++, PagePlan(copy, it))) }
            changed = true
        }.onFailure { toast(context, "That PDF could not be added") }
    }

    fun move(step: Int) {
        val order = if (step < 0) pages.indices.toList() else pages.indices.reversed().toList()
        order.forEach { i ->
            val j = i + step
            if (pages[i].key in selected && j in pages.indices && pages[j].key !in selected) {
                pages[i] = pages[j].also { pages[j] = pages[i] }
                changed = true
            }
        }
    }

    fun save(plan: List<PagePlan>, name: String) {
        busy = true
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { saveAsDocument(context, app, doc, plan, name) } }
                .onSuccess {
                    app.changed()
                    app.back()
                    app.go(Route.Details(it))
                    toast(context, "Saved as \"$name\". The original is unchanged")
                }
                .onFailure { toast(context, "Could not save: ${it.message}") }
            busy = false
        }
    }

    Screen("Edit pages", onBack = { if (changed) leaving = true else app.back() }, scroll = false, actions = {
        if (changed && !busy) Primary("Save") { save(pages.map { it.plan }, "${doc.name} (edited)") }
    }) {
        Muted(if (selected.isEmpty()) "Tap pages to select them" else "${selected.size} selected")
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Secondary("Rotate") {
                pages.indices.filter { pages[it].key in selected }.forEach {
                    pages[it] = pages[it].copy(plan = pages[it].plan.copy(turn = (pages[it].plan.turn + 90) % 360))
                    changed = true
                }
            }
            Secondary("Move earlier") { move(-1) }
            Secondary("Move later") { move(1) }
            Secondary("Delete") {
                if (selected.size >= pages.size) toast(context, "A PDF needs at least one page")
                else if (selected.isNotEmpty()) {
                    pages.removeAll { it.key in selected }
                    selected = emptySet()
                    changed = true
                }
            }
            Secondary("Extract") {
                if (selected.isEmpty()) toast(context, "Select the pages to extract")
                else if (!busy) save(pages.filter { it.key in selected }.map { it.plan }, "${doc.name} (extract)")
            }
            Secondary("Add PDF") { merge.launch(arrayOf("application/pdf")) }
            Secondary("Blank page") {
                // goes after the last selected page, or at the end
                val after = pages.indexOfLast { it.key in selected }
                pages.add(if (after < 0) pages.size else after + 1, Item(nextKey++, PagePlan(original, -1)))
                changed = true
            }
            Secondary("Duplicate") {
                if (selected.isEmpty()) toast(context, "Select the pages to duplicate")
                pages.filter { it.key in selected }.forEach { item ->
                    pages.add(pages.indexOf(item) + 1, Item(nextKey++, item.plan))
                    changed = true
                }
            }
        }
        LazyVerticalGrid(
            GridCells.Adaptive(100.dp), Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(pages, key = { it.key }) { item ->
                var thumb by remember { mutableStateOf<Bitmap?>(null) }
                LaunchedEffect(item.plan.file, item.plan.page) {
                    thumb = withContext(Dispatchers.IO) { runCatching { reader(item.plan.file).render(item.plan.page, 220) }.getOrNull() }
                }
                val on = item.key in selected
                Column(
                    Modifier.clickable { selected = if (on) selected - item.key else selected + item.key },
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        Modifier.fillMaxWidth().aspectRatio(1f)
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .border(if (on) 3.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary else Color.Transparent)
                            .padding(6.dp)
                    ) { thumb?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize().rotate(item.plan.turn.toFloat())) } }
                    Muted("${pages.indexOf(item) + 1}")
                }
            }
        }
    }
    if (leaving) Confirm("Discard page changes?", "Your changes have not been saved.", "Discard", { leaving = false }) { app.back() }
}
