package com.matazonic.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The home screen row: three ways to find something without knowing its name. */
@Composable
fun DiscoverRow(title: String, nav: Nav) {
    RowHead(title)
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        item { DiscoverCard(Ic.lyrics, "Describe it", "Say what you want to hear", 0) { nav.describe = true; nav.tab(Tab.Search) } }
        item { DiscoverCard(Ic.path, "Sonic journey", "Glide from one song to another", 1) { nav.go(Page.Journey) } }
        item { DiscoverCard(Ic.podcast, "Made for you", "A mix around what you play most", 2) { madeForYou() } }
    }
}

@Composable
private fun DiscoverCard(i: ImageVector, t: String, sub: String, n: Int, onClick: () -> Unit) {
    val (a, b) = listOf(Accent to Accent2, Accent2 to Hl, Hl to Accent)[n]
    fun Color.deep() = Color(red * 0.55f, green * 0.55f, blue * 0.55f)
    Column(Modifier.size(172.dp, 116.dp).clip(RoundedCornerShape(22.dp)).background(Brush.linearGradient(listOf(a.deep(), b.deep()))).clickable(role = Role.Button, onClick = onClick).padding(14.dp)) {
        Ico(i, 26.dp, Color.White); Spacer(Modifier.weight(1f))
        Txt(t, 16.sp, 800, Color.White); Txt(sub, 12.sp, color = Color.White.copy(alpha = 0.86f), lines = 2)
    }
}

/** Starts from a few of the songs you play most, and finds others that belong with all of them. */
fun madeForYou() = Player.playFrom(message = "Making your mix…", chosen = true) { api ->
    val top = Music(api) { Session.prefs.libraries }.topSongs(60).map { it.song }.ifEmpty { api.starredSongs() }
    if (top.isEmpty()) throw SubsonicException("Play a few songs first, then there's something to go on")
    val some = top.shuffled().take(5)
    val near = if (Muse.on) runCatching { Muse.blend(some.map { it.id }, emptyList(), 50) }.getOrDefault(emptyList()) else emptyList()
    val rest = if (near.size >= 10) near else some.take(3).flatMap { api.songRadio(it, 20).drop(1).take(14) }.shuffled()
    // One of your own every so often, so it never drifts too far from home.
    val own = ArrayDeque(top.shuffled())
    oneOfEach(rest.filter { r -> some.none { it.id == r.id } }.chunked(4).flatMap { four -> listOfNotNull(own.removeFirstOrNull()) + four })
}

/** Shown where AudioMuse is the only way to do something. */
@Composable
fun MuseNeeded(what: String, nav: Nav) = Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
    Txt("$what needs AudioMuse, a free program for your music server that listens to your songs and learns how they sound.", color = Muted, lines = 5, align = TextAlign.Center)
    BigButton("Connect AudioMuse") { nav.go(Page.Discovery) }
}

/** Play, shuffle and save for a list that isn't a playlist yet. */
@Composable
private fun NewList(name: String, songs: List<Song>) = Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
    BigButton("Play", icon = Ic.play) { Player.play(songs) }
    BigButton("Save", icon = Ic.plus, primary = false) { val api = Session.api; if (api != null) Background.run("Saved as “$name”") { api.newPlaylist(name, songs.map { it.id }); pageCache.remove("playlists") } }
    Spacer(Modifier.weight(1f)); Txt("${count(songs.size)} · ${span(songs.sumOf { it.duration }.toDouble())}", 13.sp, color = Muted)
}

private val ideas = listOf("Rainy day piano", "Upbeat 80s synths", "Angry guitars", "Late night chill", "Acoustic with a female voice", "Big brass and strings", "Sunny reggae", "Fast drum and bass", "Sad violin", "Party anthems")

