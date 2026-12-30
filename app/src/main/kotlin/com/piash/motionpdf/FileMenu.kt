package com.piash.motionpdf

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** A file stays off the Home lists until it is opened again. */
fun onHomeList(app: AppState, d: Doc) = app.prefs.getLong("hide${d.id}", 0L) < maxOf(d.opened, d.added)

/** Sends copies to another app. PDFs go with their highlights and drawings written in. */
fun shareDocs(app: AppState, context: Context, docs: List<Doc>) {
    if (docs.isEmpty()) return
    app.activity.lifecycleScope.launch {
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val folder = File(context.cacheDir, "share").apply { deleteRecursively(); mkdirs() }
                docs.mapIndexed { i, d ->
                    val name = d.name.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(60).ifBlank { "Document" }
                    var target = File(folder, "$name.${d.extension}")
                    if (target.exists()) target = File(folder, "$name $i.${d.extension}")
                    if (d.kind != Kind.Pdf || app.db.marks(d.id).isEmpty()) File(pdfDir(context), d.file).copyTo(target)
                    else target.outputStream().use { writeMarked(context, app, d, it) }
                    target
                }
            }
        }
        result.onSuccess { files ->
            val uris = ArrayList(files.map { FileProvider.getUriForFile(context, "${context.packageName}.files", it) })
            val types = docs.map { mimeOf(it.extension) }.distinct()
            val send = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE)
                .setType(if (types.size == 1) types[0] else "*/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (uris.size == 1) send.putExtra(Intent.EXTRA_STREAM, uris[0]) else send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            send.clipData = ClipData.newRawUri("", uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
            context.startActivity(Intent.createChooser(send, "Share"))
        }.onFailure { toast(context, "Could not share: ${it.message}") }
    }
}

private fun duplicate(app: AppState, context: Context, d: Doc) {
    app.activity.lifecycleScope.launch {
        withContext(Dispatchers.IO) { runCatching { saveCopy(context, app, d) } }
            .onSuccess { toast(context, "Added $it") }
            .onFailure { toast(context, "Could not duplicate: ${it.message}") }
        app.changed()
    }
}

/** The menu shown after pressing and holding a file. */
@Composable
fun FileMenu(app: AppState, d: Doc, onHome: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var step by remember { mutableStateOf("menu") }

    if (step == "menu") ModalBottomSheet(onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp).verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Text(d.name, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Setting("Open") { onDismiss(); app.go(Route.Reader(d.id)) }
            Setting("Rename") { step = "rename" }
            Setting("Share") { onDismiss(); shareDocs(app, context, listOf(d)) }
            Setting("Duplicate") { onDismiss(); duplicate(app, context, d) }
            Setting(if (d.favorite) "Remove from favorites" else "Add to favorites") {
                app.db.update("docs", d.id, "favorite" to !d.favorite)
                app.changed()
                onDismiss()
            }
            Setting("Move to folder") { step = "move" }
            if (d.folder.isNotEmpty()) Setting("Remove from this folder", d.folder.substringAfterLast('/')) {
                app.db.update("docs", d.id, "folder" to "")
                app.changed()
                onDismiss()
            }
            if (onHome) Setting("Remove from here", "Stays in Library") {
                app.prefs.edit().putLong("hide${d.id}", System.currentTimeMillis()).apply()
                app.changed()
                onDismiss()
            }
            Setting("Details") { onDismiss(); app.go(Route.Details(d.id)) }
            Setting("Remove from storage", "Delete") { step = "delete" }
        }
    }
    if (step == "rename") Ask("Rename", listOf("Name"), listOf(d.name), onDismiss) {
        if (it[0].isNotEmpty()) {
            app.db.update("docs", d.id, "name" to it[0])
            app.changed()
        }
    }
    if (step == "move") Choose("Move to", listOf("None") + app.db.folders(), onDismiss) {
        app.db.update("docs", d.id, "folder" to if (it == "None") "" else it)
        app.changed()
    }
    if (step == "delete") Confirm(
        "Remove from storage?",
        "This deletes the app's copy of the file with its highlights and bookmarks. The file you imported it from stays on your phone.",
        "Delete", onDismiss
    ) {
        File(pdfDir(context), d.file).delete()
        app.db.deleteDoc(d.id)
        app.changed()
    }
}
