package com.piash.motionpdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Words as a picture, so Bangla and other scripts come out right. */
private fun words(text: String, color: Int): Bitmap {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 120f; this.color = color }
    val metrics = paint.fontMetrics
    val bitmap = Bitmap.createBitmap(
        paint.measureText(text).toInt() + 4, (metrics.descent - metrics.ascent).toInt() + 4, Bitmap.Config.ARGB_8888
    )
    Canvas(bitmap).drawText(text, 2f, 2f - metrics.ascent, paint)
    return bitmap
}

private fun picture(context: Context, uri: Uri): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
    val options = BitmapFactory.Options().apply { inSampleSize = (maxOf(bounds.outWidth, bounds.outHeight) / 1600).coerceAtLeast(1) }
    return requireNotNull(context.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, options) }) {
        "That picture could not be read"
    }
}

private fun recompress(doc: PDDocument, image: PDImageXObject): PDImageXObject? {
    if (image.width * image.height < 250_000) return null
    val old = image.cosObject.length
    val full = image.image ?: return null
    val scale = (1600f / maxOf(full.width, full.height)).coerceAtMost(1f)
    val small = if (scale < 1f)
        Bitmap.createScaledBitmap(full, (full.width * scale).toInt(), (full.height * scale).toInt(), true) else full
    val result = JPEGFactory.createFromImage(doc, small, 0.6f)
    return if (result.cosObject.length < old * 0.8) result else null
}

/** Adds a finished file to the library as a new document. */
private fun addResult(app: AppState, source: Doc, file: File, name: String): Long {
    val pdf = Pdf(file)
    val pages = pdf.pages
    pdf.close()
    return app.db.insert(
        "docs", "name" to name, "file" to file.name, "pages" to pages, "size" to file.length(),
        "subject" to source.subject, "folder" to source.folder, "added" to System.currentTimeMillis()
    )
}

private val positions = listOf("Bottom centre", "Bottom left", "Bottom right", "Top centre", "Top left", "Top right")

