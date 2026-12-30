package com.piash.motionpdf

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The Tools tab. */
@Composable
fun HubScreen(app: AppState) {
    var picking by remember { mutableStateOf("") }
    val tools = listOf<Pair<String, Kind>>(
        "Scan document" to Kind.Image, "OCR text" to Kind.All, "Merge PDF" to Kind.Pdf, "Split PDF" to Kind.Pdf,
        "Compress PDF" to Kind.Pdf, "Protect PDF" to Kind.Pdf, "Image to PDF" to Kind.Image, "PDF to Word" to Kind.Word,
        "PDF to Image" to Kind.Image, "Signature" to Kind.Word, "Manage pages" to Kind.Pdf, "Convert" to Kind.Excel
    )
    Screen("Tools") {
        tools.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { (label, kind) ->
                    Box8(Modifier.weight(1f), onClick = {
                        when (label) {
                            "Scan document" -> app.go(Route.Scan)
                            "Merge PDF" -> app.go(Route.Merge)
                            "Image to PDF" -> app.go(Route.Convert("image"))
                            "PDF to Word" -> app.go(Route.Convert("word"))
                            "PDF to Image" -> app.go(Route.Convert("pictures"))
                            "Convert" -> app.go(Route.Convert())
                            else -> picking = label
                        }
                    }) {
                        FileIcon(kind, 30.dp)
                        Text(t(label), fontWeight = FontWeight.SemiBold, minLines = 2)
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        Spacer(Modifier.height(8.dp))
    }
    if (picking.isNotEmpty()) {
        val what = picking
        ChoosePdf(app, { picking = "" }) { d ->
            when (what) {
                "OCR text" -> app.go(Route.Ocr(d.id))
                "Protect PDF" -> app.go(Route.Protect(d.id))
                "Signature" -> app.go(Route.Sign(d.id, d.lastPage))
                "Manage pages" -> app.go(Route.Pages(d.id))
                else -> app.go(Route.Tools(d.id)) // split and compress
            }
        }
    }
}

@Composable
private fun ChoosePdf(app: AppState, onDismiss: () -> Unit, onPick: (Doc) -> Unit) {
    val docs = remember(app.version) { app.db.docs().filter { it.kind == Kind.Pdf } }
    val add = rememberImport(app, types = arrayOf("application/pdf"))
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(t("Choose a PDF")) },
        confirmButton = { TextButton(add) { Text(t("Add file")) } },
        dismissButton = { TextButton(onDismiss) { Text(t("Cancel")) } },
        text = {
            LazyColumnOf(docs.size) { i -> DocRow(app, docs[i]) { onDismiss(); onPick(docs[i]) } }
            if (docs.isEmpty()) Text(t("Add a PDF first."))
        }
    )
}

@Composable
private fun LazyColumnOf(count: Int, item: @Composable (Int) -> Unit) {
    androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 420.dp)) { items(count) { item(it) } }
}

@Composable
fun MergeScreen(app: AppState) {
    val context = LocalContext.current
    val docs = remember(app.version) { app.db.docs().filter { it.kind == Kind.Pdf } }
    val picked = remember { mutableStateListOf<Long>() }
    var busy by remember { mutableStateOf(false) }
    val add = rememberImport(app, types = arrayOf("application/pdf"))
    Screen("Merge PDF", onBack = app::back) {
        Muted("Tap the files in the order you want them.")
        Secondary("Add file", Modifier.fillMaxWidth(), add)
        Panel {
            if (docs.isEmpty()) Text(t("Add a PDF first."), Modifier.padding(vertical = 16.dp))
            docs.forEach { d ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (d.id in picked) "${picked.indexOf(d.id) + 1}" else "○", Modifier.width(28.dp), fontWeight = FontWeight.Bold)
                    Box(Modifier.weight(1f)) { DocRow(app, d) { if (d.id in picked) picked.remove(d.id) else picked.add(d.id) } }
                }
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Primary("Merge", Modifier.fillMaxWidth(), enabled = picked.size > 1 && !busy) {
            busy = true
            val chosen = picked.mapNotNull { id -> docs.firstOrNull { it.id == id } }
            app.activity.lifecycleScope.launch {
                withContext(Dispatchers.IO) { runCatching { mergeDocs(context, app, chosen) } }
                    .onSuccess { toast(context, "Saved as $it"); app.changed(); app.tab(Route.Library) }
                    .onFailure { toast(context, "Could not merge: ${it.message}") }
                busy = false
            }
        }
    }
}

