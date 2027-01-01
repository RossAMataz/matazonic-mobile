@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.matazonic.mobile

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Slider
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil.annotation.ExperimentalCoilApi
import coil.imageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.reflect.KMutableProperty0

// ---------------------------------------------------------------- building blocks

/** A setting as screen state: reading it draws it, changing it saves it. */
@Composable
fun <T> bind(p: KMutableProperty0<T>): MutableState<T> {
    val s = remember { mutableStateOf(p.get()) }
    return remember(s) {
        object : MutableState<T> {
            override var value: T
                get() = s.value
                set(v) { p.set(v); s.value = v }
            override fun component1() = value
            override fun component2(): (T) -> Unit = { value = it }
        }
    }
}

@Composable
internal fun SettingsPage(title: String, nav: Nav, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxSize().imePadding()) {
    TopBar(title, nav)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp), content = content)
}

@Composable
fun Section(t: String?, content: @Composable ColumnScope.() -> Unit) { if (t != null) Heading(t) else Spacer(Modifier.height(14.dp)); Card(Modifier.padding(horizontal = 16.dp), content) }

@Composable
fun LinkRow(t: String, sub: String? = null, end: String? = null, onClick: () -> Unit) = Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 54.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f).padding(end = 10.dp)) { Txt(t, 15.sp, 600, lines = 2); sub?.let { Txt(it, 13.sp, color = Muted, lines = 3) } }
    end?.let { Txt(it, 14.sp, 700, Hl) }
}

@Composable
internal fun Hint(t: String) = Txt(t, 13.sp, color = Muted, lines = 6, modifier = Modifier.padding(vertical = 8.dp))

@Composable
fun <T> Choice(name: String, value: T, options: List<Pair<T, String>>, note: String? = null, pick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    LinkRow(name, note, options.firstOrNull { it.first == value }?.second ?: "$value") { open = true }
    if (open) Sheet({ open = false }) {
        Txt(name, 20.sp, 800, modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp), lines = 2)
        Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) { options.forEach { (k, t) -> SheetRow(null, t, k == value) { open = false; pick(k) } } }
    }
}

@Composable
internal fun Level(name: String, value: Int, range: IntRange, show: (Int) -> String, note: String? = null, normal: Int = 0, change: (Int) -> Unit) = Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
    Row { Txt(name, 15.sp, 600, modifier = Modifier.weight(1f)); Txt(show(value), 14.sp, 700, Hl) }
    note?.let { Txt(it, 13.sp, color = Muted, lines = 3) }
    Slider(
        value.toFloat(), { change(it.roundToInt()) }, Modifier.height(38.dp).semantics { contentDescription = name }, valueRange = range.first.toFloat()..range.last.toFloat(),
        thumb = { Box(Modifier.padding(top = 1.dp).size(18.dp).clip(CircleShape).background(Ink)) },
        track = { s ->
            // Fills from the normal setting, so you can see at a glance what's been changed.
            fun at(v: Float) = ((v - range.first) / (range.last - range.first)).coerceIn(0f, 1f)
            val a = minOf(at(s.value), at(normal.toFloat())); val b = maxOf(at(s.value), at(normal.toFloat()))
            BoxWithConstraints(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(Ink.copy(alpha = 0.2f))) { Box(Modifier.offset(x = maxWidth * a).width(maxWidth * (b - a)).fillMaxHeight().background(Accent)) }
        },
    )
}

private fun db(v: Int) = if (v > 0) "+$v dB" else "$v dB"
private fun mb(b: Long) = if (b >= 1_000_000_000) "%.1f GB".format(b / 1e9) else "${b / 1_000_000} MB"

@Composable
fun Confirm(title: String, text: String, yes: String, no: String = "Cancel", onNo: () -> Unit, onDismiss: () -> Unit = onNo, onYes: () -> Unit) = AlertDialog(
    onDismiss, containerColor = SolidPanel, title = { Txt(title, 18.sp, 800, lines = 3) }, text = { Txt(text, color = Muted, lines = 8) },
    confirmButton = { TextButton(onYes) { Txt(yes, weight = 800, color = Accent2) } }, dismissButton = { TextButton(onNo) { Txt(no, weight = 700) } },
)

// ---------------------------------------------------------------- the menu

@Composable
fun SettingsScreen(nav: Nav) = SettingsPage("Settings", nav) {
    Section(null) { MenuRow(Ic.palette, "Themes", Session.prefs.theme) { nav.go(Page.Themes) } }
    Section(null) {
        MenuRow(Ic.rows, "Layout", "Home screen rows, shortcuts and sizes") { nav.go(Page.Rows) }
        MenuRow(Ic.tv, "Widgets", "Styles and sizes for your home screen") { nav.go(Page.Widgets) }
        MenuRow(Ic.sound, "Audio", "Equaliser, tone, levelling and output") { nav.go(Page.Audio) }
        if (Session.sides != "books") MenuRow(Ic.path, "Discovery", if (Muse.on) "AudioMuse is connected" else "Sound-alikes, journeys and the learning queue") { nav.go(Page.Discovery) }
        MenuRow(Ic.play, "Playback", "Queue, player and audiobook options") { nav.go(Page.Playing) }
    }
    Section(null) {
        MenuRow(Ic.person, "Accounts", "Your servers, and choosing music, audiobooks or both") { nav.go(Page.Accounts) }
        MenuRow(Ic.download, "Downloads & storage", if (Session.offline) "Offline mode is on" else "Offline mode, cache and quality") { nav.go(Page.Storage) }
    }
    Heading("Other")
    Card(Modifier.padding(horizontal = 16.dp)) {
        if (BuildConfig.UPDATES) MenuRow(Ic.update, "Updates", Updater.available?.let { "Version ${it.version} is ready" } ?: "You have ${BuildConfig.VERSION_NAME}") { nav.go(Page.Updates) }
        MenuRow(Ic.save, "Backup & restore", "Save your settings and layout to a file") { nav.go(Page.Backup) }
        MenuRow(Ic.info, "About", "Version and technical info") { nav.go(Page.About) }
    }
}

@Composable
private fun MenuRow(i: ImageVector, t: String, sub: String, onClick: () -> Unit) = Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
    Ico(i, 22.dp, Hl)
    Column(Modifier.weight(1f)) { Txt(t, 16.sp, 700); Txt(sub, 13.sp, color = Muted, lines = 2) }
    Ico(Ic.chevron, 18.dp, Muted)
}

// ---------------------------------------------------------------- layout