@Composable
fun ToolsScreen(app: AppState, id: Long) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val doc = remember { app.db.doc(id) } ?: return
    val original = remember { File(pdfDir(context), doc.file) }
    var busy by remember { mutableStateOf(false) }
    var range by remember { mutableStateOf("all") }
    var mark by remember { mutableStateOf("") }
    var strength by remember { mutableStateOf("35%") }
    var angle by remember { mutableStateOf("Diagonal") }
    var label by remember { mutableStateOf("{n} / {total}") }
    var start by remember { mutableStateOf("1") }
    var position by remember { mutableStateOf(positions[0]) }
    var back by remember { mutableStateOf("Cream") }
    var trim by remember { mutableStateOf("5%") }
    var every by remember { mutableStateOf("10") }
    var password by remember { mutableStateOf("") }
    var title by remember { mutableStateOf(doc.name) }
    var author by remember { mutableStateOf("") }
    var subject by remember { mutableStateOf(doc.subject) }

    fun job(done: String, work: () -> Unit, after: () -> Unit = {}) {
        if (busy) return
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching(work) }
            busy = false
            result.onSuccess { app.changed(); toast(context, done); after() }
                .onFailure { toast(context, it.message ?: "That did not work") }
        }
    }

    /** The PDF with the current edits drawn in, so no tool loses them. */
    fun withEdits(): File {
        val temp = File(context.cacheDir, "tool-${UUID.randomUUID()}.pdf")
        if (app.db.marks(doc.id).isEmpty()) original.copyTo(temp)
        else temp.outputStream().use { writeMarked(context, app, doc, it) }
        return temp
    }

    /** Runs a tool and keeps the result as a new document. */
    fun make(suffix: String, tool: (File, File) -> Unit) {
        var made = 0L
        job("Saved as a new document", {
            val source = withEdits()
            val target = File(pdfDir(context), "${UUID.randomUUID()}.pdf")
            try {
                tool(source, target)
                made = addResult(app, doc, target, "${doc.name} ($suffix)")
            } catch (e: Throwable) {
                target.delete()
                throw e
            } finally {
                source.delete()
            }
        }) {
            app.back()
            app.go(Route.Details(made))
        }
    }

    fun chosen() = parsePages(range, doc.pages)

    fun watermark(image: () -> Bitmap, share: Float) = make("watermark") { source, target ->
        val bitmap = image()
        var shared: PDImageXObject? = null
        val tilted = angle == "Diagonal"
        stampPages(
            source, target, chosen(), strength.dropLast(1).toInt() / 100f, if (tilted) 45f else 0f,
            { pdf, _ -> shared ?: LosslessFactory.createFromImage(pdf, bitmap).also { shared = it } },
            { item, pageW, pageH ->
                var w = pageW * share
                var h = w * item.height / item.width
                if (h > pageH * 0.5f) { w *= pageH * 0.5f / h; h = pageH * 0.5f }
                w to h
            },
            { pageW, pageH, _, _ -> pageW / 2 to pageH / 2 }
        )
    }

    val image = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) watermark({ picture(context, uri) }, 0.6f)
    }

    fun toPhone(uri: Uri?, work: (java.io.OutputStream) -> Unit) {
        if (uri != null) job("Saved to your phone", {
            context.contentResolver.openOutputStream(uri, "wt")!!.use(work)
        })
    }
    val text = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        toPhone(uri) { out ->
            val all = pageTexts(original)
            out.write(chosen().joinToString("\n\n") { "--- Page ${it + 1} ---\n${all[it]}" }.toByteArray())
        }
    }
    val images = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        toPhone(uri) { out ->
            val source = withEdits()
            val pdf = Pdf(source)
            try {
                ZipOutputStream(out).use { zip ->
                    chosen().forEach { index ->
                        val bitmap = pdf.render(index, 1600) ?: return@forEach
                        zip.putNextEntry(ZipEntry("page-${index + 1}.png"))
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)
                        zip.closeEntry()
                        bitmap.recycle()
                    }
                }
            } finally {
                pdf.close()
                source.delete()
            }
        }
    }
    val locked = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        toPhone(uri) { out ->
            val source = withEdits()
            val target = File(context.cacheDir, "locked.pdf")
            try {
                protectPdf(source, target, password)
                target.inputStream().use { it.copyTo(out) }
            } finally {
                source.delete()
                target.delete()
            }
        }
    }
    val unlock = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) job("Unlocked copy added to your library", {
            val source = File(context.cacheDir, "unlock.pdf")
            val target = File(pdfDir(context), "${UUID.randomUUID()}.pdf")
            try {
                context.contentResolver.openInputStream(uri)!!.use { input -> source.outputStream().use { input.copyTo(it) } }
                unprotectPdf(source, target, password)
                addResult(app, doc, target, "Unlocked PDF")
            } catch (e: Throwable) {
                target.delete()
                throw e
            } finally {
                source.delete()
            }
        })
    }

    Screen("Document tools", onBack = app::back) {
        Muted("Changes are saved as a new document. This one stays as it is.")
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Labeled("Pages (all, or like 1-3, 5)", range, { range = it })

        Heading("Watermark")
        Labeled("Watermark text", mark, { mark = it })
        Chips(listOf("20%", "35%", "60%", "100%"), strength) { strength = it }
        Chips(listOf("Diagonal", "Straight"), angle) { angle = it }
        Primary("Add text watermark", Modifier.fillMaxWidth(), enabled = mark.isNotBlank() && !busy) {
            watermark({ words(mark, 0xFF475569.toInt()) }, 0.7f)
        }
        Secondary("Add picture watermark", Modifier.fillMaxWidth()) { image.launch("image/*") }

        Heading("Page numbers, header and footer")
        Labeled("Text ({n} = page number, {total} = last number)", label, { label = it })
        Labeled("First number", start, { v -> start = v.filter { it.isDigit() }.take(5) }, type = KeyboardType.Number)
        Chips(positions, position) { position = it }
        Primary("Add to pages", Modifier.fillMaxWidth(), enabled = label.isNotBlank() && !busy) {
            make("numbered") { source, target ->
                val pages = chosen()
                val first = start.toIntOrNull() ?: 1
                stampPages(
                    source, target, pages, 1f, 0f,
                    { pdf, n ->
                        val line = label.replace("{n}", "${first + n}").replace("{total}", "${first + pages.size - 1}")
                        LosslessFactory.createFromImage(pdf, words(line, 0xFF0F172A.toInt()))
                    },
                    { item, pageW, _ ->
                        val h = 14f
                        val w = h * item.width / item.height
                        val fit = ((pageW - 48f) / w).coerceAtMost(1f)
                        w * fit to h * fit
                    },
                    { pageW, pageH, w, h ->
                        val x = if (position.endsWith("left")) 24f + w / 2
                        else if (position.endsWith("right")) pageW - 24f - w / 2 else pageW / 2
                        x to (if (position.startsWith("Top")) 20f + h / 2 else pageH - 20f - h / 2)
                    }
                )
            }
        }

        Heading("Page look")
        Chips(listOf("Cream", "Green", "Blue", "Grey"), back) { back = it }
        Secondary("Add background colour", Modifier.fillMaxWidth()) {
            val (r, g, b) = when (back) {
                "Green" -> Triple(236, 253, 245)
                "Blue" -> Triple(239, 246, 255)
                "Grey" -> Triple(241, 245, 249)
                else -> Triple(254, 249, 231)
            }
            make("background") { source, target -> colorPages(source, target, chosen(), r, g, b) }
        }
        Muted("Scanned pages cover the background.")
        Secondary("Add page border", Modifier.fillMaxWidth()) {
            make("border") { source, target -> borderPages(source, target, chosen()) }
        }
        Chips(listOf("3%", "5%", "8%", "12%"), trim) { trim = it }
        Secondary("Crop the edges", Modifier.fillMaxWidth()) {
            make("cropped") { source, target -> cropPages(source, target, chosen(), trim.dropLast(1).toInt() / 100f) }
        }
        Secondary("Blank, duplicate, reorder, rotate, merge", Modifier.fillMaxWidth()) { app.go(Route.Pages(id)) }

        Heading("Split")
        Labeled("Pages in each part", every, { v -> every = v.filter { it.isDigit() }.take(4) }, type = KeyboardType.Number)
        Secondary("Split into separate documents", Modifier.fillMaxWidth()) {
            val size = every.toIntOrNull() ?: 0
            if (size < 1 || size >= doc.pages) toast(context, "Choose a number smaller than ${doc.pages}")
            else job("The parts are in your library", {
                val source = withEdits()
                try {
                    (0 until doc.pages).chunked(size).forEachIndexed { i, part ->
                        val target = File(pdfDir(context), "${UUID.randomUUID()}.pdf")
                        buildPdf(part.map { PagePlan(source, it) }, target)
                        addResult(app, doc, target, "${doc.name} (part ${i + 1})")
                    }
                } finally {
                    source.delete()
                }
            })
        }

        Heading("Export")
        Secondary("Text of the pages (.txt)", Modifier.fillMaxWidth()) { text.launch("${doc.name}.txt") }
        Secondary("Pages as pictures (.zip)", Modifier.fillMaxWidth()) { images.launch("${doc.name} pages.zip") }
        Secondary("Make the file smaller", Modifier.fillMaxWidth()) {
            make("smaller") { source, target -> compressPdf(source, target, ::recompress) }
        }
        Muted("Only large pictures are reduced, so a text PDF may not shrink.")

        Heading("Password")
        Labeled("Password", password, { password = it }, password = true)
        Secondary("Export a protected copy", Modifier.fillMaxWidth()) {
            if (password.length < 4) toast(context, "Use at least 4 characters") else locked.launch("${doc.name} (protected).pdf")
        }
        Secondary("Remove the password from a file", Modifier.fillMaxWidth()) {
            if (password.isEmpty()) toast(context, "Write the file's password first") else unlock.launch(arrayOf("application/pdf"))
        }

        Heading("Properties")
        Labeled("Title", title, { title = it })
        Labeled("Author", author, { author = it })
        Labeled("Subject", subject, { subject = it })
        Secondary("Save properties to a new copy", Modifier.fillMaxWidth()) {
            make("properties") { source, target -> setProperties(source, target, title.trim(), author.trim(), subject.trim()) }
        }
        Spacer(Modifier.height(24.dp))
    }
}