// ---- convert ----

private class Conversion(val key: String, val label: String, val from: Kind, val to: String, val kind: Kind)

private val conversions = listOf(
    Conversion("image", "Image to PDF", Kind.Image, "pdf", Kind.Image),
    Conversion("pictures", "PDF to Image", Kind.Pdf, "zip", Kind.Pdf),
    Conversion("Word", "Word to PDF", Kind.Word, "pdf", Kind.Word),
    Conversion("Excel", "Excel to PDF", Kind.Excel, "pdf", Kind.Excel),
    Conversion("Ppt", "PPT to PDF", Kind.Ppt, "pdf", Kind.Ppt),
    Conversion("word", "PDF to Word", Kind.Pdf, "docx", Kind.Word),
    Conversion("excel", "PDF to Excel", Kind.Pdf, "xlsx", Kind.Excel),
    Conversion("ppt", "PDF to PPT", Kind.Pdf, "pptx", Kind.Ppt)
)

private data class Options(val page: String, val orientation: String, val margins: String, val quality: String, val compression: String) {
    val size: Pair<Int, Int> get() {
        val (w, h) = if (page == "Letter") 612 to 792 else 595 to 842
        return if (orientation == "Landscape") h to w else w to h
    }
    val margin get() = when (margins) { "None" -> 0; "Wide" -> 72; else -> 36 }
    val pixels get() = when (quality) { "Low" -> 900; "High" -> 2200; else -> 1500 }
    val jpeg get() = when (compression) { "High" -> 60; "Low" -> 95; else -> 82 }
}

private fun squeeze(bitmap: Bitmap, options: Options): Bitmap {
    // passing through JPEG is what makes the chosen compression take effect
    val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, options.jpeg, it) }.toByteArray()
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
}

/** Text, rows and pictures laid on pages by Android, which shapes Bangla correctly. */
private class Pages(val options: Options, landscape: Boolean = false) {
    val pdf = PdfDocument()
    private val width = if (landscape) maxOf(options.size.first, options.size.second) else options.size.first
    private val height = if (landscape) minOf(options.size.first, options.size.second) else options.size.second
    private val left = maxOf(options.margin, 8)
    private var page: PdfDocument.Page? = null
    private var y = 0f
    private var count = 0
    val inner get() = width - 2 * left

    private fun canvas(): Canvas = (page ?: pdf.startPage(PdfDocument.PageInfo.Builder(width, height, ++count).create()).also {
        page = it
        y = left.toFloat()
    }).canvas

    fun end() {
        page?.let { pdf.finishPage(it) }
        page = null
    }

