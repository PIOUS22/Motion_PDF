package com.piash.motionpdf

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

// Moving and resizing the things a person has put on a page.

/** Highlights and changed text belong to the words under them, so they stay put. */
fun movable(m: Mark) = m.type !in listOf("highlight", "underline", "strike", "replace") && m.points.isNotEmpty()

private val boxed = listOf("shape", "stamp", "image", "box", "table")

/** The round handles: both ends of a line, or the lower right corner of anything with an area. */
fun handles(m: Mark): List<Pair<Float, Float>> = when {
    m.points.size < 2 -> emptyList()
    m.type == "arrow" || m.type == "measure" -> listOf(m.points[0], m.points[1])
    m.type in boxed -> listOf(maxOf(m.points[0].first, m.points[1].first) to maxOf(m.points[0].second, m.points[1].second))
    m.type == "pen" -> listOf(m.points.maxOf { it.first } to m.points.maxOf { it.second })
    else -> emptyList()
}

/** The rectangle drawn around the chosen object. ratio is the page's height divided by its width. */
fun area(m: Mark, ratio: Float): Pair<Pair<Float, Float>, Pair<Float, Float>> {
    val (x, y) = m.points[0]
    return when (m.type) {
        "text" -> {
            val size = 0.035f * (if (m.width == 0f) 1f else kotlin.math.abs(m.width))
            val long = m.text.lines().maxOf { it.length }
            (x to y) to (minOf(1f, x + long * size * 0.55f) to y + m.text.lines().size * size * 1.3f / ratio)
        }
        "sticky" -> (x - 0.03f to y - 0.03f / ratio) to (x + 0.03f to y + 0.03f / ratio)
        else -> (m.points.minOf { it.first } to m.points.minOf { it.second }) to (m.points.maxOf { it.first } to m.points.maxOf { it.second })
    }
}

/** The object after a drag of dx, dy. handle is -1 to move all of it, or the number of the handle pulled. */
fun shifted(m: Mark, handle: Int, dx: Float, dy: Float): Mark {
    if (handle < 0) {
        // never further than the edge of the page
        val x = dx.coerceIn(-m.points.minOf { it.first }, (1f - m.points.maxOf { it.first }).coerceAtLeast(0f))
        val y = dy.coerceIn(-m.points.minOf { it.second }, (1f - m.points.maxOf { it.second }).coerceAtLeast(0f))
        return m.copy(points = m.points.map { it.first + x to it.second + y })
    }
    if (m.type == "arrow" || m.type == "measure") return m.copy(points = m.points.mapIndexed { i, p ->
        if (i == handle) (p.first + dx).coerceIn(0f, 1f) to (p.second + dy).coerceIn(0f, 1f) else p
    })
    val left = m.points.minOf { it.first }
    val top = m.points.minOf { it.second }
    val wide = (m.points.maxOf { it.first } - left).coerceAtLeast(0.001f)
    val high = (m.points.maxOf { it.second } - top).coerceAtLeast(0.001f)
    var across = ((wide + dx) / wide).coerceIn(0.03f / wide, ((1f - left) / wide).coerceAtLeast(0.03f / wide))
    var down = ((high + dy) / high).coerceIn(0.015f / high, ((1f - top) / high).coerceAtLeast(0.015f / high))
    if (m.type == "image") { // pictures and signatures keep their shape
        across = minOf(across, down)
        down = across
    }
    return m.copy(points = m.points.map { left + (it.first - left) * across to top + (it.second - top) * down })
}

private fun scaled(m: Mark, by: Float): Mark = when (m.type) {
    // width below zero means bold
    "text" -> m.copy(width = (if (m.width == 0f) 1f else m.width) * by)
    "sticky" -> m
    else -> {
        val cx = (m.points.minOf { it.first } + m.points.maxOf { it.first }) / 2
        val cy = (m.points.minOf { it.second } + m.points.maxOf { it.second }) / 2
        m.copy(points = m.points.map { (cx + (it.first - cx) * by).coerceIn(0f, 1f) to (cy + (it.second - cy) * by).coerceIn(0f, 1f) })
    }
}

/** The buttons for the chosen object. */
@Composable
fun ObjectBar(app: AppState, history: History, chosen: Mark?, choose: (Long?) -> Unit) {
    var editing by remember { mutableStateOf<Mark?>(null) }
    fun swap(new: Mark) {
        val old = chosen ?: return
        choose(history.swap(app.db, old, new))
        app.changed()
    }
    val on = chosen != null
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton({ editing = chosen }, enabled = chosen?.type in listOf("box", "table", "text")) { Text(t("Edit")) }
        TextButton({ chosen?.let { swap(scaled(it, 1.15f)) } }, enabled = on) { Text(t("Bigger")) }
        TextButton({ chosen?.let { swap(scaled(it, 1f / 1.15f)) } }, enabled = on) { Text(t("Smaller")) }
        TextButton({
            chosen?.let {
                choose(history.add(app.db, shifted(it, -1, 0.03f, 0.03f).copy(id = 0)))
                app.changed()
            }
        }, enabled = on) { Text(t("Duplicate")) }
        TextButton({
            chosen?.let {
                history.remove(app.db, it)
                choose(null)
                app.changed()
            }
        }, enabled = on) { Text(t("Delete")) }
    }
    editing?.let { m ->
        when (m.type) {
            "table" -> TableDialog(m, { editing = null }, ::swap)
            "box" -> TextBoxDialog(m, { editing = null }, ::swap)
            else -> TextEditor(m, { editing = null }, ::swap)
        }
    }
}
