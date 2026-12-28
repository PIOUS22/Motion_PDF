package com.piash.motionpdf

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import kotlin.math.abs

/** old was taken away, new was put in; either may be missing. */
private class Change(val old: Mark?, val new: Mark?, val files: Files? = null)

/** The PDF itself changed: copies from before and after, and the file they belong to. */
private class Files(val target: java.io.File, val before: java.io.File, val after: java.io.File)

/** Undo and redo for one document. Lasts until the app is closed. */
class History {
    private val done = mutableStateListOf<Change>()
    private val undone = mutableStateListOf<Change>()
    val canUndo get() = done.isNotEmpty()
    val canRedo get() = undone.isNotEmpty()

    fun add(db: Db, mark: Mark) = record(Change(null, mark.copy(id = db.addMark(mark))))

    fun remove(db: Db, mark: Mark) {
        db.delete("marks", mark.id)
        record(Change(mark, null))
    }

    fun swap(db: Db, old: Mark, new: Mark) {
        db.delete("marks", old.id)
        record(Change(old, new.copy(id = db.addMark(new))))
    }

    fun changedFile(target: java.io.File, before: java.io.File, after: java.io.File) =
        record(Change(null, null, Files(target, before, after)))

    /** Returns true if the PDF file itself was changed, so it has to be opened again. */
    fun undo(db: Db): Boolean {
        val change = done.removeLastOrNull() ?: return false
        change.new?.let { db.delete("marks", it.id) }
        change.old?.let { db.addMark(it, keepId = true) }
        change.files?.let { it.before.copyTo(it.target, overwrite = true) }
        undone.add(change)
        return change.files != null
    }

    fun redo(db: Db): Boolean {
        val change = undone.removeLastOrNull() ?: return false
        change.old?.let { db.delete("marks", it.id) }
        change.new?.let { db.addMark(it, keepId = true) }
        change.files?.let { it.after.copyTo(it.target, overwrite = true) }
        done.add(change)
        return change.files != null
    }

    /** After Save the marks are part of the page, so there is nothing left to undo. */
    fun clear() {
        done.clear()
        undone.clear()
    }

    private fun record(change: Change) {
        done.add(change)
        undone.clear()
        if (done.size > 100) done.removeAt(0)
    }
}

/** Highlights, underlines and strikeouts hold one pair of corners per line. */
fun touches(m: Mark, x: Float, y: Float): Boolean {
    if (m.points.isEmpty()) return false
    val (px, py) = m.points[0]
    val pad = 0.015f
    return when (m.type) {
        "pen" -> m.points.any { abs(it.first - x) < 0.04f && abs(it.second - y) < 0.03f }
        "text" -> x >= px - pad && x <= px + 0.4f && abs(y - py) < 0.04f
        "sticky" -> abs(px - x) < 0.05f && abs(py - y) < 0.04f
        else -> m.points.chunked(2).any { pair ->
            val a = pair.first()
            val b = pair.last()
            x >= minOf(a.first, b.first) - pad && x <= maxOf(a.first, b.first) + pad &&
                y >= minOf(a.second, b.second) - pad && y <= maxOf(a.second, b.second) + pad
        }
    }
}

fun DrawScope.stroke(points: List<Offset>, color: Color, width: Float) {
    val path = Path()
    path.moveTo(points[0].x, points[0].y)
    points.drop(1).forEach { path.lineTo(it.x, it.y) }
    drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

fun DrawScope.drawMark(m: Mark, measurer: TextMeasurer) {
    val p = m.points.map { Offset(it.first * size.width, it.second * size.height) }
    if (p.isEmpty()) return
    val color = Color(m.color)
    val a = p.first()
    val b = p.last()
    val line = size.width / 300f
    val lines = p.chunked(2).filter { it.size == 2 }
    when (m.type) {
        "highlight" -> lines.forEach { (s, e) ->
            drawRect(color.copy(alpha = 0.45f), s, Size(e.x - s.x, e.y - s.y), blendMode = BlendMode.Multiply)
        }
        "underline" -> lines.forEach { (s, e) -> drawLine(color, Offset(s.x, e.y), e, line * 1.5f) }
        "strike" -> lines.forEach { (s, e) ->
            drawLine(color, Offset(s.x, (s.y + e.y) / 2), Offset(e.x, (s.y + e.y) / 2), line * 1.5f)
        }
        "shape" -> drawRect(color, a, Size(b.x - a.x, b.y - a.y), style = Stroke(m.width * size.width))
        "pen" -> if (p.size > 1) stroke(p, color, m.width * size.width)
        "sticky" -> {
            drawCircle(color, size.width / 40f, a)
            drawCircle(Color(0xFF0F172A), size.width / 40f, a, style = Stroke(line))
        }
        "text" -> if (a.x < size.width - 20 && a.y < size.height - 20) drawText(
            measurer, m.text, a,
            TextStyle(
                color = color, fontSize = (size.width * 0.035f * (if (m.width == 0f) 1f else abs(m.width))).toSp(),
                fontWeight = if (m.width < 0f) FontWeight.Bold else FontWeight.Normal
            ),
            size = Size(size.width - a.x, size.height - a.y)
        )
        "stamp" -> if (p.size > 1) {
            val box = Size(b.x - a.x, b.y - a.y)
            drawRect(color, a, box, style = Stroke(size.width / 220f))
            fun layout(px: Float) = measurer.measure(m.text, TextStyle(color = color, fontSize = px.toSp(), fontWeight = FontWeight.Bold))
            val tall = box.height * 0.6f
            var label = layout(tall)
            if (label.size.width > box.width * 0.88f) label = layout(tall * box.width * 0.88f / label.size.width)
            drawText(label, topLeft = Offset(a.x + (box.width - label.size.width) / 2, a.y + (box.height - label.size.height) / 2))
        }
        "measure" -> if (p.size > 1) {
            drawLine(color, a, b, line)
            val length = (b - a).getDistance().coerceAtLeast(1f)
            val tick = Offset(-(b.y - a.y), b.x - a.x) * (size.width / 100f / length)
            drawLine(color, a - tick, a + tick, line)
            drawLine(color, b - tick, b + tick, line)
            val label = measurer.measure(
                m.text, TextStyle(color = color, fontSize = (size.width * 0.025f).toSp(), fontWeight = FontWeight.Bold)
            )
            drawText(label, topLeft = (a + b) / 2f - Offset(0f, label.size.height.toFloat()))
        }
    }
}