    private fun layout(text: String, paint: TextPaint, space: Int) =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, space.coerceAtLeast(1)).setAlignment(Layout.Alignment.ALIGN_NORMAL).build()

    fun text(text: String, size: Float, bold: Boolean) {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            color = Color.BLACK
            isFakeBoldText = bold
        }
        if (text.isBlank()) { y += size; return }
        val all = layout(text, paint, inner)
        // drawn line by line so a long paragraph can continue on the next page
        for (i in 0 until all.lineCount) {
            val tall = all.getLineBottom(i) - all.getLineTop(i)
            canvas()
            if (y + tall > height - left) end()
            val c = canvas()
            c.save()
            c.translate(left.toFloat(), y - all.getLineTop(i))
            c.clipRect(0, all.getLineTop(i), inner, all.getLineBottom(i))
            all.draw(c)
            c.restore()
            y += tall
        }
        y += size * 0.4f
    }

    fun row(cells: List<String>, columns: Int) {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 9f; color = Color.BLACK }
        val line = Paint().apply { style = Paint.Style.STROKE; color = Color.GRAY; strokeWidth = 0.5f }
        val cell = inner.toFloat() / columns
        val layouts = (0 until columns).map { layout(cells.getOrElse(it) { "" }.take(300), paint, cell.toInt() - 6) }
        val tall = (layouts.maxOf { it.height } + 6).coerceAtMost(height - 2 * left)
        canvas()
        if (y + tall > height - left) end()
        val c = canvas()
        layouts.forEachIndexed { i, l ->
            val x = left + i * cell
            c.drawRect(x, y, x + cell, y + tall, line)
            c.save()
            c.translate(x + 3, y + 3)
            c.clipRect(0f, 0f, cell - 6, tall - 6f)
            l.draw(c)
            c.restore()
        }
        y += tall
    }

    fun picture(bitmap: Bitmap) {
        end()
        val c = canvas()
        val scale = minOf(inner.toFloat() / bitmap.width, (height - 2f * options.margin.coerceAtLeast(8)) / bitmap.height)
        val w = bitmap.width * scale
        val h = bitmap.height * scale
        val x = (width - w) / 2
        val top = (height - h) / 2
        c.drawBitmap(bitmap, null, android.graphics.RectF(x, top, x + w, top + h), Paint(Paint.FILTER_BITMAP_FLAG))
        end()
    }

    fun write(out: OutputStream) {
        canvas() // an empty document still needs a page
        end()
        pdf.writeTo(out)
        pdf.close()
    }
}

