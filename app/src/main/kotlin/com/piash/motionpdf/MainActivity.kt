package com.piash.motionpdf

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

sealed interface Route {
    data object Home : Route
    data object Library : Route
    data object Notes : Route
    data object Study : Route
    data object Profile : Route
    data object Folders : Route
    data object Bookmarks : Route
    data object Highlights : Route
    data object Flashcards : Route
    data object Timer : Route
    data object Settings : Route
    data class Search(val doc: Long = 0) : Route
    data class Details(val doc: Long) : Route
    data class Reader(val doc: Long, val page: Int = -1) : Route
    data class NoteEdit(val note: Long, val doc: Long = 0, val page: Int = 0) : Route
    data class Revise(val deck: String = "") : Route
}

class AppState(val activity: MainActivity) {
    val db = Db(activity.applicationContext)
    val prefs = activity.getSharedPreferences("prefs", 0)
    val stack = mutableStateListOf<Route>(Route.Home)

    /** Screens read this so they reload after the database changes. */
    var version by mutableIntStateOf(0)
    var theme by mutableStateOf(prefs.getString("theme", "System")!!)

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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openFrom(intent)
    }

    private fun openFrom(intent: Intent?) {
        val uri = intent?.data ?: return
        runCatching { importPdf(this, app.db, uri, "", "") }
            .onSuccess { app.changed(); app.go(Route.Reader(it)) }
            .onFailure { toast(this, "This PDF could not be opened") }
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
        Updater.check(context)
    }

    AppTheme(dark) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.safeDrawingPadding()) {
                when {
                    splash -> Splash()
                    !onboarded -> Onboarding {
                        app.prefs.edit().putBoolean("onboarded", true).apply()
                        onboarded = true
                        if (Build.VERSION.SDK_INT >= 33) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    else -> Main(app)
                }
            }
        }
    }
}

@Composable
private fun Main(app: AppState) {
    val route = app.stack.last()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    BackHandler(app.stack.size > 1) { app.back() }

    Column(Modifier.fillMaxSize()) {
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
                    Route.Folders -> FoldersScreen(app)
                    is Route.Details -> DetailsScreen(app, route.doc)
                    Route.Notes -> NotesScreen(app)
                    is Route.NoteEdit -> NoteEditor(app, route)
                    Route.Bookmarks -> BookmarksScreen(app)
                    Route.Highlights -> HighlightsScreen(app)
                    is Route.Search -> SearchScreen(app, route.doc)
                    is Route.Reader -> ReaderScreen(app, route.doc, route.page)
                    Route.Study -> StudyScreen(app)
                    Route.Timer -> TimerScreen(app)
                    Route.Flashcards -> FlashcardsScreen(app)
                    is Route.Revise -> ReviseScreen(app, route.deck)
                    Route.Profile -> ProfileScreen(app)
                    Route.Settings -> SettingsScreen(app)
                }
            }
        }
        if (route !is Route.Reader && route !is Route.Revise && route !is Route.NoteEdit) BottomBar(app)
    }
}

@Composable
private fun BottomBar(app: AppState) {
    val tabs = listOf(
        Triple(Route.Home, "Home", Icons.home), Triple(Route.Library, "Library", Icons.library),
        Triple(Route.Notes, "Notes", Icons.notes), Triple(Route.Study, "Study", Icons.study),
        Triple(Route.Profile, "Profile", Icons.profile)
    )
    val current = app.stack.lastOrNull { r -> tabs.any { it.first == r } }
    HorizontalDivider()
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
        tabs.forEach { (route, label, image) ->
            val color = if (route == current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            Column(Modifier.weight(1f).clickable { app.tab(route) }.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(image, null, tint = color)
                Text(label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = color)
            }
        }
    }
}

@Composable
private fun Logo() {
    Box(Modifier.size(96.dp).clip(RoundedCornerShape(22.dp)).background(Indigo)) {
        Image(painterResource(R.drawable.ic_logo), null, Modifier.fillMaxSize())
    }
}

@Composable
private fun Splash() {
    Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
        Logo()
        Spacer(Modifier.height(16.dp))
        Text("Motion Pdf", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Muted("Read, mark and revise")
    }
}

@Composable
private fun Onboarding(done: () -> Unit) {
    var step by remember { mutableIntStateOf(0) }
    val pages = listOf(
        "Read, mark and revise in one place" to "Highlight a textbook, add a note beside the page and turn it into a flashcard.",
        "Your library works offline" to "PDFs are copied into the app. Your original files are never changed.",
        "Build a study habit" to "Set a daily goal, use the focus timer and revise cards when they are due."
    )
    Column(Modifier.fillMaxSize().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), Arrangement.End) { Secondary("Skip", onClick = done) }
        Column(Modifier.weight(1f), Arrangement.Center, Alignment.CenterHorizontally) {
            Logo()
            Spacer(Modifier.height(32.dp))
            Text(pages[step].first, fontSize = 24.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Spacer(Modifier.height(16.dp))
            Text(pages[step].second, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Muted("Step ${step + 1} of 3")
        Spacer(Modifier.height(8.dp))
        Primary(if (step == 2) "Get started" else "Next", Modifier.fillMaxWidth()) { if (step == 2) done() else step++ }
    }
}