@Composable
fun LayoutScreen(nav: Nav) = SettingsPage("Layout", nav) {
    var book by remember { mutableStateOf(nav.books) }
    var edit by remember { mutableStateOf<RowSpec?>(null) }
    var add by remember { mutableStateOf(false) }
    var tile by remember { mutableStateOf<Int?>(null) }
    var reset by remember { mutableStateOf(false) }
    val p = Session.prefs
    if (Session.sides == "both") SwitchBar(book, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) { book = it }
    Txt("Drag the handles to change the order. Tap a row to rename it or change what it shows.", 13.sp, color = Muted, lines = 3, modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 10.dp))
    key(book) { RowList(book) { edit = it } }
    BigButton("Add a row", Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp).fillMaxWidth(), Ic.plus) { add = true }
    if (!book) {
        val libs = load("libs") { Session.api!!.libraries() }.value.orEmpty()
        val tiles = Layout.tiles ?: Layout.autoTiles(libs)
        Heading("Shortcuts")
        Card(Modifier.padding(horizontal = 16.dp)) {
            Choice("Shortcuts show", if (Layout.recentTiles) "recent" else "own", listOf("recent" to "Last played", "own" to "My own choices"), "The tiles at the top of the music home screen") { Layout.recentTiles = it == "recent"; p.shortcutsShow = it }
            Choice("Number of shortcuts", Layout.tileCount, listOf(2, 4, 6, 8, 10).map { it to "$it" }) { Layout.tileCount = it; p.shortcutCount = it }
            if (Layout.recentTiles) LinkRow("Clear what I've played on this phone") { Recents.clear(); Player.toast = "Cleared" }
        }
        if (!Layout.recentTiles) {
            Spacer(Modifier.height(12.dp))
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                tiles.take(Layout.tileCount).chunked(2).forEachIndexed { r, two -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    two.forEachIndexed { c, t -> ShortcutTile(t, Modifier.weight(1f)) { tile = r * 2 + c } }
                    if (two.size == 1) Spacer(Modifier.weight(1f))
                } }
            }
            Txt("Tap a shortcut to change where it goes.", 13.sp, color = Muted, modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp))
        }
        tile?.let { i -> SourcePicker("Shortcut goes to", Kind.entries.filter { it.tile }, { tile = null }) { s ->
            Layout.saveTiles((tiles + List(8) { Source(Kind.Shuffle) }).take(maxOf(tiles.size, i + 1)).toMutableList().also { it[i] = s }); tile = null } }
        Section(null) {
            Toggle("Show library buttons", Layout.chips, "All, Celtic, Hi Res… along the top") { Layout.chips = it; p.libraryChips = it }
        }
    }
    Heading("Look")
    Card(Modifier.padding(horizontal = 16.dp)) {
        Choice("Cover size in rows", Layout.cover, listOf("small" to "Small", "medium" to "Medium", "large" to "Large")) { Layout.cover = it; p.coverSize = it }
        Choice("Covers across in grids", Layout.columns, listOf(2 to "2", 3 to "3", 4 to "4"), "The audiobook library has its own, at the top of the page") { Layout.columns = it; p.gridColumns = it }
        Toggle("Names under the bottom buttons", Layout.tabNames) { Layout.tabNames = it; p.tabNames = it }
        if (!book) {
            Toggle("Quality badges", Layout.badges, "Gold for 24-bit at 96 kHz and up, silver for other 24-bit") { Layout.badges = it; p.qualityBadges = it }
            if (Layout.badges) Toggle("16-bit badge on covers too", Layout.neonCovers, "Otherwise it's only in the player") { Layout.neonCovers = it; p.neonCovers = it }
        }
        var start by bind(p::startOn)
        if (Session.sides == "both") Choice("Open the app on", start, listOf("last" to "Where I left it", "music" to "Music", "books" to "Audiobooks")) { start = it }
    }
    Section(null) { LinkRow("Put the ${if (book) "audiobook" else "music"} home screen back to normal") { reset = true } }

    val rows = Layout.rows(book)
    val kinds = Kind.entries.filter { it.row && it.books == book }
    if (add) SourcePicker("Add a row", kinds.filter { k -> k.needs != Need.None || rows.none { it.source.kind == k } }, { add = false }) { s ->
        Layout.save(book, rows + RowSpec("r${System.currentTimeMillis()}", s)); add = false; Player.toast = "${s.title} added at the bottom"
    }
    edit?.let { r -> RowEditor(r, book, kinds) { edit = null } }
    if (reset) Confirm("Reset this home screen?", "Your own rows${if (book) "" else " and shortcuts"} will be removed.", "Reset", onNo = { reset = false }) { Layout.save(book, if (book) Layout.booksDefault() else Layout.musicDefault()); if (!book) { Layout.saveTiles(null); Layout.recentTiles = true; p.shortcutsShow = "recent" }; reset = false }
}

/** The home rows, which can be dragged into order by their handles. */
@Composable
private fun RowList(book: Boolean, onEdit: (RowSpec) -> Unit) {
    val h = with(LocalDensity.current) { 62.dp.toPx() }
    var held by remember { mutableStateOf<String?>(null) }
    var off by remember { mutableFloatStateOf(0f) }
    val rows = Layout.rows(book)
    Column(Modifier.padding(horizontal = 16.dp).clip(RoundedCornerShape(22.dp)).background(PanelC.copy(alpha = PanelC.alpha.coerceAtMost(0.7f)))) {
        rows.forEach { r ->
            key(r.id) {
                val mine = held == r.id
                Row(
                    Modifier.zIndex(if (mine) 1f else 0f).offset { androidx.compose.ui.unit.IntOffset(0, if (mine) off.roundToInt() else 0) }.fillMaxWidth().height(62.dp)
                        .background(if (mine) SolidPanel else androidx.compose.ui.graphics.Color.Transparent).clickable { onEdit(r) }.padding(start = 4.dp, end = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(48.dp).pointerInput(r.id) {
                        detectDragGestures(onDragStart = { held = r.id; off = 0f }, onDragEnd = { held = null; off = 0f }, onDragCancel = { held = null; off = 0f }) { c, d ->
                            c.consume(); off += d.y
                            val now = Layout.rows(book); val i = now.indexOfFirst { it.id == r.id }
                            val to = if (off > h * 0.6f) i + 1 else if (off < -h * 0.6f) i - 1 else i
                            if (to != i && to in now.indices) { off -= (to - i) * h; Layout.save(book, Layout.moved(now, i, to)) }
                        }
                    }, contentAlignment = Alignment.Center) { androidx.compose.material3.Icon(Ic.grip, "Drag ${r.title}", Modifier.size(20.dp), Muted) }
                    Column(Modifier.weight(1f)) {
                        Txt(r.title, 15.sp, 700, if (r.on) Ink else Muted)
                        if (r.source.kind.needs != Need.None || r.name.isNotBlank()) Txt(r.source.kind.label, 12.sp, color = Muted)
                    }
                    androidx.compose.material3.Switch(r.on, { on -> Layout.save(book, Layout.rows(book).map { if (it.id == r.id) it.copy(on = on) else it }) }, Modifier.semantics { contentDescription = "Show ${r.title}" },
                        colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = Accent, checkedThumbColor = Look.onAccent, uncheckedTrackColor = Look.solid, uncheckedThumbColor = Muted, uncheckedBorderColor = Muted))
                }
            }
        }
    }
}

