package com.matazonic.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** The bar at the top of an inner page. */
@Composable
fun TopBar(title: String, nav: Nav, end: @Composable RowScope.() -> Unit = {}) = Row(
    Modifier.fillMaxWidth().padding(start = 6.dp, end = 8.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically,
) { IcoBtn(Ic.back, "Back") { nav.back() }; Txt(title, 20.sp, 800, modifier = Modifier.weight(1f)); end() }

@Composable
private fun TabTitle(t: String) = Txt(t, 28.sp, 800, modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 8.dp))

/** This many covers across on a phone, and more on a wide screen so they don't get huge. */
@Composable
internal fun CoverGrid(state: androidx.compose.foundation.lazy.grid.LazyGridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState(), modifier: Modifier = Modifier, across: Int = Layout.columns, content: androidx.compose.foundation.lazy.grid.LazyGridScope.() -> Unit) {
    val wide = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp
    val gap = if (across >= 4) 9.dp else 14.dp
    LazyVerticalGrid(GridCells.Fixed(if (wide < 550) across else (across * wide / 400f).toInt()), modifier.fillMaxSize(), state, contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap), content = content)
}

/** Fills its grid cell, whatever the phone's width. */
@Composable
internal fun GridCard(art: Any?, title: String, sub: String, round: Boolean = false, badge: Quality? = null, count: Int = 0, onLong: (() -> Unit)? = null, onClick: () -> Unit) =
    BoxWithConstraints { CoverCard(art, title, sub, maxWidth, round = round, onLong = onLong, badge = badge, count = count, onClick = onClick) }

// ---------------------------------------------------------------- songs

/** The song whose ⋮ menu is open. */
var menuFor by mutableStateOf<Song?>(null)

@Composable
fun SongRow(s: Song, number: Boolean = false, onClick: () -> Unit) = ItemRow(
    if (number) null else Session.api?.coverUrl(s.coverArt), if (number && s.track > 0) "${s.track}.  ${s.title}" else s.title, s.artist, active = Player.current?.id == s.id, onLong = { menuFor = s },
    end = {
        when {
            Downloads.has(s.id) -> Ico(Ic.download, 16.dp, Hl)
            Downloads.waiting.any { it.id == s.id } -> Ico(Ic.download, 16.dp, Muted.copy(alpha = 0.6f))
        }
        Column(Modifier.padding(start = 8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Txt(clock(s.duration.toDouble()), 12.sp, color = Muted)
            (Downloads.done[s.id] ?: s).tier.onCovers()?.let { QualityBadge(it, 22.dp) }
        }
        IcoBtn(Ic.more, "More for ${s.title}", 20.dp, Muted, 44.dp) { menuFor = s }
    },
    onClick = onClick,
)

@Composable
fun SongMenu(nav: Nav) {
    val s = menuFor ?: return
    var lists by remember(s) { mutableStateOf(false) }
    fun done(f: () -> Unit) { f(); menuFor = null }
    Sheet({ menuFor = null }) {
        if (lists) {
            PlaylistPick({ menuFor = null }) { listOf(s.id) }
            return@Sheet
        }
        ItemRow(Session.api?.coverUrl(s.coverArt), s.title, s.artist) {}
        SheetRow(Ic.next, "Play next") { done { Player.playNext(listOf(s)) } }
        SheetRow(Ic.queue, "Add to queue") { done { Player.addToQueue(listOf(s)) } }
        SheetRow(if (s.loved) Ic.heartOn else Ic.heart, if (s.loved) "Remove from favourites" else "Add to favourites") { done { Player.toggleStar(s) } }
        SheetRow(Ic.plus, "Add to playlist") { lists = true }
        if (Downloads.has(s.id)) SheetRow(Ic.close, "Remove download") { done { Downloads.remove(listOf(s.id)) } }
        else SheetRow(Ic.download, "Download") { done { Downloads.add(listOf(s)) } }
        SheetRow(Ic.podcast, "Play songs like this") { done { Player.playFrom(message = "Finding similar songs…", chosen = true) { it.songRadio(s) } } }
        SheetRow(Ic.path, "Start a journey from here") { done { Trip.begin(s); nav.leavePlayer(); nav.go(Page.Journey) } }
        if (s.albumId.isNotBlank()) SheetRow(Ic.library, "Go to album") { done { nav.leavePlayer(); nav.go(Page.AlbumPage(s.albumId, s.album)) } }
        if (s.artistId.isNotBlank()) SheetRow(Ic.home, "Go to artist") { done { nav.leavePlayer(); nav.go(Page.ArtistPage(s.artistId, s.artist)) } }
    }
}

/** Your playlists, and a box to start a new one. The songs are only fetched once you've picked. */
@Composable
private fun PlaylistPick(close: () -> Unit, songs: suspend () -> List<String>) {
    Txt("Add to playlist", 18.sp, 800, modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp))
    val api = Session.api ?: return
    val l = load("playlists") { api.playlists() }
    var name by remember { mutableStateOf("") }
    fun add(what: suspend (List<String>) -> Unit) { close(); Background.run("Added to playlist") { what(songs()); pageCache.remove("playlists") } }
    Row(Modifier.padding(horizontal = 22.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.weight(1f)) { Field("New playlist", name) { name = it } }
        BigButton("Create", enabled = name.isNotBlank()) { add { ids -> api.newPlaylist(name.trim(), ids) } }
    }
    Loaded(l, empty = "No playlists yet") { all ->
        // One that fills itself can't have songs added by hand.
        LazyColumn(Modifier.heightIn(max = 380.dp)) { items(all.filter { !it.fixed }, key = { it.id }) { p -> SheetRow(Ic.queue, p.name, sub = "${p.songCount}") { add { ids -> ids.chunked(100).forEach { api.addToPlaylist(p.id, it) }; pageCache.remove("playlist:${p.id}") } } } }
    }
}

