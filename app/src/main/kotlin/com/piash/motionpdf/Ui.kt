package com.piash.motionpdf

import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Teal = Color(0xFF00373A)
private val Ice = Color(0xFF8BDFE6)
private val light = lightColorScheme(
    primary = Teal, onPrimary = Color.White, primaryContainer = Color(0xFF0B5356), onPrimaryContainer = Color.White,
    background = Color(0xFFEFF0F2), surface = Color.White, onBackground = Color(0xFF0D292D), onSurface = Color(0xFF0D292D),
    onSurfaceVariant = Color(0xFF4F6568), outline = Color(0xFFCBD6D8), outlineVariant = Color(0xFFDCE5E6),
    surfaceVariant = Color(0xFFDCE5E6), secondaryContainer = Color(0xFFB5EBEE), onSecondaryContainer = Teal,
    surfaceContainer = Color.White, surfaceContainerLow = Color.White, surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color(0xFFF0F1F3)
)
private val dark = darkColorScheme(
    primary = Ice, onPrimary = Color(0xFF00363A), primaryContainer = Color(0xFF0B5356), onPrimaryContainer = Color.White,
    background = Color(0xFF111416), surface = Color(0xFF1B2122), onBackground = Color(0xFFE8F1F2), onSurface = Color(0xFFE8F1F2),
    onSurfaceVariant = Color(0xFF9FB3B5), outline = Color(0xFF344142), outlineVariant = Color(0xFF2A3536),
    surfaceVariant = Color(0xFF2A3536), secondaryContainer = Color(0xFF0B5356), onSecondaryContainer = Color.White,
    surfaceContainer = Color(0xFF1B2122), surfaceContainerLow = Color(0xFF1B2122),
    surfaceContainerHigh = Color(0xFF222A2B), surfaceContainerHighest = Color(0xFF2A3536)
)

/** The dark teal of the design's buttons and banners, in both themes. */
@Composable
fun brand(): Color = if (MaterialTheme.colorScheme.background.luminance() > 0.5f) Teal else Color(0xFF0B5356)

/** The sky that fades into the page behind every screen. */
@Composable
fun Modifier.appBackground(): Modifier {
    val day = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val bottom = MaterialTheme.colorScheme.background
    return background(Brush.verticalGradient(0f to (if (day) Ice else Color(0xFF00363A)), 0.55f to bottom, 1f to bottom))
}

val highlightColors = listOf(0xFFFDE047, 0xFF86EFAC, 0xFF93C5FD, 0xFFF9A8D4, 0xFFFDBA74).map { it.toInt() }
val penColors = listOf(0xFF0F172A, 0xFF2563EB, 0xFFEF4444, 0xFF16A34A, 0xFFF59E0B).map { it.toInt() }
private val coverColors = listOf(0xFF4F46E5, 0xFF0F766E, 0xFFB45309, 0xFFBE185D, 0xFF334155).map { Color(it) }
fun cover(id: Long) = coverColors[((id - 1).coerceAtLeast(0) % coverColors.size).toInt()]

private val inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal), Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold), Font(R.font.inter_bold, FontWeight.Bold)
)

/** Body 14, secondary 13, caption 12, as in the design system. Bangla falls back to Noto Sans Bengali. */
private fun typography(family: FontFamily): Typography {
    val t = Typography()
    fun TextStyle.f() = copy(fontFamily = family)
    return Typography(
        displayLarge = t.displayLarge.f(), displayMedium = t.displayMedium.f(), displaySmall = t.displaySmall.f(),
        headlineLarge = t.headlineLarge.f(), headlineMedium = t.headlineMedium.f(), headlineSmall = t.headlineSmall.f(),
        titleLarge = t.titleLarge.f(), titleMedium = t.titleMedium.f(), titleSmall = t.titleSmall.f(),
        bodyLarge = t.bodyLarge.f().copy(fontSize = 14.sp, lineHeight = 22.sp, letterSpacing = 0.sp),
        bodyMedium = t.bodyMedium.f(), bodySmall = t.bodySmall.f(),
        labelLarge = t.labelLarge.f(), labelMedium = t.labelMedium.f(), labelSmall = t.labelSmall.f()
    )
}

@Composable
fun AppTheme(isDark: Boolean, font: String, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isDark) dark else light,
        shapes = Shapes(
            extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(8.dp),
            large = RoundedCornerShape(22.dp), extraLarge = RoundedCornerShape(24.dp)
        ),
        typography = typography(if (font == "Inter") inter else FontFamily.Default),
        content = content
    )
}

