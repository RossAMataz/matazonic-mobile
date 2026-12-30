package com.matazonic.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/** The parts an artist's records are sorted into, in the order they're shown. */
enum class Shelf(val label: String) { Albums("Albums"), EPs("EPs"), Singles("Singles"), Live("Live"), Compilations("Compilations"), Soundtracks("Soundtracks"), Appears("Appears on") }

fun shelfOf(types: List<String>, compilation: Boolean = false): Shelf {
    val t = types.map { it.lowercase() }
    return when { "live" in t -> Shelf.Live; "soundtrack" in t -> Shelf.Soundtracks; "compilation" in t || compilation -> Shelf.Compilations; "ep" in t -> Shelf.EPs; "single" in t -> Shelf.Singles; else -> Shelf.Albums }
}
/** Someone else's album that they're only a guest on goes last, whatever kind it is. */
fun shelfOf(a: Album, artist: Artist): Shelf =
    if (a.artistId.isNotBlank() && a.artistId != artist.id && !(" " + bare(a.artist) + " ").contains(" " + bare(artist.name) + " ")) Shelf.Appears else shelfOf(a.types, a.compilation)

/** One record from the whole list of what an artist has released. */
data class Release(val id: String, val title: String, val date: String, val shelf: Shelf) { val year get() = date.take(4) }

/**
 * Looks artists up on MusicBrainz (a free, open music encyclopedia) and Wikipedia, only when you ask for something your own
 * server doesn't have. Only the artist's name or MusicBrainz number is sent.
 */
object Encyclopedia {
    /** Only the tests change this. */
    var fetch: suspend (String) -> String = ::get
    private val turn = Mutex()
    private var last = 0L
    private const val MB = "https://musicbrainz.org/ws/2"

    private suspend fun get(url: String): String = withContext(Dispatchers.IO) {
        // MusicBrainz asks for no more than one question a second, and to be told who's asking.
        // It's often overloaded for a second or two, so a refusal is worth another go.
        for (go in 1..5) {
            if (url.startsWith(MB)) turn.withLock { delay((last + 1100 - System.currentTimeMillis()).coerceAtLeast(0)); last = System.currentTimeMillis() }
            ask(url)?.let { return@withContext it }
            delay(700L * go)
        }
        throw SubsonicException("MusicBrainz is busy. Try again in a minute.")
    }
    /** Null when the site is too busy to answer. */
    private fun ask(url: String): String? =
        Subsonic.http.newCall(Request.Builder().url(url).header("User-Agent", "MatazonicMobile/${BuildConfig.VERSION_NAME} ( https://github.com/RossAMataz/matazonic-mobile )").header("Accept", "application/json").build()).execute().use { r ->
            if (r.code == 503 || r.code == 429) return null
            if (!r.isSuccessful) throw SubsonicException("The lookup replied ${r.code}")
            r.body?.string().orEmpty()
        }
    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** Everything they've put out, newest first, leaving out bootlegs. */
    suspend fun releases(mbid: String): List<Release> {
        val out = LinkedHashMap<String, Release>()
        // One kind at a time: some bands have hundreds of live albums, which would crowd out the rest.
        for (kind in listOf("single", "ep", "album")) for (page in 0 until 6) {
            val o = JSONObject(fetch("$MB/release-group?artist=$mbid&type=$kind&release-group-status=website-default&limit=100&offset=${page * 100}&fmt=json"))
            (o.optJSONArray("release-groups") ?: JSONArray()).objects().forEach { g ->
                val kinds = listOf(g.optString("primary-type")) + (g.optJSONArray("secondary-types")?.let { a -> (0 until a.length()).map(a::optString) } ?: emptyList())
                out[g.optString("id")] = Release(g.optString("id"), g.optString("title"), g.optString("first-release-date"), shelfOf(kinds))
            }
            if ((page + 1) * 100 >= o.optInt("release-group-count")) break
        }
        return out.values.sortedByDescending { it.date }
    }

    /**
     * Which "Dave" is it? When the music files don't say, it's the one with that name who made an album you own.
     * Null rather than a guess.
     */
    suspend fun find(name: String, owned: List<String>): String? {
        for (title in owned.map { it.substringBefore(" (").substringBefore(" [") }.filter { it.isNotBlank() }.distinct().take(4)) {
            fun q(s: String) = "\"" + s.replace("\"", "").replace("\\", "") + "\""
            val o = JSONObject(fetch("$MB/release-group?query=${enc("releasegroup:${q(title)} AND artist:${q(name)}")}&limit=10&fmt=json"))
            (o.optJSONArray("release-groups") ?: JSONArray()).objects().filter { plainTitle(it.optString("title")) == plainTitle(title) }.forEach { g ->
                (g.optJSONArray("artist-credit") ?: JSONArray()).objects().mapNotNull { it.optJSONObject("artist") }.firstOrNull { bare(it.optString("name")) == bare(name) }?.let { return it.optString("id") }
            }
        }
        return null
    }

