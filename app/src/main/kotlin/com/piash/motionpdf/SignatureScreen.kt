package com.piash.motionpdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import java.io.File
import java.util.UUID

private fun signatureDir(context: Context) = File(context.filesDir, "signatures").apply { mkdirs() }

/** The drawn lines on a see-through picture, trimmed to the ink. */
private fun picture(lines: List<List<Offset>>, size: IntSize): Bitmap {
    val all = lines.flatten()
    val pad = 8f
    val left = (all.minOf { it.x } - pad).coerceAtLeast(0f)
    val top = (all.minOf { it.y } - pad).coerceAtLeast(0f)
    val right = (all.maxOf { it.x } + pad).coerceAtMost(size.width.toFloat())
    val bottom = (all.maxOf { it.y } + pad).coerceAtMost(size.height.toFloat())
    val bitmap = Bitmap.createBitmap(
        (right - left).toInt().coerceAtLeast(1), (bottom - top).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888
    )
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = size.width / 130f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xFF0F2A6B.toInt()
    }
    val canvas = Canvas(bitmap)
    lines.forEach { line ->
        val path = Path()
        path.moveTo(line[0].x - left, line[0].y - top)
        line.drop(1).forEach { path.lineTo(it.x - left, it.y - top) }
        canvas.drawPath(path, paint)
    }
    return bitmap
}

/** Turns white paper see-through, so a photographed signature sits cleanly on the page. */
private fun clearPaper(source: Bitmap): Bitmap {
    val width = source.width
    val height = source.height
    val pixels = IntArray(width * height)
    source.getPixels(pixels, 0, width, 0, 0, width, height)
    for (i in pixels.indices) {
        val p = pixels[i]
        val light = ((p shr 16 and 255) + (p shr 8 and 255) + (p and 255)) / 3
        if (light > 170) pixels[i] = 0
    }
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
}

@Composable
fun SignatureScreen(app: AppState, id: Long, page: Int) {
    val context = LocalContext.current
    val doc = remember { app.db.doc(id) } ?: return
    var tab by remember { mutableStateOf("Draw") }
    val lines = remember { mutableStateListOf<List<Offset>>() }
    var current by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    var chosen by remember { mutableStateOf<Bitmap?>(null) } // uploaded or saved
    var version by remember { mutableIntStateOf(0) }
    val saved = remember(version) { signatureDir(context).listFiles()?.sortedByDescending { it.lastModified() }.orEmpty() }
    val upload = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runCatching { clearPaper(loadPicture(context, uri, 1000)) }
            .onSuccess { chosen = it }
            .onFailure { toast(context, "That picture could not be read") }
    }
    fun ready(): Bitmap? = if (tab == "Draw") (if (lines.isEmpty()) null else picture(lines.toList(), box)) else chosen

    Screen("Signature", onBack = app::back) {
        Chips(listOf("Draw", "Upload", "Saved"), tab) { tab = it; chosen = null }
        if (tab == "Draw") Box(
            Modifier.fillMaxWidth().height(240.dp).clip(RoundedCornerShape(22.dp)).background(Color.White)
                .onSizeChanged { box = it }
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { current = listOf(it) },
                        onDragEnd = { if (current.size > 1) lines.add(current); current = emptyList() }
                    ) { change, _ -> change.consume(); current = current + change.position }
                }
        ) {
            androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                (lines + listOf(current)).forEach { if (it.size > 1) stroke(it, Color(0xFF0F2A6B), size.width / 130f) }
            }
        } else if (tab == "Upload") {
            Primary("Choose a photo of your signature", Modifier.fillMaxWidth()) { upload.launch(arrayOf("image/*")) }
            chosen?.let {
                Box(Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(22.dp)).background(Color.White).padding(12.dp)) {
                    Image(it.asImageBitmap(), null, Modifier.fillMaxSize())
                }
            }
        } else {
            if (saved.isEmpty()) Muted("No saved signatures yet.")
            saved.forEach { file ->
                val bitmap = remember(file) { BitmapFactory.decodeFile(file.path) }
                if (bitmap != null) Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color.White)
                        .border(if (chosen?.sameAs(bitmap) == true) 3.dp else 0.dp, if (chosen?.sameAs(bitmap) == true) brand() else Color.White, RoundedCornerShape(16.dp))
                        .clickable { chosen = bitmap }.padding(8.dp)
                ) {
                    Image(bitmap.asImageBitmap(), null, Modifier.weight(1f).height(70.dp))
                    TextButton({ file.delete(); chosen = null; version++ }) { Text(t("Delete")) }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Secondary("Clear", Modifier.weight(1f)) { lines.clear(); chosen = null }
            Secondary("Save signature", Modifier.weight(1f)) {
                val bitmap = ready()
                if (bitmap == null) toast(context, "Draw or choose a signature first")
                else {
                    File(signatureDir(context), "${UUID.randomUUID()}.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    version++
                    toast(context, "Signature saved on this phone")
                }
            }
        }
        Primary("Insert signature", Modifier.fillMaxWidth()) {
            val bitmap = ready()
            if (bitmap == null) toast(context, "Draw or choose a signature first")
            else runCatching {
                val pdf = Pdf(File(pdfDir(context), doc.file))
                try {
                    val name = storePicture(context, bitmap)
                    app.history(id).add(app.db, pictureMark(id, page.coerceIn(0, pdf.pages - 1), pdf, name, bitmap, 0.35f, 0.8f))
                } finally {
                    pdf.close()
                }
            }.onSuccess {
                app.changed()
                app.back()
                toast(context, "Added. Use Image in Edit tools to move or resize it")
            }.onFailure { toast(context, "Could not add the signature: ${it.message}") }
        }
        Muted("This adds a picture of your signature. It is not a certificate-based digital signature.")
    }
}
