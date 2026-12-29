package com.matazonic.mobile

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle as DayStyle
import java.util.Locale

private val dayMonth = DateTimeFormatter.ofPattern("d MMM", Locale.UK)

/** In January people want last year's review; after that, this year's. */
fun reviewYear(today: LocalDate = LocalDate.now()) = if (today.monthValue == 1) today.year - 1 else today.year

/** The home row: stats on the left, the yearly review on the right. */
@Composable
fun StatsRow(nav: Nav) {
    val y = reviewYear()
    Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StatTile("My stats", "Time, streaks and books", Modifier.weight(1f).background(PanelC.half())) { nav.go(Page.BookStats) }
        ReviewTile("My $y in books", "Your yearly review", Modifier.weight(1f)) { nav.review = y }
    }
}

@Composable
internal fun ReviewTile(t: String, sub: String, modifier: Modifier, onClick: () -> Unit) = StatTile(t, sub, modifier.background(Brush.linearGradient(listOf(Accent.copy(alpha = 0.55f), Accent2.copy(alpha = 0.35f)))), onClick)

@Composable
private fun StatTile(t: String, sub: String, modifier: Modifier, onClick: () -> Unit) = Column(
    Modifier.clip(RoundedCornerShape(20.dp)).then(modifier).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
) { Txt(t, 14.sp, 800); Txt(sub, 12.sp, color = if (Look.palette.dark) Ink.copy(alpha = 0.85f) else Ink, modifier = Modifier.padding(top = 2.dp)) }

// ---------------------------------------------------------------- stats

@Composable
fun BookStatsScreen(nav: Nav) = Column(Modifier.fillMaxSize()) {
    TopBar("My stats", nav)
    val l = load("b-stats${Session.booksVersion}") { Books.stats() }
    Loaded(l) { s ->
        val today = LocalDate.now()
        var year by remember { mutableIntStateOf(s.years(today).first()) }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp)) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Figure("Today", span(s.between(today, today)), Modifier.weight(1f)); Figure("Last 7 days", span(s.between(today.minusDays(6), today)), Modifier.weight(1f)) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Figure("All time", hours(s.total), Modifier.weight(1f)); Figure("Books finished", "${s.finished.size}", Modifier.weight(1f)) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Figure("Current streak", days(streakNow(s.days.keys, today)), Modifier.weight(1f)); Figure("Best streak", days(streakBest(s.days.keys)), Modifier.weight(1f)) }
            }
            val week = (6 downTo 0).map { today.minusDays(it.toLong()) }
            Section("Last 7 days") { Bars(week.map { it.dayOfWeek.getDisplayName(DayStyle.SHORT, Locale.UK) }, week.map { s.between(it, it) }) }
            Heading("By year")
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { s.years(today).forEach { y -> Pill("$y", y == year) { year = y } } }
            Spacer(Modifier.height(8.dp))
            Card(Modifier.padding(horizontal = 16.dp)) {
                val m = s.months(year)
                Txt("${hours(m.sum())} in $year", 16.sp, 800, modifier = Modifier.padding(top = 8.dp))
                Bars(listOf("J", "F", "M", "A", "M", "J", "J", "A", "S", "O", "N", "D"), m, names = java.time.Month.entries.map { it.getDisplayName(DayStyle.FULL, Locale.UK) }, labels = false)
            }
            BigButton("Play my $year review", Modifier.padding(16.dp).fillMaxWidth(), Ic.play) { nav.review = year }
            val done = s.finished.filter { it.on.year == year }.sortedByDescending { it.on }
            Heading(if (done.isEmpty()) "Books finished in $year" else "Books finished in $year · ${done.size}")
            if (done.isEmpty()) Txt("None yet. Books show up here when you reach the end.", 14.sp, color = Muted, lines = 3, modifier = Modifier.padding(horizontal = 16.dp))
            done.forEach { b -> ItemRow(Books.cover(b.id), b.title, listOf(b.author, span(b.seconds).takeIf { b.seconds > 0 }.orEmpty()).filter { it.isNotBlank() }.joinToString(" · "), end = { Txt(b.on.format(dayMonth), 13.sp, 600, Hl, Modifier.padding(end = 10.dp)) }) { nav.go(Page.BookPage(b.id, b.title)) } }
            if (s.top.isNotEmpty()) {
                Heading("Most listened to, all time")
                s.top.take(10).forEach { b -> ItemRow(Books.cover(b.id), b.title, b.author, end = { Txt(span(b.seconds), 13.sp, 600, Hl, Modifier.padding(end = 10.dp)) }) { nav.go(Page.BookPage(b.id, b.title)) } }
            }
        }
    }
}

