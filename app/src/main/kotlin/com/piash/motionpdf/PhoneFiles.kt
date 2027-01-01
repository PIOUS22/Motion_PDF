package com.piash.motionpdf

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// The phone storage file manager. It works on the person's real files.

private val documents = setOf("pdf", "docx", "xlsx", "pptx")
private val pictures = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")
private val texts = setOf("txt", "md", "csv", "json", "xml", "log", "html", "css", "js", "kt", "java", "c", "h", "cpp", "py", "ini", "yml", "yaml")

/** Kept while other screens are open, so coming back lands in the same place. */
private var lastFolder by mutableStateOf<File?>(null)
private var clipboard by mutableStateOf<List<File>>(emptyList())
private var cutting by mutableStateOf(false)

/** A long job such as copying, shown with a Cancel button. */
private var job by mutableStateOf<String?>(null)
private var jobFile by mutableStateOf("")
@Volatile
private var stop = false
private var changes by mutableIntStateOf(0)

private fun run(app: AppState, title: String, done: String, after: () -> Unit = {}, work: (Step) -> Unit) {
    val context: Context = app.activity
    if (job != null) return toast(context, "Wait for the current job to finish")
    job = title
    jobFile = ""
    stop = false
    app.activity.lifecycleScope.launch {
        var shownAt = 0L
        val result = withContext(Dispatchers.IO) {
            runCatching {
                work { name ->
                    val now = System.currentTimeMillis()
                    if (now - shownAt > 150) {
                        shownAt = now
                        jobFile = name
                    }
                    !stop
                }
            }
        }
        job = null
        changes++
        result.onSuccess {
            if (done.isNotEmpty()) toast(context, done)
            after()
        }
            .onFailure { toast(context, if (it is Cancelled) "Cancelled" else it.message ?: "That did not work") }
    }
}

@Composable
fun FileJobProgress() {
    val title = job ?: return
    AlertDialog(
        onDismissRequest = {}, title = { Text(title) },
        confirmButton = { TextButton({ stop = true }) { Text("Cancel") } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(jobFile, maxLines = 1, overflow = TextOverflow.Ellipsis)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    )
}

private fun allowed(context: Context) =
    if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
    else ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

/** The tops of the phone's own storage and of any memory card. */
private fun volumes(context: Context): List<Pair<String, File>> {
    val main = Environment.getExternalStorageDirectory()
    val cards = context.getExternalFilesDirs(null).filterNotNull()
        .map { File(it.absolutePath.substringBefore("/Android/")) }
        .filter { it != main && it.isDirectory }
    return listOf("Phone" to main) + cards.mapIndexed { i, f -> (if (i == 0) "Memory card" else "Memory card ${i + 1}") to f }
}

private fun dateOf(time: Long) = SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(Date(time))
private fun readable(context: Context, bytes: Long) = Formatter.formatShortFileSize(context, bytes)

private fun uriOf(context: Context, f: File) = FileProvider.getUriForFile(context, "${context.packageName}.files", f)
private fun typeOf(f: File) = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"

private fun openWith(context: Context, f: File) {
    runCatching {
        val type = if (f.extension.equals("apk", true)) "application/vnd.android.package-archive" else typeOf(f)
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uriOf(context, f), type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(view, "Open with"))
    }.onFailure { toast(context, "No app on this phone can open it") }
}

private fun share(context: Context, files: List<File>) {
    runCatching {
        val uris = ArrayList(files.map { uriOf(context, it) })
        val send = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE)
        send.type = files.map(::typeOf).distinct().singleOrNull() ?: "*/*"
        if (uris.size == 1) send.putExtra(Intent.EXTRA_STREAM, uris[0])
        else send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Share"))
    }.onFailure { toast(context, "Could not share these files") }
}

