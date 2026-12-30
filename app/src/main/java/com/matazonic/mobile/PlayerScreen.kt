@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.matazonic.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import androidx.media3.common.Player as M3

@Composable
fun MiniPlayer(open: () -> Unit) {
    if (!Player.hasMedia) return
    Box(Modifier.padding(horizontal = 8.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(SolidPanel).clickable(onClickLabel = "Open the player", onClick = open)) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Cover(Player.artUri, 44.dp, 14.dp)
            Column(Modifier.weight(1f)) {
                Txt(Player.title, 14.sp, 700)
                Txt(if (Player.isBook) bookLine() else Player.artist, 12.sp, color = Muted, modifier = Modifier.padding(top = 2.dp))
            }
            val badge = if (Player.isBook) "${speedText(Session.prefs.bookSpeed)}×" else Player.badge
            if (Cast.active != null) Ico(Ic.cast, 20.dp, Hl) else if (badge.isNotBlank()) Badge(badge)
            IcoBtn(if (Player.isPlaying) Ic.pause else Ic.play, if (Player.isPlaying) "Pause" else "Play", 24.dp, box = 46.dp) { Player.toggle() }
        }
        val f = if (Player.isBook) bookFraction() else if (Player.duration > 0) Player.position / Player.duration.toFloat() else 0f
        Bar(f, Modifier.align(Alignment.BottomCenter).padding(horizontal = 22.dp).fillMaxWidth(), 2.dp, PanelC, Accent)
    }
}

@Composable
private fun Badge(t: String) = Box(Modifier.border1()) { Txt(t, 11.sp, 700, Hl) }

private fun Modifier.border1() = this.clip(RoundedCornerShape(8.dp)).background(Look.palette.highlight.copy(alpha = 0.14f)).padding(horizontal = 8.dp, vertical = 4.dp)

/** Seconds into the book; reading position keeps it up to date on screen. */
@Composable
private fun bookTime(): Double { val tick = Player.position; return remember(tick, Player.isPlaying, Books.now) { Books.time() ?: 0.0 } }

@Composable
private fun bookFraction(): Float { val d = Books.now?.duration ?: 0.0; return if (d > 0) (bookTime() / d).toFloat() else 0f }

@Composable
private fun bookLine(): String {
    val b = Books.now ?: return Player.artist
    val t = bookTime()
    val c = b.chapters.getOrNull(chapterAt(b.chapters, t)) ?: return "${span(b.duration - t)} left"
    return "${c.title} · ${span(c.end - t)} left"
}

@Composable
private fun CastButton(open: () -> Unit) = IcoBtn(Ic.cast, Cast.active?.let { "Playing on ${it.name}" } ?: "Play on another device", 22.dp, if (Cast.active != null) Accent2 else Muted, onClick = open)