private fun convert(
    context: android.content.Context, app: AppState, what: Conversion, doc: Doc?, images: List<Uri>,
    options: Options, target: File, progress: (Float) -> Unit
) {
    var source = doc?.let { File(pdfDir(context), it.file) }
    if (doc != null && doc.kind == Kind.Pdf && app.db.marks(doc.id).isNotEmpty()) {
        val marked = File(context.cacheDir, "convert-source.pdf")
        marked.outputStream().use { writeMarked(context, app, doc, it) }
        source = marked
    }
    val from = source
    fun eachPage(use: (Int, Int, Bitmap) -> Unit) {
        val pdf = Pdf(from!!)
        try {
            repeat(pdf.pages) { i ->
                use(i, pdf.pages, squeeze(requireNotNull(pdf.render(i, options.pixels)), options))
                progress((i + 1f) / pdf.pages)
            }
        } finally {
            pdf.close()
        }
    }
    when (what.key) {
        "image" -> {
            val pages = Pages(options)
            val list: List<() -> Bitmap> = if (doc != null) listOf({ requireNotNull(BitmapFactory.decodeFile(from!!.path)) })
            else images.map { uri -> { loadPicture(context, uri, options.pixels) } }
            list.forEachIndexed { i, load ->
                pages.picture(squeeze(load(), options))
                progress((i + 1f) / list.size)
            }
            target.outputStream().use { pages.write(it) }
        }
        "Word" -> {
            val pages = Pages(options)
            val blocks = readDocx(from!!)
            blocks.forEachIndexed { i, b ->
                val cells = b.cells
                if (cells != null) pages.row(cells, cells.size.coerceIn(1, 8))
                else pages.text(b.text, if (b.heading) 17f else 11.5f, b.heading)
                progress((i + 1f) / blocks.size)
            }
            target.outputStream().use { pages.write(it) }
        }
        "Excel" -> {
            val pages = Pages(options)
            val sheets = readXlsx(from!!)
            sheets.forEachIndexed { i, sheet ->
                pages.end()
                pages.text(sheet.name, 14f, true)
                val columns = (sheet.rows.maxOfOrNull { it.size } ?: 1).coerceIn(1, 12)
                sheet.rows.forEach { row -> row.chunked(columns).ifEmpty { listOf(row) }.forEach { pages.row(it, columns) } }
                progress((i + 1f) / sheets.size)
            }
            target.outputStream().use { pages.write(it) }
        }
        "Ppt" -> {
            val pages = Pages(options, landscape = true)
            val slides = readPptx(from!!)
            slides.forEachIndexed { i, slide ->
                pages.end()
                pages.text(slide.title, 26f, true)
                slide.lines.forEach { pages.text("•  $it", 15f, false) }
                progress((i + 1f) / slides.size)
            }
            target.outputStream().use { pages.write(it) }
        }
        "pictures" -> ZipOutputStream(target.outputStream()).use { zip ->
            eachPage { i, _, bitmap ->
                zip.putNextEntry(ZipEntry("page ${i + 1}.jpg"))
                bitmap.compress(Bitmap.CompressFormat.JPEG, options.jpeg, zip)
                zip.closeEntry()
            }
        }
        "word" -> {
            val text = pageTexts(from!!)
            require(text.any { it.isNotBlank() }) { "This PDF has no text. Use OCR text first." }
            target.outputStream().use { writeDocx(it, text) }
        }
        "excel" -> {
            val text = pageTexts(from!!)
            require(text.any { it.isNotBlank() }) { "This PDF has no text. Use OCR text first." }
            val sheets = text.take(200).mapIndexed { i, page ->
                Sheet("Page ${i + 1}", page.trimEnd().lines().map { it.trim().split(Regex("\\t| {2,}")) })
            }
            target.outputStream().use { writeXlsx(it, sheets) }
        }
        "ppt" -> {
            val pdf = Pdf(from!!)
            try {
                require(pdf.pages <= 200) { "PDF to PPT handles up to 200 pages" }
                val wide = pdf.width(0)
                target.outputStream().use { out ->
                    writePptx(out, pdf.pages, wide, wide * pdf.ratio(0)) { i ->
                        val bytes = ByteArrayOutputStream()
                        requireNotNull(pdf.render(i, options.pixels)).compress(Bitmap.CompressFormat.JPEG, options.jpeg, bytes)
                        progress((i + 1f) / pdf.pages)
                        bytes.toByteArray()
                    }
                }
            } finally {
                pdf.close()
            }
        }
    }
}

@Composable
private fun Option(label: String, value: String, options: List<String>, pick: (String) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    Setting(label, value) { choosing = true }
    if (choosing) Choose(label, options, { choosing = false }, pick)
}