/** The album whose menu is open: hold down any album to see it. */
var albumMenu by mutableStateOf<Album?>(null)
fun SavedAlbum.asAlbum() = Album(key, name, artist, songs[0].coverArt, songs[0].year, "", "", 0, songs.size, songs[0].artistId, songs[0].genre)

@Composable
fun AlbumMenu(nav: Nav) {
    val a = albumMenu ?: return
    val api = Session.api ?: return
    var lists by remember(a) { mutableStateOf(false) }
    val saved = Downloads.album(a.id)
    val l = if (Session.offline) null else load("album:${a.id}") { api.album(a.id) }
    /** Straight from the phone when offline. Otherwise the whole album, even if only some of it is downloaded. */
    suspend fun songs(): List<Song> = if (Session.offline) saved?.songs.orEmpty() else l?.value?.second ?: try { api.album(a.id).second } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { saved?.songs ?: throw e }
    fun done(f: () -> Unit) { albumMenu = null; f() }
    fun with(f: (List<Song>) -> Unit) = done { Background.run(null) { f(songs()) } }
    Sheet({ albumMenu = null }) {
        if (lists) { PlaylistPick({ albumMenu = null }) { songs().map { it.id } }; return@Sheet }
        ItemRow(api.coverUrl(a.coverArt), a.name, listOfNotNull(a.artist, a.year.takeIf { it > 0 }?.toString()).joinToString(" · ")) { done { nav.go(if (Session.offline) Page.DownloadedAlbum(a.id, a.name) else Page.AlbumPage(a.id, a.name)) } }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            SheetRow(Ic.play, "Play") { with { Player.play(it) } }
            SheetRow(Ic.shuffle, "Shuffle") { with { Player.play(it, shuffle = true) } }
            SheetRow(Ic.next, "Play next") { with { Player.playNext(it) } }
            SheetRow(Ic.queue, "Add to queue") { with { Player.addToQueue(it) } }
            if (!Session.offline) {
                SheetRow(Ic.plus, "Add to playlist") { lists = true }
                val on = l?.value?.first?.starred ?: a.starred
                SheetRow(if (on) Ic.heartOn else Ic.heart, if (on) "Remove from favourite albums" else "Add to favourite albums") { done {
                    Background.run(if (on) "Removed from favourite albums" else "Added to favourite albums") { api.starAlbum(a.id, !on); pageCache.keys.filter { it == "album:${a.id}" || Kind.FavAlbums.name in it || ":starred:" in it }.forEach(pageCache::remove) }
                } }
            }
            // "All of it" needs the list from the server; until that's here, having any of it counts.
            val got = l?.value?.second?.let { s -> s.isNotEmpty() && s.all { Downloads.has(it.id) } } ?: (saved != null)
            if (got) SheetRow(Ic.close, "Remove download") { done { saved?.let { Downloads.remove(it.songs.map { s -> s.id }); Player.toast = "Removed from this phone" } } }
            else SheetRow(Ic.download, "Download") { with { Downloads.add(it) } }
            if (!Session.offline) {
                SheetRow(Ic.podcast, "Start album radio") { done { Player.playFrom(message = "Starting ${a.name} radio…", chosen = true) { it.albumRadio(a, songs()) } } }
                val by = a.artistId.ifBlank { l?.value?.first?.artistId.orEmpty() }
                if (by.isNotBlank() && (nav.pages.lastOrNull() as? Page.ArtistPage)?.id != by) SheetRow(Ic.person, "Go to artist") { done { nav.go(Page.ArtistPage(by, a.artist)) } }
            }
        }
    }
}

