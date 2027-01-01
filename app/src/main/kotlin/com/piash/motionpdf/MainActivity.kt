package com.piash.motionpdf

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.shape.CircleShape
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

sealed interface Route {
    data object Home : Route
    data object Library : Route
    data object Notes : Route
    data object Study : Route
    data object Profile : Route
    data object Find : Route
    data object Favorites : Route
    data object Hub : Route
    data object Scan : Route
    data object Merge : Route
    data class Recent(val only: String = "") : Route
    data class Convert(val start: String = "", val doc: Long = 0) : Route
    data class Ocr(val doc: Long) : Route
    data class Sign(val doc: Long, val page: Int) : Route
    data class Protect(val doc: Long) : Route
    data object Bookmarks : Route
    data object Highlights : Route
    data object Flashcards : Route
    data object Timer : Route
    data object Settings : Route
    data class Search(val doc: Long = 0) : Route
    data class Details(val doc: Long) : Route
    data class Reader(val doc: Long, val page: Int = -1) : Route
    data class NoteEdit(val note: Long, val doc: Long = 0, val page: Int = 0, val draw: Boolean = false, val text: String = "") : Route
    data class Pages(val doc: Long) : Route
    data class WordEdit(val doc: Long) : Route
    data class SheetEdit(val doc: Long) : Route
    data class SlidesEdit(val doc: Long) : Route
    data object Storage : Route
    data class Tools(val doc: Long) : Route
    data class Account(val page: String) : Route
    data class Admin(val tab: String) : Route
    data class Revise(val deck: String = "") : Route
    data class Assistant(val doc: Long, val page: Int, val prompt: String = "") : Route
}

class AppState(val activity: MainActivity) {
    val db = Db(activity.applicationContext)
    val prefs = activity.getSharedPreferences("prefs", 0)
    val stack = mutableStateListOf<Route>(Route.Home)

    /** Screens read this so they reload after the database changes. */
    var version by mutableIntStateOf(0)

    /** Set on tablets, where the chosen file is shown beside the list. */
    var wide = false
    var selected by mutableStateOf(0L)

    init {
        pictureFolder = pdfDir(activity.applicationContext)
        Lang.bangla = prefs.getBoolean("bangla", false)
    }
    var theme by mutableStateOf(prefs.getString("theme", "System")!!)

    var font by mutableStateOf(prefs.getString("font", "Inter")!!)
    private val histories = HashMap<Long, History>()
    fun history(doc: Long) = histories.getOrPut(doc) { History() }
    fun forgetHistories() = histories.clear()

    /** Set when the password reset link brought the person back. */
    var resetting by mutableStateOf(false)
    /** Another account's data is on this phone and must be cleared first. */
    var switching by mutableStateOf(false)
    var needsSetup by mutableStateOf<org.json.JSONObject?>(null)
    var checking by mutableStateOf(false)

    fun signedIn() {
        val owner = prefs.getString("owner", "")!!
        if (owner.isNotEmpty() && owner != Cloud.session?.user) switching = true else welcome()
    }

    /** Loads the profile after sign-in and remembers whose library this is. */
    fun welcome() {
        val user = Cloud.session?.user ?: return
        prefs.edit().putString("owner", user).apply()
        checking = true
        tab(Route.Home)
        activity.lifecycleScope.launch {
            val profile = withContext(Dispatchers.IO) {
                runCatching {
                    Cloud.registerDevice(activity.resources.configuration.smallestScreenWidthDp >= 600, justSignedIn = true)
                    Cloud.profile().also { cacheProfile(activity, it) }
                }.getOrNull()
            }
            checking = false
            if (profile != null && !profile.optBoolean("setup_done")) needsSetup = profile
            changed()
            sync()
        }
    }

    fun sync() {
        if (Cloud.session == null) return
        activity.lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                runCatching { cloudCheck(activity, db, activity.resources.configuration.smallestScreenWidthDp >= 600) }
            }
            changed()
        }
    }

    fun changed() { version++ }
    fun go(route: Route) { stack.add(route) }
    fun back() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
    fun tab(route: Route) {
        stack.clear()
        stack.add(Route.Home)
        if (route != Route.Home) stack.add(route)
    }
}

