package com.piash.motionpdf

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private fun openElsewhere(context: Context, d: Doc) {
    runCatching {
        val folder = File(context.cacheDir, "share").apply { deleteRecursively(); mkdirs() }
        val target = File(folder, "document.${d.extension}")
        File(pdfDir(context), d.file).copyTo(target)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", target)
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mimeOf(d.extension)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        view.clipData = ClipData.newRawUri("", uri)
        context.startActivity(Intent.createChooser(view, "Open with"))
    }.onFailure { toast(context, "No other app can open this file") }
}

/** Reads Word, Excel, PowerPoint and picture files. It shows their content, not their exact layout. */
@Composable
fun ViewerScreen(app: AppState, id: Long) {
    val context = LocalContext.current
    val d = remember(app.version) { app.db.doc(id) } ?: return
    val file = File(pdfDir(context), d.file)
    var menu by remember { mutableStateOf(false) }
    LaunchedEffect(id) { app.db.update("docs", id, "opened" to System.currentTimeMillis()) }
    val content by produceState<Result<Any>?>(null, d.file) {
        value = withContext(Dispatchers.IO) {
            runCatching<Any> {
                when (d.kind) {
                    Kind.Word -> readDocx(file)
                    Kind.Excel -> readXlsx(file)
                    Kind.Ppt -> readPptx(file)
                    else -> {
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(file.path, bounds)
                        val options = BitmapFactory.Options().apply {
                            inSampleSize = (maxOf(bounds.outWidth, bounds.outHeight) / 2400).coerceAtLeast(1)
                        }
                        requireNotNull(BitmapFactory.decodeFile(file.path, options))
                    }
                }
            }
        }
    }
    Screen(d.fileName, onBack = app::back, scroll = false, actions = {
        if (d.kind == Kind.Word) RoundButton(Icons.edit, "Edit") { app.go(Route.WordEdit(id)) }
        if (d.kind == Kind.Excel) RoundButton(Icons.edit, "Edit") { app.go(Route.SheetEdit(id)) }
        if (d.kind == Kind.Ppt) RoundButton(Icons.edit, "Edit") { app.go(Route.SlidesEdit(id)) }
        Box {
            RoundButton(Icons.more, "More") { menu = true }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text(t("Share")) }, { menu = false; shareDocs(app, context, listOf(d)) })
                DropdownMenuItem({ Text(t("Open with another app")) }, { menu = false; openElsewhere(context, d) })
                DropdownMenuItem({ Text(t("Convert to PDF")) }, {
                    menu = false
                    app.go(Route.Convert(if (d.kind == Kind.Image) "image" else d.kind.name, d.id))
                })
                DropdownMenuItem({ Text(t("Properties")) }, { menu = false; app.go(Route.Details(d.id)) })
            }
        }
    }) {
        val result = content
        val value = result?.getOrNull()
        @Suppress("UNCHECKED_CAST")
        when {
            result == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            value == null -> Panel { Empty("This file could not be opened", "It may be damaged or password protected.", "Open with another app") { openElsewhere(context, d) } }
            d.kind == Kind.Word -> WordView(value as List<Block>)
            d.kind == Kind.Excel -> ExcelView(value as List<Sheet>)
            d.kind == Kind.Ppt -> SlidesView(value as List<Slide>)
            else -> Zoomable((value as android.graphics.Bitmap).asImageBitmap())
        }
    }
}

@Composable
private fun ColumnScope.Zoomable(image: androidx.compose.ui.graphics.ImageBitmap) {
    var zoom by remember { mutableFloatStateOf(1f) }
    var x by remember { mutableFloatStateOf(0f) }
    var y by remember { mutableFloatStateOf(0f) }
    Box(
        Modifier.weight(1f).fillMaxWidth().pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                do {
                    val event = awaitPointerEvent()
                    zoom = (zoom * event.calculateZoom()).coerceIn(1f, 5f)
                    val pan = event.calculatePan()
                    x = if (zoom == 1f) 0f else x + pan.x
                    y = if (zoom == 1f) 0f else y + pan.y
                } while (event.changes.any { it.pressed })
            }
        }
    ) {
        Image(image, null, Modifier.fillMaxSize().graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = x, translationY = y))
    }
}

@Composable
private fun ColumnScope.WordView(blocks: List<Block>) {
    var query by remember { mutableStateOf<String?>(null) }
    var size by remember { mutableIntStateOf(15) }
    var outline by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var found by remember { mutableIntStateOf(-1) }
    fun next() {
        val q = query.orEmpty()
        if (q.isBlank()) return
        val at = (1..blocks.size).map { (found + it) % blocks.size }.firstOrNull { blocks[it].text.contains(q, true) }
        if (at != null) {
            found = at
            scope.launch { list.scrollToItem(at) }
        }
    }
    query?.let { q ->
        Field(q, t("Search"), { query = it; found = -1 })
        Muted("${blocks.count { q.isNotBlank() && it.text.contains(q, true) }} ${t("results for")} “$q”")
        Secondary("Next result") { next() }
    }
    Surface(Modifier.weight(1f).fillMaxWidth(), shape = RoundedCornerShape(22.dp), color = Color.White) {
        LazyColumn(Modifier.padding(horizontal = 18.dp), state = list) {
            items(blocks.size) { i ->
                val b = blocks[i]
                val mark = if (query?.isNotBlank() == true && b.text.contains(query!!, true)) Color(0x66FDE047) else Color.Transparent
                val cells = b.cells
                if (cells != null) Row(Modifier.fillMaxWidth().background(mark)) {
                    cells.forEach {
                        Text(it, Modifier.weight(1f).border(0.5.dp, Color(0xFFCBD5E1)).padding(6.dp), color = Color.Black, fontSize = (size - 2).sp)
                    }
                } else Text(
                    b.text, Modifier.fillMaxWidth().background(mark).padding(vertical = 4.dp), color = Color.Black,
                    fontSize = (if (b.heading) size + 5 else size).sp, lineHeight = ((if (b.heading) size + 5 else size) * 1.5f).sp,
                    fontWeight = if (b.heading) FontWeight.Bold else FontWeight.Normal
                )
            }
        }
    }
    Row(Modifier.padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Secondary("Search", Modifier.weight(1f)) { query = if (query == null) "" else null; found = -1 }
        Secondary("Zoom", Modifier.weight(1f)) { size = if (size >= 23) 13 else size + 2 }
        Secondary("Outline", Modifier.weight(1f)) { outline = true }
    }
    if (outline) {
        val heads = blocks.indices.filter { blocks[it].heading && blocks[it].text.isNotBlank() }
        AlertDialog(
            onDismissRequest = { outline = false }, title = { Text(t("Outline")) },
            confirmButton = { TextButton({ outline = false }) { Text(t("Close")) } },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (heads.isEmpty()) Text(t("This document has no headings."))
                    heads.forEach { i -> Setting(blocks[i].text.take(60)) { outline = false; scope.launch { list.scrollToItem(i) } } }
                }
            }
        )
    }
}

