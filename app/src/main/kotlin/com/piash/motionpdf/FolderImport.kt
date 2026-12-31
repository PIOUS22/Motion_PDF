package com.piash.motionpdf

import android.content.Context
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

// Bringing a whole folder from the phone into the app, keeping its name and the folders inside it.

private val wanted = setOf("pdf", "docx", "xlsx", "pptx", "png", "jpg", "jpeg", "webp")
private const val MOST_FILES = 500

/** A supported file found in the chosen folder. path is the app folder it belongs in. */
private class Found(val uri: Uri, val name: String, val size: Long, val path: String)

/** How far the current import is, or null when none is running. */
private var progress by mutableStateOf<Pair<Int, Int>?>(null)

private fun clean(name: String) = name.replace('/', ' ').trim().ifEmpty { "Folder" }

private fun find(context: Context, tree: Uri, id: String, path: String, depth: Int, out: MutableList<Found>) {
    if (depth > 8) return
    val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
    val columns = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE
    )
    val folders = mutableListOf<Pair<String, String>>()
    context.contentResolver.query(children, columns, null, null, null)?.use {
        while (it.moveToNext() && out.size < MOST_FILES) {
            val child = it.getString(0) ?: continue
            val name = it.getString(1) ?: continue
            if (name.startsWith(".")) continue // hidden
            if (it.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) folders.add(child to name)
            else if (name.substringAfterLast('.', "").lowercase() in wanted) {
                out.add(Found(DocumentsContract.buildDocumentUriUsingTree(tree, child), name, it.getLong(3), path))
            }
        }
    }
    folders.forEach { (child, name) -> find(context, tree, child, "$path/${clean(name)}", depth + 1, out) }
}

private fun addParents(db: Db, path: String) {
    val parts = path.split('/')
    for (i in 1..parts.size) db.addFolder(parts.take(i).joinToString("/"))
}

private suspend fun importFolder(app: AppState, context: Context, tree: Uri, parent: String): String = withContext(Dispatchers.IO) {
    val id = DocumentsContract.getTreeDocumentId(tree)
    val name = clean(displayName(context, DocumentsContract.buildDocumentUriUsingTree(tree, id)))
    val root = if (parent.isEmpty()) name else "$parent/$name"
    val found = mutableListOf<Found>()
    find(context, tree, id, root, 0, found)
    addParents(app.db, root)
    // adding the same folder again brings in only what is new
    val have = app.db.docs().map { "${it.folder}|${it.fileName.lowercase()}|${it.size}" }.toMutableSet()
    var added = 0
    var failed = 0
    var skipped = 0
    found.forEachIndexed { i, file ->
        withContext(Dispatchers.Main) { progress = i + 1 to found.size }
        val key = "${file.path}|${file.name.lowercase()}|${file.size}"
        if (key in have) skipped++
        else runCatching {
            addParents(app.db, file.path)
            importFile(context, app.db, file.uri, "", file.path)
        }.onSuccess { added++; have.add(key) }.onFailure { failed++ }
    }
    buildString {
        if (found.isEmpty()) append("No PDF, Word, Excel, PowerPoint or picture files in \"$name\"")
        else append("$added files added to \"$name\"")
        if (skipped > 0) append(", $skipped already there")
        if (failed > 0) append(", $failed could not be opened")
        if (found.size >= MOST_FILES) append(". Only the first $MOST_FILES were read")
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