@Composable
private fun RowEditor(start: RowSpec, book: Boolean, kinds: List<Kind>, close: () -> Unit) {
    var r by remember { mutableStateOf(start) }
    var pick by remember { mutableStateOf(false) }
    fun save(n: RowSpec) { r = n; Layout.save(book, Layout.rows(book).map { if (it.id == n.id) n else it }) }
    fun move(by: Int) { val l = Layout.rows(book); val i = l.indexOfFirst { it.id == r.id }; Layout.save(book, Layout.moved(l, i, i + by)) }
    if (pick) { SourcePicker("Row shows", kinds, { pick = false }) { save(r.copy(source = it)); pick = false }; return }
    Sheet(close) {
        Txt(r.title, 20.sp, 800, modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp))
        Box(Modifier.padding(horizontal = 22.dp, vertical = 6.dp)) { Field("Name", r.name, r.source.title) { save(r.copy(name = it)) } }
        SheetRow(Ic.edit, "Shows", sub = r.source.title) { pick = true }
        SheetRow(Ic.up, "Move up") { move(-1) }
        SheetRow(Ic.down, "Move down") { move(1) }
        SheetRow(Ic.close, "Remove this row") { Layout.save(book, Layout.rows(book).filter { it.id != r.id }); close() }
    }
}

/** Choose a kind of thing, then (if it needs one) which artist, genre and so on. */
@Composable
private fun SourcePicker(title: String, kinds: List<Kind>, close: () -> Unit, done: (Source) -> Unit) {
    var kind by remember { mutableStateOf<Kind?>(null) }
    val k = kind
    Sheet(close) {
        Txt(k?.needs?.ask ?: title, 20.sp, 800, modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp))
        if (k == null) Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
            kinds.sortedBy { it.needs == Need.None }.forEach { x -> SheetRow(null, x.label, sub = if (x.needs != Need.None) "Choose…" else null) { if (x.needs == Need.None) done(Source(x)) else kind = x } }
        } else {
            var q by remember { mutableStateOf("") }
            Box(Modifier.padding(horizontal = 22.dp, vertical = 6.dp)) { Field("Search", q) { q = it } }
            Loaded(load("choices:${k.needs}") { choices(k.needs) }, empty = "There's nothing to choose from yet") { all ->
                val hits = all.filter { q.isBlank() || it.second.contains(q.trim(), true) }
                LazyColumn(Modifier.heightIn(max = 440.dp)) { itemsIndexed(hits, key = { i, x -> "$i${x.first}" }) { _, (id, name) -> SheetRow(null, name) { done(Source(k, id, name)) } } }
            }
        }
    }
}

private suspend fun choices(n: Need): List<Pair<String, String>> {
    val api = Session.api ?: return emptyList()
    suspend fun books(what: String) = Books.libraries().filter { !it.podcasts }.flatMap { Books.choices(it, what) }.distinctBy { it.first }
    return when (n) {
        Need.Artist -> api.artists().map { it.id to it.name }
        Need.Genre -> api.genres().map { it.name to it.name }
        Need.Decade -> (2020 downTo 1930 step 10).map { "$it" to "${it}s" }
        Need.Library -> api.libraries().map { it.id to it.name }
        Need.Playlist -> api.playlists().map { it.id to it.name }
        Need.Author -> books("authors")
        Need.BookGenre -> books("genres")
        Need.Series -> books("series")
        Need.None -> emptyList()
    }
}

// ---------------------------------------------------------------- audio

private val streamQualities = listOf(0 to "Original", 320 to "320 kbps", 256 to "256 kbps", 192 to "192 kbps", 128 to "128 kbps", 96 to "96 kbps")

