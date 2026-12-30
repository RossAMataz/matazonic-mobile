package com.matazonic.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun HomeScreen(nav: Nav) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(start = 20.dp, end = 10.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Wordmark(21.sp) }
            IcoBtn(Ic.palette, "Themes") { nav.go(Page.Themes) }
            IcoBtn(Ic.settings, "Settings") { nav.go(Page.Settings) }
        }
        SwitchBar(nav.books, Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp)) { nav.switch(it) }
        if (BuildConfig.UPDATES) Updater.available?.let { u ->
            Row(
                Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(PanelHi).clickable { nav.go(Page.Updates) }.padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) { Txt("Version ${u.version} is ready", 14.sp, 700, modifier = Modifier.weight(1f)); Txt("Update", 14.sp, 800, Hl) }
        }
        HandoffCard()
        if (nav.books) BooksHome(nav) else MusicHome(nav)
    }
}

// ---------------------------------------------------------------- music

@Composable
private fun MusicHome(nav: Nav) {
    if (Session.offline) { OfflineHome(nav); return }
    val api = Session.api ?: return
    var picked by remember { mutableStateOf(Session.prefs.libraries) }
    val libs = load("libs") { api.libraries() }
    val sel = picked.sorted().joinToString(",")
    val music = remember(api, sel) { Music(api) { picked } }
    val list = libs.value.orEmpty()
    if (libs.error != null && libs.value == null) { ServerDown(libs, nav); return }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        if (Layout.chips && list.size > 1) Row(Modifier.padding(top = 10.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            fun set(s: Set<String>) { picked = s; Session.prefs.libraries = s }
            Pill("All", picked.isEmpty()) { set(emptySet()) }
            list.forEach { l -> Pill(l.name, l.id in picked) { set(if (l.id in picked) picked - l.id else picked + l.id) } }
        }
        Layout.music.filter { it.on }.forEach { r -> key(r.id) { MusicRow(r, nav, music, list, sel) } }
        Spacer(Modifier.height(20.dp))
    }
}

/** One clear message if the server can't be reached, with a way to keep listening. */
@Composable
private fun ServerDown(l: Load<*>, nav: Nav) = Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
    Spacer(Modifier.height(24.dp))
    Loaded(l) {}
    if (Downloads.done.isNotEmpty() || SavedBooks.finished.isNotEmpty()) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { BigButton("Go offline", icon = Ic.download) { Session.goOffline(true) } }
}

