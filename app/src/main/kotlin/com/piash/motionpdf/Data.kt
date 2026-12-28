package com.piash.motionpdf

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.time.LocalDate

data class Doc(
    val id: Long, val name: String, val file: String, val pages: Int, val size: Long,
    val subject: String, val folder: String, val favorite: Boolean, val lastPage: Int,
    val opened: Long, val added: Long
) {
    val progress: Float get() = if (pages == 0 || opened == 0L) 0f else (lastPage + 1f) / pages
}

/** A mark on a page. Coordinates are fractions (0..1) of the page, so they survive zoom. */
data class Mark(
    val id: Long, val doc: Long, val page: Int, val type: String, val color: Int,
    val width: Float, val points: List<Pair<Float, Float>>, val text: String, val comment: String
)

data class Bookmark(val id: Long, val doc: Long, val page: Int, val title: String, val note: String)
data class Note(val id: Long, val doc: Long, val page: Int, val title: String, val body: String, val updated: Long, val drawing: String)
data class Card(
    val id: Long, val deck: String, val front: String, val back: String,
    val doc: Long, val page: Int, val level: Int, val due: Long, val interval: Int
)

class Db(context: Context) : SQLiteOpenHelper(context, NAME, null, 3) {
    companion object { const val NAME = "motionpdf.db" }

    override fun onConfigure(db: SQLiteDatabase) = db.setForeignKeyConstraintsEnabled(true)

    override fun onCreate(db: SQLiteDatabase) {
        val ref = "INTEGER NOT NULL REFERENCES docs(id) ON DELETE CASCADE"
        listOf(
            "CREATE TABLE docs(id INTEGER PRIMARY KEY, name TEXT, file TEXT, pages INTEGER, size INTEGER, subject TEXT, folder TEXT, favorite INTEGER DEFAULT 0, lastPage INTEGER DEFAULT 0, opened INTEGER DEFAULT 0, added INTEGER)",
            "CREATE TABLE marks(id INTEGER PRIMARY KEY, doc $ref, page INTEGER, type TEXT, color INTEGER, width REAL, points TEXT, text TEXT, comment TEXT)",
            "CREATE TABLE bookmarks(id INTEGER PRIMARY KEY, doc $ref, page INTEGER, title TEXT, note TEXT)",
            // notes and cards may exist without a document (doc = 0)
            "CREATE TABLE notes(id INTEGER PRIMARY KEY, doc INTEGER, page INTEGER, title TEXT, body TEXT, updated INTEGER)",
            "CREATE TABLE cards(id INTEGER PRIMARY KEY, deck TEXT, front TEXT, back TEXT, doc INTEGER, page INTEGER, level INTEGER, due INTEGER)",
            "CREATE TABLE folders(name TEXT PRIMARY KEY)",
            "CREATE TABLE study(day INTEGER PRIMARY KEY, seconds INTEGER)",
            "CREATE TABLE reads(day INTEGER, doc INTEGER, page INTEGER, PRIMARY KEY(day, doc, page))",
            "CREATE TABLE pagetext(doc $ref, page INTEGER, text TEXT, PRIMARY KEY(doc, page))"
        ).forEach(db::execSQL)
        onUpgrade(db, 1, 2)
    }