@Composable
fun ConvertScreen(app: AppState, start: String, startDoc: Long) {
    val context = LocalContext.current
    var key by remember { mutableStateOf(start) }
    var doc by remember { mutableStateOf(if (startDoc != 0L) app.db.doc(startDoc) else null) }
    var images by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var picking by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var options by remember { mutableStateOf(Options("A4", "Portrait", "Normal", "Medium", "Medium")) }
    var toPhone by remember { mutableStateOf(app.prefs.getBoolean("toPhone", false)) }
    val what = conversions.firstOrNull { it.key == key }
    val ready = File(context.cacheDir, "converted.${what?.to ?: "pdf"}")
    val contract = remember(what?.to) { ActivityResultContracts.CreateDocument(mimeOf(what?.to ?: "pdf")) }
    val save = rememberLauncherForActivityResult(contract) { uri ->
        if (uri != null) runCatching {
            context.contentResolver.openOutputStream(uri, "wt")!!.use { out -> ready.inputStream().use { it.copyTo(out) } }
        }.onSuccess { toast(context, "Saved to your phone") }.onFailure { toast(context, "Could not save: ${it.message}") }
    }
    val pictures = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) { images = it; doc = null } }
    val add = rememberImport(app)

    Screen("Convert", onBack = app::back) {
        Panel {
            conversions.forEach { c ->
                Row(
                    Modifier.fillMaxWidth().clickable { if (key != c.key) { key = c.key; doc = null; images = emptyList() } }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FileIcon(c.kind, 28.dp)
                    Spacer(Modifier.width(12.dp))
                    Text(t(c.label), Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                    RadioButton(key == c.key, { if (key != c.key) { key = c.key; doc = null; images = emptyList() } })
                }
            }
        }
        if (what == null) Muted("Choose what to convert.")
        else {
            val source = doc?.fileName ?: if (images.isNotEmpty()) "${images.size} pictures" else "Choose"
            Panel {
                Setting("File", source) { if (what.key == "image") pictures.launch(arrayOf("image/*")) else picking = true }
                val paper = what.key in listOf("image", "Word", "Excel", "Ppt")
                if (paper) {
                    Option("Page size", options.page, listOf("A4", "Letter")) { options = options.copy(page = it) }
                    if (what.key != "Ppt") Option("Orientation", options.orientation, listOf("Portrait", "Landscape")) { options = options.copy(orientation = it) }
                    Option("Margins", options.margins, listOf("None", "Normal", "Wide")) { options = options.copy(margins = it) }
                }
                if (what.key in listOf("image", "pictures", "ppt")) {
                    Option("Image quality", options.quality, listOf("Low", "Medium", "High")) { options = options.copy(quality = it) }
                    Option("Compression", options.compression, listOf("Low", "Medium", "High")) { options = options.copy(compression = it) }
                }
                Option("Save to", if (toPhone || what.to == "zip") "Phone" else "Files in this app", if (what.to == "zip") listOf("Phone") else listOf("Files in this app", "Phone")) {
                    toPhone = it == "Phone"
                }
            }
            Muted("Layout may differ after conversion. Check the result.")
            progress?.let {
                LinearProgressIndicator({ it }, Modifier.fillMaxWidth())
                Muted("Converting, ${(it * 100).toInt()}%")
            }
            Primary("Convert", Modifier.fillMaxWidth(), enabled = progress == null && (doc != null || images.isNotEmpty())) {
                progress = 0f
                val name = doc?.name ?: "Pictures"
                app.activity.lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        runCatching {
                            convert(context, app, what, doc, images, options, ready) { progress = it.coerceIn(0f, 1f) }
                            if (!toPhone && what.to != "zip") {
                                val file = File(pdfDir(context), "${UUID.randomUUID()}.${what.to}")
                                ready.copyTo(file)
                                val count = when (what.to) {
                                    "pdf" -> Pdf(file).let { p -> p.pages.also { p.close() } }
                                    "docx" -> 1
                                    "xlsx" -> readXlsx(file).size
                                    else -> readPptx(file).size
                                }
                                addDocument(app.db, "$name (converted)", file, count)
                            }
                        }
                    }.onSuccess {
                        if (toPhone || what.to == "zip") save.launch("$name.${what.to}")
                        else { app.changed(); toast(context, "Added to Files") }
                    }.onFailure { toast(context, "Could not convert: ${it.message}") }
                    progress = null
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
    if (picking && what != null) {
        val docs = app.db.docs().filter { it.kind == what.from }
        AlertDialog(
            onDismissRequest = { picking = false }, title = { Text(t("Choose a file")) },
            confirmButton = { TextButton(add) { Text(t("Add file")) } },
            dismissButton = { TextButton({ picking = false }) { Text(t("Cancel")) } },
            text = {
                if (docs.isEmpty()) Text("No ${what.from.label} files yet. Add one first.")
                LazyColumnOf(docs.size) { i -> DocRow(app, docs[i]) { doc = docs[i]; images = emptyList(); picking = false } }
            }
        )
    }
}

// ---- protect ----

@Composable
private fun Secret(value: String, label: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth(), label = { Text(t(label)) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation()
    )
}

@Composable
fun ProtectScreen(app: AppState, id: Long) {
    val context = LocalContext.current
    val d = remember { app.db.doc(id) } ?: return
    var password by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var owner by remember { mutableStateOf("") }
    var print by remember { mutableStateOf(true) }
    var copy by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    val ready = File(context.cacheDir, "protected.pdf")
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) runCatching {
            context.contentResolver.openOutputStream(uri, "wt")!!.use { out -> ready.inputStream().use { it.copyTo(out) } }
        }.onSuccess { toast(context, "Protected copy saved") }.onFailure { toast(context, "Could not save: ${it.message}") }
        ready.delete()
    }
    Screen("Protect PDF", onBack = app::back) {
        Muted(d.fileName)
        Secret(password, "Open password") { password = it }
        Secret(again, "Confirm password") { again = it }
        Secret(owner, "Permission password (optional)") { owner = it }
        Panel {
            Setting("Allow printing", if (print) "On" else "Off") { print = !print }
            Setting("Allow copying", if (copy) "On" else "Off") { copy = !copy }
        }
        Muted("A password limits access but does not make a file fully secure.")
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Primary("Protect a copy", Modifier.fillMaxWidth(), enabled = !busy) {
            if (password.length < 4) toast(context, "Use at least 4 characters")
            else if (password != again) toast(context, "The passwords do not match")
            else {
                busy = true
                app.activity.lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        runCatching {
                            val marked = File(context.cacheDir, "to-protect.pdf")
                            marked.outputStream().use { writeMarked(context, app, d, it) }
                            try {
                                // a separate permission password stops the reader of the file from lifting the limits
                                protectPdf(marked, ready, password, owner.ifEmpty { UUID.randomUUID().toString() }, print, copy)
                            } finally {
                                marked.delete()
                            }
                        }
                    }.onSuccess { save.launch("${d.name} (protected).pdf") }
                        .onFailure { toast(context, "Could not protect: ${it.message}") }
                    busy = false
                }
            }
        }
    }
}

