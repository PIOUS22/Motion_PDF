package com.piash.motionpdf

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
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
import java.util.UUID

/** A paragraph or table on screen. key stays the same while it is edited. */
private data class WordItem(val key: Int, val part: DocPart)

private var keys = 0
private fun wordItem(part: DocPart) = WordItem(keys++, part)

private val styles = listOf("Normal" to "", "Title" to "Title", "Heading 1" to "Heading1", "Heading 2" to "Heading2")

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

private fun textStyle(look: DocLook): TextStyle {
    val points = when {
        look.size > 0 -> look.size
        look.style == "Title" -> 26
        look.style.startsWith("Heading1") -> 18
        look.style.startsWith("Heading") -> 14
        else -> 11
    }
    val heading = look.style == "Title" || look.style.startsWith("Heading")
    return TextStyle(
        color = Color.Black, fontSize = (points * 1.35f).sp, lineHeight = (points * 1.9f).sp,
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

/** Types into Word files. What is not shown here, such as pictures and headers, is kept when saving. */
@Composable
fun WordEditScreen(app: AppState, id: Long) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val d = remember(app.version) { app.db.doc(id) } ?: return
    var word by remember { mutableStateOf<WordFile?>(null) }
    var failed by remember { mutableStateOf("") }
    val items = remember { mutableStateListOf<WordItem>() }
    var dirty by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var current by remember { mutableIntStateOf(-1) } // the key of the paragraph or table being typed in
    var cell by remember { mutableStateOf(0 to 0) }
    var wanted by remember { mutableIntStateOf(-1) } // the key that should get the keyboard next
    var leaving by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val list = rememberLazyListState()

    suspend fun load() {
        runCatching { withContext(Dispatchers.IO) { WordFile.open(File(pdfDir(context), d.file)) } }
            .onSuccess { opened ->
                word = opened
                items.clear()
                items.addAll(opened.parts.map(::wordItem))
                if (items.isEmpty()) items.add(wordItem(DocPara("")))
                current = -1
                dirty = false
            }
            .onFailure { failed = it.message ?: "It may be damaged or password protected." }
    }
    LaunchedEffect(id) {
        app.db.update("docs", id, "opened" to System.currentTimeMillis())
        load()
    }

    fun save(copy: Boolean, then: () -> Unit = {}) {
        val open = word ?: return
        if (busy) return
        busy = true
        val parts = items.map { it.part }
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    if (copy) {
                        val file = File(pdfDir(context), "${UUID.randomUUID()}.docx")
                        open.save(parts, file)
                        addDocument(app.db, "${d.name} copy", file, 1, d.subject, d.folder)
                    } else {
                        open.save(parts, File(pdfDir(context), d.file))
                        fileChanged(context, app, id)
                    }
                }
            }.onSuccess {
                if (copy) toast(context, "Copy added to your library")
                else {
                    load() // the parts now come from the saved file
                    toast(context, "Saved")
                }
                app.changed()
                then()
            }.onFailure { toast(context, "Could not save: ${it.message}") }
            busy = false
        }
    }

    fun leave() {
        if (dirty) leaving = true else app.back()
    }
    BackHandler(enabled = dirty) { leaving = true }

    fun index() = items.indexOfFirst { it.key == current }
    fun change(at: Int, part: DocPart) {
        items[at] = items[at].copy(part = part)
        dirty = true
    }
    /** Changes the look of the paragraph being typed in. */
    fun dress(how: (DocLook) -> DocLook) {
        val at = index()
        val p = items.getOrNull(at)?.part as? DocPara ?: return toast(context, "Tap a paragraph first")
        change(at, p.copy(look = how(p.look)))
    }
    /** Puts a new part after the one being typed in, or at the end. */
    fun insert(part: DocPart): WordItem {
        val made = wordItem(part)
        val at = index()
        items.add(if (at < 0) items.size else at + 1, made)
        current = made.key
        wanted = made.key
        dirty = true
        return made
    }
    fun table(how: (List<DocRow>, Int, Int) -> List<DocRow>) {
        val at = index()
        val t = items.getOrNull(at)?.part as? DocTable ?: return
        val row = cell.first.coerceIn(0, t.rows.lastIndex)
        val rows = how(t.rows, row, cell.second.coerceIn(0, t.rows[row].cells.lastIndex))
        if (rows.isEmpty() || rows.any { it.cells.isEmpty() }) return toast(context, "A table needs at least one cell")
        change(at, t.copy(rows = rows))
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundButton(Icons.back, "Back", ::leave)
            Text(
                d.fileName, Modifier.weight(1f).padding(horizontal = 8.dp), fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            TextButton({ save(false) }, enabled = dirty && !busy) { Text(t("Save"), fontWeight = FontWeight.Bold) }
            Box {
                IconButton({ menu = true }) { Icon(Icons.more, "More") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text(t("Save as copy")) }, { menu = false; save(true) })
                    DropdownMenuItem({ Text(t("Share")) }, {
                        menu = false
                        if (dirty) toast(context, "Save first, then share") else shareDocs(app, context, listOf(d))
                    })
                    DropdownMenuItem({ Text(t("Convert to PDF")) }, {
                        menu = false
                        if (dirty) toast(context, "Save first, then convert") else app.go(Route.Convert(d.kind.name, d.id))
                    })
                }
            }
        }
        if (busy || (word == null && failed.isEmpty())) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (failed.isNotEmpty()) Empty("This file could not be opened for editing", failed)

        Surface(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp), shape = RoundedCornerShape(12.dp), color = Color.White) {
            LazyColumn(state = list, contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(items.size, key = { items[it].key }) { at ->
                    val entry = items[at]
                    val focus = remember { FocusRequester() }
                    LaunchedEffect(wanted) {
                        if (wanted == entry.key) {
                            runCatching { focus.requestFocus() }
                            wanted = -1
                        }
                    }
                    when (val part = entry.part) {
                        is DocPara -> Box(
                            Modifier.fillMaxWidth().border(1.dp, if (current == entry.key) Color(0x552563EB) else Color(0x14000000)).padding(4.dp)
                        ) {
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
                                        change(now, p.copy(text = typed.substring(0, cut)))
                                        val heading = p.look.style.startsWith("Heading") || p.look.style == "Title"
                                        insert(DocPara(typed.substring(cut + 1), if (heading) DocLook() else p.look))
                                    } else change(now, p.copy(text = typed))
                                },
                                Modifier.fillMaxWidth().focusRequester(focus).onFocusChanged { if (it.isFocused) current = entry.key },
                                textStyle = textStyle(part.look)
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
                                                change(now, t.copy(rows = t.rows.mapIndexed { i, line ->
                                                    if (i != r) line
                                                    else line.copy(cells = line.cells.mapIndexed { j, old -> if (j == c) old.copy(text = typed) else old })
                                                }))
                                            },
                                            Modifier.weight(1f).fillMaxHeight()
                                                .border(1.dp, if (current == entry.key && cell == r to c) Color(0xFF2563EB) else Color(0xFF94A3B8))
                                                .padding(6.dp)
                                                .then(if (r == 0 && c == 0) Modifier.focusRequester(focus) else Modifier)
                                                .onFocusChanged { if (it.isFocused) { current = entry.key; cell = r to c } },
                                            textStyle = TextStyle(color = Color.Black, fontSize = 14.sp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        val part = items.getOrNull(index())?.part
        val look = (part as? DocPara)?.look
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            @Composable
            fun Tool(label: String, on: Boolean = false, click: () -> Unit) {
                TextButton(
                    click,
                    colors = ButtonDefaults.textButtonColors(
                        containerColor = if (on) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
                    )
                ) { Text(label, fontWeight = FontWeight.SemiBold) }
            }
            Tool("+ Paragraph") { insert(DocPara("")) }
            Tool("+ Table") { adding = true }
            if (part is DocTable) {
                Tool("+ Row") {
                    table { rows, r, _ -> rows.toMutableList().apply { add(r + 1, DocRow(rows[r].cells.map { DocCell("") })) } }
                }
                Tool("+ Column") {
                    table { rows, _, c -> rows.map { it.copy(cells = it.cells.toMutableList().apply { add(minOf(c + 1, size), DocCell("")) }) } }
                }
                Tool("− Row") { table { rows, r, _ -> rows.filterIndexed { i, _ -> i != r } } }
                Tool("− Column") { table { rows, _, c -> rows.map { it.copy(cells = it.cells.filterIndexed { i, _ -> i != c }) } } }
            } else {
                Tool("B", look?.bold == true) { dress { it.copy(bold = !it.bold) } }
                Tool("I", look?.italic == true) { dress { it.copy(italic = !it.italic) } }
                Tool("U", look?.underline == true) { dress { it.copy(underline = !it.underline) } }
                Tool("A−") { dress { it.copy(size = ((if (it.size == 0) 11 else it.size) - 1).coerceAtLeast(6)) } }
                Tool("A+") { dress { it.copy(size = ((if (it.size == 0) 11 else it.size) + 1).coerceAtMost(72)) } }
                Tool("Left", look?.align == "left") { dress { it.copy(align = "left") } }
                Tool("Center", look?.align == "center") { dress { it.copy(align = "center") } }
                Tool("Right", look?.align == "right") { dress { it.copy(align = "right") } }
                styles.forEach { (label, style) ->
                    Tool(label, look != null && look.style == style) { dress { it.copy(style = style, size = 0) } }
                }
            }
            Tool("Delete") {
                val at = index()
                if (at < 0) toast(context, "Tap what you want to delete first")
                else {
                    items.removeAt(at)
                    current = -1
                    if (items.isEmpty()) items.add(wordItem(DocPara("")))
                    dirty = true
                }
            }
        }
    }

    if (adding) Ask("New table", listOf("Rows", "Columns"), listOf("3", "3"), onDismiss = { adding = false }) {
        val rows = it[0].toIntOrNull()?.coerceIn(1, 50)
        val columns = it[1].toIntOrNull()?.coerceIn(1, 8)
        if (rows == null || columns == null) toast(context, "Type numbers for rows and columns")
        else {
            cell = 0 to 0
            insert(DocTable(List(rows) { DocRow(List(columns) { DocCell("") }) }))
        }
    }
    if (leaving) AlertDialog(
        onDismissRequest = { leaving = false }, title = { Text("Save your changes?") },
        confirmButton = { TextButton({ leaving = false; save(false) { app.back() } }) { Text("Save") } },
        dismissButton = {
            Row {
                TextButton({ leaving = false }) { Text("Cancel") }
                TextButton({ leaving = false; dirty = false; app.back() }) { Text("Discard") }
            }
        }
    )
}
