package com.piash.motionpdf

import android.content.SharedPreferences
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

data class Stamp(val label: String, val color: Int, val shape: Int = 0)

val builtStamps = listOf(
    "APPROVED" to 0xFF16A34A, "REJECTED" to 0xFFEF4444, "DRAFT" to 0xFFF59E0B, "CONFIDENTIAL" to 0xFFEF4444,
    "IMPORTANT" to 0xFF2563EB, "REVIEWED" to 0xFF2563EB, "FINAL" to 0xFF0F172A, "COPY" to 0xFF7C3AED,
    "PAID" to 0xFF16A34A, "✓" to 0xFF16A34A, "✗" to 0xFFEF4444
).map { Stamp(it.first, it.second.toInt()) }

/** The stamps a person has made, one per line: colour, shape, words. */
fun savedStamps(prefs: SharedPreferences): List<Stamp> = prefs.getString("stamps", "")!!.lines().mapNotNull {
    val parts = it.split('|', limit = 3)
    if (parts.size < 3) null else Stamp(parts[2], parts[0].toIntOrNull() ?: return@mapNotNull null, parts[1].toIntOrNull() ?: 0)
}

private fun keep(prefs: SharedPreferences, stamps: List<Stamp>) =
    prefs.edit().putString("stamps", stamps.joinToString("\n") { "${it.color}|${it.shape}|${it.label}" }).apply()

@Composable
private fun StampCard(stamp: Stamp, on: Boolean, modifier: Modifier, pick: () -> Unit) {
    val corner = RoundedCornerShape(if (stamp.shape == 1) 12.dp else if (stamp.shape == 3) 24.dp else 2.dp)
    Box(
        modifier.clip(RoundedCornerShape(8.dp))
            .background(if (on) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .clickable(onClick = pick).padding(6.dp)
    ) {
        Box(Modifier.fillMaxWidth().background(Color.White, corner).border(2.dp, Color(stamp.color), corner).padding(8.dp), Alignment.Center) {
            Text(stamp.label, color = Color(stamp.color), fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

/** Choose a stamp or make one of your own. */
@Composable
fun StampPicker(prefs: SharedPreferences, chosen: Stamp, choose: (Stamp) -> Unit) {
    var own by remember { mutableStateOf(savedStamps(prefs)) }
    var words by remember { mutableStateOf("") }
    var color by remember { mutableIntStateOf(penColors[1]) }
    var shape by remember { mutableIntStateOf(0) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        (own + builtStamps).chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { StampCard(it, it == chosen, Modifier.weight(1f)) { choose(it) } }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        if (chosen in own) TextButton({
            own = own - chosen
            keep(prefs, own)
            choose(builtStamps.first())
        }) { Text("Delete \"${chosen.label}\"") }
        HorizontalDivider()
        Heading("Make your own stamp")
        OutlinedTextField(words, { words = it.replace("\n", " ").take(30) }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Stamp words") })
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            penColors.forEach { c ->
                var circle = Modifier.size(40.dp).clip(CircleShape).background(Color(c))
                if (c == color) circle = circle.border(4.dp, MaterialTheme.colorScheme.onSurfaceVariant, CircleShape)
                Box(circle.clickable { color = c })
            }
        }
        Chips(stampShapes, stampShapes[shape]) { shape = stampShapes.indexOf(it) }
        Primary("Save stamp", Modifier.fillMaxWidth(), enabled = words.isNotBlank()) {
            val made = Stamp(words.trim(), color, shape)
            own = listOf(made) + (own - made)
            keep(prefs, own)
            words = ""
            choose(made)
        }
    }
}

/** A grid of small drawings to choose a shape or arrow from. */
@Composable
fun KindPicker(kinds: List<String>, chosen: String, arrow: Boolean, pick: (String) -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    kinds.chunked(4).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.forEach { kind ->
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                        .background(if (kind == chosen) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                        .clickable { pick(kind) }.padding(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Canvas(Modifier.size(40.dp)) {
                        val w = size.width
                        val parts = if (arrow) arrowOutlines(kind, w * 0.08f, w * 0.85f, w * 0.92f, w * 0.15f, w * 0.28f)
                        else shapeOutlines(kind, w * 0.05f, w * 0.1f, w * 0.95f, w * 0.9f)
                        drawOutlines(parts, ink, 2.dp.toPx())
                    }
                    Text(kind.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            }
            repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}