/** This phone, the TVs and the speakers. */
@Composable
private fun CastSheet(close: () -> Unit) {
    LaunchedEffect(Unit) { Cast.look() }
    DisposableEffect(Unit) { onDispose { Cast.pairing = null; Cast.pairError = null } }
    Cast.pairing?.let { (d, _) ->
        var code by remember { mutableStateOf("") }
        Column(Modifier.padding(horizontal = 22.dp, vertical = 6.dp).imePadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Txt("Type the 4-digit code showing on ${d.name}. You only do this once.", 15.sp, color = Muted, lines = 3)
            Field("Code", code, type = androidx.compose.ui.text.input.KeyboardType.Number) { v -> code = v.filter(Char::isDigit).take(4) }
            Cast.pairError?.let { Txt(it, 14.sp, 700, Accent2, lines = 3) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { BigButton("Connect", enabled = code.length == 4) { Cast.answer(code) }; BigButton("Cancel", primary = false) { Cast.pairing = null } }
        }
        return
    }
    // Once a TV has been paired, the sheet has done its job.
    var asked by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Cast.active) { if (asked != null && Cast.active?.address == asked) close() }
    Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
        SheetRow(Ic.phone, "This phone", Cast.active == null) { if (Cast.active != null) Cast.stop(); close() }
        Cast.devices.forEach { d ->
            val on = d.address == Cast.active?.address
            SheetRow(if (d.tv) Ic.tv else if (d.chrome) Ic.cast else Ic.sound, d.name, on, if (on) "Playing" else if (d.chrome) "Chromecast" else if (!d.tv) "Speaker" else if (d.token.isBlank()) "Pair" else "Matazonic TV") { asked = d.address; Cast.pick(d); if (!on && (!d.tv || d.token.isNotBlank())) close() }
        }
        if (Cast.active != null && Cast.volume >= 0) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                val c = Player.controller
                IcoBtn(Ic.minus, "Quieter") { c?.decreaseDeviceVolume(0) }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) { Txt("Volume ${Cast.volume * 100 / Cast.maxVolume.coerceAtLeast(1)}%", 14.sp, 700); Bar(Cast.volume / Cast.maxVolume.coerceAtLeast(1).toFloat(), Modifier.padding(top = 6.dp).fillMaxWidth(), 5.dp) }
                IcoBtn(Ic.plus, "Louder") { c?.increaseDeviceVolume(0) }
            }
        }
        if (Cast.looking) Row(Modifier.padding(horizontal = 22.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) { CircularProgressIndicator(Modifier.size(20.dp), color = Accent, strokeWidth = 2.5.dp); Txt("Looking on your Wi-Fi…", 14.sp, color = Muted) }
        else {
            if (Cast.devices.isEmpty()) Txt("Nothing found. Everything has to be on the same Wi-Fi as this phone, and Matazonic has to be open on a TV that uses it.", 14.sp, color = Muted, lines = 4, modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp))
            SheetRow(Ic.update, "Look again") { Cast.look() }
        }
        Txt("The equaliser, speed and other sound settings only work on this phone.", 12.sp, color = Muted, lines = 2, modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp))
    }
}

/** Read through the open panel, so the label refreshes when it closes. */
private fun bookSpeed() = Session.prefs.bookSpeed

private fun speedText(s: Float) = "%.2f".format(s).trimEnd('0').trimEnd('.')

private enum class Panel { None, Queue, Lyrics, Sleep, Speed, Chapters, Cast }

