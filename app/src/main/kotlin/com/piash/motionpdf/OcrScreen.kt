package com.piash.motionpdf

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.googlecode.tesseract.android.TessBaseAPI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

// Auto reads Bangla and English together, so the person does not have to say what the page is in
private val languages = listOf("Auto" to "ben+eng", "English" to "eng", "বাংলা" to "ben")

private fun tessData(context: Context) = File(context.filesDir, "tess/tessdata").apply { mkdirs() }

/** The language file is fetched once and then used offline. */
private fun download(context: Context, code: String, progress: (Float) -> Unit) {
    val target = File(tessData(context), "$code.traineddata")
    if (target.exists()) return
    val part = File(target.path + ".part")
    val connection = URL("https://github.com/tesseract-ocr/tessdata_fast/raw/main/$code.traineddata").openConnection() as HttpURLConnection
    connection.connectTimeout = 15000
    connection.readTimeout = 30000
    try {
        check(connection.responseCode == 200) { "The language file could not be downloaded (${connection.responseCode})" }
        val total = connection.contentLength
        connection.inputStream.use { input ->
            part.outputStream().use { out ->
                val buffer = ByteArray(32 * 1024)
                var read = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    read += n
                    if (total > 0) progress(read.toFloat() / total)
                }
            }
        }
        check(part.renameTo(target)) { "The language file could not be saved" }
    } finally {
        part.delete()
        connection.disconnect()
    }
}

private fun recognize(tess: TessBaseAPI, bitmap: Bitmap): List<OcrLine> {
    tess.setImage(bitmap)
    tess.getUTF8Text() // does the reading
    val found = mutableListOf<OcrLine>()
    val level = TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE
    val lines = tess.resultIterator ?: return found
    lines.begin()
    do {
        val text = lines.getUTF8Text(level)?.trim().orEmpty()
        val box = lines.getBoundingRect(level)
        if (text.isNotEmpty()) found += OcrLine(
            text, box.left.toFloat() / bitmap.width, box.top.toFloat() / bitmap.height,
            box.right.toFloat() / bitmap.width, box.bottom.toFloat() / bitmap.height
        )
    } while (lines.next(level))
    lines.delete()
    return found
}

private fun <T> withTess(context: Context, code: String, work: (TessBaseAPI) -> T): T {
    val tess = TessBaseAPI()
    try {
        check(tess.init(File(context.filesDir, "tess").path, code)) { "The text reader could not start" }
        return work(tess)
    } finally {
        tess.recycle()
    }
}

private fun fontFiles(code: String): List<File> {
    val all = File("/system/fonts").listFiles()?.filter { it.extension.lowercase() == "ttf" }.orEmpty()
    fun first(vararg names: String) = names.firstNotNullOfOrNull { name -> all.firstOrNull { it.name.startsWith(name, true) } }
    val latin = first("Roboto-Regular", "Roboto", "DroidSans", "NotoSans-Regular")
    val bangla = first("NotoSansBengali-Regular", "NotoSansBengali", "NotoSerifBengali")
    return if ("ben" in code) listOfNotNull(bangla, latin) else listOfNotNull(latin, bangla)
}

private fun picture(file: File, page: Int): Bitmap {
    val pdf = Pdf(file)
    try {
        return requireNotNull(pdf.render(page, 2000))
    } finally {
        pdf.close()
    }
}