private fun days(n: Int) = if (n == 1) "1 day" else "$n days"

@Composable
private fun Figure(name: String, value: String, modifier: Modifier) = Column(modifier.clip(RoundedCornerShape(20.dp)).background(PanelHi.half()).padding(horizontal = 16.dp, vertical = 12.dp)) {
    Txt(name, 13.sp, color = Muted); Txt(value, 21.sp, 800, modifier = Modifier.padding(top = 2.dp))
}

/** Simple bars from zero, with the time above each one when there's room. */
@Composable
private fun Bars(under: List<String>, values: List<Double>, names: List<String> = under, labels: Boolean = true) {
    val top = values.max().coerceAtLeast(1.0)
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        values.forEachIndexed { i, v ->
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { contentDescription = "${names[i]}: ${span(v)}" }, horizontalAlignment = Alignment.CenterHorizontally) {
                if (labels) Txt(if (v < 60) "" else if (v >= 3600) "%.1fh".format(v / 3600) else "${(v / 60).toInt()}m", 11.sp, 700, Hl)
                Box(Modifier.height(96.dp).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                    Box(Modifier.fillMaxWidth().height((96 * v / top).dp.coerceAtLeast(3.dp)).clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp)).background(if (v > 0) Accent2 else Ink.copy(alpha = 0.18f)))
                }
                Txt(under[i], 11.sp, 600, Muted, Modifier.padding(top = 5.dp))
            }
        }
    }
}

// ---------------------------------------------------------------- the yearly review

internal class ReviewCard(val name: String, val body: @Composable ColumnScope.() -> Unit)

/** Full screen, one thing at a time: tap the right side to go on, the left to go back. */
@Composable
fun YearReviewScreen(year: Int, close: () -> Unit) = ReviewPage(year, close, "b-year:$year:${Session.booksVersion}", { Books.year(year) }) { r -> Review(remember(r) { cards(r) }, "My $year in books", close) }

@Composable
fun MusicYearScreen(year: Int, close: () -> Unit) = ReviewPage(year, close, "m-year:$year", { Years.of(Session.api!!, year) }) { r ->
    Review(remember(r) { musicCards(r) }, "My $year in music", close) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigButton("Play top 50", Modifier.weight(1f), Ic.play, primary = false) { Player.play(r.songs.take(50).map { it.song }); close() }
            BigButton("Save as list", Modifier.weight(1f), Ic.plus, primary = false) { Background.run("Saved in your playlists") { saveYear(r) } }
        }
    }
}

@Composable
private fun <T> ReviewPage(year: Int, close: () -> Unit, key: String, get: suspend () -> T, content: @Composable (T) -> Unit) {
    BackHandler { close() }
    Box(Modifier.fillMaxSize().background(Look.solid)) {
        Backdrop(Modifier.fillMaxSize())
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            val l = load(key, get)
            if (l.value == null) { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { IcoBtn(Ic.close, "Close") { close() } }; if (l.error == null) Txt("Looking back over $year…", 16.sp, 700, modifier = Modifier.fillMaxWidth().padding(top = 60.dp), align = TextAlign.Center) }
            Loaded(l) { content(it) }
        }
    }
}