@Composable
fun AudioScreen(nav: Nav) = SettingsPage("Audio", nav) {
    val p = Session.prefs
    val ctx = LocalContext.current
    var round by remember { mutableIntStateOf(0) }
    var reset by remember { mutableStateOf(false) }
    key(round) {
        var hiRes by bind(p::hiRes); var direct by bind(p::bitPerfect)
        Section(null) {
            val s = Player.current
            Txt("Playing now", 13.sp, 700, Muted, Modifier.padding(top = 8.dp))
            if (Player.hasMedia && Sound.input.isNotBlank()) {
                Path("File", s?.let { Player.quality(it) }?.takeIf { it.isNotBlank() } ?: Sound.input)
                Path("Effects", if (hiRes || direct) "Bypassed" else if (Eq.settings(p).idle) "None" else "On")
                Path("Output", Sound.output.ifBlank { "Starting…" })
                Path("Through", Sound.device(ctx))
                if (Sound.usb.isNotBlank()) Path("USB DAC", Sound.usb)
            } else Hint("Play something to see how it gets to your ears.")
        }
        if (hiRes || direct) Txt("${if (direct) "Bit-perfect USB" else "Hi-res output"} is on, so the equaliser, tone and headphone settings below are bypassed.", 13.sp, 600, Hl, Modifier.padding(horizontal = 18.dp, vertical = 10.dp), 4)
        Section("Sound") {
            var eq by bind(p::eqOn)
            LinkRow("Equaliser", if (p.headphoneOn) "With headphone correction" else null, if (eq) p.eqPreset else "Off") { nav.go(Page.Equaliser) }
            var bass by bind(p::bass); Level("Bass", bass, -10..10, ::db) { bass = it }
            var treble by bind(p::treble); Level("Treble", treble, -10..10, ::db) { treble = it }
            var boost by bind(p::boost); Level("Volume boost", boost, 0..12, ::db) { boost = it }
        }
        Section("Headphones & speakers") {
            var cf by bind(p::crossfeed); Level("Crossfeed", cf, 0..100, { if (it == 0) "Off" else "$it%" }, "Blends a little of each side, so headphones sound more like speakers") { cf = it }
            var w by bind(p::width); Level("Stereo width", w, 0..200, { "$it%" }, normal = 100) { w = it }
            var b by bind(p::balance); Level("Balance", b, -100..100, { if (it == 0) "Centre" else if (it < 0) "Left ${-it}%" else "Right $it%" }) { b = if (it in -4..4) 0 else it }
            var mono by bind(p::mono); Toggle("Mono", mono, "Both ears get everything: good with one earbud") { mono = it }
        }
        Section("Volume levelling") {
            var rg by bind(p::replayGain)
            Choice("ReplayGain", rg, listOf("off" to "Off", "auto" to "Automatic", "track" to "By song", "album" to "By album"), "Keeps songs at a similar loudness, using tags in your files") { rg = it }
            if (rg != "off") {
                var pre by bind(p::rgPreamp); Level("Adjust tagged songs", pre, -12..12, ::db) { pre = it }
                var fall by bind(p::rgFallback); Level("Songs without tags", fall, -12..0, ::db) { fall = it }
            }
            var lim by bind(p::limiter); Toggle("Prevent distortion", lim, "Catches peaks when sounds are boosted") { lim = it }
            var night by bind(p::nightMode); Toggle("Night mode", night, "Turns loud parts down and quiet parts up") { night = it }
        }
        Section("Between songs") {
            var how by bind(p::blend); var f by bind(p::fade)
            Choice("How songs join", how, listOf("off" to "No gap", "fade" to "Fade out and in", "cross" to "Crossfade", "auto" to "Automix"), when (how) { "auto" -> "Listens for each song's ending and overlaps them to suit"; "cross" -> "Overlaps every song by the same amount"; else -> "Albums played in order never overlap" }) { how = it; if (it != "off" && f == 0) f = 6 }
            if (how == "fade" || how == "cross") Level("Length", f.coerceAtLeast(1), 1..12, { "$it s" }) { f = it }
            if ((how == "cross" || how == "auto") && direct) Hint("Bit-perfect USB is on, so songs won't overlap.")
            var sil by bind(p::skipSilence); Choice("Skip silence", sil, listOf("off" to "Off", "books" to "Audiobooks only", "all" to "Everything")) { sil = it }
            var fp by bind(p::fadePause); Toggle("Fade when pausing", fp) { fp = it }
        }
        Section("Speed & pitch for music") {
            var sp by bind(p::musicSpeed); Level("Speed", sp / 5, 10..40, { "%.2f×".format(it * 5 / 100f) }, normal = 20) { sp = it * 5 }
            var pi by bind(p::musicPitch); Level("Pitch", pi, -12..12, { if (it > 0) "+$it" else "$it" }, "In semitones") { pi = it }
        }
        Section("Streaming quality") {
            var qw by bind(p::qualityWifi); Choice("On Wi-Fi", qw, streamQualities) { qw = it }
            var qm by bind(p::qualityMobile); Choice("On mobile data", qm, streamQualities) { qm = it }
            Hint("Anything below Original is converted to MP3 by your server. Changes start with the next thing you play.")
        }
        Section("Output") {
            Toggle("Hi-res output", hiRes, "Sends 24-bit music at full depth. Bypasses the equaliser and effects") { hiRes = it; if (it) direct = false }
            if (Build.VERSION.SDK_INT >= 34) Toggle("Bit-perfect USB DAC (experimental)", direct, "For 16-bit files, when your phone and DAC support it. Bypasses all effects, fades and levelling") { direct = it; if (it) hiRes = false }
            var buf by bind(p::buffer); Choice("Load ahead", buf, listOf(20 to "20 seconds", 50 to "50 seconds", 120 to "2 minutes", 300 to "5 minutes"), "More helps on a patchy connection") { buf = it }
            var un by bind(p::pauseUnplugged); Toggle("Pause when headphones disconnect", un) { un = it }
            var mix by bind(p::mixWithOthers); Toggle("Play alongside other apps", mix, "Doesn't pause for videos or notifications") { mix = it }
        }
        Section(null) { LinkRow("Reset all audio settings") { reset = true } }
    }
    if (reset) Confirm("Reset audio settings?", "Everything on this page and the equaliser goes back to normal. Your saved presets stay.", "Reset", onNo = { reset = false }) {
        p.apply {
            eqOn = false; eqPreset = "Flat"; eqGains = List(10) { 0f }; eqPreamp = 0; eqAutoRoom = true; headphoneOn = false; bass = 0; treble = 0; boost = 0; width = 100; crossfeed = 0; balance = 0; mono = false
            nightMode = false; limiter = true; replayGain = "off"; rgPreamp = 0; rgFallback = 0; fade = 0; blend = "off"; fadePause = false; skipSilence = "off"; musicSpeed = 100; musicPitch = 0
            qualityWifi = 0; qualityMobile = 0; hiRes = false; bitPerfect = false; buffer = 50; pauseUnplugged = true; mixWithOthers = false
        }
        round++; reset = false
    }
}

@Composable
private fun Path(a: String, b: String) = Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) { Txt(a, 14.sp, color = Muted, modifier = Modifier.width(92.dp)); Txt(b, 14.sp, 700, modifier = Modifier.weight(1f), lines = 5) }

@Composable
fun EqualiserScreen(nav: Nav) = SettingsPage("Equaliser", nav) {
    val p = Session.prefs
    val ctx = LocalContext.current
    var on by bind(p::eqOn)
    var gains by bind(p::eqGains)
    var preset by bind(p::eqPreset)
    var saved by bind(p::eqSaved)
    var pre by bind(p::eqPreamp)
    var room by bind(p::eqAutoRoom)
    var hpOn by bind(p::headphoneOn)
    var hp by bind(p::headphoneEq)
    var hpName by bind(p::headphoneName)
    var naming by remember { mutableStateOf(false) }
    var paste by remember { mutableStateOf(false) }
    val own = remember(saved) { runCatching { JSONObject(saved) }.getOrDefault(JSONObject()) }
    val scope = rememberCoroutineScope()
    fun useHeadphones(name: String, text: String) {
        if (Eq.parse(text) == null) { Player.toast = "That isn't an AutoEQ or Equalizer APO file"; return }
        hp = text; hpName = name; hpOn = true
    }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { readSmall(ctx, uri) to (fileName(ctx, uri).substringBeforeLast('.').removeSuffix(" ParametricEQ")) }.getOrNull() }
            if (r == null) Player.toast = "Couldn't open that file" else useHeadphones(r.second, r.first)
        }
    }
    Section(null) { Toggle("Equaliser", on) { on = it } }
    val curve = (if (on) Eq.filters(gains) else emptyList()) + (if (hpOn) Eq.parse(hp)?.second.orEmpty() else emptyList())
    Curve(curve, Modifier.padding(horizontal = 16.dp, vertical = 14.dp).fillMaxWidth().height(110.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        own.keys().asSequence().toList().forEach { n -> Pill(n, preset == n) { own.optString(n).split(",").mapNotNull { it.toFloatOrNull() }.takeIf { it.size == 10 }?.let { gains = it; preset = n; on = true } } }
        Eq.presets.forEach { (n, g) -> Pill(n, preset == n) { gains = g; preset = n; on = true } }
    }
    Row(Modifier.padding(horizontal = 10.dp, vertical = 10.dp).fillMaxWidth()) {
        Eq.bands.forEachIndexed { i, hz -> Band(if (hz >= 1000) "${hz / 1000}k" else "$hz", gains[i], Modifier.weight(1f)) { v -> gains = gains.toMutableList().also { it[i] = v }; preset = "Custom"; if (!on) on = true } }
    }
    Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        BigButton("Save as preset", primary = false) { naming = true }
        if (own.has(preset)) BigButton("Delete", primary = false) { own.remove(preset); saved = own.toString(); preset = "Custom" }
    }
    Section("Loudness") {
        Toggle("Make room for boosts", room, "Lowers the overall level just enough that boosted notes can't distort") { room = it }
        Level("Preamp", pre, -12..12, ::db) { pre = it }
    }
    Section("Headphone correction") {
        val parsed = remember(hp) { Eq.parse(hp) }
        if (parsed != null) {
            Toggle(hpName.ifBlank { "My headphones" }, hpOn, "${parsed.second.size} filters, preamp ${parsed.first} dB") { hpOn = it }
            LinkRow("Remove") { hpOn = false; hp = ""; hpName = "" }
        } else Hint("AutoEQ has free corrections for thousands of headphones. On autoeq.app, choose yours, pick “Equalizer APO ParametricEq” and download the file.")
        LinkRow("Open a file") { file.launch(arrayOf("text/plain", "application/octet-stream", "*/*")) }
        LinkRow("Paste the text instead") { paste = true }
    }
    if (naming) {
        var n by remember { mutableStateOf("") }
        AlertDialog({ naming = false }, containerColor = SolidPanel, title = { Txt("Name this preset", 18.sp, 800) }, text = { Field("Name", n) { n = it.take(24) } },
            confirmButton = { TextButton({ own.put(n.trim(), gains.joinToString(",")); saved = own.toString(); preset = n.trim(); naming = false }, enabled = n.isNotBlank()) { Txt("Save", weight = 800, color = Accent2) } },
            dismissButton = { TextButton({ naming = false }) { Txt("Cancel", weight = 700) } })
    }
    if (paste) {
        var t by remember { mutableStateOf("") }; var n by remember { mutableStateOf("") }
        AlertDialog({ paste = false }, containerColor = SolidPanel, title = { Txt("Headphone correction", 18.sp, 800) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { Field("Headphones", n) { n = it }
                androidx.compose.material3.OutlinedTextField(t, { t = it }, Modifier.fillMaxWidth().height(170.dp), placeholder = { Txt("Preamp: -6.0 dB\nFilter 1: ON PK Fc 105 Hz…", color = Muted, lines = 3) }) } },
            confirmButton = { TextButton({ useHeadphones(n.trim(), t); if (Eq.parse(t) != null) paste = false }) { Txt("Use", weight = 800, color = Accent2) } },
            dismissButton = { TextButton({ paste = false }) { Txt("Cancel", weight = 700) } })
    }
}