    /** The opening of their Wikipedia page, and its address. */
    suspend fun wikipedia(mbid: String): Pair<String, String>? {
        val links = (JSONObject(fetch("$MB/artist/$mbid?inc=url-rels&fmt=json")).optJSONArray("relations") ?: JSONArray()).objects()
        val q = links.firstOrNull { it.optString("type") == "wikidata" }?.optJSONObject("url")?.optString("resource")?.substringAfterLast('/')?.takeIf { Regex("Q\\d+").matches(it) } ?: return null
        val title = JSONObject(fetch("https://www.wikidata.org/w/api.php?action=wbgetentities&ids=$q&props=sitelinks&sitefilter=enwiki&format=json"))
            .optJSONObject("entities")?.optJSONObject(q)?.optJSONObject("sitelinks")?.optJSONObject("enwiki")?.optString("title")?.takeIf { it.isNotBlank() } ?: return null
        val text = JSONObject(fetch("https://en.wikipedia.org/w/api.php?action=query&prop=extracts&exintro=1&explaintext=1&redirects=1&titles=${enc(title)}&format=json&formatversion=2"))
            .optJSONObject("query")?.optJSONArray("pages")?.optJSONObject(0)?.optString("extract")?.trim().orEmpty()
        return if (text.isBlank()) null else text to "https://en.wikipedia.org/wiki/${enc(title.replace(' ', '_'))}"
    }

    /** "The Black Album (Deluxe Edition)" and "Black Album" are the same record. */
    fun plainTitle(s: String) = bare(s.substringBefore(" (").substringBefore(" [")).removePrefix("the ")
}

private class Biography(val text: String, val link: String? = null)

@Composable
fun ArtistScreen(id: String, title: String, nav: Nav) {
    val api = Session.api ?: return
    val l = load("artist:$id") { api.artist(id) }
    val info = load("artistinfo:$id") { api.artistInfo(id) }
    val top = load("artisttop:$id") { l.value?.first?.name.orEmpty().ifBlank { title }.let { api.artistTop(it) } }.value.orEmpty()
    Column { TopBar(title, nav); Loaded(l) { (a, albums) ->
        val shelves = remember(albums) { albums.groupBy { shelfOf(it, a) }.toSortedMap() }
        val mine = remember(shelves) { shelves.filterKeys { it != Shelf.Appears }.values.flatten() }
        CoverGrid {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Cover(info.value?.imageUrl ?: api.coverUrl(a.coverArt ?: "ar-$id", 800), 180.dp, 90.dp)
                    Txt(a.name, 24.sp, 800, lines = 2, align = TextAlign.Center, modifier = Modifier.padding(top = 14.dp))
                    val years = mine.map { it.year }.filter { it > 0 }
                    val facts = shelves.entries.filter { it.key != Shelf.Appears }.take(3).map { (s, x) -> if (x.size == 1) "1 ${s.label.removeSuffix("s").let { n -> if (s == Shelf.EPs) n else n.lowercase() }}" else "${x.size} ${if (s == Shelf.EPs) s.label else s.label.lowercase()}" } +
                        listOfNotNull(years.minOrNull()?.let { f -> if (f == years.max()) "$f" else "$f–${years.max()}" })
                    Txt(facts.joinToString("  ·  "), 13.sp, color = Muted, lines = 2, align = TextAlign.Center, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        BigButton("Artist radio", icon = Ic.podcast) { Player.playFrom(message = "Starting ${a.name} radio…", chosen = true) { it.artistRadio(a) } }
                        BigButton("Shuffle", icon = Ic.shuffle, primary = false) { Player.playFrom(shuffle = true, message = "Shuffling ${a.name}…") { x -> mine.take(40).flatMap { x.album(it.id).second } } }
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) { About(id, a, info.value, info.value != null || info.error != null, mine) }
            if (top.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Column {
                Part("Popular songs")
                // Song rows bring their own margins, so they're let out to the screen's edges.
                BoxWithConstraints { Column(Modifier.requiredWidth(maxWidth + 32.dp)) { top.take(5).forEachIndexed { i, s -> SongRow(s) { Player.tap(top, i) } } } }
            } }
            shelves.forEach { (s, list) ->
                item(key = "h${s.name}", span = { GridItemSpan(maxLineSpan) }) { Part(s.label) }
                items(list.sortedByDescending { it.year }, key = { "${s.name}${it.id}" }) { x -> GridCard(api.coverUrl(x.coverArt), x.name, listOfNotNull(x.year.takeIf { it > 0 }?.toString(), x.artist.takeIf { s == Shelf.Appears || x.year <= 0 }).joinToString(" · "), badge = albumBadge(x), onLong = { albumMenu = x }) { nav.go(Page.AlbumPage(x.id, x.name)) } }
            }
            item(key = "all", span = { GridItemSpan(maxLineSpan) }) { BigButton("See everything they've released", Modifier.padding(top = 8.dp).fillMaxWidth(), Ic.library, primary = false) { nav.go(Page.Discography(id, a.name)) } }
            info.value?.similar?.takeIf { it.isNotEmpty() }?.let { like -> item(key = "like", span = { GridItemSpan(maxLineSpan) }) { Column {
                Part("Similar artists you have")
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) { items(like, key = { it.id }) { x -> CoverCard(api.coverUrl(x.coverArt ?: "ar-${x.id}"), x.name, if (x.albumCount == 1) "1 album" else if (x.albumCount > 1) "${x.albumCount} albums" else "", 112.dp, round = true) { nav.go(Page.ArtistPage(x.id, x.name)) } } }
            } } }
        }
    } }
}

