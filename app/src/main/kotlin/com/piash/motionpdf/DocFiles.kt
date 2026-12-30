package com.piash.motionpdf

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

enum class Kind(val label: String, val short: String, val color: Long) {
    All("All", "ALL", 0xFF8A6300), Pdf("PDF", "PDF", 0xFFC81E1E), Word("Word", "DOC", 0xFF1D5FBF),
    Excel("Excel", "XLS", 0xFF15724A), Ppt("PPT", "PPT", 0xFFB4490A), Image("Images", "IMG", 0xFF6D28D9)
}

fun kindOf(file: String): Kind = when (file.substringAfterLast('.').lowercase()) {
    "docx" -> Kind.Word
    "xlsx" -> Kind.Excel
    "pptx" -> Kind.Ppt
    "png", "jpg", "jpeg", "webp" -> Kind.Image
    else -> Kind.Pdf
}

val Doc.kind: Kind get() = kindOf(file)
val Doc.extension: String get() = file.substringAfterLast('.', "pdf")
val Doc.fileName: String get() = "$name.$extension"

fun mimeOf(extension: String): String = when (extension.lowercase()) {
    "pdf" -> "application/pdf"
    "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
    "png" -> "image/png"
    "webp" -> "image/webp"
    "jpg", "jpeg" -> "image/jpeg"
    "txt" -> "text/plain"
    "zip" -> "application/zip"
    else -> "application/octet-stream"
}

val openable = arrayOf(
    "application/pdf", mimeOf("docx"), mimeOf("xlsx"), mimeOf("pptx"), "image/*"
)

fun day(time: Long): String = if (time == 0L) "Never" else
    DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.ENGLISH).format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()))

fun size(bytes: Long): String = when {
    bytes < 1_000_000 -> String.format(Locale.ENGLISH, "%.1f KB", bytes / 1000f)
    bytes < 1_000_000_000 -> String.format(Locale.ENGLISH, "%.1f MB", bytes / 1_000_000f)
    else -> String.format(Locale.ENGLISH, "%.1f GB", bytes / 1_000_000_000f)
}

fun displayName(context: Context, uri: Uri): String {
    var name = ""
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) name = it.getString(0).orEmpty()
        }
    }
    return name.ifEmpty { uri.lastPathSegment?.substringAfterLast('/') ?: "Document" }
}

/** Copies a PDF, Word, Excel, PowerPoint or picture file into the app. The original is never changed. */
fun importFile(context: Context, db: Db, uri: Uri, subject: String = "", folder: String = ""): Long {
    val name = displayName(context, uri)
    val type = context.contentResolver.getType(uri).orEmpty()
    val named = name.substringAfterLast('.', "").lowercase()
    val extension = when {
        named in listOf("pdf", "docx", "xlsx", "pptx", "png", "jpg", "jpeg", "webp") -> named
        type == mimeOf("docx") -> "docx"
        type == mimeOf("xlsx") -> "xlsx"
        type == mimeOf("pptx") -> "pptx"
        type == "image/png" -> "png"
        type == "image/webp" -> "webp"
        type.startsWith("image/") -> "jpg"
        else -> "pdf"
    }
    if (extension == "pdf") return importPdf(context, db, uri, subject, folder)
    val file = File(pdfDir(context), "${UUID.randomUUID()}.$extension")
    try {
        context.contentResolver.openInputStream(uri)!!.use { input -> file.outputStream().use { input.copyTo(it) } }
        val pages = when (extension) {
            "docx" -> { readDocx(file); 1 }
            "xlsx" -> readXlsx(file).size
            "pptx" -> readPptx(file).size
            else -> {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, bounds)
                require(bounds.outWidth > 0) { "That picture could not be read" }
                1
            }
        }
        return addDocument(db, name.substringBeforeLast('.'), file, pages, subject, folder)
    } catch (e: Exception) {
        file.delete()
        throw e
    }
}

/** Adds a file that is already in the app's folder to the library. */
fun addDocument(db: Db, name: String, file: File, pages: Int, subject: String = "", folder: String = ""): Long =
    db.insert(
        "docs", "name" to name, "file" to file.name, "pages" to pages, "size" to file.length(),
        "subject" to subject, "folder" to folder, "added" to System.currentTimeMillis()
    )

/** The coloured page with its type written on it. */
@Composable
fun FileIcon(kind: Kind, width: Dp = 38.dp) {
    Box(
        Modifier.size(width, width * 1.22f).clip(RoundedCornerShape(width / 8, width / 3, width / 8, width / 8))
            .background(Color(kind.color)),
        Alignment.BottomCenter
    ) {
        Text(
            kind.short, Modifier.padding(bottom = width / 7), color = Color.White,
            fontSize = (width.value * 0.27f).sp, fontWeight = FontWeight.Bold
        )
    }
}