@Composable
private fun Review(cards: List<ReviewCard>, name: String, close: () -> Unit, extra: @Composable () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val layer = rememberGraphicsLayer()
    var at by remember(cards) { mutableIntStateOf(0) }
    val last = at == cards.lastIndex
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).semantics { contentDescription = "Page ${at + 1} of ${cards.size}" }, horizontalArrangement = Arrangement.spacedBy(4.dp)) { cards.indices.forEach { i -> Box(Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp)).background(if (i <= at) Accent2 else Ink.copy(alpha = 0.25f))) } }
            IcoBtn(Ic.close, "Close") { close() }
        }
        Box(Modifier.weight(1f).fillMaxWidth().pointerInput(cards.size) { detectTapGestures { if (it.x < size.width * 0.33f) { if (at > 0) at-- } else if (at < cards.lastIndex) at++ } }) {
            AnimatedContent(at, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "review") { i ->
                Box(Modifier.fillMaxSize().then(if (i == cards.lastIndex) Modifier.drawWithContent { layer.record { this@drawWithContent.drawContent() }; drawLayer(layer) } else Modifier)) {
                    // The shared picture needs its own background.
                    if (i == cards.lastIndex) Backdrop(Modifier.fillMaxSize())
                    Column(Modifier.fillMaxSize().padding(horizontal = 26.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) { cards[i].body(this) }
                }
            }
        }
        if (last && cards.size > 1) extra()
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (at > 0) BigButton("Back", Modifier.weight(1f), primary = false) { at-- }
            if (!last) BigButton("Next", Modifier.weight(1f)) { at++ }
            else if (cards.size > 1) BigButton("Share", Modifier.weight(1f)) { scope.launch { runCatching { share(ctx, layer.toImageBitmap().asAndroidBitmap(), name) }.onFailure { Player.toast = "Couldn't make the picture" } } }
            else BigButton("Done", Modifier.weight(1f)) { close() }
        }
    }
}

private suspend fun share(ctx: Context, b: Bitmap, name: String) {
    val f = withContext(Dispatchers.IO) {
        val soft = if (b.config == Bitmap.Config.HARDWARE) b.copy(Bitmap.Config.ARGB_8888, false) else b
        File(ctx.cacheDir, "share").apply { mkdirs() }.resolve("$name.png").also { f -> f.outputStream().use { soft.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }
    val u = FileProvider.getUriForFile(ctx, "${ctx.packageName}.share", f)
    val i = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    i.clipData = android.content.ClipData.newRawUri(null, u)
    ctx.startActivity(Intent.createChooser(i, "Share your year"))
}

/** Only the pages there's something to say on. */
private fun cards(r: YearReview): List<ReviewCard> = buildList {
    if (r.empty) { add(ReviewCard("empty") { Sun(170.dp); Big("Nothing yet for ${r.year}", 28); Small("Listen to a book and your year will start filling up here.") }); return@buildList }
    add(ReviewCard("intro") { Covers(r.covers.take(6).map { Books.cover(it) }); Small("Matazonic presents"); Big("Your ${r.year}\nin books", 44) })
    if (r.seconds >= 60) add(ReviewCard("time") {
        Sun(170.dp); Small("You listened for"); Big(hours(r.seconds), 46)
        val d = r.seconds / 86400
        if (d >= 1) Small("That's ${"%.1f".format(d).removeSuffix(".0")} full days, start to finish.")
        if (r.daysListened > 1) Small("You pressed play on ${r.daysListened} different days.")
    })
    if (r.finished.isNotEmpty()) add(ReviewCard("finished") {
        Small("You finished"); Big(if (r.finished.size == 1) "1 book" else "${r.finished.size} books", 50)
        Covers(r.finished.map { Books.cover(it.id) }.take(12), if (r.finished.size > 6) 72 else 96)
        if (r.finished.size > 12) Small("…and ${r.finished.size - 12} more")
        else if (r.finished.size <= 3) r.finished.forEach { Small(it.title) }
    })
    r.longest?.let { b -> if (r.finished.size > 1) add(ReviewCard("longest") { Small("Your longest book was"); Spacer(Modifier.height(14.dp)); Cover(Books.cover(b.id, 800), 210.dp, 22.dp); Big(b.title, 28); Small(listOf(b.author, hours(b.seconds)).filter { it.isNotBlank() }.joinToString(" · ")) }) }
    if (r.authors.isNotEmpty()) add(ReviewCard("authors") { Small(if (r.authors.size == 1) "Your author of the year" else "Your top authors"); Ranking(r.authors) })
    r.narrator?.let { n -> add(ReviewCard("narrator") { Sun(170.dp); Small("The voice in your ears"); Big(n.first, 36); Small("${hours(n.second)} of narration") }) }
    if (r.genres.isNotEmpty()) add(ReviewCard("genres") { Small("You were in the mood for"); Ranking(r.genres) })
    if (r.month != null || r.streak > 1) add(ReviewCard("rhythm") {
        r.month?.let { (m, t) -> Small("Your biggest month"); Big(java.time.Month.of(m).getDisplayName(DayStyle.FULL, Locale.UK), 42); Small(hours(t)); Spacer(Modifier.height(26.dp)) }
        r.busiest?.let { (d, t) -> Small("Your biggest day was ${d.format(DateTimeFormatter.ofPattern("d MMMM", Locale.UK))}, with ${hours(t)}.") }
        if (r.streak > 1) Small("Your best streak was ${r.streak} days in a row.")
        r.weekday?.let { Small("${it.getDisplayName(DayStyle.FULL, Locale.UK)} was your favourite day to listen.") }
    })
    add(ReviewCard("summary") {
        Wordmark(24.sp); Big("My ${r.year} in books", 32); Covers(r.covers.take(6).map { Books.cover(it) }, 84); Spacer(Modifier.height(10.dp))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(PanelHi.copy(alpha = PanelHi.alpha.coerceAtMost(0.85f))).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Line("Listened", hours(r.seconds)); Line("Finished", if (r.finished.size == 1) "1 book" else "${r.finished.size} books")
            r.authors.firstOrNull()?.let { Line("Top author", it.first) }; r.narrator?.let { Line("Top narrator", it.first) }
            r.genres.firstOrNull()?.let { Line("Top genre", it.first) }; if (r.streak > 1) Line("Best streak", "${r.streak} days")
        }
    })
}

@Composable
internal fun Big(t: String, size: Int) = androidx.compose.material3.Text(
    t, Modifier.fillMaxWidth().padding(vertical = 8.dp), textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis,
    style = TextStyle(brush = Look.palette.wordmark, fontFamily = Audiowide, fontSize = size.sp, lineHeight = (size * 1.2f).sp),
)

@Composable
internal fun Small(t: String) = Txt(t, 17.sp, 600, lines = 4, align = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))

