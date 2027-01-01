package com.matazonic.mobile

import android.Manifest
import android.app.Application
import android.content.Intent
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.palette.graphics.Palette as ArtPalette
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MatazonicApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        Session.init(this)
        MixArt.init(this)
        Look.load()
        Layout.load()
        Recents.load()
        Downloads.load()
        SavedBooks.load()
        Keep.load()
        Keep.schedule()
        Updater.schedule(this)
        Session.watchNetwork()
    }

    /** Artwork is kept on the phone, so it still shows offline. */
    override fun newImageLoader() = ImageLoader.Builder(this).okHttpClient(Subsonic.http).crossfade(true)
        .diskCache(DiskCache.Builder().directory(filesDir.resolve("artwork")).maxSizeBytes(Session.prefs.artCacheMb.coerceAtLeast(20) * 1024L * 1024L).build()).respectCacheHeaders(false).build()
}

/** Small jobs that should finish even if you leave the screen. */
object Background {
    private val scope = MainScope()
    fun run(success: String?, job: suspend () -> Unit) {
        scope.launch { try { job(); success?.let { Player.toast = it } } catch (e: Exception) { Player.toast = friendly(e) } }
    }
}

enum class Tab { Home, Search, Library, Downloads }

sealed interface Page {
    data object Favourites : Page
    data object Themes : Page
    data object Settings : Page
    data object Updates : Page
    data object Rows : Page
    data object Audio : Page
    data object Equaliser : Page
    data object Playing : Page
    data object Accounts : Page
    data object MusicAccount : Page
    data object Storage : Page
    data object Backup : Page
    data object About : Page
    data object BooksSignIn : Page
    data object Bookmarks : Page
    data object BookStats : Page
    data class Albums(val title: String, val type: String, val folder: String? = null, val genre: String? = null, val from: Int? = null) : Page
    data class AlbumPage(val id: String, val title: String) : Page
    data class DownloadedAlbum(val key: String, val title: String) : Page
    data class ArtistPage(val id: String, val title: String) : Page
    data class PlaylistPage(val id: String, val title: String) : Page
    data class BookPage(val id: String, val title: String) : Page
    data class BookGrid(val title: String, val lib: BookLibrary) : Page
    /** Books by an author or narrator, or of one kind. "what" is the server's name for it. */
    data class BookList(val title: String, val what: String, val value: String) : Page
    data class SeriesList(val lib: BookLibrary) : Page
    data object Authors : Page
    data object Import : Page
    data object Forgotten : Page
    /** The rules of a playlist that fills itself, or a new one when there's no id. */
    data class SmartEdit(val id: String?, val title: String) : Page
    data object KeepSettings : Page
    data object Journey : Page
    data object Discovery : Page
    data object Widgets : Page
    data class Discography(val id: String, val name: String) : Page
}

/** Where you are: one of the four tabs, with any pages opened on top. */
class Nav {
    var tab by mutableStateOf(Tab.Home)
        private set
    val pages = mutableStateListOf<Page>()
    private var onBooks by mutableStateOf(when (Session.prefs.startOn) { "music" -> false; "books" -> true; else -> Session.prefs.booksMode })
    /** Which home screen is showing. With only one side in use, it's always that one. */
    val books: Boolean get() = when (Session.sides) { "music" -> false; "books" -> true; else -> onBooks }
    var playerOpen by mutableStateOf(false)
    /** The year whose review is open, if any. */
    var review by mutableStateOf<Int?>(null)
    var musicReview by mutableStateOf<Int?>(null)
    val libraryTab = mutableIntStateOf(0)
    /** Searching by what music sounds like, rather than by name. */
    var describe by mutableStateOf(false)

    fun go(p: Page) { if (pages.lastOrNull() != p) pages.add(p) }
    fun back() { pages.removeLastOrNull() ?: run { tab = Tab.Home } }
    fun tab(t: Tab) { pages.clear(); tab = t }
    fun switch(b: Boolean) { onBooks = b; Session.prefs.booksMode = b }
    fun leavePlayer() { playerOpen = false }
    fun reset() { pages.clear(); tab = Tab.Home; playerOpen = false; review = null; musicReview = null }
}

class MainActivity : ComponentActivity() {
    companion object { @Volatile var visible = false }

