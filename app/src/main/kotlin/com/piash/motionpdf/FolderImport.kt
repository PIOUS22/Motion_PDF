package com.piash.motionpdf

import android.content.Context
import org.json.JSONObject
import org.json.JSONArray
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import java.io.File
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Bringing a whole folder from the phone into the app, keeping its name and the folders inside it,
// and then keeping the app's copy the same as the phone's. It only reads from the phone.

private val wanted = setOf("pdf", "docx", "xlsx", "pptx", "png", "jpg", "jpeg", "webp")
private const val MOST_FILES = 500

/** A supported file found in the chosen folder. path is the app folder it belongs in. */
private class Found(val uri: Uri, val name: String, val size: Long, val modified: Long, val path: String)

/** How far the current import is, or null when none is running. */
private var progress by mutableStateOf<Pair<Int, Int>?>(null)

private fun clean(name: String) = name.replace('/', ' ').trim().ifEmpty { "Folder" }

private fun find(context: Context, tree: Uri, id: String, path: String, depth: Int, out: MutableList<Found>) {
    if (depth > 8) return
    val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
    val columns = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED
    )
    val folders = mutableListOf<Pair<String, String>>()
    val cursor = context.contentResolver.query(children, columns, null, null, null)
        ?: error("The folder could not be read")
    cursor.use {
        while (it.moveToNext() && out.size < MOST_FILES) {
            val child = it.getString(0) ?: continue
            val name = it.getString(1) ?: continue
            if (name.startsWith(".")) continue // hidden
            if (it.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) folders.add(child to name)
            else if (name.substringAfterLast('.', "").lowercase() in wanted) {
                out.add(Found(DocumentsContract.buildDocumentUriUsingTree(tree, child), name, it.getLong(3), it.getLong(4), path))
            }
        }
    }
    folders.forEach { (child, name) -> find(context, tree, child, "$path/${clean(name)}", depth + 1, out) }
}

private fun addParents(db: Db, path: String) {
    val parts = path.split('/')
    for (i in 1..parts.size) db.addFolder(parts.take(i).joinToString("/"))
}

/**
 * A file of a linked folder. file is the name of the app's copy, size and modified describe the phone's
 * file, and local is when the app's copy was written, so that editing it in the app can be noticed.
 */
private data class Entry(val file: String, val size: Long, val modified: Long, val local: Long)

/** A phone folder that is being followed. path is the app folder that mirrors it. */
private class Link(val tree: String, val path: String, val entries: MutableMap<String, Entry>, var folders: Set<String>)

private fun loadLinks(app: AppState): MutableList<Link> = runCatching {
    val all = JSONArray(app.prefs.getString("folderLinks", "[]"))
    MutableList(all.length()) { n ->
        val link = all.getJSONObject(n)
        val files = link.getJSONObject("files")
        val entries = mutableMapOf<String, Entry>()
        files.keys().forEach { key ->
            val e = files.getJSONArray(key)
            entries[key] = Entry(e.getString(0), e.getLong(1), e.getLong(2), e.getLong(3))
        }
        val folders = link.getJSONArray("folders")
        Link(link.getString("tree"), link.getString("path"), entries, (0 until folders.length()).map { folders.getString(it) }.toSet())
    }
}.getOrDefault(mutableListOf())

private fun saveLinks(app: AppState, links: List<Link>) {
    val all = JSONArray()
    links.forEach { link ->
        val files = JSONObject()
        link.entries.forEach { (key, e) -> files.put(key, JSONArray().put(e.file).put(e.size).put(e.modified).put(e.local)) }
        all.put(JSONObject().put("tree", link.tree).put("path", link.path).put("files", files).put("folders", JSONArray(link.folders.toList())))
    }
    app.prefs.edit().putString("folderLinks", all.toString()).apply()
}

private val working = Mutex()

/** The app folders that follow a phone folder. */
fun linkedFolders(app: AppState): Set<String> = loadLinks(app).map { it.path }.toSet()