class MainActivity : ComponentActivity() {
    private lateinit var app: AppState

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        app = AppState(this)
        if (savedInstanceState == null) openFrom(intent)
        setContent { Root(app) }
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch { Updater.check(this@MainActivity) }
        lifecycleScope.launch { syncFolders(app) } // pick up changes made to added folders
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openFrom(intent)
    }

    /** The sign-in, confirmation and reset links come back as motionpdf://auth#... */
    private fun fromLink(uri: Uri) {
        val values = Uri.parse("x://x?" + (uri.encodedFragment ?: uri.encodedQuery ?: ""))
        val error = values.getQueryParameter("error_description")
        if (error != null) return toast(this, error)
        val access = values.getQueryParameter("access_token") ?: return
        val refresh = values.getQueryParameter("refresh_token") ?: return
        val recovery = values.getQueryParameter("type") == "recovery"
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val user = Cloud.user(access)
                    Session(
                        access, refresh, System.currentTimeMillis() + 3_000_000, user.getString("id"), user.optString("email"),
                        user.optJSONObject("app_metadata")?.optString("provider") == "google"
                    ) to Cloud.totpFactor(user)
                }
            }
            result.onSuccess { (session, factor) ->
                // a link cannot skip two-step verification
                if (factor != null && !recovery) toast(this@MainActivity, "Sign in with your password and code")
                else {
                    Cloud.use(session)
                    app.resetting = recovery
                    app.signedIn()
                }
            }.onFailure { toast(this@MainActivity, "That link did not work. Try again") }
        }
    }

    private fun openFrom(intent: Intent?) {
        val uri = intent?.data ?: return
        if (uri.scheme == "motionpdf") {
            if (Cloud.configured) fromLink(uri)
            return
        }
        runCatching { importFile(this, app.db, uri) }
            .onSuccess { app.changed(); app.go(Route.Reader(it)) }
            .onFailure { toast(this, "This file could not be opened") }
    }
}

