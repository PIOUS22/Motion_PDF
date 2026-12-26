package com.piash.motionpdf

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

private const val MODEL = "claude-haiku-5-5"

private fun secret(context: Context) = context.getSharedPreferences("secret", 0)

/** Sends one question to the Anthropic API with the user's own key. */
private fun askAi(key: String, model: String, prompt: String): String {
    val c = URL("https://api.anthropic.com/v1/messages").openConnection() as HttpURLConnection
    try {
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 15000
        c.readTimeout = 90000
        c.setRequestProperty("x-api-key", key)
        c.setRequestProperty("anthropic-version", "2023-06-01")
        c.setRequestProperty("content-type", "application/json")
        val body = JSONObject().put("model", model).put("max_tokens", 2000)
            .put("system", "You help a student with their textbook. Answer from the given text. Use plain text without markdown.")
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val ok = c.responseCode in 200..299
        val reply = JSONObject((if (ok) c.inputStream else c.errorStream).bufferedReader().readText())
        check(ok) { reply.optJSONObject("error")?.optString("message") ?: "Error ${c.responseCode}" }
        val content = reply.getJSONArray("content")
        return (0 until content.length()).map { content.getJSONObject(it) }
            .filter { it.optString("type") == "text" }.joinToString("") { it.getString("text") }
    } finally {
        c.disconnect()
    }
}

@Composable
fun AiSettings(app: AppState, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var key by remember { mutableStateOf(secret(context).getString("key", "")!!) }
    var model by remember { mutableStateOf(secret(context).getString("model", MODEL)!!) }
    var confirm by remember { mutableStateOf(app.prefs.getBoolean("aiConfirm", true)) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("AI settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Muted("The assistant uses your own Anthropic API key from console.anthropic.com. API use is billed to you.")
                Field(key, "API key", { key = it })
                Field(model, "Model", { model = it })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Ask before sending", Modifier.weight(1f))
                    Switch(confirm, { confirm = it })
                }
            }
        },
        confirmButton = {
            TextButton({
                secret(context).edit().putString("key", key.trim()).putString("model", model.trim().ifEmpty { MODEL }).apply()
                app.prefs.edit().putBoolean("aiConfirm", confirm).apply()
                app.changed()
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } }
    )
}

private data class Turn(val question: String, val answer: String, val page: Int, val deck: Boolean)

/** Reads "Q: ... / A: ..." lines. */
private fun cardsIn(text: String): List<Pair<String, String>> {
    val found = mutableListOf<Pair<String, String>>()
    var question = ""
    text.lines().map { it.trim() }.forEach {
        if (it.startsWith("Q:")) question = it.drop(2).trim()
        else if (it.startsWith("A:") && question.isNotEmpty()) {
            found += question to it.drop(2).trim()
            question = ""
        }
    }
    return found
}

@Composable
fun AssistantScreen(app: AppState, id: Long, page: Int, initial: String) {
    val context = LocalContext.current
    val doc = remember { app.db.doc(id) } ?: return
    val file = remember { File(pdfDir(context), doc.file) }
    val scope = rememberCoroutineScope()
    var turns by remember { mutableStateOf<List<Turn>>(emptyList()) }
    var input by remember { mutableStateOf(initial) }
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Triple<String, String, Boolean>?>(null) }
    var settings by remember { mutableStateOf(false) }
    var allow by remember { mutableStateOf(false) }
    val hasKey = remember(app.version) { secret(context).getString("key", "")!!.isNotEmpty() }

    fun send(label: String, task: String, chapter: Boolean) {
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    var first = page
                    var last = page
                    if (chapter) {
                        // top-level entries of the contents are the chapters
                        val starts = outline(file).filter { !it.first.startsWith(" ") }.map { it.second }.filter { it >= 0 }
                        first = starts.filter { it <= page }.maxOrNull() ?: page
                        last = ((starts.filter { it > page }.minOrNull() ?: (first + 10)) - 1).coerceIn(first, doc.pages - 1)
                    }
                    val text = textOfPages(file, first, last).take(60000)
                    check(text.isNotBlank()) { "This page has no readable text (it may be a scan)" }
                    askAi(
                        secret(context).getString("key", "")!!, secret(context).getString("model", MODEL)!!,
                        "Text from \"${doc.name}\":\n<text>\n$text\n</text>\n\n$task"
                    )
                }
            }
            busy = false
            result.onSuccess { turns = turns + Turn(label, it, page, label == "Flashcards"); input = "" }
                .onFailure { toast(context, it.message ?: "Could not reach the AI service") }
        }
    }

    fun request(label: String, task: String, chapter: Boolean = false) {
        if (busy) return
        if (!app.prefs.getBoolean("aiData", false)) allow = true
        else if (!hasKey) settings = true
        else if (app.prefs.getBoolean("aiConfirm", true)) pending = Triple(label, task, chapter)
        else send(label, task, chapter)
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Box(Modifier.weight(1f)) {
            Screen("Study assistant", onBack = app::back) {
                Muted("${doc.name}, page ${page + 1}")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Secondary("Summarize chapter") { request("Summarize chapter", "Summarize this chapter for revision.", true) }
                    Secondary("Make MCQs") { request("Make MCQs", "Write 5 multiple choice questions, then the answers.") }
                    Secondary("Flashcards") {
                        request("Flashcards", "Write 6 flashcards. Each is one line starting 'Q:' followed by one line starting 'A:'.")
                    }
                    Secondary("Translate") { request("Translate", "Translate this text into Bangla.") }
                    Secondary("Simplify") { request("Simplify", "Explain this text in simple words.") }
                }
                if (!hasKey) Box8 {
                    Heading("Add your API key to use the assistant")
                    Primary("AI settings") { settings = true }
                }
                turns.forEach { t ->
                    Box(Modifier.fillMaxWidth(), Alignment.CenterEnd) {
                        Text(
                            t.question,
                            Modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.primary).padding(12.dp),
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                    Box8 {
                        Text("AI answer", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                        Text(t.answer)
                        Secondary("Source: page ${t.page + 1}") { app.go(Route.Reader(id, t.page)) }
                        val cards = if (t.deck) cardsIn(t.answer) else emptyList()
                        if (cards.isNotEmpty()) Primary("Save ${cards.size} flashcards") {
                            cards.forEach { addCard(app, doc.name, it.first, it.second, id, t.page) }
                            toast(context, "Saved to the ${doc.name} deck")
                        }
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        Row(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            OutlinedTextField(input, { input = it }, Modifier.weight(1f), placeholder = { Text("Ask about this PDF") }, maxLines = 4)
            Primary("Send", enabled = input.isNotBlank() && !busy) { request(input.trim(), input.trim()) }
        }
    }
    pending?.let { (label, task, chapter) ->
        Confirm(
            "Send to AI?", "Text from ${if (chapter) "this chapter" else "page ${page + 1}"} and your request go to Anthropic.",
            "Send", { pending = null }
        ) { send(label, task, chapter) }
    }
    if (settings) AiSettings(app) { settings = false }
    if (allow) Confirm(
        "Turn on AI data?", "This lets the assistant send pages you ask about to Anthropic. You can turn it off in Privacy Settings.",
        "Turn on", { allow = false }
    ) { app.prefs.edit().putBoolean("aiData", true).apply() }
}