@Composable
private fun MusicRow(r: RowSpec, nav: Nav, music: Music, libs: List<Library>, sel: String) {
    val s = r.source
    val pad = PaddingValues(horizontal = 16.dp)
    val gap = Arrangement.spacedBy(14.dp)
    val w = Layout.coverDp.dp
    when (s.kind) {
        Kind.Shortcuts -> Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (Layout.recentTiles) {
                val server = load("row:${Kind.Recent}::$sel") { music.albums("recent", 20) }
                val last = Recents.merged(Recents.list, server.value.orEmpty(), Layout.tileCount)
                // A brand-new account has played nothing yet, so it gets the ordinary shortcuts for now.
                if (last.isNotEmpty() || (server.value == null && server.error == null)) {
                    last.chunked(2).forEach { two ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            two.forEach { p -> RecentTile(p, Modifier.weight(1f), nav) }
                            if (two.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                    return@Column
                }
            }
            (Layout.tiles ?: Layout.autoTiles(libs)).take(Layout.tileCount).chunked(2).forEach { two ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    two.forEach { t -> ShortcutTile(t, Modifier.weight(1f)) { nav.open(t) } }
                    if (two.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
        Kind.Mixes -> {
            val g = load("genres") { music.api.genres() }.value.orEmpty().sortedByDescending { it.albumCount }.take(12)
            if (g.isEmpty()) return
            RowHead(r.title)
            LazyRow(contentPadding = pad, horizontalArrangement = gap) { items(g, key = { it.name }) { x ->
                CoverCard(MixArt.forGenre(x.name), "${x.name} mix", "From your library", w) { nav.open(Source(Kind.GenreMix, x.name, x.name)) } } }
        }
        Kind.Favourites, Kind.Playlist -> {
            val songs = load("row:${s.kind}:${s.arg}") { if (s.kind == Kind.Favourites) music.api.starredSongs() else music.api.playlist(s.arg).second }.value.orEmpty()
            if (songs.isEmpty()) return
            RowHead(r.title) { nav.open(s, r.title) }
            LazyRow(contentPadding = pad, horizontalArrangement = gap) { itemsIndexed(songs.take(30), key = { i, x -> "$i${x.id}" }) { i, x ->
                CoverCard(music.api.coverUrl(x.coverArt), x.title, x.artist, w, onLong = { menuFor = x }, badge = x.tier.onCovers()) { Player.tap(songs, i) } } }
        }
        Kind.Forgotten -> {
            val old = load("row:${s.kind}::$sel") { music.forgotten(20) }.value.orEmpty()
            if (old.isEmpty()) return
            val songs = remember(old) { old.map { it.first } }
            RowHead(r.title) { nav.open(s) }
            LazyRow(contentPadding = pad, horizontalArrangement = gap) { itemsIndexed(old, key = { i, x -> "$i${x.first.id}" }) { i, (x, why) ->
                CoverCard(music.api.coverUrl(x.coverArt), x.title, why, w, onLong = { menuFor = x }, badge = x.tier.onCovers()) { Player.tap(songs, i) } } }
        }
        Kind.MusicYear -> MusicYearRow(nav)
        Kind.Discover -> DiscoverRow(r.title, nav)
        Kind.Playlists -> {
            val p = load("playlists") { music.api.playlists() }.value.orEmpty()
            if (p.isEmpty()) return
            RowHead(r.title) { nav.open(s) }
            LazyRow(contentPadding = pad, horizontalArrangement = gap) { items(p, key = { it.id }) { x -> CoverCard(music.api.coverUrl(x.coverArt), x.name, "${x.songCount} songs", w) { nav.go(Page.PlaylistPage(x.id, x.name)) } } }
        }
        Kind.Downloads -> {
            val a = Downloads.albums()
            if (a.isEmpty()) return
            RowHead(r.title) { nav.open(s) }
            LazyRow(contentPadding = pad, horizontalArrangement = gap) { items(a, key = { it.key }) { x -> CoverCard(music.api.coverUrl(x.songs[0].coverArt), x.name, x.artist, w, onLong = { albumMenu = x.asAlbum() }, badge = albumTier(x.songs).onCovers()) { nav.go(Page.DownloadedAlbum(x.key, x.name)) } } }
        }
        Kind.TopSongs -> {
            val top = load("row:${s.kind}::$sel") { music.topSongs(5) }.value.orEmpty()
            if (top.isEmpty()) return
            val songs = remember(top) { top.map { it.song } }
            RowHead(r.title)
            top.forEachIndexed { i, x -> RankRow(i + 1, music.api.coverUrl(x.song.coverArt, 200), x.song.title, x.song.artist, x.playCount, onLong = { menuFor = x.song }) { Player.tap(songs, i) } }
        }
        Kind.TopAlbums -> {
            val top = load("row:${s.kind}::$sel") { music.topAlbums(5) }.value.orEmpty()
            if (top.isEmpty()) return
            RowHead(r.title) { nav.open(s, "Most played") }
            top.forEachIndexed { i, x -> RankRow(i + 1, music.api.coverUrl(x.coverArt, 200), x.name, x.artist, x.playCount, onLong = { albumMenu = x }) { nav.go(Page.AlbumPage(x.id, x.name)) } }
        }
        else -> {
            val a = load("row:${s.kind}:${s.arg}:$sel") { albumsFor(s, music) }.value.orEmpty()
            if (a.isEmpty()) return
            RowHead(r.title) { nav.open(s, r.title) }
            LazyRow(contentPadding = pad, horizontalArrangement = gap) { items(a, key = { it.id }) { AlbumCard(it, nav, w) } }
        }
    }
}

/** One line of a top 5: its place, cover, name and how often it's been played. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RankRow(place: Int, art: Any?, title: String, sub: String, plays: Int, onLong: (() -> Unit)? = null, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().combinedClickable(onLongClick = onLong, onClick = onClick).padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Txt("$place", 20.sp, 800, if (place == 1) Hl else Muted, Modifier.width(28.dp))
    Cover(art, 50.dp, 12.dp); Spacer(Modifier.width(12.dp))
    Column(Modifier.weight(1f)) { Txt(title, 15.sp, 700); Txt(sub, 13.sp, color = Muted, modifier = Modifier.padding(top = 2.dp)) }
    Txt(if (plays == 1) "1 play" else "$plays plays", 13.sp, color = Muted, modifier = Modifier.padding(start = 10.dp))
}

/** A row's name; tapping it shows everything in it. */
@Composable
internal fun RowHead(t: String, more: (() -> Unit)? = null) = Row(
    Modifier.padding(top = 18.dp, bottom = 6.dp, start = 8.dp, end = 8.dp).clip(RoundedCornerShape(12.dp)).clickable(more != null, onClickLabel = "See all") { more?.invoke() }.padding(horizontal = 8.dp, vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
) { Txt(t, 20.sp, 800, modifier = Modifier.semantics { heading() }); if (more != null) { Spacer(Modifier.width(4.dp)); Ico(Ic.chevron, 18.dp, Muted) } }

@Composable
fun ShortcutTile(t: Source, modifier: Modifier, onClick: () -> Unit) = Row(
    modifier.height(56.dp).clip(RoundedCornerShape(20.dp)).background(PanelHi.half()).clickable(onClick = onClick).padding(start = 6.dp, end = 10.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
) { Cover(tileArt(t), 44.dp, 14.dp); Txt(t.title, 13.sp, 700, lines = 2) }

/** An album you played (opens it) or a song (plays it). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RecentTile(p: Played, modifier: Modifier, nav: Nav) {
    val s = p.song
    Row(
        modifier.height(56.dp).clip(RoundedCornerShape(20.dp)).background(PanelHi.half())
            .combinedClickable(onLongClick = { if (p.album) albumMenu = Album(s.albumId, s.album, s.albumArtist.ifBlank { s.artist }, s.coverArt, s.year, "", "", 0, 0) else menuFor = s }) { if (p.album) nav.go(Page.AlbumPage(s.albumId, s.album)) else Player.play(listOf(s)) }
            .padding(start = 6.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Cover(Session.api?.coverUrl(s.coverArt, 200), 44.dp, 14.dp)
        Column(Modifier.weight(1f)) {
            Txt(if (p.album) s.album else s.title, 13.sp, 700)
            Txt(s.artist, 11.sp, color = Muted, modifier = Modifier.padding(top = 1.dp))
        }
    }
}

/** Only what's on the phone. */
@Composable
private fun OfflineBox() = Row(Modifier.padding(16.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(PanelHi.half()).padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) { Txt("You're offline", 16.sp, 800); Txt("Showing what's on this phone", 13.sp, color = Muted) }
    BigButton("Go online", primary = false) { Session.goOffline(false) }
}

@Composable
private fun OfflineBooks(nav: Nav) = Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
    OfflineBox()
    val all = SavedBooks.finished
    if (all.isEmpty()) Note("No audiobooks are downloaded yet. Go online and tap the download arrow on a book.")
    else { RowHead("Downloaded audiobooks"); all.forEach { SavedBookRow(it, nav) } }
    Spacer(Modifier.height(20.dp))
}

@Composable
private fun OfflineHome(nav: Nav) = Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
    OfflineBox()
    val a = Downloads.albums()
    if (a.isEmpty()) Note("Nothing is downloaded yet. Go online and tap the download arrow on an album.")
    else {
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) { BigButton("Shuffle all", icon = Ic.shuffle) { Player.play(a.flatMap { it.songs }, shuffle = true) } }
        RowHead("Downloaded albums")
        a.forEach { SavedAlbumRow(it, nav) }
    }
    Spacer(Modifier.height(20.dp))
}

@Composable
fun AlbumCard(a: Album, nav: Nav, width: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier) =
    CoverCard(Session.api?.coverUrl(a.coverArt), a.name, a.artist, width, modifier, onLong = { albumMenu = a }, badge = albumBadge(a)) { nav.go(Page.AlbumPage(a.id, a.name)) }

// ---------------------------------------------------------------- audiobooks

@Composable
private fun BooksHome(nav: Nav) {
    if (Session.offline) { OfflineBooks(nav); return }
    if (!Session.prefs.booksOn) {
        Column(Modifier.fillMaxSize().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Txt("Sign in to your audiobooks", 20.sp, 800)
            Txt("Your place in each book is kept on the server.", color = Muted, lines = 3, modifier = Modifier.padding(top = 6.dp, bottom = 18.dp))
            BigButton("Sign in") { nav.go(Page.BooksSignIn) }
        }
        return
    }
    val v = Session.booksVersion
    val going = load("b-going$v") { Books.inProgress() }
    val libs = load("b-libs$v") { Books.libraries() }
    // Coming back from a book: refresh how far through everything is.
    LaunchedEffect(Books.now?.id) { going.tries++ }
    if (libs.value == null) { if (libs.error != null) ServerDown(libs, nav) else Loaded(libs) {}; return }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Layout.books.filter { it.on }.forEach { r -> key(r.id) { BookRow(r, nav, going.value.orEmpty(), libs.value.orEmpty(), v) } }
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun BookRow(r: RowSpec, nav: Nav, going: List<Book>, libs: List<BookLibrary>, v: Int) {
    val s = r.source
    val w = Layout.coverDp.dp
    when (s.kind) {
        Kind.BookContinue -> going.firstOrNull()?.let { b ->
            RowHead(r.title)
            Row(
                Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(PanelHi.half()).clickable { nav.go(Page.BookPage(b.id, b.title)) }.padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Cover(Books.cover(b.id), 112.dp, 16.dp)
                Column(Modifier.weight(1f).height(112.dp)) {
                    Txt(b.episodeTitle ?: b.title, 17.sp, 800, lines = 2)
                    Txt(if (b.episodeTitle != null) b.title else b.author, 13.sp, color = Muted, modifier = Modifier.padding(top = 2.dp))
                    if (b.left > 0) Txt("${span(b.left)} left", 13.sp, color = Muted, modifier = Modifier.padding(top = 2.dp))
                    Spacer(Modifier.weight(1f))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Bar(b.progress.toFloat(), Modifier.weight(1f), 5.dp)
                        PlayDot(44) { Books.play(b.id, b.title, b.episodeId) }
                    }
                }
            }
        }
        Kind.BookShortcuts -> Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val bookLib = libs.firstOrNull { !it.podcasts }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BookTile("All books", Ic.library, Modifier.weight(1f)) { nav.tab(Tab.Library) }
                BookTile("Series", Ic.chapters, Modifier.weight(1f)) { if (bookLib != null) nav.go(Page.SeriesList(bookLib)) else Player.toast = "No series yet" }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BookTile("Authors", Ic.person, Modifier.weight(1f)) { nav.go(Page.Authors) }
                BookTile("Bookmarks", Ic.bookmark, Modifier.weight(1f)) { nav.go(Page.Bookmarks) }
            }
        }
        Kind.BookStats -> StatsRow(nav)
        Kind.BookGoing -> if (going.size > 1) {
            RowHead(r.title)
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                items(going.drop(1), key = { it.id + it.episodeId }) { b ->
                    CoverCard(Books.cover(b.id), b.episodeTitle ?: b.title, if (b.left > 0) "${span(b.left)} left" else b.author, w, progress = b.progress.toFloat()) { nav.go(Page.BookPage(b.id, b.title)) }
                }
            }
        }
        Kind.BookPopular -> PopularGrid(r.title, libs, v, nav)
        Kind.BookEpisodes -> libs.firstOrNull { it.podcasts }?.let { lib ->
            val eps = load("b-eps:${lib.id}$v") { Books.newEpisodes(lib) }.value.orEmpty()
            if (eps.isNotEmpty()) { RowHead(r.title); eps.forEach { e -> EpisodeRow(e, true) } }
        }
        else -> {
            val list = load("b-row:${s.kind}:${s.arg}$v") {
                val shelves = libs.filter { !it.podcasts }
                when (s.kind) {
                    Kind.BookNewest -> shelves.flatMap { Books.items(it, newest = true, limit = 20) }
                    Kind.BookRandom -> shelves.flatMap { Books.items(it, random = true, limit = 20) }
                    Kind.BookAuthor -> Books.filtered("authors", s.arg)
                    Kind.BookGenre -> Books.filtered("genres", s.arg)
                    else -> Books.filtered("series", s.arg)
                }.distinctBy { it.id }
            }.value.orEmpty()
            if (list.isEmpty()) return
            RowHead(r.title)
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) { items(list, key = { it.id }) { b -> CoverCard(Books.cover(b.id), b.title, b.author, w) { nav.go(Page.BookPage(b.id, b.title)) } } }
        }
    }
}