    // Add ALTER TABLE steps here when the schema changes, so updates keep the user's data.
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE notes ADD COLUMN drawing TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE cards ADD COLUMN interval INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 3) syncSchema().forEach(db::execSQL)
    }

    private fun <T> list(sql: String, vararg args: Any, map: (Cursor) -> T): List<T> =
        readableDatabase.rawQuery(sql, args.map { it.toString() }.toTypedArray()).use { c ->
            buildList { while (c.moveToNext()) add(map(c)) }
        }

    private fun number(sql: String, vararg args: Any): Int = list(sql, *args) { it.getInt(0) }.firstOrNull() ?: 0

    private fun values(vararg pairs: Pair<String, Any>) = ContentValues().apply {
        for ((k, v) in pairs) when (v) {
            is String -> put(k, v)
            is Int -> put(k, v)
            is Long -> put(k, v)
            is Float -> put(k, v)
            is Boolean -> put(k, if (v) 1 else 0)
        }
    }

    fun insert(table: String, vararg pairs: Pair<String, Any>): Long =
        writableDatabase.insert(table, null, values(*pairs))

    fun update(table: String, id: Long, vararg pairs: Pair<String, Any>) {
        writableDatabase.update(table, values(*pairs), "id=?", arrayOf(id.toString()))
    }

    fun delete(table: String, id: Long) {
        writableDatabase.delete(table, "id=?", arrayOf(id.toString()))
    }

    fun docs(): List<Doc> = list("SELECT * FROM docs ORDER BY MAX(opened, added) DESC") {
        Doc(it.getLong(0), it.getString(1), it.getString(2), it.getInt(3), it.getLong(4), it.getString(5),
            it.getString(6), it.getInt(7) == 1, it.getInt(8), it.getLong(9), it.getLong(10))
    }

    fun doc(id: Long): Doc? = docs().firstOrNull { it.id == id }

    /** Removing a PDF from this phone must not erase its highlights from the cloud copy. */
    fun deleteDoc(id: Long) {
        val start = System.currentTimeMillis() - 1000
        val uid = uid("docs", id)
        delete("docs", id)
        writableDatabase.execSQL("DELETE FROM tombstones WHERE kind IN ('highlights','bookmarks') AND t >= $start")
        // one millisecond older, so the server's copy (which knows the document) wins
        writableDatabase.execSQL("UPDATE notes SET doc=0, updated=updated-1 WHERE doc=$id")
        writableDatabase.execSQL("UPDATE cards SET doc=0, updated=updated-1 WHERE doc=$id")
        if (uid.isNotEmpty()) setTombstone("doc", uid, System.currentTimeMillis())
    }

    // ---- ids and change times used by cloud sync ----

    private fun text(sql: String, vararg args: Any): String = list(sql, *args) { it.getString(0) }.firstOrNull() ?: ""
    fun uid(table: String, id: Long): String = text("SELECT uid FROM $table WHERE id=?", id)
    fun idOf(table: String, uid: String): Long =
        list("SELECT id FROM $table WHERE uid=?", uid) { it.getLong(0) }.firstOrNull() ?: 0
    fun updated(table: String, id: Long): Long =
        list("SELECT updated FROM $table WHERE id=?", id) { it.getLong(0) }.firstOrNull() ?: 0

    fun setDocUid(id: Long, uid: String) {
        writableDatabase.execSQL("UPDATE docs SET uid=? WHERE id=?", arrayOf(uid, id))
        writableDatabase.execSQL("DELETE FROM tombstones WHERE kind='doc' AND uid=?", arrayOf(uid))
    }

    fun tombstones(kind: String): Map<String, Long> =
        list("SELECT uid, t FROM tombstones WHERE kind=?", kind) { it.getString(0) to it.getLong(1) }.toMap()

    fun setTombstone(kind: String, uid: String, t: Long) =
        writableDatabase.execSQL("INSERT OR REPLACE INTO tombstones VALUES(?,?,?)", arrayOf(kind, uid, t))

    fun forgetTombstones(kind: String, uids: List<String>) = uids.forEach {
        writableDatabase.execSQL("DELETE FROM tombstones WHERE kind=? AND uid=?", arrayOf(kind, it))
    }

    /** The saved text used by search is out of date once the PDF changes. */
    fun clearText(doc: Long) = writableDatabase.execSQL("DELETE FROM pagetext WHERE doc=$doc")

    fun changedSince(time: Long): Int =
        listOf("docs", "marks", "bookmarks", "notes", "cards").sumOf { number("SELECT COUNT(*) FROM $it WHERE updated>?", time) } +
            number("SELECT COUNT(*) FROM tombstones WHERE kind<>'doc' AND t>?", time)

    fun studyDays(): List<Pair<Long, Int>> = list("SELECT day, seconds FROM study") { it.getLong(0) to it.getInt(1) }
    fun reads(): List<Triple<Long, Long, Int>> =
        list("SELECT day, doc, page FROM reads") { Triple(it.getLong(0), it.getLong(1), it.getInt(2)) }

    fun setStudy(day: Long, seconds: Int) {
        writableDatabase.execSQL("INSERT OR IGNORE INTO study VALUES($day, 0)")
        writableDatabase.execSQL("UPDATE study SET seconds = MAX(seconds, $seconds) WHERE day = $day")
    }

    /** Removes everything, used when a different account signs in on this phone. */
    fun wipe() {
        listOf("docs", "marks", "bookmarks", "notes", "cards", "folders", "study", "reads", "pagetext", "tombstones")
            .forEach { writableDatabase.execSQL("DELETE FROM $it") }
    }

    fun marks(doc: Long? = null): List<Mark> =
        list("SELECT * FROM marks" + (if (doc != null) " WHERE doc=$doc" else "") + " ORDER BY doc, page, id") {
            Mark(it.getLong(0), it.getLong(1), it.getInt(2), it.getString(3), it.getInt(4), it.getFloat(5),
                decode(it.getString(6)), it.getString(7), it.getString(8))
        }

    private fun decode(s: String) = s.split(';').filter { it.isNotEmpty() }.map {
        val (x, y) = it.split(',')
        x.toFloat() to y.toFloat()
    }

    /** keepId puts a mark back with its old id, which undo and redo rely on. */
    fun addMark(m: Mark, keepId: Boolean = false): Long {
        val row = mutableListOf<Pair<String, Any>>(
            "doc" to m.doc, "page" to m.page, "type" to m.type, "color" to m.color, "width" to m.width,
            "points" to m.points.joinToString(";") { "${it.first},${it.second}" }, "text" to m.text, "comment" to m.comment
        )
        if (keepId) row += "id" to m.id
        return insert("marks", *row.toTypedArray())
    }

    fun bookmarks(): List<Bookmark> = list("SELECT * FROM bookmarks ORDER BY doc, page") {
        Bookmark(it.getLong(0), it.getLong(1), it.getInt(2), it.getString(3), it.getString(4))
    }

    fun notes(): List<Note> = list("SELECT * FROM notes ORDER BY updated DESC") {
        Note(it.getLong(0), it.getLong(1), it.getInt(2), it.getString(3), it.getString(4), it.getLong(5), it.getString(6))
    }

    fun cards(): List<Card> = list("SELECT * FROM cards ORDER BY due") {
        Card(it.getLong(0), it.getString(1), it.getString(2), it.getString(3), it.getLong(4), it.getInt(5),
            it.getInt(6), it.getLong(7), it.getInt(8))
    }

    fun folders(): List<String> = list("SELECT name FROM folders ORDER BY name") { it.getString(0) }

    fun addFolder(name: String) {
        writableDatabase.execSQL("INSERT OR IGNORE INTO folders VALUES(?)", arrayOf(name))
    }

    fun today(): Long = LocalDate.now().toEpochDay()

    fun addStudy(seconds: Int) {
        val db = writableDatabase
        db.execSQL("INSERT OR IGNORE INTO study VALUES(${today()}, 0)")
        db.execSQL("UPDATE study SET seconds = seconds + $seconds WHERE day = ${today()}")
    }

    fun addRead(doc: Long, page: Int, day: Long = today()) =
        writableDatabase.execSQL("INSERT OR IGNORE INTO reads VALUES($day, $doc, $page)")

    fun minutes(day: Long): Int = number("SELECT seconds FROM study WHERE day=?", day) / 60
    fun secondsSince(day: Long): Int = number("SELECT IFNULL(SUM(seconds),0) FROM study WHERE day>=?", day)
    fun pagesSince(day: Long): Int = number("SELECT COUNT(*) FROM reads WHERE day>=?", day)

    fun streak(): Int {
        var day = today()
        if (number("SELECT seconds FROM study WHERE day=?", day) == 0) day--
        var n = 0
        while (number("SELECT seconds FROM study WHERE day=?", day - n) > 0) n++
        return n
    }

    fun cachedText(doc: Long): Map<Int, String> =
        list("SELECT page, text FROM pagetext WHERE doc=?", doc) { it.getInt(0) to it.getString(1) }.toMap()

    fun cacheText(doc: Long, pages: List<String>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            pages.forEachIndexed { i, t -> insert("pagetext", "doc" to doc, "page" to i, "text" to t) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }
}

