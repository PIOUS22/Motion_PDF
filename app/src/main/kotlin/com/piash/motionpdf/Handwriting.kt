package com.piash.motionpdf

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp

/** Strokes are stored as "x,y;x,y|x,y;x,y", both measured in pad widths. */
private fun strokes(drawing: String) = drawing.split('|').filter { it.isNotEmpty() }.map { stroke ->
    stroke.split(';').map { val (x, y) = it.split(','); Offset(x.toFloat(), y.toFloat()) }
}

@Composable
fun HandwritingPad(drawing: String, editing: Boolean, onChange: (String) -> Unit) {
    var line by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var redo by remember { mutableStateOf<List<String>>(emptyList()) }
    val current by rememberUpdatedState(drawing)
    val change by rememberUpdatedState(onChange)
    val ink = MaterialTheme.colorScheme.onSurface

    Surface(shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) {
        Canvas(
            Modifier.fillMaxWidth().height(320.dp).clipToBounds().pointerInput(editing) {
                if (!editing) return@pointerInput
                detectDragGestures(
                    onDragStart = { line = listOf(it) },
                    onDragCancel = { line = emptyList() },
                    onDragEnd = {
                        if (line.size > 1) {
                            val stroke = line.joinToString(";") { "${it.x / size.width},${it.y / size.width}" }
                            change(if (current.isEmpty()) stroke else "$current|$stroke")
                            redo = emptyList()
                        }
                        line = emptyList()
                    }
                ) { event, _ ->
                    event.consume()
                    line = line + event.position
                }
            }
        ) {
            val width = 2.5.dp.toPx()
            strokes(drawing).forEach { s -> if (s.size > 1) stroke(s.map { it * size.width }, ink, width) }
            if (line.size > 1) stroke(line, ink, width)
        }
    }
    if (editing) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Secondary("Undo") {
            if (drawing.isNotEmpty()) {
                redo = redo + drawing.substringAfterLast('|')
                onChange(drawing.substringBeforeLast('|', ""))
            }
        }
        Secondary("Redo") {
            redo.lastOrNull()?.let {
                onChange(if (drawing.isEmpty()) it else "$drawing|$it")
                redo = redo.dropLast(1)
            }
        }
        Secondary("Clear") {
            redo = drawing.split('|').filter { it.isNotEmpty() }.reversed()
            onChange("")
        }
    }
}