@Composable
private fun Part(t: String) = Txt(t, 20.sp, 800, modifier = Modifier.padding(top = 14.dp))

/** The server's biography. If it hasn't got one, a button finds one on Wikipedia. */
@Composable
private fun About(id: String, a: Artist, info: ArtistInfo?, asked: Boolean, mine: List<Album>) {
    val ctx = LocalContext.current
    val key = "bio:$id"
    var found by remember(id) { mutableStateOf(pageCache[key] as? Biography) }
    var busy by remember(id) { mutableStateOf(false) }
    var more by remember(id) { mutableStateOf(false) }
    val bio = info?.bio?.takeIf { it.isNotBlank() }?.let { Biography(it) } ?: found
    if (bio != null) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(PanelC.copy(alpha = PanelC.alpha.coerceAtMost(0.7f))).clickable { more = !more }.padding(18.dp)) {
        Txt("Biography", 16.sp, 800)
        Txt(bio.text, 14.sp, color = Ink.copy(alpha = 0.88f), lines = if (more) 200 else 4, modifier = Modifier.padding(top = 6.dp))
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(if (more) "Read less" else "Read more", 14.sp, 700, Hl, Modifier.weight(1f))
            bio.link?.let { u -> Txt("From Wikipedia (CC BY-SA)", 12.sp, color = Muted, modifier = Modifier.clickable { openPage(ctx, u) }.padding(vertical = 4.dp)) }
        }
    } else if (asked && !Session.offline) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        BigButton(if (busy) "Looking…" else "Find a biography", icon = Ic.info, primary = false, enabled = !busy) {
            busy = true
            Background.run(null) {
                try {
                    val mbid = a.mbid.ifBlank { info?.mbid.orEmpty() }.ifBlank { Encyclopedia.find(a.name, mine.map { it.name }).orEmpty() }
                    val w = if (mbid.isBlank()) null else Encyclopedia.wikipedia(mbid)
                    if (w == null) Player.toast = "Couldn't find a biography of ${a.name}" else { found = Biography(w.first, w.second); pageCache[key] = found }
                } finally { busy = false }
            }
        }
    }
}

/** Everything an artist has released, with a tick on what you have. */
@Composable
fun DiscographyScreen(id: String, name: String, nav: Nav) {
    val api = Session.api ?: return
    val ctx = LocalContext.current
    val l = load("discog:$id") {
        val (a, albums) = api.artist(id)
        val mbid = a.mbid.ifBlank { runCatching { api.artistInfo(id).mbid }.getOrDefault("") }.ifBlank { Encyclopedia.find(a.name, albums.map { it.name }).orEmpty() }
        if (mbid.isBlank()) throw SubsonicException("Couldn't be sure which $name this is. Tagging your files with MusicBrainz Picard fixes that.")
        Encyclopedia.releases(mbid) to albums
    }
    var pick by remember { mutableStateOf<Shelf?>(null) }
    Column { TopBar(name, nav); Loaded(l) { (all, albums) ->
        val have = remember(albums) { albums.associateBy { Encyclopedia.plainTitle(it.name) } }
        val kinds = remember(all) { all.map { it.shelf }.distinct().sorted() }
        val on = pick ?: kinds.firstOrNull()
        val shown = all.filter { it.shelf == on }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item { LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(kinds, key = { it.name }) { k -> Pill("${k.label} ${all.count { it.shelf == k }}", k == on) { pick = k } } } }
            item { Txt("You have ${shown.count { Encyclopedia.plainTitle(it.title) in have }} of ${shown.size}", 14.sp, 600, Hl, Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
            items(shown, key = { it.id }) { r ->
                val mine = have[Encyclopedia.plainTitle(r.title)]
                ItemRow(if (mine != null) api.coverUrl(mine.coverArt, 200) else "https://coverartarchive.org/release-group/${r.id}/front-250", r.title, r.year.ifBlank { "No date" }, end = {
                    if (mine != null) Box(Modifier.padding(end = 12.dp).semantics { contentDescription = "In your library" }) { Ico(Ic.check, 20.dp, Accent2) }
                }) { if (mine != null) nav.go(Page.AlbumPage(mine.id, mine.name)) else openPage(ctx, "https://musicbrainz.org/release-group/${r.id}") }
            }
            item { Txt("From MusicBrainz and the Cover Art Archive. Tap something you don't have to read about it.", 12.sp, color = Muted, lines = 3, modifier = Modifier.padding(16.dp)) }
        }
    } }
}