/** Big artwork, title and Play / Shuffle / Download buttons above a list of songs. */
@Composable
internal fun SongPage(nav: Nav, title: String, sub: String, art: Any?, songs: List<Song>, number: Boolean, onSub: (() -> Unit)? = null, radio: (() -> Unit)? = null) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 20.dp)) {
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box {
                    Cover(art, 220.dp, 22.dp)
                    if (number) albumTier(songs).onCovers()?.let { QualityBadge(it, 48.dp, Modifier.align(Alignment.BottomEnd).padding(end = 10.dp, bottom = 10.dp)) }
                }
                Txt(title, 22.sp, 800, lines = 3, align = TextAlign.Center, modifier = Modifier.padding(top = 16.dp))
                Txt(sub, 14.sp, color = if (onSub != null) Hl else Muted, lines = 2, align = TextAlign.Center, modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onSub != null) { onSub?.invoke() }.padding(8.dp))
                Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BigButton("Play", icon = Ic.play) { Player.play(songs) }
                    BigButton("Shuffle", icon = Ic.shuffle, primary = false) { Player.play(songs, shuffle = true) }
                    val all = songs.isNotEmpty() && songs.all { Downloads.has(it.id) }
                    IcoBtn(if (all) Ic.check else Ic.download, if (all) "Remove downloads" else "Download all", tint = if (all) Hl else Ink) {
                        if (all) { Downloads.remove(songs.map { it.id }); Player.toast = "Removed from this phone" } else Downloads.add(songs)
                    }
                    if (radio != null) IcoBtn(Ic.podcast, "Album radio", onClick = radio)
                }
            }
        }
        val discs = number && songs.map { it.disc }.distinct().size > 1
        itemsIndexed(songs, key = { i, s -> "$i${s.id}" }) { i, s -> Column {
            if (discs && (i == 0 || songs[i - 1].disc != s.disc)) Txt(if (s.disc > 0) "Disc ${s.disc}" else "Other songs", 14.sp, 700, Hl, Modifier.padding(start = 16.dp, top = 14.dp, bottom = 4.dp))
            SongRow(s, number) { Player.tap(songs, i) }
        } }
    }
}