@Composable
internal fun Line(a: String, b: String) = Row { Txt(a, 15.sp, color = Muted, modifier = Modifier.width(112.dp)); Txt(b, 15.sp, 800, modifier = Modifier.weight(1f), lines = 2) }

@Composable
private fun Ranking(list: List<Pair<String, Double>>) = Column(Modifier.fillMaxWidth().padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
    list.take(3).forEachIndexed { i, (n, t) ->
        Column {
            Txt("${i + 1}.  $n", if (i == 0) 28.sp else 21.sp, 800, lines = 2)
            Bar((t / list[0].second).toFloat(), Modifier.padding(top = 8.dp).fillMaxWidth(), 8.dp, Ink.copy(alpha = 0.15f), if (i == 0) Accent else Accent2)
            Txt(hours(t), 14.sp, color = Muted, modifier = Modifier.padding(top = 5.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Covers(ids: List<String>, size: Int = 96) {
    if (ids.isEmpty()) { Sun(170.dp); return }
    val across = if (ids.size == 4) 2 else 6
    FlowRow(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = across) { ids.forEach { Cover(it, size.dp, 14.dp) } }
}

/** The retrowave sun, in the theme's own colours. */
@Composable
internal fun Sun(size: Dp) {
    val a = Look.palette.accent2; val b = Look.accent
    Canvas(Modifier.padding(bottom = 22.dp).size(size)) {
        val circle = androidx.compose.ui.graphics.Path().apply { addOval(androidx.compose.ui.geometry.Rect(Offset.Zero, this@Canvas.size)) }
        clipPath(circle) {
            // Solid on top, then stripes that get thinner towards the horizon.
            val h = this.size.height; val w = this.size.width; val fill = Brush.verticalGradient(listOf(a, b))
            var y = h * 0.55f; drawRect(fill, size = Size(w, y))
            var gap = h * 0.018f
            while (y < h) { y += gap; val s = h * 0.075f; clipPathRect(y, s) { drawRect(fill) }; y += s; gap *= 1.45f }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.clipPathRect(top: Float, height: Float, block: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit) {
    drawContext.canvas.save(); drawContext.canvas.clipRect(0f, top, size.width, top + height); block(); drawContext.canvas.restore()
}
