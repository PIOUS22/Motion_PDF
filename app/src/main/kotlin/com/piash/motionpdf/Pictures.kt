package com.piash.motionpdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.util.UUID

/** A picture from the phone, made small enough to sit inside a page. */
fun loadPicture(context: Context, uri: Uri, most: Int = 1600): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
    val options = BitmapFactory.Options().apply { inSampleSize = (maxOf(bounds.outWidth, bounds.outHeight) / most).coerceAtLeast(1) }
    return requireNotNull(context.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, options) }) {
        "That picture could not be read"
    }
}

/** Keeps a copy beside the PDFs and returns its file name. */
fun storePicture(context: Context, bitmap: Bitmap): String {
    val name = "img-${UUID.randomUUID()}.png"
    File(pdfDir(context), name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    return name
}

private fun stored(context: Context, name: String): Bitmap =
    requireNotNull(BitmapFactory.decodeFile(File(pdfDir(context), name).path)) { "The picture is missing" }

fun turnedPicture(context: Context, name: String, degrees: Int): String {
    val old = stored(context, name)
    val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
    return storePicture(context, Bitmap.createBitmap(old, 0, 0, old.width, old.height, matrix, true))
}

/** A new picture mark in the middle of the page. share is how much of the page width it takes. */
fun pictureMark(doc: Long, page: Int, pdf: Pdf, name: String, bitmap: Bitmap, share: Float, centreY: Float = 0.5f): Mark {
    val ratio = pdf.ratio(page)
    var w = share
    var h = w * bitmap.height / bitmap.width / ratio
    if (h > 0.8f) {
        w *= 0.8f / h
        h = 0.8f
    }
    val x = 0.5f - w / 2
    val y = (centreY - h / 2).coerceIn(0f, 1f - h)
    return Mark(0, doc, page, "image", 0xFF000000.toInt(), 0f, listOf(x to y, x + w to y + h), name, "")
}

@Composable
private fun Item(label: String, icon: ImageVector, enabled: Boolean, onClick: () -> Unit) {
    val color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline
    Column(
        Modifier.clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled, onClick = onClick).widthIn(min = 68.dp).padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, label, tint = color)
        Text(t(label), fontSize = 11.sp, color = color, maxLines = 1)
    }
}

/** The bottom bar of picture editing. These are pictures added in this app, not ones printed in the PDF. */
@Composable
fun ImageBar(app: AppState, pdf: Pdf, history: History, doc: Long, page: Int, chosen: Mark?, onChoose: (Long?) -> Unit) {
    val context = LocalContext.current
    var replacing by remember { mutableStateOf<Mark?>(null) }
    var asking by remember { mutableStateOf("") }

    fun change(new: Mark) {
        val old = chosen ?: return
        onChoose(history.swap(app.db, old, new))
        app.changed()
    }
    fun attempt(work: () -> Unit) {
        runCatching(work).onFailure { toast(context, "Could not change the picture: ${it.message}") }
    }
    val insert = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) attempt {
            val bitmap = loadPicture(context, uri)
            val old = replacing
            replacing = null
            if (old == null) {
                onChoose(history.add(app.db, pictureMark(doc, page, pdf, storePicture(context, bitmap), bitmap, 0.5f)))
            } else {
                // the new picture takes the old one's width
                val (a, b) = old.points[0] to old.points[1]
                val h = (b.first - a.first) * bitmap.height / bitmap.width / pdf.ratio(old.page)
                onChoose(history.swap(app.db, old, old.copy(text = storePicture(context, bitmap), points = listOf(a, b.first to a.second + h))))
            }
            app.changed()
        }
    }

    Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
        HorizontalDivider()
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(6.dp)) {
            val on = chosen != null
            Item("Insert", Icons.plus, true) { replacing = null; insert.launch(arrayOf("image/*")) }
            Item("Replace", Icons.image, on) { replacing = chosen; insert.launch(arrayOf("image/*")) }
            Item("Delete", Icons.close, on) {
                chosen?.let { history.remove(app.db, it); onChoose(null); app.changed() }
            }
            Item("Crop", Icons.measure, on) { asking = "crop" }
            Item("Resize", Icons.fullScreen, on) { asking = "resize" }
            Item("Rotate", Icons.rotate, on) {
                chosen?.let { m ->
                    attempt {
                        val (a, b) = m.points[0] to m.points[1]
                        val ratio = pdf.ratio(m.page)
                        val cx = (a.first + b.first) / 2
                        val cy = (a.second + b.second) / 2
                        // width and height change places, measured on the page
                        val w = (b.second - a.second) * ratio
                        val h = (b.first - a.first) / ratio
                        change(m.copy(text = turnedPicture(context, m.text, 90), points = listOf(cx - w / 2 to cy - h / 2, cx + w / 2 to cy + h / 2)))
                    }
                }
            }
            Item("Move", Icons.arrow, on) { asking = "move" }
        }
    }
    if (asking == "crop") Choose("Cut a strip from", listOf("Top", "Bottom", "Left", "Right"), { asking = "" }) { side ->
        chosen?.let { m ->
            attempt {
                val old = stored(context, m.text)
                val dx = (old.width * 0.1f).toInt()
                val dy = (old.height * 0.1f).toInt()
                val cut = Bitmap.createBitmap(
                    old, if (side == "Left") dx else 0, if (side == "Top") dy else 0,
                    old.width - if (side == "Left" || side == "Right") dx else 0,
                    old.height - if (side == "Top" || side == "Bottom") dy else 0
                )
                var (left, top) = m.points[0]
                var (right, bottom) = m.points[1]
                val w = right - left
                val h = bottom - top
                when (side) {
                    "Left" -> left += w * 0.1f
                    "Right" -> right -= w * 0.1f
                    "Top" -> top += h * 0.1f
                    else -> bottom -= h * 0.1f
                }
                change(m.copy(text = storePicture(context, cut), points = listOf(left to top, right to bottom)))
            }
        }
    }
    if (asking == "resize") Choose("Resize", listOf("Bigger", "Smaller"), { asking = "" }) { way ->
        chosen?.let { m ->
            val (a, b) = m.points[0] to m.points[1]
            val k = if (way == "Bigger") 1.2f else 1f / 1.2f
            change(m.copy(points = listOf(a, a.first + (b.first - a.first) * k to a.second + (b.second - a.second) * k)))
        }
    }
    if (asking == "move") Choose("Move", listOf("Left", "Right", "Up", "Down"), { asking = "" }) { way ->
        chosen?.let { m ->
            val dx = if (way == "Left") -0.03f else if (way == "Right") 0.03f else 0f
            val dy = if (way == "Up") -0.03f else if (way == "Down") 0.03f else 0f
            change(m.copy(points = m.points.map { it.first + dx to it.second + dy }))
        }
    }
}