/** Search by description: words go in, music that sounds like them comes out. */
@Composable
fun DescribeResults(q: String, nav: Nav, pick: (String) -> Unit) {
    if (!Muse.on) { MuseNeeded("Finding music from a description", nav); return }
    if (q.length < 3) {
        Txt("Try something like", 14.sp, color = Muted, modifier = Modifier.padding(start = 16.dp, top = 18.dp, bottom = 10.dp))
        LazyColumn { items(ideas) { i -> Row(Modifier.fillMaxWidth().clickable { pick(i) }.padding(horizontal = 16.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) { Ico(Ic.search, 18.dp, Hl); Txt(i, 16.sp, 600) } } }
        return
    }
    Loaded(load("describe:${q.lowercase()}") { delay(900); Muse.describe(q) }, empty = "Nothing sounds quite like that. Try other words.") { songs ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 20.dp)) {
            item { NewList(q.replaceFirstChar(Char::uppercase), songs) }
            itemsIndexed(songs, key = { i, s -> "$i${s.id}" }) { i, s -> SongRow(s) { Player.tap(songs, i) } }
        }
    }
}

/** What's been chosen so far, kept while you look around elsewhere. */
object Trip {
    var from by mutableStateOf<Song?>(null)
    var to by mutableStateOf<Song?>(null)
    var mood by mutableStateOf<Muse.Mood?>(null)
    var steps by mutableIntStateOf(20)
    var plan by mutableStateOf<List<Song>?>(null)
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    fun begin(s: Song) { from = s; plan = null; error = null }
    val name: String get() = "${from?.title.orEmpty()} to ${to?.title ?: mood?.label?.lowercase().orEmpty()}".take(80)
}

@Composable
fun JourneyScreen(nav: Nav) = Column(Modifier.fillMaxSize()) {
    TopBar("Sonic journey", nav)
    if (!Muse.on) { MuseNeeded("A sonic journey", nav); return@Column }
    val scope = rememberCoroutineScope()
    var choosing by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { if (Trip.from == null) Trip.from = Player.current }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Txt("Pick where to start and where to end up. Every song in between sounds a little more like the end.", 14.sp, color = Muted, lines = 3, modifier = Modifier.padding(top = 4.dp))
                Stop("Start", Trip.from, "Choose a song") { choosing = "from" }
                Stop("End", Trip.to, if (Trip.mood != null) "${Trip.mood!!.label} music" else "Choose a song, or a mood below") { choosing = "to" }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Muse.Mood.entries.forEach { m -> Pill(m.label, Trip.mood == m) { Trip.mood = if (Trip.mood == m) null else m; Trip.to = null; Trip.plan = null } }
            }
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Txt("Songs", 14.sp, 600, Muted, Modifier.padding(end = 4.dp)); listOf(10, 20, 30, 50).forEach { n -> Pill("$n", Trip.steps == n) { Trip.steps = n; Trip.plan = null } }
            }
            val from = Trip.from; val ready = from != null && (Trip.to != null || Trip.mood != null) && from.id != Trip.to?.id
            BigButton(if (Trip.busy) "Finding the way…" else if (Trip.plan == null) "Plan the journey" else "Plan it again", Modifier.padding(16.dp).fillMaxWidth(), Ic.path, primary = Trip.plan == null, enabled = ready && !Trip.busy) {
                Trip.busy = true; Trip.error = null
                scope.launch {
                    try { Trip.plan = Muse.journey(from!!, Trip.to, Trip.mood, Trip.steps).takeIf { it.size > 2 } ?: throw SubsonicException("There's no good way between those two. Try another song.") }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Trip.plan = null; Trip.error = friendly(e) }
                    finally { Trip.busy = false }
                }
            }
            Trip.error?.let { Txt(it, 14.sp, 600, Accent2, Modifier.padding(horizontal = 18.dp), 4) }
        }
        val songs = Trip.plan.orEmpty()
        if (songs.isNotEmpty()) {
            item { NewList(Trip.name, songs) }
            itemsIndexed(songs, key = { i, s -> "$i${s.id}" }) { i, s -> SongRow(s) { Player.play(songs, i) } }
        }
    }
    choosing?.let { which -> SongPicker(if (which == "from") "Start with" else "End with", { choosing = null }) { s -> if (which == "from") Trip.from = s else { Trip.to = s; Trip.mood = null }; Trip.plan = null; Trip.error = null; choosing = null } }
}