@Composable
fun AlbumScreen(id: String, title: String, nav: Nav) {
    val api = Session.api ?: return
    if (Session.offline && Downloads.album(id) != null) { DownloadedAlbumScreen(id, title, nav); return }
    val l = load("album:$id") { api.album(id) }
    LaunchedEffect(l.value) { l.value?.let { (a, songs) -> Qualities.learn(a, songs); Qualities.save() } }
    Column { TopBar(title, nav) { l.value?.let { (a, _) -> IcoBtn(Ic.more, "Album options") { albumMenu = a } } }; Loaded(l) { (a, songs) ->
        val info = listOfNotNull(a.artist, a.year.takeIf { it > 0 }?.toString()).joinToString(" · ")
        SongPage(nav, a.name, info, api.coverUrl(a.coverArt, 800), songs, true, if (a.artistId.isBlank()) null else ({ nav.go(Page.ArtistPage(a.artistId, a.artist)) }), radio = { Player.playFrom(message = "Starting ${a.name} radio…", chosen = true) { it.albumRadio(a, songs) } })
    } }
}

@Composable
fun PlaylistScreen(id: String, title: String, nav: Nav) {
    val api = Session.api ?: return
    val l = load("playlist:$id") { api.playlist(id) }
    val smart = load("smart") { api.smartPlaylists() }.value?.containsKey(id) == true
    var menu by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    var kept by remember { mutableStateOf(id in Session.prefs.keepLists) }
    if (menu) Sheet({ menu = false }) {
        Txt(title, 18.sp, 800, modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp))
        SheetRow(Ic.download, if (kept) "Stop keeping it on this phone" else "Always keep on this phone") {
            menu = false; Session.prefs.keepLists = if (kept) Session.prefs.keepLists - id else Session.prefs.keepLists + (id to title); kept = !kept; Keep.schedule(soon = true)
            Player.toast = if (!kept) "It will be removed from this phone" else if (Session.prefs.downloadOnWifiOnly && Session.metered()) "It will download on Wi-Fi and stay up to date" else "Downloading, and it will stay up to date"
        }
        if (smart) { SheetRow(Ic.edit, "Edit the rules") { menu = false; nav.go(Page.SmartEdit(id, title)) }; SheetRow(Ic.close, "Delete this playlist") { menu = false; delete = true } }
    }
    if (delete) Confirm("Delete $title?", "It goes from the server and all your devices. The songs themselves stay.", "Delete", onNo = { delete = false }) { delete = false; Background.run("Playlist deleted") { api.deletePlaylist(id); Session.prefs.keepLists -= id; Smart.changed(id); nav.back() } }
    Column { TopBar(title, nav) { IcoBtn(Ic.more, "Playlist options") { menu = true } }; Loaded(l) { (p, songs) -> SongPage(nav, p.name, "${songs.size} songs · ${span(songs.sumOf { it.duration }.toDouble())}", api.coverUrl(p.coverArt, 800), songs, false) } }
}

/** Songs you used to play a lot, and ones that have never had a turn. */
@Composable
fun ForgottenScreen(nav: Nav) {
    val api = Session.api ?: return
    val l = load("forgotten") { Music(api) { Session.prefs.libraries }.forgotten(60) }
    Column { TopBar("Forgotten music", nav); Loaded(l, empty = "Nothing has been forgotten yet. Come back when you've played a bit more.") { all -> SongPage(nav, "Forgotten music", "Old favourites, and songs still waiting for a turn", R.drawable.mix_jazz, all.map { it.first }, false) } }
}

@Composable
fun FavouritesScreen(nav: Nav) {
    val api = Session.api ?: return
    val l = load("starred") { api.starredSongs() }
    Column { TopBar("Favourite songs", nav); Loaded(l, empty = "Tap the heart on a song and it shows up here.") { it.filter { s -> s.loved }.let { l -> SongPage(nav, "Favourite songs", count(l.size), R.drawable.mix_rock, l, false) } } }
}