/** Version 3: permanent ids, change times and a record of deletions, kept by the database itself. */
fun syncSchema(): List<String> {
    val now = "CAST((julianday('now') - 2440587.5) * 86400000 AS INTEGER)"
    val random = "lower(hex(randomblob(16)))"
    val out = mutableListOf("CREATE TABLE tombstones(kind TEXT, uid TEXT, t INTEGER, PRIMARY KEY(kind, uid))")
    for (table in listOf("docs", "marks", "bookmarks", "notes", "cards")) {
        out += "ALTER TABLE $table ADD COLUMN uid TEXT NOT NULL DEFAULT ''"
        if (table != "notes") out += "ALTER TABLE $table ADD COLUMN updated INTEGER NOT NULL DEFAULT 0" // notes have it already
    }
    // a PDF counts as changed only when its details are edited; a new one gives way to the server's copy
    out += "CREATE TRIGGER docs_changed AFTER UPDATE OF name, subject, folder, favorite ON docs WHEN NEW.updated = OLD.updated " +
        "BEGIN UPDATE docs SET updated = $now WHERE id = NEW.id; END"
    for ((table, kind) in listOf("marks" to "highlights", "bookmarks" to "bookmarks", "notes" to "notes", "cards" to "flashcards")) {
        out += "UPDATE $table SET uid = $random"
        if (table != "notes") out += "UPDATE $table SET updated = $now"
        out += "CREATE TRIGGER ${table}_uid AFTER INSERT ON $table WHEN NEW.uid = '' " +
            "BEGIN UPDATE $table SET uid = $random WHERE id = NEW.id; END"
        if (table != "notes") out += "CREATE TRIGGER ${table}_new AFTER INSERT ON $table WHEN NEW.updated = 0 " +
            "BEGIN UPDATE $table SET updated = $now WHERE id = NEW.id; END"
        out += "CREATE TRIGGER ${table}_changed AFTER UPDATE ON $table WHEN NEW.updated = OLD.updated AND OLD.uid <> '' " +
            "BEGIN UPDATE $table SET updated = $now WHERE id = NEW.id; END"
        out += "CREATE TRIGGER ${table}_gone AFTER DELETE ON $table " +
            "BEGIN INSERT OR REPLACE INTO tombstones VALUES('$kind', OLD.uid, $now); END"
    }
    return out
}
