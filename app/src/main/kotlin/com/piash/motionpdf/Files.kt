package com.piash.motionpdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

fun pdfDir(context: Context) = File(context.filesDir, "pdfs").apply { mkdirs() }

/** PdfRenderer allows one open page at a time, so every call is synchronized. */
class Pdf(file: File) {
    private val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = try {
        PdfRenderer(descriptor)
    } catch (e: Exception) {
        descriptor.close()
        throw e
    }
    private var closed = false
    val pages: Int = renderer.pageCount

    /** Height divided by width. */
    fun ratio(index: Int): Float = ratios[index] ?: measure(index) // kept, so scrolling doesn't wait for a render

    private val ratios = java.util.concurrent.ConcurrentHashMap<Int, Float>()

    @Synchronized
    private fun measure(index: Int): Float {
        if (closed) return 1.41f
        return renderer.openPage(index).use { it.height.toFloat() / it.width }.also { ratios[index] = it }
    }

    /** Page width in points. */
    @Synchronized
    fun width(index: Int): Float {
        if (closed) return 595f
        return renderer.openPage(index).use { it.width.toFloat() }
    }

    @Synchronized
    fun render(index: Int, width: Int): Bitmap? {
        if (closed) return null
        return renderer.openPage(index).use { page ->
            val height = (width.toFloat() * page.height / page.width).toInt().coerceAtLeast(1)
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                it.eraseColor(Color.WHITE)
                page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
        }
    }

    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        renderer.close()
        descriptor.close()
    }
}

/** Copies the chosen PDF into app storage. The original file is never modified. */
fun importPdf(context: Context, db: Db, uri: Uri, subject: String, folder: String): Long {
    var name = "Document"
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0)?.let { s -> name = s }
    }
    val file = File(pdfDir(context), "${UUID.randomUUID()}.pdf")
    try {
        context.contentResolver.openInputStream(uri)!!.use { input -> file.outputStream().use { input.copyTo(it) } }
        val pdf = Pdf(file)
        val pages = pdf.pages
        pdf.close()
        return db.insert(
            "docs", "name" to name.removeSuffix(".pdf").removeSuffix(".PDF"), "file" to file.name,
            "pages" to pages, "size" to file.length(), "subject" to subject, "folder" to folder,
            "added" to System.currentTimeMillis()
        )
    } catch (e: Exception) {
        file.delete()
        throw e
    }
}

/** Puts a fresh copy behind an existing document, keeping its highlights and notes. */
fun replacePdf(context: Context, uri: Uri, name: String) {
    val temp = File(context.cacheDir, "replace.pdf")
    context.contentResolver.openInputStream(uri)!!.use { input -> temp.outputStream().use { input.copyTo(it) } }
    Pdf(temp).close() // throws if it is not a readable PDF
    temp.copyTo(File(pdfDir(context), name), overwrite = true)
    temp.delete()
}

fun backup(context: Context, db: Db, target: Uri) {
    db.close() // flushes everything to the database file
    ZipOutputStream(context.contentResolver.openOutputStream(target, "wt")!!).use { zip ->
        fun add(name: String, file: File) {
            zip.putNextEntry(ZipEntry(name))
            file.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
        add(Db.NAME, context.getDatabasePath(Db.NAME))
        pdfDir(context).listFiles()?.forEach { add("pdfs/${it.name}", it) }
    }
}

/** Unpacks into a temporary folder first, so a bad file leaves the current library untouched. */
fun restore(context: Context, db: Db, source: Uri) {
    val temp = File(context.cacheDir, "restore").apply { deleteRecursively(); mkdirs() }
    ZipInputStream(context.contentResolver.openInputStream(source)!!).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            val out = File(temp, entry.name)
            require(out.canonicalPath.startsWith(temp.canonicalPath + File.separator)) { "Bad backup file" }
            if (entry.isDirectory) continue
            out.parentFile?.mkdirs()
            out.outputStream().use { zip.copyTo(it) }
        }
    }
    val newDb = File(temp, Db.NAME)
    require(newDb.exists()) { "This is not a Motion Pdf backup" }
    db.close()
    val dbFile = context.getDatabasePath(Db.NAME)
    File(dbFile.path + "-journal").delete()
    File(dbFile.path + "-wal").delete()
    File(dbFile.path + "-shm").delete()
    newDb.copyTo(dbFile, overwrite = true)
    pdfDir(context).listFiles()?.forEach { it.delete() }
    File(temp, "pdfs").listFiles()?.forEach { it.copyTo(File(pdfDir(context), it.name), overwrite = true) }
    temp.deleteRecursively()
}
