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

/** The text of a line found under a tap, with its corners as fractions of the page. */
fun lineAt(words: List<Word>, x: Float, y: Float): Pair<String, List<Pair<Float, Float>>>? {
    val hit = words.filter { y >= it.top && y <= it.bottom && x >= it.left - 0.02f && x <= it.right + 0.02f }
        .minByOrNull { abs((it.left + it.right) / 2 - x) } ?: return null
    val height = hit.bottom - hit.top
    val row = words.filter { abs(it.bottom - hit.bottom) < height / 2 }.sortedBy { it.left }
    // a wide gap means another column
    val parts = mutableListOf(mutableListOf(row.first()))
    row.drop(1).forEach {
        if (it.left - parts.last().last().right > height * 2) parts.add(mutableListOf(it)) else parts.last().add(it)
    }
    val line = parts.first { part -> part.any { it === hit } }
    return line.joinToString(" ") { it.text } to listOf(
        line.minOf { it.left } to line.minOf { it.top }, line.maxOf { it.right } to line.maxOf { it.bottom }
    )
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