    private val nav by lazy { Nav() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) open(intent)
        setContent {
            val dark = Look.palette.dark || Look.black
            LaunchedEffect(dark) {
                val c = Color.Transparent.toArgb()
                val style = if (dark) SystemBarStyle.dark(c) else SystemBarStyle.light(c, c)
                enableEdgeToEdge(style, style)
            }
            MatazonicTheme { App(nav) }
        }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); open(intent) }

    private fun open(i: Intent?) {
        if (i?.getBooleanExtra("player", false) == true) nav.playerOpen = true
        if (i?.getBooleanExtra("updates", false) == true) nav.go(Page.Updates)
        // A playlist shared from another music app. You press the button, so nothing is fetched just by sharing.
        if (i?.action == Intent.ACTION_SEND && !Session.prefs.musicSide) Player.toast = "Switch music on in Settings → Accounts first"
        else if (i?.action == Intent.ACTION_SEND) i.getStringExtra(Intent.EXTRA_TEXT)?.let { t -> Importer.reset(); Importer.link = PlaylistReader.linkIn(t) ?: t.take(500); nav.switch(false); nav.leavePlayer(); nav.go(Page.Import) }
    }

    override fun onStart() { super.onStart(); visible = true; Session.tryHome(); if (Player.controller != null) Handoff.look() }
    override fun onStop() { visible = false; Widget.refresh(); super.onStop() }
}

@Composable
fun App(nav: Nav) {
    Box(Modifier.fillMaxSize()) {
        Backdrop(Modifier.fillMaxSize())
        if (!Session.inside) SignInScreen() else Shell(nav)
        Toast()
    }
}

@Composable
private fun BoxScope.Toast() {
    val t = Player.toast ?: return
    LaunchedEffect(t) { delay(3200); if (Player.toast == t) Player.toast = null }
    Box(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 24.dp, end = 24.dp, bottom = 150.dp).clip(RoundedCornerShape(22.dp)).background(Ink).padding(horizontal = 18.dp, vertical = 12.dp)) {
        Txt(t, 14.sp, 700, if (Look.palette.dark) Color(0xFF14101F) else Color.White, lines = 4)
    }
}

@Composable
private fun Shell(nav: Nav) {
    val ctx = LocalContext.current
    // Asked once, so the app can say when an update is ready.
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        Player.connect()
        Downloads.findDiscs()
        Years.keepUp()
        if (BuildConfig.UPDATES) {
            if (Build.VERSION.SDK_INT >= 33 && !Session.prefs.askedNotify) { Session.prefs.askedNotify = true; askNotify.launch(Manifest.permission.POST_NOTIFICATIONS) }
            Updater.check(quiet = true)
        }
    }
    // Colours from album art, when that's switched on in Themes.
    LaunchedEffect(Player.artUri, Session.prefs.artColours, Look.palette) {
        val uri = Player.artUri
        if (!Session.prefs.artColours || uri == null) { Look.art = null; return@LaunchedEffect }
        val r = ctx.imageLoader.execute(ImageRequest.Builder(ctx).data(uri).size(120).allowHardware(false).build())
        val bmp = ((r as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap ?: return@LaunchedEffect
        val p = ArtPalette.from(bmp).generate()
        Look.art = (if (Look.palette.dark) p.lightVibrantSwatch ?: p.vibrantSwatch else p.darkVibrantSwatch ?: p.vibrantSwatch)?.let { Color(it.rgb) }
    }
    BackHandler(nav.pages.isNotEmpty() || nav.tab != Tab.Home) { nav.back() }
    val holder = rememberSaveableStateHolder()
    // On its side, or on a tablet, the tabs go down the edge so the screen isn't squashed.
    val wide = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 600
    val tabs: @Composable (Tab, androidx.compose.ui.graphics.vector.ImageVector, Modifier) -> Unit = { t, i, m ->
                val on = nav.tab == t
                Column(
                    m.height(if (Layout.tabNames) 54.dp else 48.dp).clip(RoundedCornerShape(18.dp)).semantics { selected = on; contentDescription = t.name }.clickable(role = Role.Tab) { nav.tab(t) },
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                ) { Ico(i, if (Layout.tabNames) 22.dp else 26.dp, if (on) Accent2 else Muted); if (Layout.tabNames) Txt(t.name, 11.sp, 700, if (on) Accent2 else Muted) }
    }
    val all = listOf(Tab.Home to Ic.home, Tab.Search to Ic.search, Tab.Library to Ic.library, Tab.Downloads to Ic.download)
    Row(Modifier.fillMaxSize().systemBarsPadding().displayCutoutPadding()) {
        if (wide) Column(Modifier.width(92.dp).fillMaxHeight().padding(horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) { all.forEach { (t, i) -> tabs(t, i, Modifier.fillMaxWidth()) } }
        Column(Modifier.weight(1f).fillMaxHeight()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val page = nav.pages.lastOrNull()
            holder.SaveableStateProvider("${nav.tab}/${nav.pages.size}/$page/${nav.books}") { if (page != null) PageContent(page, nav) else when (nav.tab) {
                Tab.Home -> HomeScreen(nav)
                Tab.Search -> if (Session.offline) DownloadsScreen(nav) else SearchScreen(nav)
                Tab.Library -> if (Session.offline) DownloadsScreen(nav) else LibraryScreen(nav)
                Tab.Downloads -> DownloadsScreen(nav)
            } }
        }
            MiniPlayer { nav.playerOpen = true }
            if (wide) Spacer(Modifier.height(8.dp)) else Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) { all.forEach { (t, i) -> tabs(t, i, Modifier.weight(1f)) } }
        }
    }
    nav.review?.let { YearReviewScreen(it) { nav.review = null } }
    nav.musicReview?.let { MusicYearScreen(it) { nav.musicReview = null } }
    AnimatedVisibility(nav.playerOpen && Player.hasMedia, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
        BackHandler { nav.playerOpen = false }
        PlayerScreen(nav)
    }
    SongMenu(nav)
    AlbumMenu(nav)
    if (!nav.playerOpen) NewsOnce(ctx)
}

