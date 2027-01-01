package com.piash.motionpdf

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** What the "new file" button says for each type. */
fun newLabel(kind: Kind) = when (kind) {
    Kind.Word -> "New Word document"
    Kind.Excel -> "New Excel sheet"
    Kind.Ppt -> "New presentation"
    else -> "New PDF file"
}

/** Makes an empty file of one type, adds it to the library and opens it for typing. */
fun createFile(app: AppState, context: Context, kind: Kind, name: String) {
    val title = name.ifBlank { "New document" }
    if (kind == Kind.Word) return createWord(app, context, title)
    runCatching {
        val extension = if (kind == Kind.Excel) "xlsx" else if (kind == Kind.Ppt) "pptx" else "pdf"
        val file = File(pdfDir(context), "${UUID.randomUUID()}.$extension")
        if (kind == Kind.Pdf) PDDocument().use {
            it.addPage(PDPage(PDRectangle.A4))
            it.save(file)
        } else context.assets.open("blank.$extension").use { input -> file.outputStream().use { input.copyTo(it) } }
        val id = addDocument(app.db, title, file, 1)
        app.changed()
        app.go(if (kind == Kind.Excel) Route.SheetEdit(id) else if (kind == Kind.Ppt) Route.SlidesEdit(id) else Route.Reader(id))
    }.onFailure { toast(context, "Could not create the file: ${it.message}") }
}

@Composable
fun NewFile(app: AppState, kind: Kind, onDismiss: () -> Unit) {
    val context = LocalContext.current
    Ask(newLabel(kind), listOf("Name"), onDismiss = onDismiss) { createFile(app, context, kind, it[0]) }
}

/** Saving, saving a copy and asking before unsaved typing is lost. */
private class Editing(val dirty: Boolean, val busy: Boolean, val save: (copy: Boolean) -> Unit, val back: () -> Unit)

@Composable
private fun editing(app: AppState, d: Doc, dirty: Boolean, write: (File) -> Int, saved: () -> Unit): Editing {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    val back: () -> Unit = {
        if (dirty) {
            leaving = true
        } else {
            app.back()
        }
    }
    BackHandler(dirty) { leaving = true }
    if (leaving) Confirm("Leave without saving?", "Your changes to ${d.name} will be lost.", "Discard", { leaving = false }) { app.back() }
    return Editing(dirty, busy, { copy ->
        if (!busy) {
            busy = true
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        if (copy) {
                            val file = File(pdfDir(context), "${UUID.randomUUID()}.${d.extension}")
                            val pages = write(file)
                            addDocument(app.db, "${d.name} copy", file, pages, d.subject, d.folder)
                        } else {
                            val pages = write(File(pdfDir(context), d.file))
                            app.db.update("docs", d.id, "pages" to pages)
                            fileChanged(context, app, d.id)
                        }
                    }
                }.onSuccess {
                    if (!copy) saved()
                    app.changed()
                    toast(context, if (copy) "Copy added to your library" else "Saved")
                }.onFailure { toast(context, "Could not save: ${it.message}") }
                busy = false
            }
        }
    }, back)
}

@Composable
private fun <T> load(app: AppState, d: Doc, open: (File) -> T): Result<T>? {
    val context = LocalContext.current
    val result by produceState<Result<T>?>(null, d.id) {
        app.db.update("docs", d.id, "opened" to System.currentTimeMillis())
        value = withContext(Dispatchers.IO) { runCatching { open(File(pdfDir(context), d.file)) } }
    }
    return result
}

@Composable
private fun SaveButtons(edit: Editing) {
    TextButton({ edit.save(false) }, enabled = edit.dirty && !edit.busy) { Text("Save") }
    TextButton({ edit.save(true) }, enabled = !edit.busy) { Text("Save copy") }
}

private val cellWidth = 104.dp