private fun icon(path: String): ImageVector =
    ImageVector.Builder(defaultWidth = 22.dp, defaultHeight = 22.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(
            pathData = addPathNodes(path), stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round
        ).build()

object Icons {
    val home = icon("M4 11 L12 4 L20 11 V20 H4 Z")
    val fullScreen = icon("M4 9 V4 H9 M15 4 H20 V9 M20 15 V20 H15 M9 20 H4 V15")
    val rotate = icon("M5 12 A7 7 0 1 0 8 6 M8 2 V6 H12")
    val library = icon("M5 4 V20 M10 4 V20 M14 5 L20 19")
    val notes = icon("M5 3 H19 V21 H5 Z M8 8 H16 M8 12 H16 M8 16 H13")
    val study = icon("M12 3 A9 9 0 1 0 12.01 3 Z M12 7 V12 L15 14")
    val profile = icon("M12 4 A4 4 0 1 0 12.01 4 Z M4 21 C4 13 20 13 20 21")
    val file = icon("M6 3 H14 L19 8 V21 H6 Z M14 3 V8 H19")
    val back = icon("M15 5 L8 12 L15 19")
    val next = icon("M9 5 L16 12 L9 19")
    val search = icon("M10 4 A6 6 0 1 0 10.01 4 Z M15 15 L20 20")
    val bookmark = icon("M7 4 H17 V20 L12 16 L7 20 Z")
    val more = icon("M12 5 V5.1 M12 12 V12.1 M12 19 V19.1")
    val select = icon("M6 4 L18 12 L12 13 L9 19 Z")
    val move = icon("M12 3 V21 M3 12 H21 M9 6 L12 3 L15 6 M9 18 L12 21 L15 18 M6 9 L3 12 L6 15 M18 9 L21 12 L18 15")
    val textBox = icon("M3 5 H21 V19 H3 Z M8 9 H16 M12 9 V15")
    val table = icon("M3 4 H21 V20 H3 Z M3 10 H21 M3 15 H21 M9 4 V20 M15 4 V20")
    val highlight = icon("M7 15 L16 6 L19 9 L10 18 L6 19 Z M5 22 H19")
    val underline = icon("M7 4 V11 C7 18 17 18 17 11 V4 M5 21 H19")
    val strike = icon("M4 12 H20 M16 7 C14 3 7 4 8 9 M8 17 C10 21 18 20 16 15")
    val pen = icon("M5 19 L6 15 L16 5 L19 8 L9 18 Z")
    val marker = icon("M8 14 L15 4 L20 8 L13 17 Z M8 14 L5 20 L13 17")
    val eraser = icon("M4 15 L13 6 L20 13 L14 19 H8 Z")
    val shape = icon("M4 4 H14 V14 H4 Z M15 10 A5 5 0 1 0 15.01 10 Z")
    val text = icon("M5 5 H19 M12 5 V20")
    val note = icon("M5 4 H19 V14 L14 20 H5 Z M19 14 H14 V20")
    val edit = icon("M4 20 H9 L19 10 L14 5 L4 15 Z M12 7 L17 12 M13 20 H20")
    val pages = icon("M4 4 H10 V10 H4 Z M14 4 H20 V10 H14 Z M4 14 H10 V20 H4 Z M14 14 H20 V20 H14 Z")
    val scroll = icon("M6 3 H18 V10 H6 Z M6 14 H18 V21 H6 Z")
    val single = icon("M6 4 H18 V20 H6 Z")
    val sliders = icon("M4 8 H20 M4 16 H20 M15 5 V11 M9 13 V19")
    val undo = icon("M9 6 L4 11 L9 16 M4 11 H14 C22 11 22 20 14 20")
    val keyboard = icon("M3 6 H21 V18 H3 Z M6 10 H6.1 M10 10 H10.1 M14 10 H14.1 M18 10 H18.1 M8 14 H16")
    val addText = icon("M4 6 H14 M9 6 V19 M14 16 H21 M17.500 12.500 V19.500")
    val stamp = icon("M9 4 H15 V8 L13.500 14 H10.500 L9 8 Z M5 14 H19 V17 H5 Z M5 21 H19")
    val measure = icon("M3 8 H21 V16 H3 Z M7 8 V12 M11 8 V11 M15 8 V12 M19 8 V11")
    val plus = icon("M12 5 V19 M5 12 H19")
    val scan = icon("M4 8 V4 H8 M16 4 H20 V8 M20 16 V20 H16 M8 20 H4 V16 M4 12 H20")
    val sun = icon("M12 8 A4 4 0 1 0 12.01 8 Z M12 2 V4 M12 20 V22 M2 12 H4 M20 12 H22 M4.900 4.900 L6.300 6.300 M17.700 17.700 L19.100 19.100 M4.900 19.100 L6.300 17.700 M17.700 6.300 L19.100 4.900")
    val folder = icon("M3 6 H10 L12 8 H21 V19 H3 Z")
    val star = icon("M12 4 L14.500 9.200 L20 10 L16 14 L17 19.500 L12 16.800 L7 19.500 L8 14 L4 10 L9.500 9.200 Z")
    val gear = icon("M12 9 A3 3 0 1 0 12.01 9 Z M12 3 V6 M12 18 V21 M3 12 H6 M18 12 H21 M5.600 5.600 L7.700 7.700 M16.300 16.300 L18.400 18.400 M5.600 18.400 L7.700 16.300 M16.300 7.700 L18.400 5.600")
    val image = icon("M4 5 H20 V19 H4 Z M4 16 L9 11 L14 16 L17 13 L20 16 M15 8.500 H15.1")
    val close = icon("M6 6 L18 18 M18 6 L6 18")
    val arrow = icon("M5 19 L19 5 M10 5 H19 V14")
    val comment = icon("M4 5 H20 V17 H10 L5 21 V17 H4 Z")
    val share = icon("M12 15 V4 M8 8 L12 4 L16 8 M7 11 H5 V20 H19 V11 H17")
    val redo = icon("M15 6 L20 11 L15 16 M20 11 H10 C2 11 2 20 10 20")
}

@Composable
fun RoundButton(picture: ImageVector, label: String, onClick: () -> Unit) {
    Surface(Modifier.size(48.dp), shape = CircleShape, color = MaterialTheme.colorScheme.surface) {
        IconButton(onClick) { Icon(picture, t(label)) }
    }
}

/** A white rounded card without a border. */
@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), content = content)
    }
}

