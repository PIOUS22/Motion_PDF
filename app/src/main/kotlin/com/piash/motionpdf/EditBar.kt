package com.piash.motionpdf

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

private val fonts = listOf("Original", "Helvetica", "Times", "Courier")
private val points = listOf(8, 9, 10, 11, 12, 14, 16, 18, 20, 24, 28, 32, 36, 48)

/** The line being edited, or a new piece of text being added. */
class LineEdit(val page: Int, first: List<Pair<Float, Float>>, found: String, val adding: Boolean = false) {
    var corners by mutableStateOf(first)
    var old by mutableStateOf(found)
    var text by mutableStateOf(found)
    var look by mutableStateOf<TextLook?>(null)
    var color by mutableIntStateOf(0) // 0 keeps the old colour
    var scale by mutableFloatStateOf(1f)
    var family by mutableIntStateOf(0)
    var bold by mutableStateOf<Boolean?>(null) // null keeps the old weight
    var italic by mutableStateOf<Boolean?>(null)
    var underline by mutableStateOf(false)
    var strike by mutableStateOf(false)
    var align by mutableIntStateOf(0) // 0 keeps the place, then left, centre, right
    var typing by mutableStateOf(adding)

    val isBold get() = bold ?: heavyName(look?.font ?: "")
    val isItalic get() = italic ?: slantName(look?.font ?: "")

    /** True if the words themselves have to be written again. */
    val rewrites get() = text != old || color != 0 || scale != 1f || family != 0 || align != 0 ||
        isBold != heavyName(look?.font ?: "") || isItalic != slantName(look?.font ?: "")

    val changed get() = if (adding) text.isNotBlank() else rewrites || underline || strike

    fun style() = EditStyle(color, scale, bold, italic, underline, strike, family, align)
}

@Composable
private fun Action(label: String, icon: ImageVector, on: Boolean = false, enabled: Boolean = true, click: () -> Unit) {
    val tint = when {
        !enabled -> MaterialTheme.colorScheme.outline
        on -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurface
    }
    Column(
        Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled = enabled, onClick = click).padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, label, tint = tint)
        Text(label, fontSize = 11.sp, color = tint)
    }
}

@Composable
private fun Pick(shown: String, width: Int, options: List<String>, enabled: Boolean, pick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.padding(horizontal = 4.dp)) {
        OutlinedButton(
            { open = true }, Modifier.width(width.dp), enabled = enabled, shape = RoundedCornerShape(8.dp),
            contentPadding = PaddingValues(horizontal = 10.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Text(shown, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurface)
            Text(" ▾", color = MaterialTheme.colorScheme.onSurface)
        }
        DropdownMenu(open, { open = false }) {
            options.forEachIndexed { i, name -> DropdownMenuItem({ Text(name) }, { open = false; pick(i) }) }
        }
    }
}