/** What the equaliser does to each note, low on the left, high on the right. */
@Composable
private fun Curve(filters: List<Filter>, modifier: Modifier) {
    val line = Accent2; val grid = Ink.copy(alpha = 0.12f)
    val pts = remember(filters) { (0..90).map { i -> filters.sumOf { Eq.responseDb(it, 20 * 1000.0.pow(i / 90.0)) }.toFloat() } }
    Canvas(modifier.clip(RoundedCornerShape(18.dp)).background(PanelC.half())) {
        val top = maxOf(12f, pts.maxOf { kotlin.math.abs(it) } + 2)
        listOf(-0.5f, 0f, 0.5f).forEach { f -> val y = size.height * (0.5f - f / 2 * 1.0f); drawLine(grid, Offset(0f, y), Offset(size.width, y), if (f == 0f) 3f else 1.5f) }
        listOf(100.0, 1000.0, 10000.0).forEach { hz -> val x = (ln(hz / 20) / ln(1000.0)).toFloat() * size.width; drawLine(grid, Offset(x, 0f), Offset(x, size.height), 1.5f) }
        val path = Path()
        pts.forEachIndexed { i, v -> val x = size.width * i / 90f; val y = size.height * (0.5f - v / top * 0.46f); if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
        drawPath(path, line, style = Stroke(3.dp.toPx()))
    }
}

/** One upright equaliser slider, from -12 to +12 dB. */
@Composable
private fun Band(name: String, value: Float, modifier: Modifier, change: (Float) -> Unit) {
    val now by rememberUpdatedState(change)
    fun snap(v: Float) = (v.coerceIn(-12f, 12f) * 2).roundToInt() / 2f
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Txt(if (value > 0) "+${"%.1f".format(value).removeSuffix(".0")}" else "%.1f".format(value).removeSuffix(".0"), 11.sp, 700, if (value == 0f) Muted else Hl)
        BoxWithConstraints(
            Modifier.padding(vertical = 6.dp).fillMaxWidth().height(190.dp)
                .semantics { contentDescription = "$name hertz"; progressBarRangeInfo = ProgressBarRangeInfo(value, -12f..12f, 47); setProgress { now(snap(it)); true } }
                .pointerInput(Unit) { detectTapGestures { now(snap(12 - it.y / size.height * 24)) } }
                .pointerInput(Unit) { detectVerticalDragGestures { c, _ -> c.consume(); now(snap(12 - c.position.y / size.height * 24)) } },
            contentAlignment = Alignment.TopCenter,
        ) {
            val y = (maxHeight - 20.dp) * ((12 - value) / 24)
            val mid = maxHeight / 2
            Box(Modifier.width(5.dp).fillMaxHeight().clip(RoundedCornerShape(3.dp)).background(Ink.copy(alpha = 0.18f)))
            Box(Modifier.offset(y = minOf(y + 10.dp, mid)).width(5.dp).height(if (y + 10.dp > mid) y + 10.dp - mid else mid - y - 10.dp).background(Accent))
            Box(Modifier.offset(y = y).size(20.dp).clip(CircleShape).background(Ink))
        }
        Txt(name, 11.sp, 600, Muted)
    }
}

private fun readSmall(ctx: Context, uri: Uri): String = ctx.contentResolver.openInputStream(uri)!!.use { i ->
    val b = i.readNBytesCompat(512 * 1024); String(b)
}

private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(8192)
    while (out.size() < max) { val n = read(buf); if (n < 0) break; out.write(buf, 0, n) }
    return out.toByteArray()
}

private fun fileName(ctx: Context, uri: Uri): String = ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "My headphones"

// ---------------------------------------------------------------- playback