@Composable
private fun Root(app: AppState) {
    val dark = when (app.theme) { "Dark" -> true; "Light" -> false; else -> isSystemInDarkTheme() }
    val context = LocalContext.current
    var splash by remember { mutableStateOf(true) }
    var onboarded by remember { mutableStateOf(app.prefs.getBoolean("onboarded", false)) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    LaunchedEffect(dark) {
        WindowCompat.getInsetsController(app.activity.window, app.activity.window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    LaunchedEffect(Unit) {
        delay(600)
        splash = false
        if (!app.checking) app.sync()
    }

    AppTheme(dark, app.font) {
        Surface(
            Modifier.fillMaxSize().appBackground(), color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground
        ) {
            Box(Modifier.safeDrawingPadding()) {
                when {
                    splash -> Splash()
                    !onboarded -> Onboarding {
                        app.prefs.edit().putBoolean("onboarded", true).apply()
                        onboarded = true
                        if (Build.VERSION.SDK_INT >= 33) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    app.switching -> AlertDialog(
                        onDismissRequest = {},
                        title = { Text("Different account") },
                        text = { Text("This phone holds another account's library. Signing in removes it from this phone.") },
                        confirmButton = {
                            TextButton({
                                app.switching = false
                                app.db.wipe()
                                pdfDir(context).listFiles()?.forEach { it.delete() }
                                app.prefs.edit().remove("synced").remove("profile")
                                    .putString("owner", Cloud.session?.user ?: "").apply()
                                app.welcome()
                            }) { Text("Remove and continue") }
                        },
                        dismissButton = {
                            TextButton({
                                app.switching = false
                                Cloud.forget()
                            }) { Text("Cancel") }
                        }
                    )
                    Cloud.configured && Cloud.session == null -> AuthFlow(app)
                    app.resetting -> NewPassword(app)
                    app.checking -> Splash()
                    app.needsSetup != null -> SetupProfile(app, app.needsSetup!!) { app.needsSetup = null; app.changed() }
                    else -> Main(app)
                }
                if (!splash && onboarded) UpdatePopup(app)
            }
        }
    }
}

/** Asks to update as soon as a newer release is found. */
@Composable
private fun UpdatePopup(app: AppState) {
    val release = Updater.release ?: return
    if (Updater.later == release.code) return
    val context = LocalContext.current
    val progress = Updater.progress
    AlertDialog(
        onDismissRequest = { Updater.later = release.code },
        title = { Text("Update available") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Motion Pdf ${release.name} is ready. Your files and notes stay as they are.")
                if (progress != null) {
                    LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
                    Muted("Downloading ${(progress * 100).toInt()}%")
                }
            }
        },
        confirmButton = {
            TextButton({ app.activity.lifecycleScope.launch { Updater.downloadAndInstall(context) } }, enabled = progress == null) {
                Text("Update now")
            }
        },
        dismissButton = { TextButton({ Updater.later = release.code }) { Text("Later") } }
    )
}

@Composable
private fun Main(app: AppState) {
    val route = app.stack.last()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    BackHandler(app.stack.size > 1) { app.back() }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val tablet = maxWidth >= 840.dp && maxHeight >= 500.dp
        val rail = tablet && route !is Route.Reader && route !is Route.WordEdit
        val pane = tablet && (route == Route.Home || route == Route.Library || route == Route.Favorites || route is Route.Recent)
        SideEffect { app.wide = pane }
        FolderProgress()
        FileJobProgress()
        Row(Modifier.fillMaxSize()) {
            if (rail) Rail(app)
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Updater.release?.let { release ->
                    Row(
                        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer).padding(12.dp, 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val progress = Updater.progress
                        Text(
                            if (progress == null) "Version ${release.name} is ready" else "Downloading ${(progress * 100).toInt()}%",
                            Modifier.weight(1f), color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Primary("Update", enabled = progress == null) { scope.launch { Updater.downloadAndInstall(context) } }
                    }
                }
                Box(Modifier.weight(1f)) {
                    key(route) {
                        when (route) {
                            Route.Home -> HomeScreen(app)
                            Route.Library -> LibraryScreen(app)
                            Route.Favorites -> FavoritesScreen(app)
                            Route.Hub -> HubScreen(app)
                            Route.Find -> FindScreen(app)
                            is Route.Recent -> RecentScreen(app, route.only)
                            Route.Scan -> ScanScreen(app)
                            Route.Merge -> MergeScreen(app)
                            is Route.Convert -> ConvertScreen(app, route.start, route.doc)
                            is Route.Ocr -> OcrScreen(app, route.doc)
                            is Route.Sign -> SignatureScreen(app, route.doc, route.page)
                            is Route.Protect -> ProtectScreen(app, route.doc)
                            is Route.Details -> DetailsScreen(app, route.doc)
                            Route.Notes -> NotesScreen(app)
                            is Route.NoteEdit -> NoteEditor(app, route)
                            Route.Bookmarks -> BookmarksScreen(app)
                            Route.Highlights -> HighlightsScreen(app)
                            is Route.Search -> SearchScreen(app, route.doc)
                            is Route.Reader -> {
                                val kind = remember { app.db.doc(route.doc)?.kind }
                                if (kind == null || kind == Kind.Pdf) ReaderScreen(app, route.doc, route.page)
                                else ViewerScreen(app, route.doc)
                            }
                            Route.Study -> StudyScreen(app)
                            Route.Timer -> TimerScreen(app)
                            Route.Flashcards -> FlashcardsScreen(app)
                            is Route.Revise -> ReviseScreen(app, route.deck)
                            is Route.Assistant -> AssistantScreen(app, route.doc, route.page, route.prompt)
                            Route.Profile -> ProfileScreen(app)
                            is Route.Account -> AccountScreen(app, route.page)
                            is Route.Admin -> AdminScreen(app, route.tab)
                            is Route.Pages -> PagesScreen(app, route.doc)
                            is Route.WordEdit -> WordEditScreen(app, route.doc)
                            is Route.SheetEdit -> SheetEditScreen(app, route.doc)
                            is Route.SlidesEdit -> SlidesEditScreen(app, route.doc)
                            Route.Storage -> PhoneFilesScreen(app)
                            is Route.Tools -> ToolsScreen(app, route.doc)
                            Route.Settings -> SettingsScreen(app)
                        }
                    }
                }
                // the same screens as in the design have the bottom bar; the reader adds its own
                val barred = route == Route.Home || route == Route.Library || route == Route.Hub || route == Route.Favorites ||
                    route == Route.Settings || route is Route.Recent || route == Route.Notes || route == Route.Study ||
                    route == Route.Profile || route == Route.Flashcards
                if (barred && !tablet) BottomBar(app)
            }
            if (pane) DetailPane(app)
        }
    }
}

private val tabs: List<Triple<Route, String, ImageVector>>
    get() = listOf(
        Triple(Route.Home, "Home", Icons.home), Triple(Route.Library, "Files", Icons.folder),
        Triple(Route.Hub, "Tools", Icons.pages), Triple(Route.Favorites, "Favorites", Icons.star),
        Triple(Route.Settings, "Settings", Icons.gear)
    )

private fun currentTab(app: AppState): Route = when (app.stack.last()) {
    is Route.Reader, Route.Bookmarks, Route.Highlights, is Route.Recent, is Route.Details -> Route.Library
    Route.Notes, Route.Study, Route.Flashcards, Route.Profile, is Route.Account -> Route.Settings
    else -> app.stack.lastOrNull { r -> tabs.any { it.first == r } } ?: Route.Home
}

@Composable
fun BottomBar(app: AppState) {
    val current = currentTab(app)
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp), color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.padding(horizontal = 4.dp, vertical = 6.dp)) {
            tabs.forEach { (route, label, image) ->
                val on = route == current
                val color = if (on) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                        .background(if (on) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                        .clickable { app.tab(route) }.padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(image, null, tint = color)
                    Text(t(label), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = color, maxLines = 1)
                }
            }
        }
    }
}