// ---- scan ----

/** Google's document scanner finds the page edges, straightens and cleans the picture. */
@Composable
fun ScanScreen(app: AppState) {
    val context = LocalContext.current
    var multi by remember { mutableStateOf(true) }
    var gallery by remember { mutableStateOf(true) }
    var scanned by remember { mutableStateOf<Long?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val uri = GmsDocumentScanningResult.fromActivityResultIntent(result.data)?.pdf?.uri
        if (uri != null) runCatching {
            val id = importPdf(context, app.db, uri, "", "")
            app.db.update("docs", id, "name" to "Scan ${day(System.currentTimeMillis()).replace('/', '-')}")
            id
        }.onSuccess { scanned = it; app.changed() }.onFailure { toast(context, "Could not save the scan: ${it.message}") }
    }
    Screen("Scan document", onBack = app::back) {
        Box8 {
            Text(t("The scanner finds the page edges and can enhance the picture."), textAlign = TextAlign.Start)
        }
        Panel {
            Setting("Multi-page", if (multi) "On" else "Off") { multi = !multi }
            Setting("Import from gallery", if (gallery) "On" else "Off") { gallery = !gallery }
        }
        Primary("Capture page", Modifier.fillMaxWidth()) {
            val options = GmsDocumentScannerOptions.Builder()
                .setGalleryImportAllowed(gallery)
                .setPageLimit(if (multi) 50 else 1)
                .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_PDF)
                .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
                .build()
            GmsDocumentScanning.getClient(options).getStartScanIntent(app.activity)
                .addOnSuccessListener { launcher.launch(IntentSenderRequest.Builder(it).build()) }
                .addOnFailureListener { toast(context, "The scanner is not available on this phone: ${it.message}") }
        }
        scanned?.let { id ->
            Muted("Saved to Files.")
            Secondary("Open", Modifier.fillMaxWidth()) { app.go(Route.Reader(id)) }
            Secondary("Recognize text (OCR)", Modifier.fillMaxWidth()) { app.go(Route.Ocr(id)) }
        }
    }
}