@Composable
fun OcrScreen(app: AppState, id: Long) {
    val context = LocalContext.current
    val doc = remember { app.db.doc(id) } ?: return
    val file = remember { File(pdfDir(context), doc.file) }
    var code by remember { mutableStateOf("ben+eng") }
    var page by remember { mutableIntStateOf(0) }
    val found = remember { mutableStateMapOf<Int, List<OcrLine>>() }
    val edited = remember { mutableStateMapOf<Int, String>() }
    var status by remember { mutableStateOf("") }
    val preview by produceState<Bitmap?>(null, page) {
        value = withContext(Dispatchers.IO) {
            runCatching { Pdf(file).let { pdf -> pdf.render(page, 700).also { pdf.close() } } }.getOrNull()
        }
    }

    /** Changed text goes into the places the original lines were found. */
    fun corrected(p: Int): List<OcrLine> {
        val lines = found[p].orEmpty()
        val typed = edited[p]?.lines() ?: return lines
        if (lines.isEmpty()) return lines
        return lines.mapIndexed { i, line ->
            val text = if (i == lines.lastIndex) typed.drop(i).joinToString(" ") else typed.getOrElse(i) { "" }
            line.copy(text = text)
        }
    }

    suspend fun fetch() {
        status = "Getting the language file…"
        withContext(Dispatchers.IO) {
            code.split("+").forEach { part -> download(context, part) { status = "Downloading language file, ${(it * 100).toInt()}%" } }
        }
    }

    fun read() {
        app.activity.lifecycleScope.launch {
            runCatching {
                fetch()
                status = "Reading page ${page + 1}…"
                val at = page
                val lines = withContext(Dispatchers.IO) { withTess(context, code) { recognize(it, picture(file, at)) } }
                found[at] = lines
                edited[at] = lines.joinToString("\n") { it.text }
                if (lines.isEmpty()) toast(context, "No text was found on this page")
            }.onFailure { toast(context, "Could not read the text: ${it.message}") }
            status = ""
        }
    }

    fun save() {
        app.activity.lifecycleScope.launch {
            runCatching {
                fetch()
                withContext(Dispatchers.IO) {
                    val has = pageTexts(file)
                    withTess(context, code) { tess ->
                        for (p in 0 until doc.pages) {
                            // pages that already have real text are left as they are
                            if (p !in found && has.getOrElse(p) { "" }.isBlank()) {
                                status = "Reading page ${p + 1} of ${doc.pages}…"
                                found[p] = recognize(tess, picture(file, p))
                            }
                        }
                    }
                    status = "Saving…"
                    val target = File(pdfDir(context), "${UUID.randomUUID()}.pdf")
                    try {
                        addTextLayer(file, target, found.keys.associateWith { corrected(it) }, fontFiles(code))
                        addDocument(app.db, "${doc.name} (searchable)", target, doc.pages)
                    } catch (e: Exception) {
                        target.delete()
                        throw e
                    }
                }
                app.changed()
                toast(context, "Searchable PDF added to Files")
            }.onFailure { toast(context, "Could not save: ${it.message}") }
            status = ""
        }
    }

    Screen("Recognize text", onBack = app::back) {
        Chips(languages.map { it.first }, languages.first { it.second == code }.first) { name ->
            code = languages.first { it.first == name }.second
            found.clear()
            edited.clear()
        }
        Muted("Auto reads Bangla and English together. Pick one language only if Auto makes mistakes.")
        preview?.let {
            Image(
                it.asImageBitmap(), null,
                Modifier.fillMaxWidth().height(260.dp).clip(RoundedCornerShape(16.dp)).background(Color.White)
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Secondary("Previous") { if (page > 0) page-- }
            Secondary("Page ${page + 1} / ${doc.pages}", Modifier.weight(1f)) {}
            Secondary("Next") { if (page < doc.pages - 1) page++ }
        }
        if (status.isNotEmpty()) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Muted(status)
        }
        Primary("Recognize this page", Modifier.fillMaxWidth(), enabled = status.isEmpty()) { read() }
        edited[page]?.let { text ->
            OutlinedTextField(text, { edited[page] = it }, Modifier.fillMaxWidth(), label = { Text("Recognized text (keep one line per line)") }, minLines = 6)
        }
        Muted("The original scan is kept. The first use downloads a language file, so it needs the internet.")
        Primary("Save searchable PDF", Modifier.fillMaxWidth(), enabled = status.isEmpty()) { save() }
        Spacer(Modifier.height(8.dp))
    }
}