@Composable
fun PlayerScreen(nav: Nav) {
    var panel by remember { mutableStateOf(Panel.None) }
    val book = Player.isBook
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(Unit) { view.keepScreenOn = Session.prefs.keepScreenOn; onDispose { view.keepScreenOn = false } }
    Box(
        Modifier.fillMaxSize().background(Look.solid).pointerInput(Unit) {
            var total = 0f
            detectVerticalDragGestures(onDragStart = { total = 0f }, onDragEnd = { if (total > 160) nav.playerOpen = false }) { _, d -> total += d }
        },
    ) {
        // A soft wash of the artwork's own picture behind everything.
        val style = Session.prefs.artMotion
        val t = drift(style != "off" && Player.isPlaying)
        AsyncImage(Player.artUri, null, Modifier.fillMaxWidth().fillMaxHeight(0.7f).graphicsLayer { val k = if (style == "off") 1f else 1.15f; scaleX = k; scaleY = k; translationX = size.width * 0.06f * kotlin.math.sin(t.floatValue / 6f) }, contentScale = ContentScale.Crop, alpha = 0.28f)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Look.solid.copy(alpha = 0.35f), 0.62f to Look.solid.copy(alpha = 0.94f), 0.7f to Look.solid)))
        BoxWithConstraints(Modifier.fillMaxSize().systemBarsPadding().displayCutoutPadding().padding(horizontal = 24.dp)) {
            val beside = maxWidth > maxHeight && maxWidth >= 560.dp; val short = maxHeight < 420.dp
            val top: @Composable () -> Unit = {
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.offset(x = (-12).dp)) { IcoBtn(Ic.down, "Close the player", 26.dp) { nav.playerOpen = false } }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Cast.active?.let { Txt("On ${it.name}", 12.sp, 700, Hl) } ?: Txt(if (book) "Audiobook" else "Playing from", 12.sp, color = Muted)
                    Txt(if (book) Books.now?.author ?: Player.artist else Player.current?.album ?: "", 14.sp, 700)
                }
                Box(Modifier.offset(x = 12.dp)) { if (book) IcoBtn(Ic.bookmark, "Add a bookmark") { Background.run(null) { Player.toast = Books.addBookmark(); pageCache.remove("b-marks") } } else IcoBtn(Ic.more, "More") { menuFor = Player.current } }
            }
            }
            val picture: @Composable (Modifier) -> Unit = { m ->
            BoxWithConstraints(m, contentAlignment = Alignment.Center) {
                val side = minOf(maxWidth, maxHeight - 24.dp).coerceAtLeast(80.dp)
                val swipe = Modifier.pointerInput(book) {
                    var total = 0f
                    if (!book && Session.prefs.swipeArt) detectHorizontalDragGestures(onDragStart = { total = 0f }, onDragEnd = { if (total < -120) Player.next() else if (total > 120) Player.previous() }) { _, d -> total += d }
                }
                if (style == "off") Cover(Player.artUri, side, 24.dp, swipe) else MovingCover(Player.artUri, side, 24.dp, t, style, swipe)
                if (Layout.badges && !book) Player.tier?.let { Box(Modifier.size(side), contentAlignment = Alignment.BottomEnd) { QualityBadge(it, 60.dp, Modifier.padding(end = 14.dp, bottom = 14.dp)) } }
            }
            }
            val rest: @Composable ColumnScope.() -> Unit = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Txt(Player.title, if (short) 20.sp else 24.sp, 800, lines = if (short) 1 else 2)
                    Txt(if (book) bookLine() else Player.artist, 16.sp, color = Muted, modifier = Modifier.padding(top = 3.dp))
                }
                if (!book) Player.current?.let { s -> IcoBtn(if (s.loved) Ic.heartOn else Ic.heart, if (s.loved) "Remove from favourites" else "Add to favourites", 27.dp, if (s.loved) Accent else Ink) { Player.toggleStar(s) } }
            }
            if (book) BookSeek() else SongSeek()
            if (book) Books.next?.let { n ->
                Row(Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(16.dp)).background(Ink.copy(alpha = 0.1f)).padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(vertical = 8.dp)) { Txt("Next in the series", 12.sp, color = Muted); Txt(n.book.title, 14.sp, 700) }
                    Txt("Stop after this", 13.sp, 700, Hl, Modifier.clip(RoundedCornerShape(12.dp)).clickable { Books.stopAfterThis() }.padding(horizontal = 10.dp, vertical = 12.dp))
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                if (book) {
                    IcoBtn(Ic.prev, "Previous chapter", 26.dp) { Books.chapterStep(-1) }
                    SkipBtn(Ic.back30, "Back", Session.prefs.skipBack) { Books.skip(-Session.prefs.skipBack.toDouble()) }
                    BigPlay()
                    SkipBtn(Ic.fwd30, "Forward", Session.prefs.skipForward) { Books.skip(Session.prefs.skipForward.toDouble()) }
                    IcoBtn(Ic.next, "Next chapter", 26.dp) { Books.chapterStep(1) }
                } else {
                    IcoBtn(Ic.shuffle, if (Player.shuffle) "Shuffle is on" else "Shuffle is off", 22.dp, if (Player.shuffle) Accent2 else Muted) { Player.toggleShuffle() }
                    IcoBtn(Ic.prev, "Previous", 30.dp) { Player.previous() }
                    BigPlay()
                    IcoBtn(Ic.next, "Next", 30.dp) { Player.next() }
                    Box(contentAlignment = Alignment.TopEnd) {
                        IcoBtn(Ic.repeat, when (Player.repeat) { M3.REPEAT_MODE_ONE -> "Repeating this song"; M3.REPEAT_MODE_ALL -> "Repeating all"; else -> "Repeat is off" }, 22.dp, if (Player.repeat == M3.REPEAT_MODE_OFF) Muted else Accent2) { Player.cycleRepeat() }
                        if (Player.repeat == M3.REPEAT_MODE_ONE) Txt("1", 11.sp, 800, Accent2, Modifier.padding(top = 4.dp, end = 5.dp))
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                val timing = Player.sleepAt != null || Player.sleepAtEnd
                IcoBtn(Ic.moon, "Sleep timer", 21.dp, if (timing) Accent2 else Muted) { panel = Panel.Sleep }
                if (book) {
                    Box(Modifier.clip(RoundedCornerShape(14.dp)).clickable(onClickLabel = "Change speed") { panel = Panel.Speed }.padding(14.dp)) { Txt("${speedText(bookSpeed())}× speed", 14.sp, 700, Hl) }
                    Row { CastButton { panel = Panel.Cast }; IcoBtn(Ic.chapters, "Chapters", 22.dp, Muted) { panel = Panel.Chapters } }
                } else {
                    if (Player.badge.isNotBlank()) Box(Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = "Audio settings") { nav.leavePlayer(); nav.go(Page.Audio) }.padding(6.dp)) { Badge(Player.badge) }
                    Row { CastButton { panel = Panel.Cast }; IcoBtn(Ic.lyrics, "Lyrics", 21.dp, Muted) { panel = Panel.Lyrics }; IcoBtn(Ic.queue, "Queue", 21.dp, Muted) { panel = Panel.Queue } }
                }
            }
            }
            if (beside) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically) {
                picture(Modifier.weight(0.85f).fillMaxHeight())
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.Center) { top(); if (!short) Spacer(Modifier.height(20.dp)); rest() }
            } else Column(Modifier.fillMaxSize()) { top(); picture(Modifier.weight(1f).fillMaxWidth()); rest() }
        }
    }
    val close = { panel = Panel.None }
    when (panel) {
        Panel.None -> Unit
        Panel.Queue -> Sheet(close) {
            SheetTitle("Up next")
            if (Player.upNext.isEmpty()) Note("Nothing else in the queue")
            LazyColumn(Modifier.heightIn(max = 520.dp)) { items(Player.upNext, key = { it.index }) { q -> ItemRow(q.art, q.title, q.artist, end = { IcoBtn(Ic.close, "Remove ${q.title}", 18.dp, Muted) { Player.remove(q.index) } }) { Player.jumpTo(q.index) } } }
        }
        Panel.Cast -> Sheet(close) { SheetTitle("Play on"); CastSheet(close) }
        Panel.Lyrics -> Sheet(close) { SheetTitle("Lyrics"); Lyrics() }
        Panel.Sleep -> Sheet(close) {
            SheetTitle("Sleep timer")
            fun set(m: Int?, end: Boolean = false) { Player.sleepAt = m?.let { System.currentTimeMillis() + it * 60_000L }; Player.sleepAtEnd = end; close() }
            Player.sleepAt?.let { Txt("Stops in ${span((it - System.currentTimeMillis()) / 1000.0 + 59)}", 14.sp, 600, Hl, Modifier.padding(horizontal = 22.dp, vertical = 4.dp)) }
            listOf(15, 30, 45, 60, 90).forEach { m -> SheetRow(null, "$m minutes") { set(m) } }
            SheetRow(null, if (book) "End of this chapter" else "End of this song", Player.sleepAtEnd) { set(null, true) }
            if (Player.sleepAt != null || Player.sleepAtEnd) SheetRow(null, "Turn off") { set(null) }
        }
        Panel.Speed -> Sheet(close) {
            SheetTitle("Speed")
            listOf(0.75f, 0.9f, 1f, 1.1f, 1.2f, 1.35f, 1.5f, 1.75f, 2f).forEach { v -> SheetRow(null, "${speedText(v)}×", Session.prefs.bookSpeed == v) { Session.prefs.bookSpeed = v; close() } }
        }
        Panel.Chapters -> Sheet(close) {
            SheetTitle("Chapters")
            val b = Books.now
            if (b == null || b.chapters.isEmpty()) Note("This one has no chapters")
            else {
                val at = remember { chapterAt(b.chapters, Books.time() ?: 0.0) }
                LazyColumn(Modifier.heightIn(max = 520.dp), rememberLazyListState((at - 2).coerceAtLeast(0))) { itemsIndexed(b.chapters, key = { i, _ -> i }) { i, c -> SheetRow(null, c.title, i == at, clock(c.end - c.start)) { Books.seek(c.start); close() } } }
            }
        }
    }
}

