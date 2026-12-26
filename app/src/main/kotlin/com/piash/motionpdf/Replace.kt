package com.piash.motionpdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint

/**
 * The picture used for replaced or removed text: a white patch over each selected line with the
 * new words on it. The screen and the saved PDF both use it, so they look the same.
 * ratio is the page height divided by its width.
 */
fun patchBitmap(m: Mark, ratio: Float): Bitmap? {
    val lines = m.points.chunked(2).filter { it.size == 2 }
    if (lines.isEmpty()) return null
    val box = bounds(m) ?: return null
    val page = 1600f
    fun px(x: Float) = (x - box.first.first) * page
    fun py(y: Float) = (y - box.first.second) * page * ratio
    val width = px(box.second.first).toInt().coerceAtLeast(1)
    val height = py(box.second.second).toInt().coerceAtLeast(1)
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val white = Paint().apply { color = android.graphics.Color.WHITE }
    lines.forEach { (a, b) -> canvas.drawRect(px(a.first), py(a.second), px(b.first), py(b.second), white) }

    val words = m.text.split(' ').filter { it.isNotEmpty() }
    if (words.isEmpty()) return bitmap
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = m.color
        // width holds the chosen size (1 = as the old line); below zero means bold
        val size = if (m.width == 0f) 1f else kotlin.math.abs(m.width)
        textSize = (py(lines[0][1].second) - py(lines[0][0].second)) * 0.7f * size
        if (m.width < 0f) typeface = android.graphics.Typeface.DEFAULT_BOLD
    }
    // fill the selected lines in order, making the letters smaller until the words fit
    fun wrap(): List<String> {
        var next = 0
        val out = lines.map { (a, b) ->
            var row = ""
            while (next < words.size) {
                val longer = if (row.isEmpty()) words[next] else "$row ${words[next]}"
                if (row.isNotEmpty() && paint.measureText(longer) > px(b.first) - px(a.first)) break
                row = longer
                next++
            }
            row
        }.toMutableList()
        if (next < words.size) out[out.lastIndex] = out.last() + " " + words.drop(next).joinToString(" ")
        return out
    }
    fun fits(rows: List<String>) = rows.indices.all { paint.measureText(rows[it]) <= px(lines[it][1].first) - px(lines[it][0].first) }
    var rows = wrap()
    val smallest = paint.textSize * 0.6f
    while (!fits(rows) && paint.textSize > smallest) {
        paint.textSize *= 0.93f
        rows = wrap()
    }
    rows.forEachIndexed { i, row ->
        if (row.isEmpty()) return@forEachIndexed
        val (a, b) = lines[i]
        val room = px(b.first) - px(a.first)
        paint.textScaleX = (room / paint.measureText(row)).coerceAtMost(1f) // last resort: narrower letters
        canvas.drawText(row, px(a.first), py(a.second) + (py(b.second) - py(a.second)) * 0.74f, paint)
        paint.textScaleX = 1f
    }
    return bitmap
}

/** Top-left and bottom-right corners around every line of a mark. */
fun bounds(m: Mark): Pair<Pair<Float, Float>, Pair<Float, Float>>? {
    if (m.points.isEmpty()) return null
    return (m.points.minOf { it.first } to m.points.minOf { it.second }) to
        (m.points.maxOf { it.first } to m.points.maxOf { it.second })
}
