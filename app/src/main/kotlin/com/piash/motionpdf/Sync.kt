package com.piash.motionpdf

import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

val syncKinds = listOf(
    "library" to "PDF library metadata", "notes" to "Notes", "highlights" to "Highlights", "bookmarks" to "Bookmarks",
    "progress" to "Reading progress", "flashcards" to "Flashcards", "stats" to "Study statistics",
    "preferences" to "Preferences"
)

private val syncedPrefs = listOf("goal", "pomodoro", "theme", "font", "tint", "continuous", "color", "sort", "grid", "weekend")

private fun hash(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(65536)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }.take(32)
}

fun isOnline(context: Context) = context.getSystemService(ConnectivityManager::class.java).activeNetwork != null

object Sync {
    var step by mutableStateOf("")
    var error by mutableStateOf("")

    /** Two-way sync of the chosen kinds. Blocking; returns false if another sync is running. */
    fun run(context: Context, db: Db): Boolean {
        synchronized(this) {
            if (step.isNotEmpty()) return false
            step = "Starting"
            error = ""
        }
        val prefs = context.getSharedPreferences("prefs", 0)
        try {
            val started = System.currentTimeMillis()
            // the same PDF gets the same id on every phone
            db.docs().filter { it.kind == Kind.Pdf && db.uid("docs", it.id).isEmpty() }.forEach {
                val file = File(pdfDir(context), it.file)
                if (file.exists()) db.setDocUid(it.id, hash(file))
            }
            val wanted = syncKinds.map { it.first }.filter { prefs.getBoolean("sync_$it", true) }
            wanted.forEachIndexed { i, kind ->
                step = "${i + 1} of ${wanted.size}"
                when (kind) {
                    "library" -> library(context, db, prefs.getBoolean("uploadPdfs", false))
                    "preferences" -> preferences(context)
                    else -> {
                        val merged = merge(local(db, kind), Cloud.loadData(kind))
                        apply(db, kind, merged)
                        Cloud.saveData(kind, merged)
                    }
                }
            }
            prefs.edit().putLong("synced", started).apply()
            return true
        } catch (e: Exception) {
            error = e.message ?: "Sync failed"
            throw e
        } finally {
            step = ""
        }
    }

    private fun library(context: Context, db: Db, files: Boolean) {
        val mine = JSONObject()
        db.docs().forEach { d ->
            val uid = db.uid("docs", d.id)
            if (uid.isNotEmpty()) mine.put(
                uid, JSONObject().put("name", d.name).put("subject", d.subject).put("folder", d.folder)
                    .put("favorite", d.favorite).put("pages", d.pages).put("t", db.updated("docs", d.id))
            )
        }
        val merged = merge(mine, Cloud.loadData("library"))
        val uploaded = if (files) Cloud.files() else emptyMap()
        val removed = db.tombstones("doc").keys
        merged.keys().asSequence().toList().forEach { uid ->
            val r = merged.getJSONObject(uid)
            val id = db.idOf("docs", uid)
            if (r.optString("folder").isNotEmpty()) db.addFolder(r.getString("folder"))
            if (id != 0L) {
                if (r.optLong("t") > db.updated("docs", id)) db.update(
                    "docs", id, "name" to r.getString("name"), "subject" to r.optString("subject"),
                    "folder" to r.optString("folder"), "favorite" to r.optBoolean("favorite"), "updated" to r.optLong("t")
                )
            } else if (files && "$uid.pdf" in uploaded && uid !in removed) {
                val target = File(pdfDir(context), "${UUID.randomUUID()}.pdf")
                Cloud.download("$uid.pdf", target)
                db.insert(
                    "docs", "name" to r.getString("name"), "file" to target.name, "pages" to r.getInt("pages"),
                    "size" to target.length(), "subject" to r.optString("subject"), "folder" to r.optString("folder"),
                    "favorite" to r.optBoolean("favorite"), "added" to System.currentTimeMillis(), "uid" to uid,
                    "updated" to r.optLong("t")
                )
            }
        }
        if (files) db.docs().forEach { d ->
            val uid = db.uid("docs", d.id)
            val file = File(pdfDir(context), d.file)
            if (uid.isNotEmpty() && "$uid.pdf" !in uploaded && file.exists()) Cloud.upload("$uid.pdf", file)
        }
        Cloud.saveData("library", merged)
    }

    private fun preferences(context: Context) {
        val prefs = context.getSharedPreferences("prefs", 0)
        val values = JSONObject()
        syncedPrefs.forEach { key -> prefs.all[key]?.let { values.put(key, it) } }
        // the change time moves only when a value really differs from the last sync
        if (values.toString() != prefs.getString("prefsSeen", "")) {
            val first = !prefs.contains("prefsSeen")
            prefs.edit().putString("prefsSeen", values.toString())
                .putLong("prefsTime", if (first) 1 else System.currentTimeMillis()).apply()
        }
        val mine = JSONObject().put("all", JSONObject().put("values", values).put("t", prefs.getLong("prefsTime", 1)))
        val merged = merge(mine, Cloud.loadData("preferences"))
        val result = merged.getJSONObject("all").getJSONObject("values")
        val edit = prefs.edit()
        result.keys().forEach { key ->
            when (val v = result.get(key)) {
                is Boolean -> edit.putBoolean(key, v)
                is Int -> edit.putInt(key, v)
                is String -> edit.putString(key, v)
            }
        }
        val after = JSONObject()
        syncedPrefs.forEach { key -> if (result.has(key)) after.put(key, result.get(key)) }
        edit.putString("prefsSeen", after.toString()).putLong("prefsTime", merged.getJSONObject("all").getLong("t")).apply()
        Cloud.saveData("preferences", merged)
    }