/** All albums of one kind, fetched a page at a time as you scroll. */
@Composable
fun AlbumGrid(type: String, folder: String?, nav: Nav, genre: String? = null, from: Int? = null) {
    val api = Session.api ?: return
    if (type == "alphabeticalByName") { EveryAlbum(folder, nav); return }
    val key = "grid:$type:$folder:$genre:$from"
    @Suppress("UNCHECKED_CAST")
    val list = remember(key) { mutableStateListOf<Album>().apply { addAll(pageCache[key] as? List<Album> ?: emptyList()) } }
    var end by remember(key) { mutableStateOf(false) }
    var error by remember(key) { mutableStateOf<String?>(null) }
    var want by remember(key) { mutableIntStateOf(if (list.isEmpty()) 1 else 0) }
    LaunchedEffect(key, want) {
        if (want == 0 || end) return@LaunchedEffect
        error = null
        try {
            val extra = if (genre != null) listOf("genre" to genre) else if (from != null) listOf("fromYear" to "$from", "toYear" to "${from + 9}") else emptyList()
            // These are put in order on the phone, so they come all at once.
            if (type == "released") { if (list.isEmpty()) { list.addAll(Music(api) { Session.prefs.libraries }.latest(200)); pageCache[key] = list.toList() }; end = true; return@LaunchedEffect }
            val more = api.albumList(type, 60, folder, list.size, extra).filter { n -> list.none { it.id == n.id } }
            // "Random" never runs out, so one screenful is enough.
            if (type == "random" && list.isNotEmpty()) end = true
            else if (more.isEmpty()) end = true else { list.addAll(more); pageCache[key] = list.toList() }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { error = friendly(e) }
    }
    when {
        list.isEmpty() && error != null -> { val l = remember(error) { Load<Unit>(null).also { it.error = error } }; LaunchedEffect(l.tries) { if (l.tries > 0) want++ }; Loaded(l) {} }
        list.isEmpty() && end -> Note("Nothing here yet")
        list.isEmpty() -> Loaded(remember { Load<Unit>(null) }) {}
        else -> CoverGrid {
            items(list, key = { it.id }) { a -> GridCard(api.coverUrl(a.coverArt), a.name, a.artist, badge = albumBadge(a), onLong = { albumMenu = a }) { nav.go(Page.AlbumPage(a.id, a.name)) } }
            if (!end) item(span = { GridItemSpan(maxLineSpan) }) { LaunchedEffect(list.size) { want++ }; Spacer(Modifier.height(1.dp)) }
        }
    }
}

/** All the albums by name, with the letters down the side once they're all here. */
@Composable
private fun EveryAlbum(folder: String?, nav: Nav) {
    val api = Session.api ?: return
    var part by remember(folder) { mutableStateOf<List<Album>>(emptyList()) }
    val l = load("every:$folder") { val all = api.everyAlbum(folder) { some -> withContext(Dispatchers.Main) { if (part.isEmpty()) part = some } }; withContext(Dispatchers.Default) { byLetter(all) { it.name } } }
    val full = l.value
    val grid: @Composable (androidx.compose.foundation.lazy.grid.LazyGridState, List<Album>, Modifier) -> Unit = { state, list, m ->
        CoverGrid(state, m) { items(list, key = { it.id }) { a -> GridCard(api.coverUrl(a.coverArt), a.name, a.artist, badge = albumBadge(a), onLong = { albumMenu = a }) { nav.go(Page.AlbumPage(a.id, a.name)) } } }
    }
    val before = rememberLazyGridState()
    if (full == null) { if (part.isEmpty()) Loaded(l) {} else grid(before, part, Modifier); return }
    if (full.isEmpty()) { Note("Nothing here yet"); return }
    // The full list may be in a slightly different order, so carry on from the album that was at the top.
    val start = remember(full) { before.firstVisibleItemIndex.takeIf { it > 0 }?.let { part.getOrNull(it)?.id }?.let { id -> full.indexOfFirst { it.id == id } }?.coerceAtLeast(0) ?: 0 }
    val state = rememberLazyGridState(start)
    val names = remember(full) { full.map { it.name } }
    val letters = remember(names) { needsLetters(names) }
    Box(Modifier.fillMaxSize()) { grid(state, full, Modifier.padding(end = if (letters) 16.dp else 0.dp)); if (letters) Letters(names, state) }
}

// ---------------------------------------------------------------- search

@Composable
fun SearchScreen(nav: Nav) {
    var q by remember(nav.books) { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        TabTitle("Search")
        val describe = !nav.books && nav.describe
        if (!nav.books) Row(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { Pill("By name", !describe) { nav.describe = false }; Pill("Describe it", describe) { nav.describe = true } }
        Box(Modifier.padding(horizontal = 16.dp)) { Field(if (nav.books) "Books, authors and podcasts" else if (describe) "What should it sound like?" else "Songs, albums and artists", q) { q = it } }
        if (nav.books) BookResults(q.trim(), nav) else if (describe) DescribeResults(q.trim(), nav) { q = it } else MusicResults(q.trim(), nav)
    }
}

@Composable
private fun MusicResults(q: String, nav: Nav) {
    val api = Session.api ?: return
    if (q.length < 2) return
    val l = load("search:$q") { delay(300); api.search(q) }
    Loaded(l) { r ->
        if (r.songs.isEmpty() && r.albums.isEmpty() && r.artists.isEmpty()) { Note("Nothing found for “$q”"); return@Loaded }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 20.dp)) {
            if (r.artists.isNotEmpty()) item { Heading("Artists"); LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                items(r.artists, key = { it.id }) { a -> CoverCard(api.coverUrl(a.coverArt), a.name, "Artist", 104.dp, round = true) { nav.go(Page.ArtistPage(a.id, a.name)) } } } }
            if (r.albums.isNotEmpty()) item { Heading("Albums"); LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                items(r.albums, key = { it.id }) { a -> AlbumCard(a, nav, 124.dp) } } }
            if (r.songs.isNotEmpty()) { item { Heading("Songs") }; itemsIndexed(r.songs, key = { _, s -> s.id }) { i, s -> SongRow(s) { Player.tap(r.songs, i) } } }
        }
    }
}

