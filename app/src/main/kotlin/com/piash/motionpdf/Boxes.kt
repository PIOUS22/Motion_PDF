package com.piash.motionpdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/*
 * Text boxes and tables. Both are one mark with two corners. The first line of the mark's text holds
 * the settings and the rest holds the words. Android draws them into a picture that is used on screen
 * and in the saved PDF, so the two match and Bangla comes out right.
 */

private const val CELL = '\u001f'
private const val PAGE = 1200f // the picture is made as if the page were this many pixels wide

/** fill is 0 for none. */
data class TextBoxData(val border: Boolean, val fill: Int, val words: String)

data class TableData(val rows: Int, val columns: Int, val cells: List<String>) {
    fun encode() = "$rows,$columns\n" + cells.joinToString(CELL.toString())
    fun cell(row: Int, column: Int) = cells.getOrElse(row * columns + column) { "" }
}

fun TextBoxData.encode() = "${if (border) 1 else 0},$fill\n$words"

fun textBoxData(text: String): TextBoxData {
    val head = text.substringBefore('\n').split(',')
    return TextBoxData(head[0] == "1", head.getOrNull(1)?.toIntOrNull() ?: 0, text.substringAfter('\n', ""))
}

fun tableData(text: String): TableData {
    val head = text.substringBefore('\n').split(',')
    val rows = (head[0].toIntOrNull() ?: 1).coerceIn(1, 40)
    val columns = (head.getOrNull(1)?.toIntOrNull() ?: 1).coerceIn(1, 10)
    val cells = text.substringAfter('\n', "").split(CELL)
    return TableData(rows, columns, List(rows * columns) { cells.getOrElse(it) { "" } })
}

/** Words wrapped to the width, made smaller if they would not fit the height. */
private fun write(canvas: Canvas, words: String, color: Int, size: Float, left: Float, top: Float, width: Int, height: Float) {
    if (words.isEmpty() || width < 4) return
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; textSize = size }
    fun layout() = StaticLayout.Builder.obtain(words, 0, words.length, paint, width).setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
    var made = layout()
    while (made.height > height && paint.textSize > 8f) {
        paint.textSize *= 0.9f
        made = layout()
    }
    canvas.save()
    canvas.clipRect(left, top, left + width, top + height)
    canvas.translate(left, top)
    made.draw(canvas)
    canvas.restore()
}

/** The picture of a text box or table. ratio is the page's height divided by its width. */
fun boxBitmap(m: Mark, ratio: Float): Bitmap? {
    val (from, to) = bounds(m) ?: return null
    val w = ((to.first - from.first) * PAGE).toInt().coerceIn(8, 1600)
    val h = ((to.second - from.second) * PAGE * ratio).toInt().coerceIn(8, 2400)
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val size = PAGE * 0.028f * (if (m.width == 0f) 1f else m.width)
    val line = Paint().apply { color = 0xFF334155.toInt(); style = Paint.Style.STROKE; strokeWidth = 3f }
    val pad = 8f
    if (m.type == "table") {
        val t = tableData(m.text)
        val cw = (w - 3f) / t.columns
        val ch = (h - 3f) / t.rows
        for (r in 0 until t.rows) for (c in 0 until t.columns) {
            val x = 1.5f + c * cw
            val y = 1.5f + r * ch
            canvas.drawRect(x, y, x + cw, y + ch, line)
            write(canvas, t.cell(r, c), m.color, size, x + pad, y + pad / 2, (cw - pad * 2).toInt(), ch - pad)
        }
    } else {
        val box = textBoxData(m.text)
        if (box.fill != 0) canvas.drawColor(box.fill)
        if (box.border) canvas.drawRect(1.5f, 1.5f, w - 1.5f, h - 1.5f, line)
        write(canvas, box.words, m.color, size, pad, pad, (w - pad * 2).toInt(), h - pad * 2)
    }
    return bitmap
}

private val fills = listOf(0, 0xFFFFFFFF.toInt(), 0xFFFEF08A.toInt(), 0xFFBFDBFE.toInt(), 0xFFBBF7D0.toInt())

@Composable
private fun Dots(colors: List<Int>, chosen: Int, pick: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        colors.forEach { c ->
            var circle = Modifier.size(34.dp).clip(CircleShape).background(if (c == 0) Color.LightGray else Color(c))
            circle = circle.border(if (c == chosen) 4.dp else 1.dp, MaterialTheme.colorScheme.onSurfaceVariant, CircleShape)
            Box(circle.clickable { pick(c) }, Alignment.Center) { if (c == 0) Text("✕", color = Color.Black) }
        }
    }
}

/** The words, colours and size of a text box. */
@Composable
fun TextBoxDialog(mark: Mark, onDismiss: () -> Unit, onSave: (Mark) -> Unit) {
    val start = remember { textBoxData(mark.text) }
    var words by remember { mutableStateOf(start.words) }
    var border by remember { mutableStateOf(start.border) }
    var fill by remember { mutableIntStateOf(start.fill) }
    var color by remember { mutableIntStateOf(mark.color) }
    var size by remember { mutableFloatStateOf(if (mark.width == 0f) 1f else mark.width) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Text box") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(words, { words = it }, Modifier.fillMaxWidth(), minLines = 3, placeholder = { Text("Type here") })
                Text("Text color")
                Dots(penColors, color) { color = it }
                Text("Background")
                Dots(fills, fill) { fill = it }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(border, { border = it })
                    Text("Border")
                }
                Text("Text size: ${(size * 100).toInt()}%")
                Slider(size, { size = it }, valueRange = 0.6f..3f)
            }
        },
        confirmButton = {
            TextButton(
                { onSave(mark.copy(color = color, width = size, text = TextBoxData(border, fill, words).encode())); onDismiss() },
                enabled = words.isNotBlank() || border || fill != 0
            ) { Text("Done") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } }
    )
}

/** Every cell of a table, with buttons to add or remove rows and columns. */
@Composable
fun TableDialog(mark: Mark, onDismiss: () -> Unit, onSave: (Mark) -> Unit) {
    var table by remember { mutableStateOf(tableData(mark.text)) }
    fun resize(rows: Int, columns: Int) {
        table = TableData(
            rows, columns,
            List(rows * columns) { i ->
                val r = i / columns
                val c = i % columns
                if (r < table.rows && c < table.columns) table.cell(r, c) else ""
            }
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Table") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Rows ${table.rows}", Modifier.weight(1f))
                    TextButton({ resize(table.rows - 1, table.columns) }, enabled = table.rows > 1) { Text("−") }
                    TextButton({ resize(table.rows + 1, table.columns) }, enabled = table.rows < 40) { Text("+") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Columns ${table.columns}", Modifier.weight(1f))
                    TextButton({ resize(table.rows, table.columns - 1) }, enabled = table.columns > 1) { Text("−") }
                    TextButton({ resize(table.rows, table.columns + 1) }, enabled = table.columns < 10) { Text("+") }
                }
                for (r in 0 until table.rows) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (c in 0 until table.columns) {
                        OutlinedTextField(
                            table.cell(r, c),
                            { typed ->
                                val at = r * table.columns + c
                                table = table.copy(cells = table.cells.mapIndexed { i, old -> if (i == at) typed.replace(CELL, ' ') else old })
                            },
                            Modifier.weight(1f)
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton({ onSave(mark.copy(text = table.encode())); onDismiss() }) { Text("Done") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } }
    )
}
