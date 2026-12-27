package com.matazonic.mobile

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** One song from the list, the ones of yours that could be it, and the one that will be used (or none). */
class Pick(val wanted: Wanted, val options: List<Pair<Song, Sure>>) {
    var chosen by mutableStateOf(options.firstOrNull()?.takeIf { it.second == Sure.Yes }?.first)
    val sure get() = options.firstOrNull()?.second ?: Sure.No
}

/** Copies a playlist's song names from somewhere else and finds them in your library. Carries on if you leave the page. */
object Importer {
    var link by mutableStateOf("")
    var name by mutableStateOf("")
    var working by mutableStateOf<String?>(null)
        private set
    var done by mutableIntStateOf(0)
        private set
    var total by mutableIntStateOf(0)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var cut by mutableStateOf<String?>(null)
        private set
    var picture by mutableStateOf<String?>(null)
        private set
    var withPicture by mutableStateOf(true)
    var picks by mutableStateOf<List<Pick>?>(null)
        private set
    private val scope = MainScope()
    private var job: Job? = null

    fun reset() { job?.cancel(); link = ""; name = ""; working = null; error = null; cut = null; picture = null; withPicture = true; picks = null; done = 0; total = 0 }

    fun fromLink(text: String) { link = PlaylistReader.linkIn(text) ?: text.trim(); start("Reading the playlist…") { PlaylistReader.link(text) } }
    fun fromFile(ctx: Context, uri: Uri) = start("Reading the file…") {
        withContext(Dispatchers.IO) {
            val called = runCatching { ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull() ?: uri.lastPathSegment.orEmpty()
            val bytes = ctx.contentResolver.openInputStream(uri)?.use { s -> val b = java.io.ByteArrayOutputStream(); val buf = ByteArray(64 * 1024); while (b.size() <= 5_000_000) { val n = s.read(buf); if (n < 0) break; b.write(buf, 0, n) }; b.toByteArray() } ?: throw SubsonicException("That file couldn't be opened")
            if (bytes.size > 5_000_000) throw SubsonicException("That file is too big to be a playlist")
            PlaylistReader.file(called, bytes.toString(Charsets.UTF_8))
        }
    }

    internal fun start(first: String, read: suspend () -> SongList) {
        val api = Session.api ?: return
        job?.cancel(); picks = null; error = null; cut = null; picture = null; done = 0; total = 0; working = first
        job = scope.launch {
            try {
                val list = read()
                name = list.name; cut = list.cut; picture = list.picture; total = list.songs.size; working = "Finding your songs…"
                val few = Semaphore(5); val shelf = ArtistShelf(api)
                val first = coroutineScope { list.songs.map { w -> async { few.withPermit { w to SongMatch.find(api, w, shelf) }.also { done++ } } }.awaitAll() }
                // Someone can be Santan Dave there and Dave here. Once that's clear from a few songs, the rest are looked for again under your name for them.
                val alias = SongMatch.learn(first)
                picks = coroutineScope { first.map { (w, r) -> async {
                    val too = if (r.firstOrNull()?.second == Sure.Yes) emptyList() else SongMatch.names(w.artist).mapNotNull { alias[it] }
                    Pick(w, if (too.isEmpty()) r else few.withPermit { SongMatch.find(api, w.copy(artist = (too + w.artist).joinToString(", ")), shelf) }.ifEmpty { r })
                } }.awaitAll() }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { android.util.Log.w("Matazonic", "Import failed", e); error = friendly(e) }
            working = null
        }
    }

    /** The songs to save, in the list's order, each once. */
    val songs: List<Song> get() = picks.orEmpty().mapNotNull { it.chosen }.distinctBy { it.id }

    fun saveNew(nav: Nav) = save { api, songs ->
        val called = name.trim().ifBlank { "Imported playlist" }; val art = picture?.takeIf { withPicture }
        val id = api.newPlaylist(called, songs.map { it.id })
        // The playlist is already safe by now, so a problem with the picture only gets a mention.
        val drawn = art == null || id == null || try { withContext(Dispatchers.IO) { PlaylistReader.fetchPicture(art) }?.let { (b, t) -> api.setPlaylistPicture(id, b, t) } ?: false } catch (e: CancellationException) { throw e } catch (e: Exception) { android.util.Log.w("Matazonic", "Playlist picture failed", e); false }
        nav.done(id, called); if (drawn) "Playlist saved" else "Playlist saved, but without the picture. That needs Navidrome 0.61 or newer."
    }
    fun addTo(p: Playlist, nav: Nav) = save { api, songs ->
        val have = api.playlist(p.id).second.map { it.id }.toSet()
        songs.map { it.id }.filter { it !in have }.chunked(100).forEach { api.addToPlaylist(p.id, it) }
        pageCache.remove("playlist:${p.id}"); nav.done(p.id, p.name); "Added to ${p.name}"
    }
    private fun Nav.done(id: String?, name: String) { Importer.reset(); if (pages.lastOrNull() == Page.Import) back(); if (id != null) go(Page.PlaylistPage(id, name)) }
    private fun save(how: suspend (Subsonic, List<Song>) -> String) {
        val api = Session.api ?: return; val list = songs; if (list.isEmpty() || working != null) return
        working = "Saving…"; done = 0; total = 0; error = null
        scope.launch { try { pageCache.remove("playlists"); val say = how(api, list); pageCache.remove("playlists"); Player.toast = say } catch (e: CancellationException) { throw e } catch (e: Exception) { error = friendly(e) }; working = null }
    }
}

@Composable
fun ImportScreen(nav: Nav) = Column(Modifier.fillMaxSize()) {
    val picks = Importer.picks; val working = Importer.working
    TopBar("Import a playlist", nav) { if (picks != null && working == null) IcoBtn(Ic.close, "Start again") { Importer.reset() } }
    when {
        working != null -> Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Txt(working, 18.sp, 800)
            if (Importer.total > 0) { Bar(Importer.done / Importer.total.toFloat(), Modifier.fillMaxWidth(), 6.dp, PanelHi, Accent); Txt("${Importer.done} of ${Importer.total}", 14.sp, color = Muted) }
            else androidx.compose.material3.CircularProgressIndicator(color = Accent)
            if (working != "Saving…") BigButton("Cancel", primary = false) { Importer.reset() }
        }
        picks == null -> Choose()
        else -> Review(picks, nav)
    }
}

@Composable
private fun Problem(t: String) = Txt(t, 14.sp, 700, Accent2, Modifier.padding(horizontal = 18.dp, vertical = 8.dp), lines = 6)

@Composable
private fun Choose() {
    val ctx = LocalContext.current
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) Importer.fromFile(ctx.applicationContext, u) }
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) { item {
        Txt("Copies the song names from a playlist on another service, then makes one like it from your own songs.", 14.sp, color = Muted, lines = 4, modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp))
        Section("From a link") {
            Spacer(Modifier.height(8.dp))
            Field("Playlist link", Importer.link, "https://") { Importer.link = it }
            BigButton("Find my songs", Modifier.fillMaxWidth().padding(top = 12.dp), Ic.search, enabled = Importer.link.isNotBlank()) { Importer.fromLink(Importer.link) }
            Txt("Works with public playlists on ${PlaylistReader.Service.entries.joinToString(", ") { it.label }}. You can also use Share in those apps and pick Matazonic.", 13.sp, color = Muted, lines = 5, modifier = Modifier.padding(vertical = 12.dp))
        }
        Importer.error?.let { Problem(it) }
        Section("From a file") {
            Txt("For everything else, and for long or private playlists. Takes CSV, TSV, M3U, XSPF, or a text file with Artist - Title on each line.", 13.sp, color = Muted, lines = 5, modifier = Modifier.padding(vertical = 10.dp))
            BigButton("Choose a file", Modifier.fillMaxWidth().padding(bottom = 10.dp), Ic.queue, primary = false) { file.launch(arrayOf("*/*")) }
        }
    } }
}