@Composable
fun SheetEditScreen(app: AppState, id: Long) {
    val context = LocalContext.current
    val d = remember { app.db.doc(id) } ?: return
    val opened = load(app, d) { Workbook.open(it) }
    val book = opened?.getOrNull()
    var sheet by remember { mutableIntStateOf(0) }
    var at by remember { mutableStateOf(0 to 0) }
    var version by remember { mutableIntStateOf(0) }
    var dirty by remember { mutableStateOf(false) }
    val edit = editing(app, d, dirty, { file ->
        val open = requireNotNull(book)
        synchronized(open) { open.save(file) }
        open.names.size
    }) { dirty = false }

    Screen(d.fileName, onBack = edit.back, scroll = false, actions = { SaveButtons(edit) }) {
        if (book == null) {
            if (opened == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else Panel { Empty("This sheet cannot be edited", opened.exceptionOrNull()?.message ?: "It may be damaged.") }
            return@Screen
        }
        val cells = remember(sheet, version) { runCatching { book.cells(sheet) }.getOrDefault(emptyMap()) }
        val editable = remember(sheet, version, at) { runCatching { book.canEdit(sheet, at.first, at.second) }.getOrDefault(false) }
        val rows = maxOf((cells.keys.maxOfOrNull { it.first } ?: 0) + 20, at.first + 10, 40)
        val columns = maxOf((cells.keys.maxOfOrNull { it.second } ?: 0) + 3, at.second + 2, 8).coerceAtMost(200)

        OutlinedTextField(
            cells[at].orEmpty(),
            {
                // the box keeps one line, so Enter moves to the cell below
                if ('\n' in it) at = at.first + 1 to at.second
                else {
                    runCatching { book.set(sheet, at.first, at.second, it) }.onSuccess { version++; dirty = true }
                        .onFailure { e -> toast(context, e.message ?: "This cell cannot be changed") }
                }
            },
            Modifier.fillMaxWidth(), enabled = editable && !edit.busy, maxLines = 2,
            label = { Text("Cell ${columnName(at.second)}${at.first + 1}") },
            supportingText = { Text(if (editable) "Start with = for a formula. Excel works it out when opened there." else "This formula is shared. Change it in Excel.") }
        )
        val line = MaterialTheme.colorScheme.outlineVariant
        Box(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
            LazyColumn(Modifier.width(44.dp + cellWidth * columns)) {
                item {
                    Row {
                        Box(Modifier.size(44.dp, 32.dp))
                        repeat(columns) {
                            Box(Modifier.size(cellWidth, 32.dp).border(0.5.dp, line), Alignment.Center) { Text(columnName(it), fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                        }
                    }
                }
                items(rows) { r ->
                    Row {
                        Box(Modifier.size(44.dp, 40.dp).border(0.5.dp, line), Alignment.Center) { Text("${r + 1}", fontSize = 12.sp) }
                        repeat(columns) { c ->
                            val here = at == r to c
                            Box(
                                Modifier.size(cellWidth, 40.dp)
                                    .background(if (here) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface)
                                    .border(if (here) 2.dp else 0.5.dp, if (here) MaterialTheme.colorScheme.primary else line)
                                    .clickable { at = r to c }.padding(horizontal = 6.dp),
                                Alignment.CenterStart
                            ) { Text(cells[r to c].orEmpty(), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                }
            }
        }
        if (book.names.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            book.names.forEachIndexed { i, name ->
                FilterChip(i == sheet, { sheet = i; at = 0 to 0 }, { Text(name) })
            }
        }
    }
}

@Composable
fun SlidesEditScreen(app: AppState, id: Long) {
    val context = LocalContext.current
    val d = remember { app.db.doc(id) } ?: return
    val opened = load(app, d) { Deck.open(it) }
    val deck = opened?.getOrNull()
    var version by remember { mutableIntStateOf(0) }
    var dirty by remember { mutableStateOf(false) }
    var removing by remember { mutableIntStateOf(-1) }
    val edit = editing(app, d, dirty, { file ->
        val open = requireNotNull(deck)
        synchronized(open) { open.save(file) }
        open.size
    }) { dirty = false }
    fun change(act: () -> Unit) {
        runCatching(act).onSuccess { version++; dirty = true }.onFailure { toast(context, it.message ?: "That did not work") }
    }

    Screen(d.fileName, onBack = edit.back, scroll = false, actions = { SaveButtons(edit) }) {
        if (deck == null) {
            if (opened == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else Panel { Empty("These slides cannot be edited", opened.exceptionOrNull()?.message ?: "The file may be damaged.") }
            return@Screen
        }
        val slides = remember(version) { runCatching { (0 until deck.size).map { deck.texts(it) } }.getOrDefault(emptyList()) }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(slides.size) { i ->
                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Slide ${i + 1}", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                        TextButton({ change { deck.add(i) } }, enabled = !edit.busy) { Text("Add after") }
                        TextButton({ removing = i }, enabled = slides.size > 1 && !edit.busy) { Text("Delete") }
                    }
                    slides[i].forEachIndexed { box, text ->
                        OutlinedTextField(
                            text.text, { new -> change { deck.setText(i, box, new) } }, Modifier.fillMaxWidth().padding(bottom = 8.dp),
                            enabled = !edit.busy, label = { Text(if (text.title) "Title" else "Text") }, minLines = if (text.title) 1 else 3
                        )
                    }
                    if (slides[i].isEmpty()) Muted("This slide has no text boxes", Modifier.padding(bottom = 8.dp))
                }
            }
        }
        if (removing >= 0) {
            // kept here because the dialog clears "removing" before the delete runs
            val slide = removing
            Confirm("Delete slide ${slide + 1}?", "It is removed when you save.", "Delete", { removing = -1 }) { change { deck.delete(slide) } }
        }
    }
}