/** Stops following the phone folder. The files stay in the app. */
fun stopSyncing(app: AppState, path: String) {
    val links = loadLinks(app)
    links.filter { it.path == path }.forEach {
        runCatching {
            app.activity.contentResolver.releasePersistableUriPermission(Uri.parse(it.tree), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
    links.removeAll { it.path == path }
    saveLinks(app, links)
}

/** Renames a folder of the app, with everything in it. A linked phone folder stays linked. */
fun renameFolder(app: AppState, from: String, to: String) {
    fun moved(path: String) = if (path == from || path.startsWith("$from/")) to + path.removePrefix(from) else path
    app.db.folders().filter { it == from || it.startsWith("$from/") }.forEach {
        app.db.addFolder(moved(it))
        app.db.writableDatabase.execSQL("DELETE FROM folders WHERE name=?", arrayOf(it))
    }
    app.db.docs().filter { it.folder == from || it.folder.startsWith("$from/") }.forEach {
        app.db.update("docs", it.id, "folder" to moved(it.folder))
    }
    saveLinks(app, loadLinks(app).map { Link(it.tree, moved(it.path), it.entries, it.folders.map(::moved).toSet()) })
    val favorite = app.prefs.getStringSet("favFolders", emptySet()).orEmpty()
    app.prefs.edit().putStringSet("favFolders", favorite.map(::moved).toSet()).apply()
    app.changed()
}

/** Whether the person has done something with this copy that must not be thrown away. */
private fun touched(context: Context, app: AppState, d: Doc, e: Entry): Boolean {
    val copy = File(pdfDir(context), d.file)
    return copy.lastModified() != e.local || d.favorite ||
        app.db.marks(d.id).isNotEmpty() ||
        app.db.bookmarks().any { it.doc == d.id } ||
        app.db.readableDatabase.rawQuery(
            "SELECT 1 FROM notes WHERE doc=${d.id} UNION SELECT 1 FROM cards WHERE doc=${d.id}", null
        ).use { it.moveToFirst() }
}

private fun isOpen(app: AppState, id: Long) = app.stack.any { Regex("[(, ](doc|id)=$id[,)]").containsMatchIn(it.toString()) }

private class Tally {
    var added = 0
    var updated = 0
    var removed = 0
    var renamed = 0
    var kept = 0
    var failed = 0
    var truncated = false

    val changed get() = added + updated + removed + renamed + kept > 0

    fun words() = listOf(added to "added", updated to "updated", renamed to "renamed", removed to "removed")
        .filter { it.first > 0 }.joinToString(", ") { "${it.first} ${it.second}" } +
        (if (kept > 0) "${if (added + updated + renamed + removed > 0) ". " else ""}$kept deleted on the phone kept here because you edited them" else "")
}

/** Makes the app folder match the phone folder. Throws, changing nothing, if the phone folder cannot be read. */
private suspend fun mirror(app: AppState, context: Context, link: Link, save: () -> Unit, report: Boolean): Tally {
    val tree = Uri.parse(link.tree)
    val found = mutableListOf<Found>()
    find(context, tree, DocumentsContract.getTreeDocumentId(tree), link.path, 0, found)
    val tally = Tally()
    tally.truncated = found.size >= MOST_FILES
    val docs = app.db.docs().associateBy { it.file }.toMutableMap()
    val here = found.map { it.uri.toString() }.toSet()
    val taken = link.entries.values.map { it.file }.toMutableSet()

    fun entryFor(doc: Doc, f: Found) = Entry(doc.file, f.size, f.modified, File(pdfDir(context), doc.file).lastModified())
    fun bringIn(f: Found): Doc {
        addParents(app.db, f.path)
        val id = importFile(context, app.db, f.uri, "", f.path)
        return app.db.doc(id)!!
    }

    found.forEachIndexed { i, f ->
        if (report) withContext(Dispatchers.Main) { progress = i + 1 to found.size }
        val key = f.uri.toString()
        val entry = link.entries[key]
        runCatching {
            if (entry != null) {
                val doc = docs[entry.file]
                // removed in the app by the person: leave it removed
                if (doc == null || (entry.size == f.size && entry.modified == f.modified)) return@runCatching
                if (isOpen(app, doc.id)) return@runCatching // next time
                if (touched(context, app, doc, entry)) {
                    // the edited copy stays as it is and the new one comes in beside it
                    val fresh = bringIn(f)
                    app.db.update("docs", fresh.id, "name" to "${fresh.name} (new version)")
                    link.entries[key] = entryFor(fresh, f)
                    tally.added++
                } else {
                    // read the new file completely before letting go of the old one
                    val fresh = bringIn(f)
                    val copy = File(pdfDir(context), doc.file)
                    File(pdfDir(context), fresh.file).copyTo(copy, overwrite = true)
                    File(pdfDir(context), fresh.file).delete()
                    app.db.delete("docs", fresh.id)
                    app.db.update("docs", doc.id, "pages" to fresh.pages)
                    fileChanged(context, app, doc.id)
                    link.entries[key] = entryFor(doc, f)
                    tally.updated++
                }
            } else {
                // the same size and time under a new name is a file renamed or moved on the phone
                val old = if (f.modified <= 0) null else link.entries.entries.firstOrNull {
                    it.key !in here && it.value.size == f.size && it.value.modified == f.modified &&
                        docs[it.value.file]?.extension?.equals(f.name.substringAfterLast('.'), ignoreCase = true) == true
                }
                if (old != null) {
                    val doc = docs.getValue(old.value.file)
                    addParents(app.db, f.path)
                    app.db.update("docs", doc.id, "name" to f.name.substringBeforeLast('.'), "folder" to f.path)
                    link.entries.remove(old.key)
                    link.entries[key] = old.value
                    tally.renamed++
                } else {
                    // already in the app from before the folder was linked
                    val same = docs.values.firstOrNull {
                        it.file !in taken && it.folder == f.path && it.size == f.size && it.fileName.equals(f.name, ignoreCase = true)
                    }
                    val doc = same ?: bringIn(f).also { docs[it.file] = it; tally.added++ }
                    taken.add(doc.file)
                    link.entries[key] = entryFor(doc, f)
                }
            }
            save()
        }.onFailure { tally.failed++ }
    }

    // gone from the phone; not judged when only part of the folder was read
    if (!tally.truncated) link.entries.keys.filter { it !in here }.forEach { key ->
        val entry = link.entries.getValue(key)
        val doc = app.db.docs().firstOrNull { it.file == entry.file }
        if (doc != null) {
            if (isOpen(app, doc.id)) return@forEach
            if (touched(context, app, doc, entry)) tally.kept++
            else {
                File(pdfDir(context), doc.file).delete()
                app.db.deleteDoc(doc.id)
                tally.removed++
            }
        }
        link.entries.remove(key)
        save()
    }

    // subfolders: add new ones, and drop those that left the phone once they are empty
    val now = found.map { it.path }.toSet()
    now.forEach { addParents(app.db, it) }
    if (!tally.truncated) link.folders.filter { old -> old != link.path && now.none { it == old || it.startsWith("$old/") } }
        .sortedByDescending { it.length }.forEach { old ->
            if (app.db.docs().none { it.folder == old || it.folder.startsWith("$old/") }) {
                app.db.writableDatabase.execSQL("DELETE FROM folders WHERE name=?", arrayOf(old))
            }
        }
    link.folders = now
    save()
    return tally
}

private suspend fun importFolder(app: AppState, context: Context, tree: Uri, parent: String): String = working.withLock {
    withContext(Dispatchers.IO) {
        val links = loadLinks(app)
        val before = links.firstOrNull { it.tree == tree.toString() && it.path in app.db.folders() }
        val id = DocumentsContract.getTreeDocumentId(tree)
        val name = clean(displayName(context, DocumentsContract.buildDocumentUriUsingTree(tree, id)))
        val root = before?.path ?: if (parent.isEmpty()) name else "$parent/$name"
        // picking the folder again also brings back files removed in the app
        val have = app.db.docs().map { it.file }.toSet()
        val link = Link(
            tree.toString(), root,
            before?.entries?.filterValues { it.file in have }?.toMutableMap() ?: mutableMapOf(), before?.folders ?: emptySet()
        )
        links.removeAll { it.tree == link.tree || it.path == root }
        links.add(link)
        addParents(app.db, root)
        val kept = runCatching {
            context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }.isSuccess
        val tally = mirror(app, context, link, { saveLinks(app, links) }, report = true)
        buildString {
            if (tally.added + link.entries.size == 0) append("No PDF, Word, Excel, PowerPoint or picture files in \"$name\" yet")
            else append("${tally.added} files added to \"$name\"")
            if (tally.failed > 0) append(", ${tally.failed} could not be opened")
            if (tally.truncated) append(". Only the first $MOST_FILES were read")
            if (!kept) append(". This phone does not allow following the folder for changes")
        }
    }
}

/** Looks at every linked phone folder for changes. say is true when the person asked for it. */
suspend fun syncFolders(app: AppState, say: Boolean = false) {
    val context: Context = app.activity
    if (working.isLocked) return
    working.withLock {
        val messages = mutableListOf<String>()
        var changed = false
        withContext(Dispatchers.IO) {
            val links = loadLinks(app)
            // a folder deleted in the app is no longer followed
            val folders = app.db.folders().toSet()
            if (links.removeAll { it.path !in folders }) saveLinks(app, links)
            links.forEach { link ->
                runCatching { mirror(app, context, link, { saveLinks(app, links) }, report = false) }
                    .onSuccess {
                        if (it.changed) {
                            changed = true
                            messages.add("${link.path.substringAfterLast('/')}: ${it.words()}")
                        }
                    }
                    .onFailure { if (say) messages.add("Could not read \"${link.path.substringAfterLast('/')}\". Add the folder again.") }
            }
        }
        if (changed) app.changed()
        if (messages.isNotEmpty()) toast(context, messages.joinToString("\n"))
        else if (say) toast(context, "Folders are up to date")
    }
}

/** Opens the phone's folder picker. parent is the app folder to put the new one in. */
@Composable
fun rememberFolderImport(app: AppState, parent: String = ""): () -> Unit {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree == null) return@rememberLauncherForActivityResult
        if (progress != null) return@rememberLauncherForActivityResult toast(context, "A folder is already being added")
        progress = 0 to 0
        app.activity.lifecycleScope.launch {
            runCatching { importFolder(app, context, tree, parent) }
                .onSuccess { toast(context, it) }
                .onFailure { toast(context, "Could not add the folder: ${it.message}") }
            progress = null
            app.changed()
        }
    }
    return {
        runCatching { picker.launch(null) }.onFailure { toast(context, "This phone has no folder picker") }
    }
}

/** Shown over any screen while a folder is coming in. */
@Composable
fun FolderProgress() {
    val (done, total) = progress ?: return
    AlertDialog(
        onDismissRequest = {}, confirmButton = {}, title = { Text("Adding folder") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (total == 0) "Looking for files…" else "File $done of $total")
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    )
}