@Composable
private fun PageContent(p: Page, nav: Nav) = when (p) {
    Page.Favourites -> FavouritesScreen(nav)
    Page.Themes -> ThemesScreen(nav)
    Page.Settings -> SettingsScreen(nav)
    Page.Updates -> UpdatesScreen(nav)
    Page.Rows -> LayoutScreen(nav)
    Page.Audio -> AudioScreen(nav)
    Page.Equaliser -> EqualiserScreen(nav)
    Page.Playing -> PlayingScreen(nav)
    Page.Accounts -> AccountsScreen(nav)
    Page.MusicAccount -> MusicAccountScreen(nav)
    Page.Storage -> StorageScreen(nav)
    Page.Backup -> BackupScreen(nav)
    Page.About -> AboutScreen(nav)
    Page.BooksSignIn -> BooksSignInScreen(nav)
    Page.Bookmarks -> BookmarksScreen(nav)
    Page.BookStats -> BookStatsScreen(nav)
    is Page.Albums -> Column { TopBar(p.title, nav); AlbumGrid(p.type, p.folder, nav, p.genre, p.from) }
    is Page.AlbumPage -> AlbumScreen(p.id, p.title, nav)
    is Page.DownloadedAlbum -> DownloadedAlbumScreen(p.key, p.title, nav)
    is Page.ArtistPage -> ArtistScreen(p.id, p.title, nav)
    is Page.PlaylistPage -> PlaylistScreen(p.id, p.title, nav)
    is Page.BookPage -> BookScreen(p.id, p.title, nav)
    is Page.BookGrid -> Column { TopBar(p.title, nav); BooksGrid(p.lib, nav) }
    is Page.BookList -> BookListScreen(p.title, p.what, p.value, nav)
    is Page.SeriesList -> SeriesScreen(p.lib, nav)
    Page.Authors -> AuthorsScreen(nav)
    Page.Import -> ImportScreen(nav)
    Page.Forgotten -> ForgottenScreen(nav)
    Page.KeepSettings -> KeepScreen(nav)
    Page.Journey -> JourneyScreen(nav)
    Page.Discovery -> DiscoveryScreen(nav)
    Page.Widgets -> WidgetsScreen(nav)
    is Page.SmartEdit -> SmartScreen(p.id, p.title, nav)
    is Page.Discography -> DiscographyScreen(p.id, p.name, nav)
}