@Composable
private fun ColumnScope.ExcelView(sheets: List<Sheet>) {
    var current by remember { mutableIntStateOf(0) }
    var zoom by remember { mutableFloatStateOf(1f) }
    val sheet = sheets.getOrNull(current) ?: return Muted("This workbook has no sheets.")
    val columns = (sheet.rows.maxOfOrNull { it.size } ?: 0).coerceIn(3, 60)
    val cell = 100.dp * zoom
    val number = 40.dp * zoom

    @Composable
    fun Cell(text: String, width: androidx.compose.ui.unit.Dp, head: Boolean) {
        Text(
            text, Modifier.width(width).height(34.dp * zoom).background(if (head) Color(0xFFDCEBEC) else Color.White)
                .border(0.5.dp, Color(0xFFCBD5E1)).padding(horizontal = 6.dp, vertical = 6.dp * zoom),
            color = Color.Black, fontSize = (13 * zoom).sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            fontWeight = if (head) FontWeight.Bold else FontWeight.Normal,
            textAlign = if (head) TextAlign.Center else TextAlign.Start
        )
    }
    var opened by remember { mutableStateOf("") }
    Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color.White)) {
        Box(Modifier.horizontalScroll(rememberScrollState())) {
            LazyColumn(Modifier.width(number + cell * columns)) {
                item { Row { Cell("", number, true); repeat(columns) { Cell(columnName(it), cell, true) } } }
                items(sheet.rows.size) { r ->
                    Row {
                        Cell("${r + 1}", number, true)
                        repeat(columns) { c ->
                            val value = sheet.rows[r].getOrElse(c) { "" }
                            Box(Modifier.clickable(enabled = value.isNotEmpty()) { opened = value }) { Cell(value, cell, false) }
                        }
                    }
                }
            }
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        sheets.forEachIndexed { i, s ->
            if (i == current) Primary(s.name) { current = i } else Secondary(s.name) { current = i }
        }
        Secondary("Zoom") { zoom = if (zoom >= 1.6f) 0.8f else zoom + 0.2f }
    }
    if (opened.isNotEmpty()) AlertDialog(
        onDismissRequest = { opened = "" }, text = { Text(opened) },
        confirmButton = { TextButton({ opened = "" }) { Text(t("Close")) } }
    )
}

@Composable
private fun SlideCard(slide: Slide, modifier: Modifier) {
    Surface(modifier, shape = RoundedCornerShape(16.dp), color = Color(0xFF0E2F33)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(slide.title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            slide.lines.forEach { Text("•  $it", color = Color(0xFFD7F0F2)) }
        }
    }
}

@Composable
private fun ColumnScope.SlidesView(slides: List<Slide>) {
    var current by remember { mutableIntStateOf(0) }
    var showing by remember { mutableStateOf(false) }
    if (slides.isEmpty()) return Muted("This presentation has no slides.")
    SlideCard(slides[current], Modifier.fillMaxWidth().aspectRatio(1.6f))
    Muted("Slide ${current + 1} of ${slides.size}")
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(slides.size) { i ->
            Surface(
                Modifier.size(110.dp, 72.dp).clip(RoundedCornerShape(12.dp)).clickable { current = i },
                shape = RoundedCornerShape(12.dp),
                color = if (i == current) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface
            ) {
                Column(Modifier.padding(8.dp)) {
                    Text("Slide ${i + 1}", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Text(slides[i].title, fontSize = 10.sp, maxLines = 2)
                }
            }
        }
    }
    Spacer(Modifier.weight(1f))
    Primary("Start presentation", Modifier.fillMaxWidth().padding(bottom = 8.dp)) { showing = true }
    if (showing) Dialog({ showing = false }, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Color.Black).padding(12.dp), verticalArrangement = Arrangement.Center) {
            Box(Modifier.clickable { if (current < slides.size - 1) current++ else showing = false }) {
                SlideCard(slides[current], Modifier.fillMaxWidth().aspectRatio(1.6f))
            }
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                TextButton({ if (current > 0) current-- }) { Text(t("Previous"), color = Color.White) }
                Text("${current + 1} / ${slides.size}", color = Color.White)
                TextButton({ showing = false }) { Text(t("Exit"), color = Color.White) }
            }
        }
    }
}