private fun songs(n: Int) = if (n == 1) "1 song" else "$n songs"

@Composable
private fun Review(picks: List<Pick>, nav: Nav) {
    val check = remember(picks) { picks.filter { it.sure == Sure.Maybe } }
    val found = remember(picks) { picks.filter { it.sure == Sure.Yes } }
    val missing = remember(picks) { picks.filter { it.sure == Sure.No } }
    var change by remember { mutableStateOf<Pick?>(null) }
    var adding by remember { mutableStateOf(false) }
    var all by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val n = Importer.songs.size
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Txt(listOfNotNull("${found.size} found", "${check.size} to check".takeIf { check.isNotEmpty() }, "${missing.size} you don't have".takeIf { missing.isNotEmpty() }).joinToString(" · "), 15.sp, 700, Hl, Modifier.padding(top = 8.dp), lines = 2)
                Field("Playlist name", Importer.name) { Importer.name = it }
                Importer.picture?.let { art -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) { Cover(art, 64.dp, 14.dp); Box(Modifier.weight(1f)) { Toggle("Copy the picture too", Importer.withPicture) { Importer.withPicture = it } } } }
                BigButton("Save as a playlist (${songs(n)})", Modifier.fillMaxWidth(), Ic.check, enabled = n > 0) { Importer.saveNew(nav) }
                BigButton("Add to a playlist I have", Modifier.fillMaxWidth(), Ic.plus, primary = false, enabled = n > 0) { adding = true }
            }
            Importer.error?.let { Problem(it) }
            Importer.cut?.let { Txt(it, 13.sp, color = Muted, lines = 4, modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) }
        }
        if (check.isNotEmpty()) {
            item { Heading("Check these"); Txt("They're close, but might be a different version. Tap one to choose, or tick it to use it.", 13.sp, color = Muted, lines = 3, modifier = Modifier.padding(start = 18.dp, end = 18.dp, bottom = 6.dp)) }
            items(check) { p -> PickRow(p) { change = p } }
        }
        if (missing.isNotEmpty()) {
            item {
                Heading("Not in your library")
                Txt("Copy this list", 14.sp, 700, Hl, Modifier.clickable(role = Role.Button) {
                    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Songs", missing.joinToString("\n") { listOf(it.wanted.artist, it.wanted.title).filter(String::isNotBlank).joinToString(" - ") })); Player.toast = "Copied"
                }.padding(horizontal = 18.dp, vertical = 8.dp))
            }
            items(missing) { p -> Column(Modifier.padding(horizontal = 18.dp, vertical = 7.dp)) { Txt(p.wanted.title, 15.sp, 700); if (p.wanted.artist.isNotBlank()) Txt(p.wanted.artist, 13.sp, color = Muted) } }
        }
        if (found.isNotEmpty()) {
            item { Heading("Found") }
            items(if (all) found else found.take(5)) { p -> PickRow(p) { change = p } }
            if (!all && found.size > 5) item { BigButton("Show all ${found.size}", Modifier.padding(16.dp).fillMaxWidth(), primary = false) { all = true } }
        }
    }
    change?.let { p -> Sheet({ change = null }) {
        Txt(p.wanted.title, 18.sp, 800, modifier = Modifier.padding(start = 22.dp, end = 22.dp, top = 8.dp), lines = 2)
        Txt("${p.wanted.artist.ifBlank { "Unknown artist" }}${if (p.wanted.seconds > 0) " · " + clock(p.wanted.seconds.toDouble()) else ""}", 14.sp, color = Muted, modifier = Modifier.padding(start = 22.dp, end = 22.dp, bottom = 8.dp))
        LazyColumn(Modifier.heightIn(max = 460.dp)) {
            items(p.options.take(12)) { (s, _) -> ItemRow(Session.api?.coverUrl(s.coverArt), s.title, "${s.artist} · ${s.album}", active = p.chosen?.id == s.id, end = { Txt(clock(s.duration.toDouble()), 12.sp, color = Muted, modifier = Modifier.padding(horizontal = 10.dp)) }) { p.chosen = s; change = null } }
            item { SheetRow(Ic.close, "Leave this song out", p.chosen == null) { p.chosen = null; change = null } }
        }
    } }
    if (adding) Sheet({ adding = false }) {
        Txt("Add to", 18.sp, 800, modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp))
        val api = Session.api ?: return@Sheet
        Loaded(load("playlists") { api.playlists() }, empty = "No playlists yet") { l -> LazyColumn(Modifier.heightIn(max = 460.dp)) { items(l, key = { it.id }) { x -> SheetRow(Ic.queue, x.name, sub = "${x.songCount}") { adding = false; Importer.addTo(x, nav) } } } }
    }
}

@Composable
private fun PickRow(p: Pick, open: () -> Unit) {
    val s = p.chosen ?: p.options.first().first
    ItemRow(Session.api?.coverUrl(s.coverArt), s.title, listOf(s.artist, s.album).filter { it.isNotBlank() }.joinToString(" · "), end = {
        androidx.compose.material3.Checkbox(p.chosen != null, { on -> p.chosen = if (on) s else null }, Modifier.semantics { contentDescription = "Use ${s.title}" },
            colors = androidx.compose.material3.CheckboxDefaults.colors(checkedColor = Accent, checkmarkColor = Look.onAccent, uncheckedColor = Muted))
    }, onClick = open)
    if (p.sure == Sure.Maybe) Txt("Wanted: ${p.wanted.title}${if (p.wanted.artist.isNotBlank()) " by ${p.wanted.artist}" else ""}", 12.sp, color = Hl, lines = 2, modifier = Modifier.padding(start = 78.dp, end = 60.dp, bottom = 6.dp))
}