@Composable
fun PlayingScreen(nav: Nav) = SettingsPage("Playback", nav) {
    val p = Session.prefs
    if (Session.sides != "books") Section("Music") {
        var tap by bind(p::tapAction); Choice("Tapping a song", tap, listOf("list" to "Plays the whole list", "one" to "Plays just that song", "next" to "Plays it next", "queue" to "Adds it to the queue")) { tap = it }
        var auto by bind(p::autoplay); Toggle("Keep playing similar songs", auto, "When the queue runs out") { auto = it }
        var res by bind(p::restoreQueue); Toggle("Remember the queue", res, "Picks up where you left off when you open the app") { res = it }
        var ho by bind(p::handoff); Toggle("Carry on from other devices", ho, "Start on the TV and pick it up here, or the other way round") { ho = it; if (!it) Handoff.forget() }
        var scr by bind(p::scrobble); Toggle("Count plays on the server", scr, "Used for Most played, Recently played and Last.fm") { scr = it }
    }
    Section("Player screen") {
        var sw by bind(p::swipeArt); Toggle("Swipe the artwork to skip", sw) { sw = it }
        var wv by bind(p::waveform); if (Session.sides != "books") Choice("Waveform on the seek bar", wv, listOf("wifi" to "On Wi-Fi", "always" to "Always", "off" to "Off"), "Uses about 1 MB for each new song. Downloaded songs use nothing") { wv = it }
        var mo by bind(p::artMotion); Choice("Moving artwork", mo, listOf("off" to "Off", "gentle" to "Gentle", "lively" to "Lively"), "The cover drifts and catches the light while music plays") { mo = it }
        var keep by bind(p::keepScreenOn); Toggle("Keep the screen on", keep, "While the player is open") { keep = it }
        var sl by bind(p::sleepFade); Toggle("Sleep timer fades out", sl, "Over the last 30 seconds") { sl = it }
    }
    if (Session.sides != "music") Section("Audiobooks & podcasts") {
        var sp by bind(p::bookSpeed); Choice("Speed", sp, listOf(0.75f, 0.9f, 1f, 1.1f, 1.2f, 1.35f, 1.5f, 1.75f, 2f).map { it to "${"%.2f".format(it).trimEnd('0').trimEnd('.')}×" }) { sp = it }
        val secs = listOf(5, 10, 15, 30, 45, 60).map { it to "$it seconds" }
        var b by bind(p::skipBack); Choice("Skip back", b, secs) { b = it }
        var f by bind(p::skipForward); Choice("Skip forward", f, secs) { f = it }
        var r by bind(p::bookRewind); Choice("Rewind after a break", r, listOf(0 to "Off", 5 to "5 seconds", 10 to "10 seconds", 20 to "20 seconds", 30 to "30 seconds"), "When you've been paused for over a minute") { r = it }
        var ra by bind(p::bookRatings); Toggle("Show Audible ratings", ra, "Your audiobook server looks up the book on Audible") { ra = it }
        var w by bind(p::wholeBookBar); Toggle("Progress bar covers the whole book", w, "Instead of just the chapter") { w = it }
    }
}

// ---------------------------------------------------------------- accounts

@Composable
fun AccountsScreen(nav: Nav) = SettingsPage("Accounts", nav) {
    val p = Session.prefs
    var out by remember { mutableStateOf(false) }
    var booksOut by remember { mutableStateOf(false) }
    val v = Session.booksVersion; val sides = Session.sides
    Section("Use Matazonic for") {
        SidePicker(sides != "books", sides != "music", Modifier.padding(top = 10.dp)) { m, b ->
            when {
                // Music needs its login before it can be switched on.
                m && sides == "books" && !p.signedIn -> nav.go(Page.MusicAccount)
                else -> { Session.use(m, b); if (b && !p.booksOn) nav.go(Page.BooksSignIn) }
            }
        }
        Hint("Switching one off hides it. Your login and downloads are kept for when you want it back.")
    }
    if (sides != "books") Section("Music") {
        Path("Username", p.user)
        Path("Server", if (BuildConfig.MUSIC_URL.isNotBlank()) "Built into this app" else p.server)
        if (p.awayServer.isNotBlank()) Path("Away", p.awayServer)
        Status(v, "music") { Session.api!!.serverVersion() }
        LinkRow("Change music account") { nav.go(Page.MusicAccount) }
    }
    if (sides != "music") Section("Audiobooks") {
        if (p.booksOn) {
            Path("Username", p.absUser)
            Path("Server", if (BuildConfig.BOOKS_URL.isNotBlank()) "Built into this app" else p.absServer)
            Status(v, "books") { Books.libraries(); "Audiobookshelf ${Books.version()}" }
            LinkRow("Change audiobook account") { nav.go(Page.BooksSignIn) }
            if (sides == "both") LinkRow("Sign out of audiobooks") { booksOut = true }
        } else LinkRow("Sign in to audiobooks") { nav.go(Page.BooksSignIn) }
    }
    Section(null) { LinkRow("Sign out of everything") { out = true } }
    if (booksOut) Confirm("Sign out of audiobooks?", "This also removes books downloaded to this phone. Your place in each book is safe on the server.", "Sign out", onNo = { booksOut = false }) {
        booksOut = false; if (Player.isBook) Player.stopAll(); BookAuth.signOut(); Session.refresh()
    }
    if (out) Confirm("Sign out of everything?", "This also removes music and books downloaded to this phone. Your settings and layout stay.", "Sign out", onNo = { out = false }) {
        out = false; Player.stopAll(); BookAuth.signOut(); Downloads.clear(); Keep.forget(); Years.forget(); Background.run(null) { withContext(Dispatchers.IO) { StreamCache.wipe() } }; p.signOut(); Recents.clear(); Qualities.clear(); Importer.reset(); pageCache.clear(); nav.reset(); Session.goOffline(false); Session.refresh()
    }
}

@Composable
internal fun Status(v: Int, which: String, check: suspend () -> String) {
    val l = load("status:$which$v", check)
    // Always ask again rather than trusting last time's answer.
    Path("Status", if (l.error != null) l.error!! else l.value?.let { "Connected · ${it.replaceFirstChar(Char::uppercase)}" } ?: "Checking…")
}

@Composable
fun MusicAccountScreen(nav: Nav) = SettingsPage("Music account", nav) {
    val p = Session.prefs
    val fixed = BuildConfig.MUSIC_URL.isNotBlank()
    var server by remember { mutableStateOf(p.server) }
    var away by remember { mutableStateOf(p.awayServer) }
    var user by remember { mutableStateOf(p.user) }
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var ask by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun save(keep: Boolean) {
        val moved = normalizeServer(server) != normalizeServer(p.server) || user.trim() != p.user
        if (moved) { Player.stopAll(); if (!keep || normalizeServer(server) == normalizeServer(p.server)) Recents.clear() }
        if (!keep) Downloads.clear()
        p.server = normalizeServer(server); p.awayServer = away.trim().let { if (it.isBlank()) "" else normalizeServer(it) }
        p.user = user.trim(); if (pass.isNotEmpty()) p.password = pass
        if (!keep) p.libraries = emptySet()
        if (!p.musicSide) p.sides = "both"
        p.savedQueue = if (moved) "" else p.savedQueue
        pageCache.clear(); Session.refresh(); Player.toast = "Music account saved"; nav.back()
    }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!fixed) {
            Field("Navidrome address", server, "https://music.example.com", type = KeyboardType.Uri) { server = it }
            Field("Second address (optional)", away, "https://music.example.com", type = KeyboardType.Uri) { away = it }
            Hint("The second address is tried when the first can't be reached. For example, your home Wi-Fi address first and your outside address second.")
        }
        Field("Username", user) { user = it }
        Field("Password", pass, "Leave empty to keep the same one", secret = true) { pass = it }
        error?.let { Txt(it, 14.sp, 600, Accent2, lines = 4) }
        BigButton(if (busy) "Checking…" else "Save", Modifier.fillMaxWidth(), enabled = !busy && server.isNotBlank() && user.isNotBlank()) {
            busy = true; error = null
            scope.launch {
                try {
                    // Only saved once the server says yes, so a typo can't lock you out.
                    Subsonic(server, user.trim(), pass.ifEmpty { p.password }, away).ping()
                    val moved = normalizeServer(server) != normalizeServer(p.server) || user.trim() != p.user
                    if (moved && (Downloads.done.isNotEmpty() || Downloads.waiting.isNotEmpty())) ask = true else save(true)
                } catch (e: Exception) { error = friendly(e) }
                busy = false
            }
        }
    }
    if (ask) Confirm("Keep your downloads?", "Keep them if this is the same music library. If it's a different one, remove them, because they won't match.", "Keep", "Remove", onNo = { ask = false; save(false) }, onDismiss = { ask = false }) { ask = false; save(true) }
}