@Composable
private fun BookResults(q: String, nav: Nav) {
    if (!Session.prefs.booksOn) { Note("Sign in to your audiobooks first"); return }
    val l = load("b-all${Session.booksVersion}") { Books.libraries().flatMap { Books.items(it) } }
    if (q.length < 2) return
    Loaded(l) { all ->
        val hits = all.filter { it.title.contains(q, true) || it.author.contains(q, true) }
        if (hits.isEmpty()) Note("Nothing found for “$q”")
        else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 12.dp)) { items(hits, key = { it.id }) { b -> ItemRow(Books.cover(b.id), b.title, b.author) { nav.go(Page.BookPage(b.id, b.title)) } } }
    }
}

// ---------------------------------------------------------------- library

@Composable
fun LibraryScreen(nav: Nav) {
    Column(Modifier.fillMaxSize()) {
        TabTitle("Library")
        if (nav.books) BookLibraries(nav) else MusicLibrary(nav)
    }
}

@Composable
private fun MusicLibrary(nav: Nav) {
    val api = Session.api ?: return
    var tab by nav.libraryTab
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("Playlists", "Albums", "Artists", "Genres").forEachIndexed { i, t -> Pill(t, tab == i) { tab = i } }
    }
    when (tab) {
        0 -> Column { Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) { BigButton("Smart", Modifier.weight(1f), Ic.plus, primary = false) { nav.go(Page.SmartEdit(null, "")) }; BigButton("Import", Modifier.weight(1f), Ic.plus, primary = false) { nav.go(Page.Import) } }
            val smart = load("smart") { api.smartPlaylists() }.value.orEmpty()
            Loaded(load("playlists") { api.playlists() }, empty = "No playlists yet. Make a smart one, import one, or use a song's ⋮ menu to make one.") { all ->
            LazyColumn(contentPadding = PaddingValues(vertical = 10.dp)) { items(all, key = { it.id }) { p -> ItemRow(api.coverUrl(p.coverArt), p.name, if (p.id in smart) "Smart · fills itself" else "${p.songCount} songs") { nav.go(Page.PlaylistPage(p.id, p.name)) } } }
        } }
        1 -> AlbumGrid("alphabeticalByName", null, nav)
        2 -> Loaded(load("artists") { api.artists().let { a -> withContext(Dispatchers.Default) { byLetter(a) { it.name } } } }, empty = "No artists yet") { all ->
            val names = remember(all) { all.map { it.name } }
            val letters = remember(names) { needsLetters(names) }
            val list = androidx.compose.foundation.lazy.rememberLazyListState()
            Box(Modifier.fillMaxSize()) { LazyColumn(Modifier.fillMaxSize().padding(end = if (letters) 24.dp else 0.dp), list, contentPadding = PaddingValues(vertical = 10.dp)) { items(all, key = { it.id }) { a -> ItemRow(api.coverUrl(a.coverArt), a.name, if (a.albumCount == 1) "1 album" else "${a.albumCount} albums", round = true) { nav.go(Page.ArtistPage(a.id, a.name)) } } }; if (letters) Letters(names, list) }
        }
        else -> Loaded(load("genres") { api.genres() }, empty = "No genres yet") { all ->
            LazyColumn(contentPadding = PaddingValues(vertical = 10.dp)) { items(all, key = { it.name }) { g -> ItemRow(MixArt.forGenre(g.name), g.name, "${g.albumCount} albums") { nav.go(Page.Albums(g.name, "byGenre", genre = g.name)) } } }
        }
    }
}

