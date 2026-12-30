package com.piash.motionpdf

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

val Danger = Color(0xFFB91C1C)
val Success = Color(0xFF166534)

/** Runs a server request off the main thread, with a busy flag and the error shown to the person. */
class Task(private val run: (suspend () -> Unit) -> Unit) {
    var busy by mutableStateOf(false)

    fun <T> start(work: () -> T, done: (T) -> Unit = {}) {
        if (busy) return
        busy = true
        run {
            val result = withContext(Dispatchers.IO) { runCatching(work) }
            busy = false
            result.onSuccess(done).onFailure { error = it.message ?: "Could not reach the server" }
        }
    }

    var error by mutableStateOf("")
}

@Composable
fun rememberTask(): Task {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val task = remember { Task { block -> scope.launch { block() } } }
    LaunchedEffect(task.error) {
        if (task.error.isNotEmpty()) {
            toast(context, task.error)
            task.error = ""
        }
    }
    return task
}

/** A field with its label above, as in the account design. */
@Composable
fun Labeled(
    label: String, value: String, onChange: (String) -> Unit, password: Boolean = false, show: Boolean = false,
    type: KeyboardType = KeyboardType.Text, lines: Int = 1, enabled: Boolean = true
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, fontWeight = FontWeight.SemiBold)
        OutlinedTextField(
            value, onChange, Modifier.fillMaxWidth(), enabled = enabled, singleLine = lines == 1, minLines = lines,
            keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else type),
            visualTransformation = if (password && !show) PasswordVisualTransformation() else VisualTransformation.None
        )
    }
}

/** A bordered group of rows. */
@Composable
fun Group(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) { Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), content = content) }
}

@Composable
fun Row2(title: String, subtitle: String = "", onClick: (() -> Unit)? = null, end: @Composable () -> Unit = {}) {
    var m = Modifier.fillMaxWidth()
    if (onClick != null) m = m.clickable(onClick = onClick)
    Row(m.heightIn(min = 54.dp).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            if (subtitle.isNotEmpty()) Muted(subtitle)
        }
        end()
    }
}

@Composable
fun NavRow(title: String, onClick: () -> Unit) = Row2(title, onClick = onClick) { Muted("›") }

@Composable
fun ValueRow(title: String, value: String, onClick: (() -> Unit)? = null) = Row2(title, onClick = onClick) { Muted(value) }

@Composable
fun CheckRow(title: String, checked: Boolean, subtitle: String = "", onChange: (Boolean) -> Unit) =
    Row2(title, subtitle, { onChange(!checked) }) { Checkbox(checked, onChange) }

@Composable
fun Section(text: String) =
    Text(text.uppercase(), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun DangerButton(text: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick, Modifier.fillMaxWidth().heightIn(min = 44.dp), shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, Color(0xFFFCA5A5)),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.surface, contentColor = Danger)
    ) { Text(text, fontWeight = FontWeight.SemiBold) }
}

@Composable
fun Tile(value: String, label: String, modifier: Modifier = Modifier) {
    Box8(modifier) {
        Text(value, fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold)
        Muted(label)
    }
}

@Composable
fun Bars(values: List<Int>) {
    Box8 {
        val top = (values.maxOrNull() ?: 0).coerceAtLeast(1)
        Row(Modifier.fillMaxWidth().height(100.dp), Arrangement.spacedBy(8.dp), Alignment.Bottom) {
            values.forEach {
                Box(
                    Modifier.weight(1f).height((100f * it / top).coerceAtLeast(2f).dp).clip(RoundedCornerShape(4.dp))
                        .background(MaterialTheme.colorScheme.primary)
                )
            }
        }
    }
}

@Composable
fun Avatar(name: String, photo: String, size: Int) {
    val picture = remember(photo) { decodePhoto(photo) }
    Box(Modifier.size(size.dp).clip(CircleShape).background(brand()), Alignment.Center) {
        if (picture != null) androidx.compose.foundation.Image(
            picture, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop
        ) else Text(
            name.split(' ').filter { it.isNotEmpty() }.take(2).joinToString("") { it.take(1) }.uppercase(),
            color = Color.White, fontSize = (size / 3).sp, fontWeight = FontWeight.Bold
        )
    }
}