/** Copies a document into the app's library and returns its number there. Unchanged files are not copied twice. */
private fun intoLibrary(app: AppState, f: File): Long {
    val key = "opened:${f.path}"
    val state = "${f.length()},${f.lastModified()}"
    val before = app.prefs.getString(key, "").orEmpty()
    val old = before.substringAfterLast(',').toLongOrNull()
    if (old != null && before.substringBeforeLast(',') == state && app.db.doc(old) != null) return old
    val id = importFile(app.activity, app.db, Uri.fromFile(f), "", "")
    app.prefs.edit().putString(key, "$state,$id").apply()
    return id
}

private fun openDocument(app: AppState, f: File) {
    val context: Context = app.activity
    app.activity.lifecycleScope.launch {
        withContext(Dispatchers.IO) { runCatching { intoLibrary(app, f) } }
            .onSuccess {
                app.changed()
                app.db.doc(it)?.let { d -> openDoc(app, d) }
            }
            .onFailure { openWith(context, f) }
    }
}

@Composable
private fun Thumbnail(f: File) {
    val extension = f.extension.lowercase()
    val picture by produceState<ImageBitmap?>(null, f.path, f.lastModified()) {
        if (extension in pictures) value = withContext(Dispatchers.IO) {
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.path, bounds)
                val options = BitmapFactory.Options().apply { inSampleSize = maxOf(1, minOf(bounds.outWidth, bounds.outHeight) / 120) }
                BitmapFactory.decodeFile(f.path, options)?.asImageBitmap()
            }.getOrNull()
        }
    }
    Box(Modifier.size(42.dp), Alignment.Center) {
        val shown = picture
        if (shown != null) Image(shown, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else if (f.isDirectory) Icon(Icons.folder, null, Modifier.size(34.dp), tint = MaterialTheme.colorScheme.primary)
        else Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small) {
            Text(
                extension.take(4).uppercase().ifEmpty { "FILE" }, Modifier.padding(horizontal = 4.dp, vertical = 10.dp),
                fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1
            )
        }
    }
}

/** Reads and writes a small text file. Writes the real file. */
@Composable
private fun TextFile(app: AppState, f: File, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var text by remember { mutableStateOf<String?>(null) }
    var saved by remember { mutableStateOf("") }
    var asking by remember { mutableStateOf(false) }
    LaunchedEffect(f) {
        val read = withContext(Dispatchers.IO) { runCatching { f.readBytes().toString(Charsets.UTF_8) }.getOrNull() }
        // bytes that are not UTF-8 text would be damaged by saving
        if (read == null || read.contains('\uFFFD') || read.contains('\u0000')) {
            openWith(context, f)
            onDismiss()
        } else {
            saved = read
            text = read
        }
    }
    fun leave() {
        if (text != null && text != saved) asking = true else onDismiss()
    }
    Dialog(::leave, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RoundButton(Icons.back, "Back", ::leave)
                    Text(f.name, Modifier.weight(1f).padding(horizontal = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                    TextButton({
                        val now = text ?: return@TextButton
                        runCatching {
                            // written beside the file first, so a failure cannot leave it half saved
                            val temp = freeName(f.parentFile!!, ".${f.name}.saving")
                            temp.writeText(now)
                            if (!temp.renameTo(f)) {
                                temp.delete()
                                error("the file could not be replaced")
                            }
                        }
                            .onSuccess { saved = now; changes++; toast(context, "Saved") }
                            .onFailure { toast(context, "Could not save: ${it.message}") }
                    }, enabled = text != null && text != saved) { Text("Save") }
                }
                val now = text
                if (now == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else OutlinedTextField(now, { text = it }, Modifier.fillMaxSize())
            }
        }
    }
    if (asking) Confirm("Leave without saving?", "Your changes to ${f.name} will be lost.", "Discard", { asking = false }, onDismiss)
}

