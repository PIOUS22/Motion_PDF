package com.piash.motionpdf

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.SystemClock
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

fun addCard(app: AppState, deck: String, front: String, back: String, doc: Long = 0, page: Int = 0) {
    track(app.activity, "Flashcards")
    app.db.insert(
        "cards", "deck" to deck.ifEmpty { "General" }, "front" to front, "back" to back, "doc" to doc,
        "page" to page, "level" to 0, "due" to app.db.today()
    )
    app.changed()
}

@Composable
fun StudyScreen(app: AppState) {
    val today = app.db.today()
    val goal = app.prefs.getInt("goal", 60)
    val minutes = app.db.minutes(today)
    // the week starts on Saturday, as in the design
    val saturday = today - (LocalDate.now().dayOfWeek.value + 1) % 7
    val week = remember(app.version) { (0..6).map { saturday + it to app.db.minutes(saturday + it) } }
    val monthStart = LocalDate.now().withDayOfMonth(1).toEpochDay()
    val inProgress = app.db.docs().count { it.opened > 0 && it.progress < 1f }
    val next = app.db.cards().minByOrNull { it.due }
    Screen("Study") {
        Box8 {
            Heading("Today: $minutes of $goal minutes")
            Bar(minutes.toFloat() / goal)
            Muted("${app.db.pagesSince(today)} pages read, ${app.db.streak()}-day streak")
        }
        Box8 {
            Heading("This week, minutes per day")
            val top = week.maxOf { it.second }.coerceAtLeast(goal).toFloat()
            Row(Modifier.fillMaxWidth().height(120.dp), Arrangement.spacedBy(8.dp), Alignment.Bottom) {
                week.forEach { (day, m) ->
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.fillMaxWidth().height((90 * m / top).coerceAtLeast(2f).dp).clip(RoundedCornerShape(4.dp)).background(MaterialTheme.colorScheme.primary))
                        Muted(LocalDate.ofEpochDay(day).dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH))
                    }
                }
            }
        }
        Box8 {
            Heading("Pomodoro")
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text("%d:00".format(app.prefs.getInt("pomodoro", 25)), fontSize = 32.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold)
                Primary("Start focus") { app.go(Route.Timer) }
            }
        }
        Box8 {
            Heading("This month")
            Text("${app.db.secondsSince(monthStart) / 3600} hours, ${app.db.pagesSince(monthStart)} pages, $inProgress books in progress")
        }
        Box8(onClick = { app.go(Route.Flashcards) }) {
            Heading("Next revision")
            Text(
                if (next == null) "No flashcards yet"
                else "${next.deck}, ${if (next.due <= today) "today" else if (next.due == today + 1) "tomorrow" else "in ${next.due - today} days"}"
            )
        }
    }
}

@Composable
fun TimerScreen(app: AppState) {
    val focus = remember { app.prefs.getInt("pomodoro", 25) }
    val modes = listOf("Focus $focus" to focus, "Break 5" to 5, "Long break 15" to 15)
    var mode by remember { mutableStateOf(modes[0]) }
    var left by remember { mutableIntStateOf(focus * 60) }
    var running by remember { mutableStateOf(false) }
    var session by remember { mutableIntStateOf(1) }

    DisposableEffect(running) {
        if (running) app.activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { app.activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        // based on the clock, so it stays right if the app goes to the background
        val end = SystemClock.elapsedRealtime() + left * 1000L
        while (left > 0) {
            delay(500)
            left = ((end - SystemClock.elapsedRealtime() + 999) / 1000).toInt().coerceAtLeast(0)
        }
        running = false
        if (mode == modes[0]) {
            app.db.addStudy(mode.second * 60)
            app.changed()
            session = session % 4 + 1
        }
        runCatching { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 90).startTone(ToneGenerator.TONE_PROP_BEEP2, 600) }
        notify(app.activity, 3, "Timer finished", "${mode.first} is done")
    }

    fun set(m: Pair<String, Int>) {
        running = false
        mode = m
        left = m.second * 60
    }
    Screen("Focus timer", onBack = app::back) {
        Chips(modes.map { it.first }, mode.first) { name -> set(modes.first { it.first == name }) }
        Box(Modifier.align(Alignment.CenterHorizontally).padding(32.dp).size(240.dp), Alignment.Center) {
            CircularProgressIndicator({ left / (mode.second * 60f) }, Modifier.fillMaxSize(), strokeWidth = 8.dp)
            Text("%02d:%02d".format(left / 60, left % 60), fontSize = 48.sp, fontWeight = FontWeight.Bold)
        }
        Muted("Session $session of 4", Modifier.align(Alignment.CenterHorizontally))
        val book = remember { app.db.docs().filter { it.opened > 0 }.maxByOrNull { it.opened }?.name }
        if (book != null) Text(book, Modifier.align(Alignment.CenterHorizontally), fontWeight = FontWeight.SemiBold)
        Muted("Keep this screen open while the timer runs.", Modifier.align(Alignment.CenterHorizontally))
        Primary(if (running) "Pause" else "Start focus", Modifier.fillMaxWidth()) {
            if (left == 0) left = mode.second * 60
            running = !running
        }
        Secondary("Reset", Modifier.fillMaxWidth()) { set(mode) }
    }
}