@Composable
private fun Stop(label: String, s: Song?, none: String, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(PanelHi.half()).clickable(role = Role.Button, onClick = onClick).padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
) {
    if (s != null) Cover(Session.api?.coverUrl(s.coverArt, 200), 52.dp, 14.dp) else Box(Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)).background(PanelC), contentAlignment = Alignment.Center) { Ico(Ic.search, 22.dp, Muted) }
    Column(Modifier.weight(1f)) { Txt(label, 12.sp, 700, Hl); Txt(s?.title ?: none, 15.sp, 700); if (s != null) Txt(s.artist, 13.sp, color = Muted) }
    Ico(Ic.chevron, 18.dp, Muted)
}

@Composable
private fun SongPicker(title: String, close: () -> Unit, pick: (Song) -> Unit) = Sheet(close) {
    val api = Session.api ?: return@Sheet
    var q by remember { mutableStateOf("") }
    Txt(title, 20.sp, 800, modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp))
    Box(Modifier.padding(horizontal = 22.dp)) { Field("Search songs", q) { q = it } }
    val t = q.trim()
    LazyColumn(Modifier.heightIn(min = 320.dp, max = 460.dp).padding(top = 8.dp)) {
        if (t.length < 2) Player.current?.let { s -> item { ItemRow(api.coverUrl(s.coverArt), s.title, "Playing now · ${s.artist}") { pick(s) } } }
        else item { val l = load("search:$t") { delay(300); api.search(t) }; Loaded(l) { r -> Column { if (r.songs.isEmpty()) Note("Nothing found for “$t”"); r.songs.take(25).forEach { s -> ItemRow(api.coverUrl(s.coverArt), s.title, s.artist) { pick(s) } } } } }
    }
}

/** Settings: connecting AudioMuse, and the queue that learns. */
@Composable
fun DiscoveryScreen(nav: Nav) = SettingsPage("Discovery", nav) {
    val p = Session.prefs; val scope = rememberCoroutineScope()
    var server by remember { mutableStateOf(p.museServer) }
    var away by remember { mutableStateOf(p.museAway) }
    var token by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Section("Queue") {
        var smart by bind(p::smartQueue); Toggle("Learn from my skips and hearts", smart, "Changes what's coming up in a radio or mix. Never touches songs you added yourself") { smart = it }
    }
    Section("AudioMuse") {
        if (Muse.on) { Status(Muse.version, "muse") { Muse.check() } }
        Hint("AudioMuse-AI is a free program that runs on your music server and listens to every song. It lets you search by description, take sonic journeys, and find music that truly sounds alike.")
    }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Field("AudioMuse address", server, "192.168.1.10:8000", type = KeyboardType.Uri) { server = it }
        Field("Second address (optional)", away, "https://muse.example.com", type = KeyboardType.Uri) { away = it }
        Field("API token", token, if (p.museToken.isBlank()) "From AudioMuse's setup page" else "Leave empty to keep the same one", secret = true) { token = it }
        error?.let { Txt(it, 14.sp, 600, Accent2, lines = 4) }
        BigButton(if (busy) "Checking…" else if (Muse.on) "Save" else "Connect", Modifier.fillMaxWidth(), enabled = !busy && server.isNotBlank()) {
            busy = true; error = null
            scope.launch {
                try {
                    // The token opens everything in AudioMuse, so it's only kept once the address has proved to be the right one.
                    val t = token.trim().ifEmpty { p.museToken }; val said = Muse.check(server, t)
                    p.museServer = museAddress(server); p.museAway = museAddress(away.trim()); p.museToken = t
                    server = p.museServer; away = p.museAway; token = ""; Muse.forget(); Muse.version++; Player.toast = said
                } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { error = friendly(e) }
                busy = false
            }
        }
        if (Muse.on) BigButton("Disconnect", Modifier.fillMaxWidth(), primary = false) { p.museServer = ""; p.museAway = ""; p.museToken = ""; server = ""; away = ""; token = ""; Muse.forget(); Muse.version++ }
    }
}