@Composable
fun EpisodeRow(e: Episode, showPodcast: Boolean) = ItemRow(
    if (showPodcast) Books.cover(e.bookId) else null, e.title,
    listOfNotNull(e.podcast.takeIf { showPodcast && it.isNotBlank() }, span(e.duration).takeIf { e.duration > 0 }).joinToString(" · "),
    end = { BookDownload(e.bookId, e.id, e.title, 18.dp); IcoBtn(Ic.play, "Play", 18.dp, Accent2) { Books.play(e.bookId, e.title, e.id) } },
) { Books.play(e.bookId, e.title, e.id) }

@Composable
private fun BookTile(name: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) = Row(
    modifier.height(52.dp).clip(RoundedCornerShape(20.dp)).background(PanelC.half()).clickable(onClick = onClick).padding(horizontal = 16.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
) { Ico(icon, 20.dp, Hl); Txt(name, 13.sp, 700) }

@Composable
fun PlayDot(size: Int, icon: ImageVector = Ic.play, label: String = "Play", onClick: () -> Unit) = Box(
    Modifier.size(size.dp).glow(true, CircleShape).clip(CircleShape).background(Accent).clickable(onClickLabel = label, onClick = onClick), contentAlignment = Alignment.Center,
) { androidx.compose.material3.Icon(icon, label, Modifier.size((size * 0.45f).dp), Look.onAccent) }