@Composable
fun FlashcardsScreen(app: AppState) {
    val all = remember(app.version) { app.db.cards() }
    val today = app.db.today()
    var chapter by remember { mutableStateOf("") }
    var picking by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var managing by remember { mutableStateOf<String?>(null) }
    val cards = if (chapter.isEmpty()) all else all.filter { it.deck == chapter }
    Screen("Flashcards", actions = { Secondary("New card") { adding = true } }) {
        val due = cards.count { it.due <= today }
        Box8 {
            Heading("$due cards to revise today")
            Primary("Start revision", Modifier.fillMaxWidth(), enabled = due > 0) { app.go(Route.Revise()) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (chapter.isEmpty()) Primary("All subjects") {} else Secondary("All subjects") { chapter = "" }
            if (chapter.isEmpty()) Secondary("Chapter") { picking = true } else Primary(chapter.take(18)) { picking = true }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Difficult" to 1, "Learning" to 2, "Mastered" to 3).forEach { (label, level) ->
                Box8(Modifier.weight(1f)) {
                    Text("${cards.count { it.level == level }}", fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold)
                    Muted(label)
                }
            }
        }
        Heading("Decks")
        if (cards.isEmpty()) Muted("No cards yet. Add one here or from a highlight.")
        cards.groupBy { it.deck }.toSortedMap().forEach { (deck, list) ->
            BookRow(
                cover(list.minOf { it.id }), deck, "${list.size} cards, ${list.count { it.due <= today }} due",
                list.count { it.level == 3 } / list.size.toFloat()
            ) { managing = deck }
        }
    }
    if (picking) Choose("Chapter", all.map { it.deck }.distinct().sorted(), { picking = false }) { chapter = it }
    if (adding) Ask("New flashcard", listOf("Deck (chapter)", "Question", "Answer"), listOf(chapter), { adding = false }) {
        if (it[1].isNotEmpty()) addCard(app, it[0], it[1], it[2])
    }
    managing?.let { deck ->
        AlertDialog(
            onDismissRequest = { managing = null }, title = { Text(deck) },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    all.filter { it.deck == deck }.forEach { c ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(c.front, Modifier.weight(1f), maxLines = 2)
                            TextButton({ app.db.delete("cards", c.id); app.changed() }) { Text("Delete") }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ managing = null; app.go(Route.Revise(deck)) }) { Text("Revise deck") } },
            dismissButton = { TextButton({ managing = null }) { Text("Close") } }
        )
    }
}

/** With a deck name it revises the whole deck, otherwise everything due today. */
@Composable
fun ReviseScreen(app: AppState, deck: String) {
    val cards = remember {
        app.db.cards().filter { if (deck.isEmpty()) it.due <= app.db.today() else it.deck == deck }
    }
    var index by remember { mutableIntStateOf(0) }
    var answer by remember { mutableStateOf(false) }
    val card = cards.getOrNull(index)
    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Secondary("Close", onClick = app::back)
            if (card != null) Text("Card ${index + 1} of ${cards.size}", fontWeight = FontWeight.SemiBold)
        }
        if (card == null) {
            Empty("All done", "Come back when more cards are due.", "Close") { app.back() }
            return@Column
        }
        Bar(index / cards.size.toFloat())
        Box8(Modifier.weight(1f)) {
            Column(
                Modifier.fillMaxWidth().heightIn(min = 320.dp).verticalScroll(rememberScrollState()),
                Arrangement.Center, Alignment.CenterHorizontally
            ) {
                Muted(card.deck)
                Spacer(Modifier.height(16.dp))
                Text(card.front, fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                if (answer) {
                    Spacer(Modifier.height(24.dp))
                    Text(card.back.ifEmpty { "No answer written" }, textAlign = TextAlign.Center)
                }
                val source = remember(card.id) { app.db.doc(card.doc) }
                if (source != null) {
                    Spacer(Modifier.height(16.dp))
                    Muted("${source.name}, page ${card.page + 1}", Modifier.clickable { app.go(Route.Reader(card.doc, card.page)) })
                }
            }
        }
        Primary(if (answer) "Hide answer" else "Show answer", Modifier.fillMaxWidth()) { answer = !answer }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // spaced repetition: each time a card is mastered again, the gap doubles
            listOf(Triple("Difficult", 1, 1), Triple("Learning", 2, 3), Triple("Mastered", 3, 7)).forEach { (label, level, days) ->
                Secondary(label, Modifier.weight(1f)) {
                    val gap = if (level == 3) maxOf(days, card.interval * 2).coerceAtMost(180) else days
                    app.db.update("cards", card.id, "level" to level, "due" to app.db.today() + gap, "interval" to gap)
                    app.changed()
                    answer = false
                    index++
                }
            }
        }
    }
}