// ---------------------------------------------------------------- downloads and storage

@kotlin.OptIn(ExperimentalCoilApi::class)
@Composable
fun StorageScreen(nav: Nav) = SettingsPage("Downloads & storage", nav) {
    val p = Session.prefs
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val music = Session.sides != "books"; val books = Session.sides != "music"
    var tick by remember { mutableIntStateOf(0) }
    val sizes by produceState(listOf(0L, 0L, 0L, 0L), tick, Downloads.done.size, SavedBooks.finished.size) {
        value = withContext(Dispatchers.IO) { listOf(Downloads.size(), runCatching { StreamCache.size() }.getOrDefault(0), ctx.imageLoader.diskCache?.size ?: 0, SavedBooks.size()) }
    }
    var clear by remember { mutableStateOf(false) }
    var clearBooks by remember { mutableStateOf(false) }
    Section(null) { Toggle("Offline mode", Session.offline, "Only use ${if (!books) "music" else if (!music) "books" else "music and books"} that ${if (books) "are" else "is"} on this phone") { Session.goOffline(it) } }
    Section("On this phone") {
        if (music || sizes[0] > 0) Path("Music", "${Downloads.done.size} songs · ${mb(sizes[0])}")
        if (books || sizes[3] > 0) Path("Audiobooks", "${SavedBooks.finished.size} · ${mb(sizes[3])}")
        Path("Cache", mb(sizes[1]))
        Path("Artwork", mb(sizes[2]))
        Path("Free space", mb(ctx.filesDir.usableSpace))
    }
    Section("Downloads") {
        var wifi by bind(p::downloadOnWifiOnly); Toggle("Download on Wi-Fi only", wifi) { wifi = it; if (Downloads.waiting.isNotEmpty()) Downloads.start(); if (SavedBooks.next() != null) SavedBooks.start(restart = true) }
        var q by bind(p::downloadQuality); if (music) Choice("Download quality", q, listOf(0 to "Original", 320 to "320 kbps", 256 to "256 kbps", 192 to "192 kbps", 128 to "128 kbps"), "Smaller files are MP3. Applies to new downloads") { q = it }
        var fav by bind(p::downloadFavourites); if (music) Toggle("Download a song when I heart it", fav, "It stays until you remove it") { fav = it }
        if (music) LinkRow("Download all my favourites now") { Background.run(null) { val a = Session.api!!.starredSongs(); if (a.isEmpty()) Player.toast = "You have no favourite songs yet" else Downloads.add(a) } }
        if (Downloads.done.isNotEmpty() || Downloads.waiting.isNotEmpty()) LinkRow("Remove all music downloads") { clear = true }
        if (SavedBooks.all.isNotEmpty()) LinkRow("Remove all audiobook downloads") { clearBooks = true }
        if (books) Hint("Audiobooks and podcasts always download as the original files.")
    }
    Section("Smart downloads") { LinkRow("Smart downloads", if (music) "Keeps your favourites, most played and playlists on the phone by itself" else "Keeps the books you're listening to on the phone by itself", if (Keep.on) "On" else "Off") { nav.go(Page.KeepSettings) } }
    if (music) Section("Streaming cache") {
        var c by bind(p::streamCacheMb)
        Choice("Keep songs you've streamed", c, listOf(0 to "Off", 500 to "500 MB", 1000 to "1 GB", 2000 to "2 GB", 5000 to "5 GB", 10000 to "10 GB"), "Playing them again uses no data. The oldest make way for new ones") { c = it }
        LinkRow("Clear the cache") { scope.launch { withContext(Dispatchers.IO) { StreamCache.wipe() }; tick++; Player.toast = "Cache cleared" } }
    }
    Section("Artwork") {
        var a by bind(p::artCacheMb); Choice("Space for artwork", a, listOf(100 to "100 MB", 250 to "250 MB", 500 to "500 MB", 1000 to "1 GB"), "Applies next time the app starts") { a = it }
        LinkRow("Clear artwork") { scope.launch { withContext(Dispatchers.IO) { ctx.imageLoader.diskCache?.clear() }; ctx.imageLoader.memoryCache?.clear(); tick++; Player.toast = "Artwork cleared" } }
    }
    if (clearBooks) Confirm("Remove all audiobook downloads?", "They'll still be on your server, and your place in each is kept.", "Remove", "Keep", onNo = { clearBooks = false }) { Session.prefs.keepBooks = false; SavedBooks.all.keys.toList().forEach { SavedBooks.remove(it) }; clearBooks = false; tick++ }
    if (clear) Confirm("Remove all music downloads?", "They'll still be on your server.", "Remove", "Keep", onNo = { clear = false }) { Downloads.clear(); clear = false; tick++ }
}