@Composable
private fun SheetTitle(t: String) = Txt(t, 20.sp, 800, modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp))

@Composable
private fun BigPlay() = Box(contentAlignment = Alignment.Center) {
    PlayDot(72, if (Player.isPlaying) Ic.pause else Ic.play, if (Player.isPlaying) "Pause" else "Play") { Player.toggle() }
    if (Player.buffering) CircularProgressIndicator(Modifier.size(84.dp), color = Accent2, strokeWidth = 3.dp)
}

@Composable
private fun SkipBtn(i: androidx.compose.ui.graphics.vector.ImageVector, label: String, seconds: Int, onClick: () -> Unit) = Box(contentAlignment = Alignment.Center) {
    IcoBtn(i, "$label $seconds seconds", 36.dp, box = 54.dp, onClick = onClick)
    Txt("$seconds", 10.sp, 800)
}

@Composable
private fun Seek(value: Float, left: String, right: String, wave: FloatArray? = null, live: (Float) -> Unit, done: (Float) -> Unit) {
    var drag by remember { mutableStateOf<Float?>(null) }
    Slider(
        drag ?: value.coerceIn(0f, 1f), { drag = it; live(it) }, Modifier.fillMaxWidth().padding(top = 8.dp).height(if (wave != null) 56.dp else 36.dp), onValueChangeFinished = { drag?.let(done); drag = null },
        thumb = { if (wave != null) Box(Modifier.width(3.dp).height(52.dp).clip(RoundedCornerShape(2.dp)).background(Ink)) else Box(Modifier.padding(top = 3.dp).size(14.dp).clip(CircleShape).background(Ink)) },
        track = { s -> if (wave != null) Box(Modifier.fillMaxWidth().height(44.dp)) { WaveTrack(wave, s.value) } else Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(Ink.copy(alpha = 0.22f))) { Box(Modifier.fillMaxWidth(s.value).fillMaxHeight().background(Brush.horizontalGradient(listOf(Accent, Accent2)))) } },
        colors = SliderDefaults.colors(),
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Txt(left, 12.sp, color = Muted); Txt(right, 12.sp, color = Muted) }
}

