package com.piash.motionpdf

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
import kotlin.math.abs

/** The text of a line found near a tap, with its corners as fractions of the page. */
fun lineAt(words: List<Word>, x: Float, y: Float): Pair<String, List<Pair<Float, Float>>>? {
    // a line is very thin on a phone, so the nearest one within a finger's reach counts
    fun below(w: Word) = maxOf(w.top - y, 0f, y - w.bottom)
    fun beside(w: Word) = maxOf(w.left - x, 0f, x - w.right)
    val hit = words.filter { below(it) <= 0.015f && beside(it) <= 0.04f }
        .minByOrNull { below(it) * 4 + beside(it) } ?: return null
    val height = hit.bottom - hit.top
    val row = words.filter { abs(it.bottom - hit.bottom) < height / 2 }.sortedBy { it.left }
    return joined(columns(row, height).first { part -> part.any { it === hit } })
}

/** A wide gap means another column. */
private fun columns(row: List<Word>, height: Float): List<List<Word>> {
    val parts = mutableListOf(mutableListOf(row.first()))
    row.drop(1).forEach {
        if (it.left - parts.last().last().right > height * 2) parts.add(mutableListOf(it)) else parts.last().add(it)
    }
    return parts
}

private fun joined(line: List<Word>) = line.joinToString(" ") { it.text } to listOf(
    line.minOf { it.left } to line.minOf { it.top }, line.maxOf { it.right } to line.maxOf { it.bottom }
)

/** Every line on the page, from top to bottom, cut the same way as a tapped one. */
fun linesOf(words: List<Word>): List<Pair<String, List<Pair<Float, Float>>>> {
    val rows = mutableListOf<MutableList<Word>>()
    words.sortedBy { it.bottom }.forEach { w ->
        val first = rows.lastOrNull()?.first()
        if (first != null && w.bottom - first.bottom < (first.bottom - first.top) / 2) rows.last().add(w)
        else rows.add(mutableListOf(w))
    }
    return rows.flatMap { row ->
        val sorted = row.sortedBy { it.left }
        columns(sorted, sorted.first().bottom - sorted.first().top).map { joined(it) }
    }
}

/** A box drawn by hand, cut into rows so that longer text wraps like a paragraph. */
fun rows(box: List<Pair<Float, Float>>, ratio: Float): List<Pair<Float, Float>> {
    val (from, to) = box
    val n = ((to.second - from.second) * ratio / 0.024f).toInt().coerceAtLeast(1)
    val step = (to.second - from.second) / n
    return (0 until n).flatMap { listOf(from.first to from.second + step * it, to.first to from.second + step * (it + 1)) }
}

/**
 * Change text, colour, size and weight. Size and bold are offered only for text already in the PDF.
 * mark.width carries them: the size, made negative for bold.
 */
@Composable
fun TextEditor(mark: Mark, onDismiss: () -> Unit, onSave: (Mark) -> Unit) {
    var text by remember(mark) { mutableStateOf(mark.text) }
    var color by remember(mark) { mutableIntStateOf(mark.color) }
    var size by remember(mark) { mutableFloatStateOf(if (mark.width == 0f) 1f else abs(mark.width)) }
    var bold by remember(mark) { mutableStateOf(mark.width < 0f) }
    val replacing = mark.type == "replace"

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit text") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), minLines = 3)
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    penColors.forEach { c ->
                        var circle = Modifier.size(36.dp).clip(CircleShape).background(Color(c))
                        if (c == color) circle = circle.border(3.dp, MaterialTheme.colorScheme.onSurfaceVariant, CircleShape)
                        Box(circle.clickable { color = c })
                    }
                }
                if (mark.color == 0) Muted("Pick a colour only if you want to change it.")
                if (replacing) {
                    Text("Size: ${(size * 100).toInt()}%")
                    Slider(size, { size = it }, valueRange = 0.6f..1.4f)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(bold, { bold = it })
                        Text("Bold")
                    }
                    Muted("Long text gets smaller so that it stays inside the line.")
                }
            }
        },
        confirmButton = {
            TextButton({
                val width = if (!replacing) mark.width else if (bold) -size else size
                onSave(mark.copy(text = text.trim(), color = color, width = width))
                onDismiss()
            }, enabled = replacing || text.isNotBlank()) { Text("Apply") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } }
    )
}