@Composable
private fun BookLibraries(nav: Nav) {
    if (!Session.prefs.booksOn) { Note("Sign in to your audiobooks from the Audiobooks home screen."); return }
    val libs = load("b-libs${Session.booksVersion}") { Books.libraries() }
    var pick by rememberSaveable { mutableIntStateOf(0) }
    Loaded(libs, empty = "No libraries yet") { all ->
        if (all.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { all.forEachIndexed { i, l -> Pill(l.name, i == pick) { pick = i } } }
        BooksGrid(all[pick.coerceIn(0, all.lastIndex)], nav)
    }
}

@Composable
fun SeriesScreen(lib: BookLibrary, nav: Nav) = Column {
    TopBar("Series", nav)
    Loaded(load("b-series:${lib.id}") { Books.series(lib) }, empty = "No series yet") { all ->
        val names = remember(all) { all.map { it.name } }
        val letters = remember(names) { needsLetters(names) }
        val list = androidx.compose.foundation.lazy.rememberLazyListState()
        Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().padding(end = if (letters) 30.dp else 0.dp), list, contentPadding = PaddingValues(bottom = 20.dp)) {
            items(all, key = { it.id }) { s ->
                Heading(s.name)
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(s.books, key = { it.id }) { b -> CoverCard(Books.cover(b.id), b.title, b.author, 118.dp) { nav.go(Page.BookPage(b.id, b.title)) } }
                }
            }
        }
        if (letters) Letters(names, list)
        }
    }
}

@Composable
fun BookmarksScreen(nav: Nav) = Column {
    TopBar("Bookmarks", nav)
    Loaded(load("b-marks") { Books.bookmarks() }, empty = "Tap the bookmark while a book is playing and it shows up here.") { all ->
        LazyColumn { itemsIndexed(all, key = { i, _ -> i }) { _, m -> ItemRow(Books.cover(m.bookId), m.title, clock(m.time)) { Books.play(m.bookId, m.title, at = m.time) } } }
    }
}

// ---------------------------------------------------------------- downloads
internal fun count(n: Int) = if (n == 1) "1 song" else "$n songs"

