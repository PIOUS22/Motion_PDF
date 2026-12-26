package com.piash.motionpdf

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject

private val tabs = listOf("Overview", "Users", "Analytics", "Feedback", "Announce")

private fun day(iso: String): String = runCatching {
    date(java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli())
}.getOrDefault("")

/** Newest first from the server, oldest first on the chart. */
private fun JSONArray?.series(): List<Int> = if (this == null) emptyList() else (length() - 1 downTo 0).map { optInt(it) }

/** The server checks owner rights on every request; this screen only shows what it returns. */
@Composable
fun AdminScreen(app: AppState, tab: String) {
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) {
            when (tab) {
                "Overview" -> Overview(false)
                "Analytics" -> Overview(true)
                "Users" -> Users()
                "Feedback" -> FeedbackList()
                else -> Announcements()
            }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
            tabs.forEach {
                Text(
                    it,
                    Modifier.weight(1f).clickable {
                        app.back()
                        app.go(Route.Admin(it))
                    }.padding(vertical = 20.dp),
                    fontSize = 12.sp, textAlign = TextAlign.Center, maxLines = 1,
                    fontWeight = if (it == tab) FontWeight.Bold else FontWeight.Normal,
                    color = if (it == tab) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun Overview(analytics: Boolean) {
    val task = rememberTask()
    var stats by remember { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(Unit) { task.start({ JSONObject(Cloud.rpc("admin_stats")) }) { stats = it } }
    Screen(if (analytics) "Analytics" else "Admin overview") {
        val s = stats
        if (s == null) {
            if (task.busy) LinearProgressIndicator(Modifier.fillMaxWidth()) else Muted("Could not load. Check your internet.")
            return@Screen
        }
        fun n(key: String) = "%,d".format(s.optInt(key))
        if (!analytics) {
            Muted("Owner only.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Tile(n("registered"), "Registered users", Modifier.weight(1f))
                Tile(n("daily"), "Daily active", Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Tile(n("monthly"), "Monthly active", Modifier.weight(1f))
                Tile(n("new_week"), "New this week", Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Tile(n("verified"), "Verified", Modifier.weight(1f))
                Tile("${"%,d".format(s.optInt("registered") - s.optInt("premium"))} / ${n("premium")}", "Free / Premium", Modifier.weight(1f))
            }
            Bars(s.optJSONArray("growth").series())
        } else {
            Section("User growth")
            Bars(s.optJSONArray("growth").series())
            Section("Daily active users")
            Bars(s.optJSONArray("dau").series())
            val features = s.optJSONArray("features") ?: JSONArray()
            Group {
                ValueRow("Monthly active", n("monthly"))
                ValueRow("Retention, 30 days", "${s.optInt("retention")}%")
                ValueRow("Most used", features.optString(0, "-"))
                ValueRow("Next", features.optString(1, "-"))
            }
        }
    }
}

@Composable
private fun Users() {
    val task = rememberTask()
    var users by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("All") }
    var picked by remember { mutableStateOf<JSONObject?>(null) }
    var confirming by remember { mutableStateOf<Triple<JSONObject, Boolean, String>?>(null) }
    fun load() = task.start({ JSONArray(Cloud.rpc("admin_users")).objects() }) { users = it }
    LaunchedEffect(Unit) { load() }

    Screen("Users") {
        Labeled("Search users", query, { query = it })
        Chips(listOf("All", "Unverified", "Premium"), filter) { filter = it }
        if (task.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        val shown = users.filter {
            (it.optString("name") + it.optString("email")).contains(query, true) &&
                (filter != "Unverified" || !it.optBoolean("verified")) && (filter != "Premium" || it.optString("plan") == "premium")
        }
        if (shown.isNotEmpty()) Group {
            shown.forEach { u ->
                Row2(
                    u.optString("name").ifEmpty { u.optString("email") },
                    "Joined ${day(u.optString("joined"))}, ${if (u.optBoolean("verified")) "verified" else "unverified"}, " +
                        u.optString("plan").replaceFirstChar { it.uppercase() },
                    { picked = u }
                ) { Muted(if (u.optBoolean("suspended")) "Suspended" else "Active") }
            }
        }
        Muted("Account actions ask for confirmation. Private content is never shown.")
    }
    picked?.let { u ->
        val suspended = u.optBoolean("suspended")
        val premium = u.optString("plan") == "premium"
        val suspend = if (suspended) "Restore account" else "Suspend account"
        Choose(u.optString("email"), listOf(suspend, if (premium) "Change to Free" else "Change to Premium"), { picked = null }) {
            confirming = if (it == suspend) Triple(u, !suspended, u.optString("plan"))
            else Triple(u, suspended, if (premium) "free" else "premium")
        }
    }
    confirming?.let { (u, suspended, plan) ->
        Confirm(
            "Are you sure?", "${u.optString("email")}: ${if (suspended) "suspended" else "active"}, $plan plan.", "Confirm",
            { confirming = null }
        ) {
            task.start({
                Cloud.rpc("admin_set", JSONObject().put("target", u.getString("id")).put("set_suspended", suspended).put("set_plan", plan))
                JSONArray(Cloud.rpc("admin_users")).objects()
            }) { users = it }
        }
    }
}

@Composable
private fun FeedbackList() {
    val context = LocalContext.current
    val task = rememberTask()
    var items by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var filter by remember { mutableStateOf("All") }
    var open by remember { mutableStateOf<JSONObject?>(null) }
    var status by remember { mutableStateOf<JSONObject?>(null) }
    fun fetch() = Cloud.rows("/rest/v1/feedback?select=*&order=id.desc&limit=200").objects()
    LaunchedEffect(Unit) { task.start({ fetch() }) { items = it } }
    val names = mapOf("bug" to "Bug report", "feature" to "Feature request", "feedback" to "User feedback", "support" to "Support request", "crash" to "Crash report")

    Screen("Feedback") {
        Chips(listOf("All", "Bugs", "Features", "Support"), filter) { filter = it }
        if (task.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        val shown = items.filter {
            val kind = it.optString("kind")
            filter == "All" || (filter == "Bugs" && (kind == "bug" || kind == "crash")) ||
                (filter == "Features" && kind == "feature") || (filter == "Support" && kind == "support")
        }
        if (shown.isEmpty() && !task.busy) Muted("No messages.")
        else if (shown.isNotEmpty()) Group {
            shown.forEach { f ->
                Row2(f.optString("title"), names[f.optString("kind")] ?: f.optString("kind"), { open = f }) { Muted(f.optString("status")) }
            }
        }
    }
    open?.let { f ->
        Confirm(f.optString("title"), f.optString("message"), "Change status", { open = null }) { status = f }
    }
    status?.let { f ->
        Choose("Status", listOf("New", "Read", "Open", "Planned", "Closed"), { status = null }) { value ->
            task.start({
                Cloud.call("PATCH", "/rest/v1/feedback?id=eq.${f.getLong("id")}", JSONObject().put("status", value))
                fetch()
            }) { items = it; toast(context, "Status changed") }
        }
    }
}

@Composable
private fun Announcements() {
    val context = LocalContext.current
    val task = rememberTask()
    var items by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var title by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf<Long?>(null) }
    var confirming by remember { mutableStateOf(false) }
    fun fetch() = Cloud.rows("/rest/v1/announcements?select=*&order=id.desc&limit=50").objects()
    LaunchedEffect(Unit) { task.start({ fetch() }) { items = it } }

    fun send(publish: Boolean) {
        val body = JSONObject().put("title", title.trim()).put("message", message.trim()).put("published", publish)
        val id = draft
        task.start({
            if (id == null) Cloud.call("POST", "/rest/v1/announcements", body)
            else {
                // a draft that is published gets a new row, so phones see it as new
                if (publish) {
                    Cloud.call("POST", "/rest/v1/announcements", body)
                    Cloud.call("PATCH", "/rest/v1/announcements?id=eq.$id", JSONObject().put("title", "").put("published", false))
                } else Cloud.call("PATCH", "/rest/v1/announcements?id=eq.$id", body)
            }
            fetch()
        }) {
            items = it
            title = ""
            message = ""
            draft = null
            toast(context, if (publish) "Published" else "Draft saved")
        }
    }

    Screen("Announcements") {
        Labeled("Title", title, { title = it })
        Labeled("Message", message, { message = it }, lines = 2)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Primary("Publish update", enabled = title.isNotBlank() && !task.busy) { confirming = true }
            Secondary("Save draft") { if (title.isNotBlank()) send(false) }
        }
        Muted("Publishing asks you to confirm.")
        Section("History")
        val shown = items.filter { it.optString("title").isNotEmpty() }
        if (shown.isNotEmpty()) Group {
            shown.forEach { a ->
                val published = a.optBoolean("published")
                ValueRow(a.optString("title"), if (published) day(a.optString("created_at")) else "Draft") {
                    title = a.optString("title")
                    message = a.optString("message")
                    draft = if (published) null else a.getLong("id")
                }
            }
        }
    }
    if (confirming) Confirm("Publish to everyone?", title, "Publish", { confirming = false }) { send(true) }
}