@Composable
fun Screen(
    title: String, onBack: (() -> Unit)? = null, scroll: Boolean = true,
    actions: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit
) {
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 14.dp).heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (onBack != null) RoundButton(Icons.back, "Back", onBack)
            Text(
                t(title), Modifier.weight(1f), fontSize = if (onBack == null) 28.sp else 20.sp, fontWeight = FontWeight.Bold,
                textAlign = if (onBack == null) TextAlign.Start else TextAlign.Center,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            actions()
            if (onBack != null) Spacer(Modifier.widthIn(min = 8.dp))
        }
        val state = rememberScrollState()
        Column(
            Modifier.weight(1f).fillMaxWidth().then(if (scroll) Modifier.verticalScroll(state) else Modifier),
            verticalArrangement = Arrangement.spacedBy(12.dp), content = content
        )
    }
}

@Composable
fun Primary(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick, modifier.heightIn(min = 46.dp), enabled = enabled, shape = CircleShape,
        colors = ButtonDefaults.buttonColors(containerColor = brand(), contentColor = Color.White),
        contentPadding = PaddingValues(horizontal = 16.dp)
    ) { Text(t(text), fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center) }
}

@Composable
fun Secondary(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(
        onClick, modifier.heightIn(min = 46.dp), shape = CircleShape,
        contentPadding = PaddingValues(horizontal = 16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface
        )
    ) { Text(t(text), fontWeight = FontWeight.SemiBold, maxLines = 1) }
}

@Composable
fun Chips(options: List<String>, selected: String, onSelect: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { if (it == selected) Primary(it) { onSelect(it) } else Secondary(it) { onSelect(it) } }
    }
}

@Composable
fun Box8(
    modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, onLongClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    var m = modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp))
    if (onClick != null || onLongClick != null) m = m.combinedClickable(onClick = onClick ?: {}, onLongClick = onLongClick)
    Surface(m, shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
fun Heading(text: String) = Text(t(text), fontSize = 18.sp, fontWeight = FontWeight.Bold)

@Composable
fun Muted(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun Bar(value: Float) {
    Box(Modifier.fillMaxWidth().height(4.dp).background(MaterialTheme.colorScheme.surfaceVariant)) {
        Box(Modifier.fillMaxWidth(value.coerceIn(0f, 1f)).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
    }
}

@Composable
fun BookRow(
    color: Color, title: String, subtitle: String, progress: Float, onLongClick: (() -> Unit)? = null, onClick: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(40.dp, 54.dp).clip(RoundedCornerShape(4.dp)).background(color))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Muted(subtitle)
            Bar(progress)
        }
    }
}

@Composable
fun Setting(label: String, value: String = "", onClick: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(t(label), Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            Muted(t(value))
        }
    }
}

@Composable
fun Empty(title: String, text: String, button: String? = null, onClick: () -> Unit = {}) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 64.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(t(title), fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Muted(t(text))
        if (button != null) Primary(button, Modifier.fillMaxWidth(), onClick = onClick)
    }
}

@Composable
fun Field(value: String, label: String, onChange: (String) -> Unit, lines: Int = 1, number: Boolean = false) {
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth(), placeholder = { Text(label) }, minLines = lines,
        singleLine = lines == 1,
        keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Number else KeyboardType.Text)
    )
}

/** A dialog with one or more text fields. */
@Composable
fun Ask(title: String, labels: List<String>, initial: List<String> = emptyList(), onDismiss: () -> Unit, onOk: (List<String>) -> Unit) {
    val values = remember { mutableStateListOf<String>().apply { labels.indices.forEach { add(initial.getOrElse(it) { "" }) } } }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                labels.forEachIndexed { i, label -> Field(values[i], label, { values[i] = it }) }
            }
        },
        confirmButton = { TextButton({ onOk(values.map { it.trim() }); onDismiss() }) { Text("Save") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun Choose(title: String, options: List<String>, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) }, confirmButton = {},
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                options.forEach { Setting(it) { onPick(it); onDismiss() } }
            }
        }
    )
}

@Composable
fun Confirm(title: String, text: String, ok: String, onDismiss: () -> Unit, onOk: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) }, text = { Text(text) },
        confirmButton = { TextButton({ onDismiss(); onOk() }) { Text(ok) } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } }
    )
}