@Composable
private fun Letter(letter: String, on: Boolean, enabled: Boolean, click: () -> Unit) {
    Box(
        Modifier.padding(horizontal = 2.dp).size(44.dp).clip(RoundedCornerShape(8.dp))
            .background(if (on) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
            .clickable(enabled = enabled, onClick = click),
        Alignment.Center
    ) {
        Text(
            letter, fontSize = 20.sp,
            fontWeight = if (letter == "B") FontWeight.Bold else FontWeight.Normal,
            fontStyle = if (letter == "I") FontStyle.Italic else FontStyle.Normal,
            textDecoration = when (letter) {
                "U" -> TextDecoration.Underline
                "S" -> TextDecoration.LineThrough
                else -> TextDecoration.None
            },
            color = when {
                !enabled -> MaterialTheme.colorScheme.outline
                on -> MaterialTheme.colorScheme.onPrimaryContainer
                else -> MaterialTheme.colorScheme.onSurface
            }
        )
    }
}

/** The bottom bar of text editing. edit is null until a line is tapped. */
@Composable
fun EditBar(
    edit: LineEdit?, placing: Boolean, canUndo: Boolean, canRedo: Boolean,
    onUndo: () -> Unit, onRedo: () -> Unit, onAdd: () -> Unit, onApply: () -> Unit,
    onDelete: () -> Unit, onCancel: () -> Unit, onClose: () -> Unit, onFind: () -> Unit, onStep: (Int) -> Unit
) {
    val focus = remember { FocusRequester() }
    val compact = LocalConfiguration.current.screenHeightDp < 500
    Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
        HorizontalDivider()
        // sideways with the keyboard up there is room for one row only
        if (compact && edit != null && edit.typing) {
            Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(edit.text, { edit.text = it }, Modifier.weight(1f).focusRequester(focus), singleLine = true)
                TextButton({ edit.typing = false }) { Text("Style") }
                TextButton(onCancel) { Text("Cancel") }
                TextButton(onApply, enabled = edit.changed) { Text("Apply", fontWeight = FontWeight.Bold) }
            }
            LaunchedEffect(edit) { focus.requestFocus() }
            return@Column
        }
        Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Text", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            IconButton(onUndo, enabled = canUndo) { Icon(Icons.undo, "Undo") }
            IconButton(onRedo, enabled = canRedo) { Icon(Icons.redo, "Redo") }
            if (edit == null) TextButton(onClose) { Text("Close", fontWeight = FontWeight.Bold) }
            else {
                TextButton(onCancel) { Text("Cancel") }
                TextButton(onApply, enabled = edit.changed) { Text("Apply", fontWeight = FontWeight.Bold) }
            }
        }
        if (edit == null) Muted(
            if (placing) "Tap the page where the new text should go."
            else "Tap a line to edit it. Press and hold, then drag, to choose an area.",
            Modifier.padding(horizontal = 16.dp)
        )
        else if (edit.typing) {
            OutlinedTextField(
                edit.text, { edit.text = it },
                Modifier.fillMaxWidth().padding(horizontal = 12.dp).focusRequester(focus),
                maxLines = 3, placeholder = { Text("Type here") },
                trailingIcon = {
                    if (edit.text.isNotEmpty()) IconButton({ edit.text = "" }) { Icon(Icons.close, "Clear the words") }
                }
            )
            LaunchedEffect(edit) { focus.requestFocus() }
        } else Muted(
            if (edit.text.isBlank()) "(no text)" else edit.text.take(90), Modifier.padding(horizontal = 16.dp)
        )
        if (edit != null && !edit.adding) Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ onStep(-1) }) { Text("◀ Previous line") }
            Spacer(Modifier.weight(1f))
            TextButton({
                edit.text = edit.old
                edit.color = 0
                edit.scale = 1f
                edit.family = 0
                edit.bold = null
                edit.italic = null
                edit.underline = false
                edit.strike = false
                edit.align = 0
            }, enabled = edit.changed) { Text("Reset") }
            Spacer(Modifier.weight(1f))
            TextButton({ onStep(1) }) { Text("Next line ▶") }
        }
        val on = edit != null
        val written = edit != null && !edit.adding // added text has colour, size and bold only
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Action("Keyboard", Icons.keyboard, on = edit?.typing == true, enabled = on) { edit?.let { it.typing = !it.typing } }
            Action("Add text", Icons.addText, on = placing, click = onAdd)
            VerticalDivider(Modifier.height(32.dp).padding(horizontal = 4.dp))
            val original = edit?.look?.font.orEmpty().ifEmpty { "Original" }
            Pick(
                if (edit == null || edit.family == 0) original else fonts[edit.family], 140,
                listOf(original) + fonts.drop(1), written
            ) { edit?.family = it }
            val base = edit?.look?.size ?: 0f
            // real sizes in points when the line has real text, a percentage when it does not
            Pick(
                when {
                    edit == null -> "Size"
                    base > 0f -> "${(base * edit.scale).roundToInt()}"
                    else -> "${(edit.scale * 100).roundToInt()}%"
                }, 84,
                if (base > 0f) points.map { "$it" } else listOf("60%", "80%", "100%", "120%", "140%", "170%", "200%"), on
            ) {
                edit?.scale = if (base > 0f) points[it] / base else listOf(0.6f, 0.8f, 1f, 1.2f, 1.4f, 1.7f, 2f)[it]
            }
            Letter("B", edit?.isBold == true, on) { edit?.let { it.bold = !it.isBold } }
            Letter("I", edit?.isItalic == true, written) { edit?.let { it.italic = !it.isItalic } }
            Letter("U", edit?.underline == true, written) { edit?.let { it.underline = !it.underline } }
            Letter("S", edit?.strike == true, written) { edit?.let { it.strike = !it.strike } }
            VerticalDivider(Modifier.height(32.dp).padding(horizontal = 4.dp))
            listOf("Left", "Center", "Right").forEachIndexed { i, label ->
                TextButton({ edit?.let { it.align = if (it.align == i + 1) 0 else i + 1 } }, enabled = written) {
                    Text(t(label), fontWeight = if (edit?.align == i + 1) FontWeight.Bold else FontWeight.Normal)
                }
            }
            TextButton(onFind) { Text(t("Find and replace")) }
            VerticalDivider(Modifier.height(32.dp).padding(horizontal = 4.dp))
            penColors.forEach { c ->
                var circle = Modifier.padding(horizontal = 4.dp).size(30.dp).clip(CircleShape).background(Color(c))
                if (edit?.color == c) circle = circle.border(3.dp, MaterialTheme.colorScheme.primary, CircleShape)
                Box(circle.clickable(enabled = on) { edit?.color = c })
            }
            if (written) Action("Delete", Icons.eraser, click = onDelete)
        }
    }
}