/** What smart downloads should look after. */
@Composable
fun KeepScreen(nav: Nav) = SettingsPage("Smart downloads", nav) {
    val p = Session.prefs
    var pick by remember { mutableStateOf(false) }
    var lists by bind(p::keepLists)
    fun changed() = Keep.schedule(soon = true)
    Txt("Choose what you always want on this phone. ${if (Session.sides == "books") "New books" else "New songs"} arrive by themselves, and ones you don't need any more make way. Anything you download yourself is left alone.", 14.sp, color = Muted, lines = 5, modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp))
    if (Session.sides != "books") Section("Music") {
        var fav by bind(p::keepFavourites); Toggle("Favourite songs", fav) { fav = it; changed() }
        LinkRow("Playlists", "Smart ones too", if (lists.isEmpty()) "None" else if (lists.size == 1) lists.values.first() else "${lists.size} chosen") { pick = true }
        var top by bind(p::keepTop); Choice("Most played songs", top, listOf(0 to "Off", 25 to "Top 25", 50 to "Top 50", 100 to "Top 100", 250 to "Top 250")) { top = it; changed() }
        var new by bind(p::keepNew); Choice("Newest albums", new, listOf(0 to "Off", 3 to "Last 3", 5 to "Last 5", 10 to "Last 10", 20 to "Last 20"), "As they're added to your server") { new = it; changed() }
        var mb by bind(p::keepMb); Choice("Most space to use", mb, listOf(1000 to "1 GB", 2000 to "2 GB", 5000 to "5 GB", 10000 to "10 GB", 20000 to "20 GB", 50000 to "50 GB", 0 to "As much as fits"), "Favourites come first, then playlists, most played and new albums") { mb = it; changed() }
    }
    if (p.booksOn) Section("Audiobooks") { var b by bind(p::keepBooks); Toggle("Books I'm listening to", b, "The latest three. They're removed once you finish them. This is on top of the music space") { b = it; changed() } }
    Section(null) {
        Path("Kept now", "${Keep.songs.count { Downloads.has(it) }} songs" + if (Keep.books.isNotEmpty()) " · ${Keep.books.size} books" else "")
        if (Downloads.waiting.isNotEmpty()) Path("Waiting", "${Downloads.waiting.size} songs")
        Path("Last checked", if (p.keepAt == 0L) "Not yet" else android.text.format.DateUtils.getRelativeTimeSpanString(p.keepAt).toString())
        Keep.problem?.let { Path("Problem", it) }
        LinkRow(if (Keep.busy) "Checking…" else "Check now") { if (!Keep.busy) Background.run(null) { Player.toast = if (Session.offline) "Turn off offline mode first" else if (Keep.sync()) (if (Downloads.waiting.isEmpty()) "Everything is up to date" else if (p.downloadOnWifiOnly && Session.metered()) "Downloads will start on Wi-Fi" else "Downloading ${Downloads.waiting.size} songs") else Keep.problem ?: "Couldn't check" } }
        Hint(if (p.downloadOnWifiOnly) "Only on Wi-Fi, as chosen in Downloads & storage. It looks twice a day." else "Can use mobile data, as chosen in Downloads & storage. It looks twice a day.")
    }
    if (pick) { val all = load("playlists") { Session.api!!.playlists() }.value.orEmpty()
        Several("Playlists to keep", (all.map { it.id to it.name } + lists.toList()).distinctBy { it.first }, lists.keys.toList(), { pick = false }) { ids -> lists = ids.associateWith { i -> all.firstOrNull { it.id == i }?.name ?: lists[i].orEmpty() }; changed() } }
}

// ---------------------------------------------------------------- backup and about

@Composable
fun BackupScreen(nav: Nav) = SettingsPage("Backup & restore", nav) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val out = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri != null) scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(backupText().toByteArray()) } }.isSuccess }
            Player.toast = if (ok) "Backup saved" else "Couldn't save the backup"
        }
    }
    val inn = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            val n = withContext(Dispatchers.IO) { runCatching { restoreText(readSmall(ctx, uri)) }.getOrDefault(0) }
            if (n > 0) { Look.load(); Layout.load() }
            Player.toast = if (n > 0) "Settings restored" else "That isn't a Matazonic backup"
        }
    }
    Section(null) {
        LinkRow("Save a backup", "Themes, layout, audio, presets and playback settings") { out.launch("Matazonic settings.json") }
        LinkRow("Restore a backup", "Replaces the settings you have now") { inn.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
        Hint("Server addresses and passwords are never put in the file, so it's safe to share with a friend. Rows for a certain artist or playlist only work on the same server.")
    }
}

fun backupText(): String = JSONObject().put("app", "matazonic-mobile").put("format", 1).put("settings", Session.prefs.export()).toString(2)
fun restoreText(t: String): Int { val o = JSONObject(t); return if (o.optString("app") == "matazonic-mobile") Session.prefs.import(o.getJSONObject("settings")) else 0 }

@Composable
fun AboutScreen(nav: Nav) = SettingsPage("About", nav) {
    val ctx = LocalContext.current
    val v = Session.booksVersion
    val music = load("about:music$v") { Session.api?.serverVersion() ?: "Switched off" }
    val books = load("about:books$v") { if (Session.prefs.booksOn) "Audiobookshelf ${Books.version()}" else if (Session.prefs.booksSide) "Not signed in" else "Switched off" }
    val m = android.content.res.Resources.getSystem().displayMetrics
    val app = listOf(
        "Version" to "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", "Edition" to if (BuildConfig.UPDATES) "GitHub" else "Friends",
        "App ID" to BuildConfig.APPLICATION_ID, "Phone" to "${Build.MANUFACTURER.replaceFirstChar(Char::uppercase)} ${Build.MODEL}", "Android" to "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
        "Processor" to Build.SUPPORTED_ABIS.first(), "Screen" to "${m.widthPixels} × ${m.heightPixels}",
    )
    val servers = listOf("Music" to (music.value ?: music.error ?: "Checking…").replaceFirstChar(Char::uppercase), "Audiobooks" to (books.value ?: books.error ?: "Checking…"))
    val sound = listOf(
        "Player" to "Media3 ${androidx.media3.common.MediaLibraryInfo.VERSION}", "File" to Sound.input.ifBlank { "Nothing played yet" }, "Decoder" to Sound.decoder.ifBlank { "–" }, "Output" to Sound.output.ifBlank { "–" }, "Through" to Sound.device(ctx),
        "Last problem" to Session.prefs.lastProblem.ifBlank { "None" },
    ) + (Sound.usbDac(ctx)?.let { d -> listOf("USB DAC" to "${d.productName} · ${d.sampleRates.sorted().joinToString("/") { "${it / 1000.0}".removeSuffix(".0") }.ifBlank { "any rate" }} kHz") } ?: emptyList())
    Column(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) { Wordmark(30.sp); Txt("Your music. Your server.", 14.sp, color = Muted, modifier = Modifier.padding(top = 6.dp)) }
    Section("App") { app.forEach { (a, b) -> Path(a, b) } }
    Section("Servers") { servers.forEach { (a, b) -> Path(a, b) } }
    Section("Sound") { sound.forEach { (a, b) -> Path(a, b) } }
    var news by remember { mutableStateOf(false) }
    if (news) NewsSheet(News.all) { news = false }
    Section(null) {
        LinkRow("What's new", "What changed in this version and the one before") { news = true }
        LinkRow("Copy technical info", "Handy when reporting a problem. Leaves out your addresses and logins") {
            val t = (listOf("Matazonic Mobile") + (app + servers + sound).map { "${it.first}: ${it.second}" }).joinToString("\n")
            (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Matazonic", t))
            Player.toast = "Copied"
        }
        if (BuildConfig.UPDATES) LinkRow("Source code on GitHub") { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/RossAMataz/matazonic-mobile"))) } }
        Hint("Matazonic is free and open source under GPL-3.0. Built with AndroidX Media3, Jetpack Compose, OkHttp and Coil (Apache 2.0), and the Inter, Audiowide and Space Mono (SIL OFL) and Permanent Marker (Apache 2.0) fonts. Works with Navidrome and Audiobookshelf, but isn't made by them.")
    }
}