@Composable
private fun SongSeek() {
    val d = Player.duration
    var preview by remember { mutableStateOf<Float?>(null) }
    val at = preview?.let { (it * d).toLong() } ?: Player.position
    val song = Player.current
    val wave by produceState(song?.let { Waves.saved(it.id) }.takeIf { Session.prefs.waveform != "off" }, song?.id) { value = null; if (song != null) value = Waves.of(song) }
    Seek(if (d > 0) Player.position / d.toFloat() else 0f, clock(at / 1000.0), clock(d / 1000.0), wave, { preview = it }) { preview = null; if (d > 0) Player.seekTo((it * d).toLong()) }
}

/** The bar covers the chapter you're in; the whole book's time left is underneath. */
@Composable
private fun BookSeek() {
    val b = Books.now ?: return
    val t = bookTime()
    val c = (if (Session.prefs.wholeBookBar) null else b.chapters.getOrNull(chapterAt(b.chapters, t))) ?: Chapter(b.title, 0.0, b.duration)
    val len = (c.end - c.start).coerceAtLeast(1.0)
    var preview by remember { mutableStateOf<Float?>(null) }
    val into = preview?.let { it * len } ?: (t - c.start)
    Seek(((t - c.start) / len).toFloat(), clock(into), "-" + clock(len - into), null, { preview = it }) { preview = null; Books.seek(c.start + it * len) }
    Txt("${span((b.duration - t) / Session.prefs.bookSpeed)} left in the book", 12.sp, 600, Hl)
}

@Composable
private fun Lyrics() {
    val s = Player.current ?: return
    val api = Session.api ?: return
    Loaded(load("lyrics:${s.id}") { api.lyrics(s) }, empty = "No lyrics for this song") { lines ->
        if (lines.none { it.startMs != null }) {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()).padding(horizontal = 22.dp)) { lines.forEach { Txt(it.text, 18.sp, 600, lines = 6, modifier = Modifier.padding(vertical = 5.dp)) } }
            return@Loaded
        }
        val at = lines.indexOfLast { (it.startMs ?: 0) <= Player.position + 300 }
        val state = rememberLazyListState()
        LaunchedEffect(at) { if (at >= 0 && !state.isScrollInProgress) { delay(20); state.animateScrollToItem((at - 3).coerceAtLeast(0)) } }
        LazyColumn(Modifier.heightIn(max = 520.dp), state) {
            itemsIndexed(lines, key = { i, _ -> i }) { i, l -> Txt(l.text.ifBlank { "♪" }, 20.sp, 700, if (i == at) Ink else Muted.copy(alpha = 0.6f), Modifier.fillMaxWidth().clickable { l.startMs?.let(Player::seekTo) }.padding(horizontal = 22.dp, vertical = 8.dp), lines = 6) }
        }
    }
}