@Composable
fun SavedAlbumRow(a: SavedAlbum, nav: Nav) =
    ItemRow(Session.api?.coverUrl(a.songs[0].coverArt), a.name, "${a.artist} · ${count(a.songs.size)}", onLong = { albumMenu = a.asAlbum() }, end = { IcoBtn(Ic.play, "Play ${a.name}", 18.dp, Accent2) { Player.play(a.songs) } }) { nav.go(Page.DownloadedAlbum(a.key, a.name)) }

/** One album's songs that are on the phone. Works without a connection. */
@Composable
fun DownloadedAlbumScreen(key: String, title: String, nav: Nav) {
    val a = Downloads.album(key)
    Column {
        TopBar(title, nav)
        if (a == null) Note("This album isn't on your phone any more.")
        else SongPage(nav, a.name, "${a.artist} · ${count(a.songs.size)} on this phone", Session.api?.coverUrl(a.songs[0].coverArt, 800), a.songs, true)
    }
}


@Composable
fun DownloadsScreen(nav: Nav) = Column(Modifier.fillMaxSize()) {
    TabTitle("Downloads")
    if (nav.books) {
        val books = SavedBooks.all.values.sortedWith(compareBy({ it.done }, { it.title.lowercase() }))
        if (books.isEmpty()) { Note("No audiobooks downloaded yet. Tap the download arrow on a book or podcast episode."); return@Column }
        val here = books.filter { it.done }
        Txt("${if (here.size == 1) "1 on this phone" else "${here.size} on this phone"} · ${bytes(here.sumOf { it.size })}", 14.sp, color = Muted, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
        LazyColumn(contentPadding = PaddingValues(bottom = 20.dp)) { items(books, key = { it.key }) { SavedBookRow(it, nav) } }
        return@Column
    }
    val songs = Downloads.done.values.sortedWith(compareBy({ it.artist.lowercase() }, { it.album.lowercase() }, { it.disc }, { it.track }))
    val albums = Downloads.albums()
    var clear by remember { mutableStateOf(false) }
    var single by rememberSaveable { mutableStateOf(false) }
    if (songs.isEmpty() && Downloads.waiting.isEmpty()) { Note("Nothing downloaded yet. Tap the download arrow on an album, or use a song's ⋮ menu."); return@Column }
    LazyColumn(contentPadding = PaddingValues(bottom = 20.dp)) {
        item {
            val mb = remember(songs.size) { Downloads.size() / 1_000_000 }
            Txt("${count(songs.size)} · ${if (mb >= 1000) "%.1f GB".format(mb / 1000f) else "$mb MB"}", 14.sp, color = Muted, modifier = Modifier.padding(horizontal = 16.dp))
            if (Downloads.waiting.isNotEmpty()) Txt("${Downloads.waiting.size} still to download", 14.sp, 600, Hl, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            if (songs.isNotEmpty()) Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                BigButton("Play", icon = Ic.play) { Player.play(songs) }
                BigButton("Shuffle", icon = Ic.shuffle, primary = false) { Player.play(songs, shuffle = true) }
                IcoBtn(Ic.close, "Remove all downloads") { clear = true }
            }
            if (songs.isNotEmpty()) Row(Modifier.padding(start = 16.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { Pill("Albums", !single) { single = false }; Pill("Songs", single) { single = true } }
        }
        if (single) itemsIndexed(songs, key = { _, s -> s.id }) { i, s -> SongRow(s) { Player.tap(songs, i) } }
        else items(albums, key = { it.key }) { SavedAlbumRow(it, nav) }
    }
    if (clear) AlertDialog(
        { clear = false }, containerColor = SolidPanel, title = { Txt("Remove all downloads?", 18.sp, 800, lines = 2) }, text = { Txt("They'll still be on your server.", color = Muted, lines = 3) },
        confirmButton = { TextButton({ Downloads.clear(); clear = false }) { Txt("Remove", weight = 800, color = Accent2) } }, dismissButton = { TextButton({ clear = false }) { Txt("Keep", weight = 700) } },
    )
}