    private fun docUid(db: Db, id: Long) = if (id == 0L) "" else db.uid("docs", id)

    /** What this phone has, in the server's form. */
    private fun local(db: Db, kind: String): JSONObject {
        val out = JSONObject()
        fun add(table: String, id: Long, record: JSONObject) {
            out.put(db.uid(table, id), record.put("t", db.updated(table, id)))
        }
        when (kind) {
            "highlights" -> db.marks().filter { it.type != "image" }.forEach { m ->
                val doc = docUid(db, m.doc)
                if (doc.isNotEmpty()) add(
                    "marks", m.id, JSONObject().put("doc", doc).put("page", m.page).put("type", m.type)
                        .put("color", m.color).put("width", m.width.toDouble())
                        .put("points", m.points.joinToString(";") { "${it.first},${it.second}" })
                        .put("text", m.text).put("comment", m.comment)
                )
            }
            "bookmarks" -> db.bookmarks().forEach { b ->
                val doc = docUid(db, b.doc)
                if (doc.isNotEmpty()) add(
                    "bookmarks", b.id, JSONObject().put("doc", doc).put("page", b.page).put("title", b.title).put("note", b.note)
                )
            }
            "notes" -> db.notes().forEach { n ->
                add(
                    "notes", n.id, JSONObject().put("doc", docUid(db, n.doc)).put("page", n.page).put("title", n.title)
                        .put("body", n.body).put("drawing", n.drawing)
                )
            }
            "flashcards" -> db.cards().forEach { c ->
                add(
                    "cards", c.id, JSONObject().put("doc", docUid(db, c.doc)).put("page", c.page).put("deck", c.deck)
                        .put("front", c.front).put("back", c.back).put("level", c.level).put("due", c.due)
                        .put("interval", c.interval)
                )
            }
            "progress" -> db.docs().filter { it.opened > 0 }.forEach { d ->
                val uid = db.uid("docs", d.id)
                if (uid.isNotEmpty()) out.put(uid, JSONObject().put("lastPage", d.lastPage).put("t", d.opened))
            }
            "stats" -> {
                db.studyDays().forEach { (day, seconds) -> out.put("s:$day", JSONObject().put("seconds", seconds).put("t", 1)) }
                db.reads().forEach { (day, doc, page) ->
                    val uid = docUid(db, doc)
                    if (uid.isNotEmpty()) out.put("r:$day:$uid:$page", JSONObject().put("t", 1))
                }
            }
        }
        val table = tables[kind]
        if (table != null) db.tombstones(kind).forEach { (uid, t) -> out.put(uid, JSONObject().put("del", true).put("t", t)) }
        return out
    }

    private val tables = mapOf("highlights" to "marks", "bookmarks" to "bookmarks", "notes" to "notes", "flashcards" to "cards")

    private fun apply(db: Db, kind: String, records: JSONObject) {
        records.keys().forEach { key ->
            val r = records.getJSONObject(key)
            val t = r.optLong("t")
            when (kind) {
                "progress" -> {
                    val id = db.idOf("docs", key)
                    val doc = db.doc(id)
                    if (doc != null && t > doc.opened) db.update("docs", id, "lastPage" to r.getInt("lastPage"), "opened" to t)
                }
                "stats" -> {
                    val parts = key.split(':')
                    if (parts[0] == "s") db.setStudy(parts[1].toLong(), r.getInt("seconds"))
                    else db.idOf("docs", parts[2]).let { if (it != 0L) db.addRead(it, parts[3].toInt(), parts[1].toLong()) }
                }
                else -> {
                    val table = tables.getValue(kind)
                    val id = db.idOf(table, key)
                    if (r.optBoolean("del")) {
                        if (id != 0L && t >= db.updated(table, id)) db.delete(table, id)
                        db.setTombstone(kind, key, t)
                        return@forEach
                    }
                    if (id != 0L && t <= db.updated(table, id)) return@forEach
                    val doc = r.optString("doc").let { if (it.isEmpty()) 0L else db.idOf("docs", it) }
                    // marks and bookmarks wait until their PDF is on this phone
                    if (doc == 0L && (kind == "highlights" || kind == "bookmarks")) return@forEach
                    val values = mutableListOf<Pair<String, Any>>("doc" to doc, "page" to r.getInt("page"), "uid" to key, "updated" to t)
                    fun text(vararg names: String) = names.forEach { values.add(it to r.optString(it)) }
                    when (kind) {
                        "highlights" -> {
                            text("type", "points", "text", "comment")
                            values.add("color" to r.getInt("color"))
                            values.add("width" to r.getDouble("width").toFloat())
                        }
                        "bookmarks" -> text("title", "note")
                        "notes" -> text("title", "body", "drawing")
                        else -> {
                            text("deck", "front", "back")
                            values.add("level" to r.getInt("level"))
                            values.add("due" to r.getLong("due"))
                            values.add("interval" to r.getInt("interval"))
                        }
                    }
                    if (id == 0L) db.insert(table, *values.toTypedArray()) else db.update(table, id, *values.toTypedArray())
                }
            }
        }
    }

    /** Changes made since the last successful sync. */
    fun pending(context: Context, db: Db): Int = db.changedSince(context.getSharedPreferences("prefs", 0).getLong("synced", 0))
}