/** The side menu of the tablet design. */
@Composable
private fun Rail(app: AppState) {
    val current = currentTab(app)
    Column(Modifier.width(190.dp).fillMaxHeight().background(brand()).padding(12.dp), Arrangement.spacedBy(6.dp)) {
        Text("MOTION PDF", Modifier.padding(12.dp), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        tabs.forEach { (route, label, image) ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                    .background(if (route == current) Color.White.copy(alpha = 0.18f) else Color.Transparent)
                    .clickable { app.tab(route) }.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(image, null, tint = Color.White)
                Spacer(Modifier.width(12.dp))
                Text(t(label), color = Color.White, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** Facts about the chosen file, beside the list on a tablet. */
@Composable
private fun DetailPane(app: AppState) {
    val d = remember(app.version, app.selected) { app.db.doc(app.selected) }
    Column(
        Modifier.width(300.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surface).padding(20.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally
    ) {
        if (d == null) Muted(t("Choose a file to see it here."))
        else {
            Spacer(Modifier.height(12.dp))
            FileIcon(d.kind, 80.dp)
            Text(d.fileName, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Setting("Type", d.extension.uppercase())
            Setting("Size", size(d.size))
            Setting("Modified", day(maxOf(d.opened, d.added)))
            Primary("Open", Modifier.fillMaxWidth()) { app.go(Route.Reader(d.id)) }
        }
    }
}

@Composable
private fun Splash() {
    Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
        FileIcon(Kind.Pdf, 92.dp)
        Spacer(Modifier.height(24.dp))
        Text("MOTION PDF", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Muted(t("Read, edit and manage documents"))
    }
}

/** A page with the other file types floating round it, as in the design. */
@Composable
private fun Illustration() {
    Box(Modifier.fillMaxWidth().height(300.dp)) {
        Surface(
            Modifier.align(Alignment.Center).size(180.dp, 260.dp), shape = RoundedCornerShape(24.dp),
            color = Color.White, shadowElevation = 6.dp
        ) {
            Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                listOf(0.6f, 1f, 0.9f, 1f, 0.7f, 0.95f, 0.8f, 0.5f).forEach {
                    Box(Modifier.fillMaxWidth(it).height(10.dp).clip(CircleShape).background(Color(0xFFDCE5E6)))
                }
            }
        }
        Box(Modifier.align(Alignment.TopStart).padding(start = 24.dp, top = 30.dp)) { FileIcon(Kind.Word, 56.dp) }
        Box(Modifier.align(Alignment.TopEnd).padding(end = 24.dp, top = 56.dp)) { FileIcon(Kind.Ppt, 56.dp) }
        Box(Modifier.align(Alignment.BottomStart).padding(start = 30.dp, bottom = 40.dp)) { FileIcon(Kind.Pdf, 62.dp) }
        Box(Modifier.align(Alignment.BottomEnd).padding(end = 30.dp, bottom = 16.dp)) { FileIcon(Kind.Excel, 56.dp) }
    }
}

@Composable
private fun Onboarding(done: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(24.dp))
        Illustration()
        Spacer(Modifier.height(32.dp))
        Text("PDF Reader, Read All Docs", fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(14.dp))
        Text(
            "Read, manage & organize all your documents easily in one place.", textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(36.dp))
        Primary("Get Started  →", Modifier.fillMaxWidth(), onClick = done)
    }
}