@Composable
private fun Details(context: Context, files: List<File>, onDismiss: () -> Unit) {
    val total by produceState<Pair<Long, Int>?>(null, files) {
        value = withContext(Dispatchers.IO) {
            files.map { measure(it) }.fold(0L to 0) { a, b -> a.first + b.first to a.second + b.second }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (files.size > 1) "Info" else if (files.first().isDirectory) "Folder info" else "File info") }, confirmButton = { TextButton(onDismiss) { Text("Close") } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val one = files.singleOrNull()
                Text(one?.name ?: "${files.size} items", fontWeight = FontWeight.Bold)
                val t = total
                Text(if (t == null) "Counting…" else "Size: ${readable(context, t.first)} (${t.second} files)")
                if (one != null) {
                    Text("Changed: ${dateOf(one.lastModified())}")
                    Text("Location: ${one.parent}")
                }
            }
        }
    )
}

/** Choosing where to copy or move to. action is the word on the button. */
@Composable
private fun PickFolder(
    context: Context, start: File, drives: List<Pair<String, File>>, action: String, hidden: Boolean,
    onDismiss: () -> Unit, onPick: (File) -> Unit
) {
    var at by remember { mutableStateOf(start) }
    var naming by remember { mutableStateOf(false) }
    var made by remember { mutableIntStateOf(0) }
    val drive = drives.lastOrNull { at.path == it.second.path || at.path.startsWith(it.second.path + "/") } ?: drives.first()
    val folders by produceState<List<File>?>(null, at, made) {
        value = withContext(Dispatchers.IO) {
            at.listFiles().orEmpty().filter { it.isDirectory && (hidden || !it.name.startsWith(".")) }.sortedBy { it.name.lowercase() }
        }
    }
    fun up() {
        if (at == drive.second) onDismiss() else at = at.parentFile ?: drive.second
    }
    Dialog(::up, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RoundButton(Icons.back, "Back", ::up)
                    Text(
                        if (at == drive.second) drive.first else at.name, Modifier.weight(1f).padding(horizontal = 10.dp),
                        fontWeight = FontWeight.Bold, fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    TextButton({ naming = true }) { Text("New folder") }
                }
                if (drives.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    drives.forEach { AssistChip({ at = it.second }, { Text(it.first) }) }
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    items(folders.orEmpty(), key = { it.path }) { f ->
                        Row(Modifier.fillMaxWidth().clickable { at = f }.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.folder, null, tint = MaterialTheme.colorScheme.primary)
                            Text(f.name, Modifier.padding(start = 14.dp))
                        }
                    }
                    if (folders?.isEmpty() == true) item { Muted("No folders inside this one", Modifier.padding(vertical = 14.dp)) }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onDismiss) { Text("Cancel") }
                    Spacer(Modifier.weight(1f))
                    Primary("$action here") { onPick(at) }
                }
            }
        }
    }
    if (naming) Ask("New folder", listOf("Name"), onDismiss = { naming = false }) {
        val name = goodName(it[0])
        if (name == null || !File(at, name).mkdir()) toast(context, "Could not create that folder") else made++
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PhoneFilesScreen(app: AppState) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(allowed(context)) }
    DisposableEffect(Unit) {
        // the permission is given on a system screen, so look again on return
        val watch = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                granted = allowed(context)
                changes++
            }
        }
        app.activity.lifecycle.addObserver(watch)
        onDispose { app.activity.lifecycle.removeObserver(watch) }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted = allowed(context) }

    if (!granted) {
        Screen("Phone storage", onBack = app::back) {
            Panel {
                Text("Allow access to your files", Modifier.padding(vertical = 8.dp), fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text(
                    "To show, copy, move and delete the files on this phone, Motion Pdf needs permission for all files. " +
                        "You can turn it off again in the phone's settings. The app does not upload them because of this permission.",
                    Modifier.padding(bottom = 12.dp)
                )
                Primary("Allow access", Modifier.fillMaxWidth()) {
                    if (Build.VERSION.SDK_INT >= 30) {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
                            )
                        }.onFailure {
                            runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                                .onFailure { toast(context, "Open the phone's settings and allow file access for Motion Pdf") }
                        }
                    } else ask.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
                }
            }
        }
        return
    }

    val drives = remember(changes) { volumes(context) }
    val home = drives.first().second
    var folder by remember { mutableStateOf(lastFolder?.takeIf { it.isDirectory } ?: home) }
    var query by remember { mutableStateOf<String?>(null) }
    var picked by remember { mutableStateOf(setOf<File>()) }
    var inTrash by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf("") } // "folder" or "file"
    var renaming by remember { mutableStateOf<File?>(null) }
    var sorting by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf<List<File>>(emptyList()) }
    var reading by remember { mutableStateOf<File?>(null) }
    var zipping by remember { mutableStateOf<List<File>>(emptyList()) }
    var unzipping by remember { mutableStateOf<File?>(null) }
    var grid by remember { mutableStateOf(app.prefs.getBoolean("storageGrid", false)) }
    var itemMenu by remember { mutableStateOf<File?>(null) }
    var transfer by remember { mutableStateOf<Pair<List<File>, Boolean>?>(null) } // files, and whether they move
    var erasing by remember { mutableStateOf<List<File>>(emptyList()) }
    var sort by remember { mutableStateOf(app.prefs.getString("storageSort", "Name")!!) }
    var reverse by remember { mutableStateOf(app.prefs.getBoolean("storageReverse", false)) }
    var hidden by remember { mutableStateOf(app.prefs.getBoolean("storageHidden", false)) }
    var favorites by remember { mutableStateOf(app.prefs.getStringSet("storageFavorites", emptySet()).orEmpty().toSet()) }

    val volume = drives.lastOrNull { folder.path == it.second.path || folder.path.startsWith(it.second.path + "/") } ?: drives.first()
    val top = volume.second

    fun open(to: File) {
        folder = to
        lastFolder = to
        query = null
        picked = emptySet()
        inTrash = false
    }

    // null while reading, so an unread folder is not called empty
    val listing by produceState<Pair<File, List<File>?>?>(null, folder, query, sort, reverse, hidden, changes) {
        if (!query.isNullOrBlank()) delay(300) // while still typing
        value = withContext(Dispatchers.IO) {
            val q = query
            val all = if (q.isNullOrBlank()) folder.listFiles()?.filter { hidden || !it.name.startsWith(".") }
            else runCatching { search(folder, q.trim(), hidden) }.getOrDefault(emptyList())
            val by: Comparator<File> = when (sort) {
                "Date" -> compareByDescending { it.lastModified() }
                "Size" -> compareByDescending { if (it.isDirectory) -1L else it.length() }
                "Type" -> compareBy<File> { it.extension.lowercase() }.thenBy { it.name.lowercase() }
                else -> compareBy { it.name.lowercase() }
            }
            val ordered = all?.sortedWith(by)?.let { if (reverse) it.reversed() else it }
            folder to ordered?.sortedBy { !it.isDirectory } // folders first
        }
    }
    val shown = listing?.takeIf { it.first == folder }?.second
    val unread = listing?.first == folder && listing?.second == null
    val chosen = picked.toList()

    BackHandler(picked.isNotEmpty() || query != null || inTrash || folder != top) {
        when {
            picked.isNotEmpty() -> picked = emptySet()
            query != null -> query = null
            inTrash -> inTrash = false
            else -> folder.parentFile?.let(::open)
        }
    }

    fun tap(f: File) {
        val extension = f.extension.lowercase()
        when {
            picked.isNotEmpty() -> picked = if (f in picked) picked - f else picked + f
            f.isDirectory -> open(f)
            extension in documents -> openDocument(app, f)
            extension in texts && f.length() < 500_000 -> reading = f
            extension == "zip" -> unzipping = f
            else -> openWith(context, f)
        }
    }

    fun paste() {
        val files = clipboard
        val move = cutting
        val to = folder
        run(app, if (move) "Moving" else "Copying", if (move) "Moved" else "Copied") { step ->
            files.filter { it.exists() }.forEach { if (move) moveInto(it, to, step) else copyInto(it, to, step) }
            if (move) clipboard = emptyList()
        }
    }

    /** A folder cannot be handed to another app, so folders are zipped first. */
    fun send(files: List<File>) {
        if (files.none { it.isDirectory }) return share(context, files)
        val out = File(context.cacheDir, "share")
        val name = files.singleOrNull()?.name ?: "Files"
        val target = File(out, "$name.zip")
        run(app, "Preparing to share", "", after = { share(context, listOf(target)) }) { step ->
            out.deleteRecursively()
            out.mkdirs()
            zip(files, target, step)
        }
    }

    /** The three dot menu of one file or folder. */
    @Composable
    fun ItemMenu(f: File) {
        Box {
            IconButton({ itemMenu = f }) { Icon(Icons.more, "Options for ${f.name}") }
            DropdownMenu(itemMenu == f, { itemMenu = null }) {
                @Composable
                fun choice(label: String, act: () -> Unit) = DropdownMenuItem({ Text(label) }, { itemMenu = null; act() })
                choice("Select") { picked = setOf(f) }
                choice("Share") { send(listOf(f)) }
                if (f.isFile) choice("Open with…") { openWith(context, f) }
                choice("Move to") { transfer = listOf(f) to true }
                choice("Copy to") { transfer = listOf(f) to false }
                choice("Rename") { renaming = f }
                choice("Compress") { zipping = listOf(f) }
                if (f.isFile && f.extension.equals("zip", true)) choice("Extract") { unzipping = f }
                choice("Move to Trash") {
                    run(app, "Moving to trash", "Moved to Trash") { trash(f, top) }
                }
                choice("Delete permanently") { erasing = listOf(f) }
                choice(if (f.isDirectory) "Folder info" else "File info") { details = listOf(f) }
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.padding(top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundButton(Icons.back, "Back") {
                when {
                    picked.isNotEmpty() -> picked = emptySet()
                    query != null -> query = null
                    inTrash -> inTrash = false
                    folder != top -> folder.parentFile?.let(::open)
                    else -> app.back()
                }
            }
            val title = when {
                picked.isNotEmpty() -> "${picked.size} selected"
                inTrash -> "Trash"
                folder == top -> volume.first
                else -> folder.name
            }
            Text(title, Modifier.weight(1f).padding(horizontal = 10.dp), fontWeight = FontWeight.Bold, fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (picked.isNotEmpty()) TextButton({ picked = if (picked.size == shown?.size) emptySet() else shown.orEmpty().toSet() }) { Text("All") }
            else if (!inTrash) {
                TextButton({ query = if (query == null) "" else null }) { Text("Search") }
                TextButton({
                    grid = !grid
                    app.prefs.edit().putBoolean("storageGrid", grid).apply()
                }) { Text(if (grid) "List" else "Grid") }
                Box {
                    RoundButton(Icons.more, "More") { menu = true }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("New folder") }, { menu = false; naming = "folder" })
                        DropdownMenuItem({ Text("New text file") }, { menu = false; naming = "file" })
                        DropdownMenuItem({ Text("Select all") }, { menu = false; picked = shown.orEmpty().toSet() })
                        DropdownMenuItem({ Text("Sort by $sort") }, { menu = false; sorting = true })
                        DropdownMenuItem({ Text(if (reverse) "Normal order" else "Reverse order") }, {
                            menu = false
                            reverse = !reverse
                            app.prefs.edit().putBoolean("storageReverse", reverse).apply()
                        })
                        DropdownMenuItem({ Text(if (hidden) "Hide hidden files" else "Show hidden files") }, {
                            menu = false
                            hidden = !hidden
                            app.prefs.edit().putBoolean("storageHidden", hidden).apply()
                        })
                        DropdownMenuItem({ Text(if (folder.path in favorites) "Remove from favorites" else "Add folder to favorites") }, {
                            menu = false
                            favorites = if (folder.path in favorites) favorites - folder.path else favorites + folder.path
                            app.prefs.edit().putStringSet("storageFavorites", favorites).apply()
                        })
                        DropdownMenuItem({ Text("Refresh") }, { menu = false; changes++ })
                    }
                }
            }
        }

        query?.let { q ->
            OutlinedTextField(q, { query = it; picked = emptySet() }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Search this folder and inside it") })
        }

        if (!inTrash && query == null && picked.isEmpty()) {
            // where we are
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                val path = generateSequence(folder) { if (it == top) null else it.parentFile }.toList().reversed()
                path.forEachIndexed { i, f ->
                    TextButton({ open(f) }) { Text((if (i == 0) volume.first else "› ${f.name}"), fontSize = 13.sp) }
                }
            }
            if (folder == top) {
                Muted("${readable(context, top.usableSpace)} free of ${readable(context, top.totalSpace)}")
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    drives.filter { it.second != top }.forEach { AssistChip({ open(it.second) }, { Text(it.first) }) }
                    listOf("Download", "Documents", "DCIM", "Pictures", "Movies", "Music").map { File(home, it) }.filter { it.isDirectory }
                        .forEach { AssistChip({ open(it) }, { Text(it.name) }) }
                    favorites.map(::File).filter { it.isDirectory }.forEach { AssistChip({ open(it) }, { Text("★ ${it.name}") }) }
                    AssistChip({ inTrash = true }, { Text("Trash") })
                }
            }
        }

        if (inTrash) {
            val bin by produceState<List<Trashed>?>(null, top, changes) { value = withContext(Dispatchers.IO) { trashed(top) } }
            var emptying by remember { mutableStateOf(false) }
            var forever by remember { mutableStateOf<Trashed?>(null) }
            Muted("Deleted items stay here, and still use space, until you empty the trash.")
            TextButton({ emptying = true }, enabled = !bin.isNullOrEmpty()) { Text("Empty trash") }
            LazyColumn(Modifier.weight(1f)) {
                items(bin.orEmpty(), key = { it.slot.path }) { item ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        Text(item.item.name, fontWeight = FontWeight.SemiBold)
                        Muted("Deleted ${dateOf(item.time)} from ${File(item.origin).parent}")
                        Row {
                            TextButton({ run(app, "Restoring", "Restored") { restore(item) } }) { Text("Restore") }
                            TextButton({ forever = item }) { Text("Delete forever") }
                        }
                        HorizontalDivider()
                    }
                }
            }
            if (bin?.isEmpty() == true) Empty("The trash is empty", "Deleted files and folders appear here.")
            if (emptying) Confirm("Empty the trash?", "Everything in it is deleted for good.", "Delete", { emptying = false }) {
                val all = bin.orEmpty()
                run(app, "Deleting", "Trash emptied") { step -> all.forEach { deleteTree(it.slot, step) } }
            }
            forever?.let { item ->
                Confirm("Delete forever?", "${item.item.name} cannot be brought back.", "Delete", { forever = null }) {
                    run(app, "Deleting", "Deleted") { step -> deleteTree(item.slot, step) }
                }
            }
        } else Box(Modifier.weight(1f).fillMaxWidth()) {
            @Composable
            fun note(f: File): String {
                val text by produceState("", f.path, changes) {
                    value = withContext(Dispatchers.IO) {
                        if (f.isDirectory) "${f.list()?.size ?: 0} items"
                        else "${readable(context, f.length())} · ${dateOf(f.lastModified())}"
                    }
                }
                return text
            }
            if (!grid) LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 88.dp)) {
                items(shown.orEmpty(), key = { it.path }) { f ->
                    Row(
                        Modifier.fillMaxWidth().combinedClickable(onClick = { tap(f) }, onLongClick = { picked = picked + f }).padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (picked.isNotEmpty()) Checkbox(f in picked, { tap(f) })
                        Thumbnail(f)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(f.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val info = note(f)
                            Muted(if (query.isNullOrBlank()) info else "$info · ${f.parentFile?.name}")
                        }
                        if (picked.isEmpty()) ItemMenu(f)
                    }
                }
            } else LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 88.dp)) {
                gridItems(shown.orEmpty(), key = { it.path }) { f ->
                    Column(
                        Modifier.combinedClickable(onClick = { tap(f) }, onLongClick = { picked = picked + f }).padding(4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Row(Modifier.fillMaxWidth().height(48.dp), horizontalArrangement = Arrangement.End) {
                            if (picked.isEmpty()) ItemMenu(f) else Checkbox(f in picked, { tap(f) })
                        }
                        Thumbnail(f)
                        Text(f.name, fontSize = 12.sp, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                        Muted(note(f))
                    }
                }
            }
            Column(Modifier.align(Alignment.TopCenter).fillMaxWidth()) {
                if (shown == null && !unread) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (unread) Empty("Cannot open this folder", "Android does not let apps into some folders, such as Android/data.")
                if (shown?.isEmpty() == true) Empty(if (query == null) "This folder is empty" else "Nothing found", "")
            }
            if (picked.isEmpty() && query == null) FloatingActionButton({ naming = "folder" }, Modifier.align(Alignment.BottomEnd).padding(bottom = 12.dp)) {
                Text("+ Folder", Modifier.padding(horizontal = 14.dp), fontWeight = FontWeight.Bold)
            }
        }

        if (picked.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            TextButton({ clipboard = chosen; cutting = false; picked = emptySet() }) { Text("Copy") }
            TextButton({ clipboard = chosen; cutting = true; picked = emptySet() }) { Text("Cut") }
            TextButton({ deleting = true }) { Text("Delete") }
            TextButton({ send(chosen) }) { Text("Share") }
            Box {
                TextButton({ more = true }) { Text("More ⋮") }
                DropdownMenu(more, { more = false }) {
                    val one = chosen.singleOrNull()
                    DropdownMenuItem({ Text("Move to") }, { more = false; transfer = chosen to true })
                    DropdownMenuItem({ Text("Copy to") }, { more = false; transfer = chosen to false })
                    if (one != null) DropdownMenuItem({ Text("Rename") }, { more = false; renaming = one })
                    if (one != null && one.isFile) DropdownMenuItem({ Text("Open with…") }, { more = false; openWith(context, one) })
                    DropdownMenuItem({ Text("Compress to ZIP") }, { more = false; zipping = chosen })
                    if (one != null && one.extension.equals("zip", true)) DropdownMenuItem({ Text("Extract") }, { more = false; unzipping = one })
                    if (chosen.all { it.isFile && it.extension.lowercase() in documents + pictures }) {
                        DropdownMenuItem({ Text("Add to app library") }, {
                            more = false
                            val files = chosen
                            picked = emptySet()
                            run(app, "Adding to library", "Added to the library") { step ->
                                files.forEach { if (!step(it.name)) throw Cancelled(); intoLibrary(app, it) }
                                app.changed()
                            }
                        })
                    }
                    DropdownMenuItem({ Text("Info") }, { more = false; details = chosen })
                }
            }
        }
        if (picked.isEmpty() && clipboard.isNotEmpty() && !inTrash && query == null) {
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${clipboard.size} to ${if (cutting) "move" else "copy"}", Modifier.weight(1f))
                TextButton({ clipboard = emptyList() }) { Text("Cancel") }
                Primary("Paste here", onClick = ::paste)
            }
        }
    }

    if (naming.isNotEmpty()) {
        val isFolder = naming == "folder"
        Ask(if (isFolder) "New folder" else "New text file", listOf("Name"), onDismiss = { naming = "" }) {
            var name = goodName(it[0])
            if (name != null && !isFolder && '.' !in name) name = "$name.txt"
            val target = name?.let { n -> File(folder, n) }
            when {
                target == null -> toast(context, "That name cannot be used")
                target.exists() -> toast(context, "That name is taken")
                !runCatching { if (isFolder) target.mkdir() else target.createNewFile() }.getOrDefault(false) -> toast(context, "Could not create it here")
                else -> {
                    changes++
                    if (!isFolder) reading = target
                }
            }
        }
    }
    renaming?.let { f ->
        Ask("Rename", listOf("Name"), listOf(f.name), onDismiss = { renaming = null }) {
            val name = goodName(it[0])
            val target = name?.let { n -> File(f.parentFile, n) }
            when {
                target == null -> toast(context, "That name cannot be used")
                name == f.name -> {}
                // changing only capital letters is the same file to the phone
                target.exists() && !name.equals(f.name, ignoreCase = true) -> toast(context, "That name is taken")
                !f.renameTo(target) -> toast(context, "Could not rename it")
                else -> { changes++; picked = emptySet() }
            }
        }
    }
    if (sorting) Choose("Sort by", listOf("Name", "Date", "Size", "Type"), { sorting = false }) {
        sort = it
        app.prefs.edit().putString("storageSort", it).apply()
    }
    if (deleting) AlertDialog(
        onDismissRequest = { deleting = false }, title = { Text("Delete ${chosen.size} item(s)?") },
        text = { Text("These are real files on your phone. Moving to Trash lets you restore them.") },
        confirmButton = {
            TextButton({
                deleting = false
                val files = chosen
                picked = emptySet()
                run(app, "Moving to trash", "Moved to Trash") { step ->
                    files.forEach { if (!step(it.name)) throw Cancelled(); trash(it, top) }
                }
            }) { Text("Move to Trash") }
        },
        dismissButton = {
            var sure by remember { mutableStateOf(false) }
            Row {
                TextButton({ deleting = false }) { Text("Cancel") }
                TextButton({
                    if (!sure) sure = true
                    else {
                        deleting = false
                        val files = chosen
                        picked = emptySet()
                        run(app, "Deleting", "Deleted") { step -> files.forEach { if (!deleteTree(it, step)) error("Could not delete ${it.name}") } }
                    }
                }) { Text(if (sure) "Tap again: no undo" else "Delete forever", color = MaterialTheme.colorScheme.error) }
            }
        }
    )
    transfer?.let { (files, move) ->
        PickFolder(context, folder, drives, if (move) "Move" else "Copy", hidden, { transfer = null }) { to ->
            transfer = null
            picked = emptySet()
            run(app, if (move) "Moving" else "Copying", if (move) "Moved" else "Copied") { step ->
                files.filter { it.exists() }.forEach { if (move) moveInto(it, to, step) else copyInto(it, to, step) }
            }
        }
    }
    if (erasing.isNotEmpty()) {
        // kept here because the dialog clears "erasing" before the delete runs
        val files = erasing
        val what = files.singleOrNull()?.name ?: "${files.size} items"
        Confirm("Delete permanently?", "$what will be deleted from your phone. This cannot be undone.", "Delete", { erasing = emptyList() }) {
            run(app, "Deleting", "Deleted") { step -> files.forEach { if (!deleteTree(it, step)) error("Could not delete ${it.name}") } }
        }
    }
    if (details.isNotEmpty()) Details(context, details) { details = emptyList() }
    reading?.let { TextFile(app, it) { reading = null } }
    if (zipping.isNotEmpty()) {
        val files = zipping
        Ask("Compress to ZIP", listOf("Name"), listOf(files.singleOrNull()?.nameWithoutExtension ?: "Archive"), onDismiss = { zipping = emptyList() }) {
            val name = goodName(it[0]) ?: return@Ask toast(context, "That name cannot be used")
            val to = folder
            picked = emptySet()
            run(app, "Compressing", "ZIP created") { step -> zip(files, freeName(to, "${name.removeSuffix(".zip")}.zip"), step) }
        }
    }
    unzipping?.let { f ->
        Choose(f.name, listOf("Extract here", "Open with another app"), { unzipping = null }) {
            picked = emptySet()
            if (it == "Extract here") run(app, "Extracting", "Extracted") { step -> unzip(f, step) } else openWith(context, f)
        }
    }
}
