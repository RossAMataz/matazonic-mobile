package com.matazonic.mobile

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

data class InSeries(val id: String, val name: String, val number: String)

/** What the server knows about a book besides its sound. Anything missing is left empty. */
data class BookAbout(
    val subtitle: String = "", val authors: List<Pair<String, String>> = emptyList(), val narrators: List<String> = emptyList(), val series: List<InSeries> = emptyList(), val genres: List<String> = emptyList(),
    val publisher: String = "", val published: String = "", val language: String = "", val asin: String = "", val abridged: Boolean = false, val explicit: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().put("subtitle", subtitle).put("authors", JSONArray(authors.map { JSONObject().put("id", it.first).put("name", it.second) })).put("narrators", JSONArray(narrators))
        .put("series", JSONArray(series.map { JSONObject().put("id", it.id).put("name", it.name).put("sequence", it.number) })).put("genres", JSONArray(genres)).put("publisher", publisher).put("publishedDate", published)
        .put("language", language).put("asin", asin).put("abridged", abridged).put("explicit", explicit)

    companion object {
        /** Reads the server's own way of describing a book, which is also how it's kept with a download. */
        fun of(o: JSONObject): BookAbout = with(BookAuth) {
            fun words(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).filter { !a.isNull(it) }.map(a::optString).filter { it.isNotBlank() } }.orEmpty()
            fun things(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).mapNotNull(a::optJSONObject) }.orEmpty()
            BookAbout(
                o.text("subtitle"), things("authors").map { it.text("id") to it.text("name") }.filter { it.second.isNotBlank() }, words("narrators"),
                things("series").map { InSeries(it.text("id"), it.text("name"), it.text("sequence")) }.filter { it.name.isNotBlank() }, words("genres"),
                o.text("publisher"), o.text("publishedDate").ifBlank { o.text("publishedYear") }, o.text("language"), o.text("asin"), o.optBoolean("abridged"), o.optBoolean("explicit"),
            )
        }
    }
}

internal fun bare(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}"), "").replace(Regex("[^a-z0-9]+"), " ").trim()

/** Whether Audible's book is this one: the same title (give or take a subtitle) and at least one of the same authors. */
fun sameBook(title: String, authors: List<String>, theirs: String, theirAuthors: String): Boolean {
    fun main(s: String) = bare(s.substringBefore(':').substringBefore(" ("))
    if (main(title).isBlank() || main(title) != main(theirs)) return false
    val them = theirAuthors.split(',').map(::bare)
    return authors.flatMap { it.split(',') }.map(::bare).any { it.isNotBlank() && it in them }
}

/** "2026-11-05" -> "5 November 2026". Just a year, or anything else, stays as it is. */
fun releaseDate(s: String): String = runCatching { LocalDate.parse(s.take(10)).format(DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.UK)) }.getOrDefault(s)

@Composable
fun BookScreen(id: String, title: String, nav: Nav) = Box(Modifier.fillMaxSize()) {
    val state = rememberLazyListState()
    val l = load("book:$id:${Session.offline}") { Books.detail(id) }
    Loaded(l, Modifier.padding(top = 64.dp)) { d -> BookBody(id, d, state, nav) }
    // The name slides into the bar once the big one has scrolled away.
    val gone by remember { derivedStateOf { state.firstVisibleItemIndex > 0 } }
    val shown = gone || l.value == null
    Row(Modifier.fillMaxWidth().background(if (gone) SolidPanel else Color.Transparent).padding(start = 6.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.clip(androidx.compose.foundation.shape.CircleShape).background(if (shown) Color.Transparent else Look.solid.copy(alpha = 0.45f))) { IcoBtn(Ic.back, "Back") { nav.back() } }
        if (shown) Txt(l.value?.book?.title ?: title, 18.sp, 800, modifier = Modifier.weight(1f).padding(start = 4.dp)) else Spacer(Modifier.weight(1f))
        l.value?.takeIf { gone && !it.book.podcast }?.let { d -> IcoBtn(Ic.play, "Play ${d.book.title}", 22.dp, Accent2) { Books.play(id, d.book.title) } }
    }
}

@Composable
private fun BookBody(id: String, d: BookDetail, state: androidx.compose.foundation.lazy.LazyListState, nav: Nav) {
    val a = d.about
    val more = if (d.book.podcast || Session.offline) null else load("b-more:$id") { Books.more(id, a) }.value
    var all by rememberSaveable(id) { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(), state, contentPadding = PaddingValues(bottom = 24.dp)) {
        item { Hero(id, d, nav) }
        item { Actions(id, d) }
        if (!d.book.podcast) d.about.series.firstOrNull { it.id.isNotBlank() }?.let { s -> item { SeriesListen(id, s) } }
        if (!d.book.podcast) item { People(d, nav) }
        if (d.description.isNotBlank()) item { Summary(d.description) }
        if (a.genres.isNotEmpty()) item { Genres(a.genres, nav) }
        if (!d.book.podcast) item { Details(d, nav) }
        if (d.book.podcast) { item { Heading("Episodes") }; items(d.episodes, key = { it.id }) { EpisodeRow(it, false) } }
        else if (d.chapters.isNotEmpty()) {
            item { Heading(if (d.chapters.size == 1) "1 chapter" else "${d.chapters.size} chapters") }
            val at = if (d.book.progress > 0 && d.book.progress < 1) chapterAt(d.chapters, d.duration - d.book.left) else -1
            // Around where you are, so a long book's list doesn't bury everything under it.
            val from = if (all) 0 else (at - 1).coerceIn(0, (d.chapters.size - 5).coerceAtLeast(0))
            itemsIndexed(if (all) d.chapters else d.chapters.drop(from).take(5), key = { i, _ -> "c${i + from}" }) { i, c -> ItemRow(null, c.title, "", active = i + from == at, end = { Txt(span(c.end - c.start), 13.sp, color = Muted, modifier = Modifier.padding(end = 12.dp)) }) { Books.play(id, d.book.title, at = c.start) } }
            if (d.chapters.size > 5) item { More(if (all) "Show fewer chapters" else "Show all ${d.chapters.size} chapters", all, Modifier.padding(start = 16.dp)) { all = !all } }
        }
        more?.forEach { (name, books) -> item(key = name) {
            Heading(name)
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) { items(books, key = { it.id }) { b -> CoverCard(Books.cover(b.id), b.title, b.author, 132.dp) { nav.go(Page.BookPage(b.id, b.title)) } } }
        } }
        if (!d.book.podcast && !Session.offline) item(key = "reviews") { Reviews(d) }
    }
}

/** Neither site lets other apps show its reviews, so these open the book there instead. */
internal enum class ReviewSite(val label: String, val about: String) {
    Goodreads("Goodreads", "Star ratings and written reviews from one of the biggest groups of readers online."),
    Fable("Fable", "Reviews, reactions and book club chat from Fable's readers. Opens in the Fable app if you have it.");
    fun address(title: String, author: String): String {
        val words = "${title.substringBefore(':').trim()} $author".trim()
        return if (this == Goodreads) "https://www.goodreads.com/search?q=${android.net.Uri.encode(words)}"
        // Fable has no search page on the web, so ask a search engine for its page on this book.
        else "https://www.google.com/search?q=${android.net.Uri.encode("site:fable.co/book $words")}"
    }
}

@Composable
private fun Reviews(d: BookDetail) = Column {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Heading("Explore reviews")
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(ReviewSite.entries, key = { it.name }) { s ->
            Column(Modifier.width(286.dp).height(196.dp).clip(RoundedCornerShape(22.dp)).background(PanelC.copy(alpha = PanelC.alpha.coerceAtMost(0.75f))).padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { Ico(Ic.star, 18.dp, Accent2); Txt(s.label, 18.sp, 800) }
                Txt(s.about, 14.sp, 500, Ink.copy(alpha = 0.85f), Modifier.padding(top = 10.dp), 4)
                Spacer(Modifier.weight(1f))
                BigButton("Read reviews", primary = false) { openPage(ctx, s.address(d.book.title, d.about.authors.firstOrNull()?.second ?: d.book.author)) }
            }
        }
    }
}

/** Opens a page in a browser tab on top of the app, so Back comes straight here. */
internal fun openPage(ctx: android.content.Context, url: String) {
    val i = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
        .putExtras(android.os.Bundle().apply { putBinder("android.support.customtabs.extra.SESSION", null) }).putExtra("android.support.customtabs.extra.TITLE_VISIBILITY", 1)
    runCatching { ctx.startActivity(i) }.onFailure { Player.toast = "There's no browser to open that with" }
}

/** The cover, with a soft wash of itself behind that melts into the theme. */
@Composable
private fun Hero(id: String, d: BookDetail, nav: Nav) = Box(Modifier.fillMaxWidth()) {
    AsyncImage(
        Books.cover(id, 800), null,
        Modifier.fillMaxWidth().height(400.dp).graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent { drawContent(); drawRect(Brush.verticalGradient(0f to Color.Black, 0.45f to Color.Black.copy(alpha = 0.85f), 1f to Color.Transparent), blendMode = BlendMode.DstIn) }
            .clipToBounds().then(if (Build.VERSION.SDK_INT >= 31) Modifier.blur(26.dp) else Modifier).alpha(if (Build.VERSION.SDK_INT >= 31) 0.75f else 0.35f),
        contentScale = ContentScale.Crop,
    )
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 58.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Cover(Books.cover(id, 800), 248.dp, 22.dp, Modifier.shadow(24.dp, RoundedCornerShape(22.dp)))
        d.about.series.firstOrNull()?.let { s ->
            Txt(if (s.number.isNotBlank()) "Book ${s.number} · ${s.name}" else s.name, 14.sp, 700, Hl, Modifier.padding(top = 14.dp).clip(RoundedCornerShape(10.dp)).clickable(enabled = s.id.isNotBlank() && !Session.offline, onClickLabel = "See the series") { nav.go(Page.BookList(s.name, "series", s.id)) }.padding(horizontal = 8.dp, vertical = 4.dp), 2, TextAlign.Center)
        } ?: Spacer(Modifier.height(16.dp))
        Txt(d.book.title, 27.sp, 800, lines = 4, align = TextAlign.Center)
        if (d.about.subtitle.isNotBlank()) Txt(d.about.subtitle, 15.sp, 500, Muted, Modifier.padding(top = 4.dp), 3, TextAlign.Center)
        val facts = listOfNotNull(if (d.book.podcast) "Podcast" else "Audiobook", span(d.duration).takeIf { d.duration > 0 }, "Abridged".takeIf { d.about.abridged }, "Explicit".takeIf { d.about.explicit }, d.about.published.take(4).takeIf { !d.book.podcast && it.length == 4 })
        Txt(facts.joinToString("  ·  "), 14.sp, 600, modifier = Modifier.padding(top = 10.dp), lines = 2, align = TextAlign.Center)
        if (!d.book.podcast && Session.prefs.bookRatings && !Session.offline && Session.prefs.booksOn) load("b-rating:$id") { listOfNotNull(Books.rating(d.book, d.about)) }.value?.firstOrNull()?.let { Stars5(it) }
    }
}

@Composable
private fun Stars5(score: Double) = Row(Modifier.padding(top = 10.dp).clearAndSetSemantics { contentDescription = "Rated %.1f out of 5 on Audible".format(score) }, verticalAlignment = Alignment.CenterVertically) {
    Txt("%.1f".format(score), 16.sp, 800)
    Spacer(Modifier.width(8.dp))
    (0 until 5).forEach { i ->
        Box(Modifier.size(20.dp)) {
            Ico(Ic.star, 18.dp, Ink.copy(alpha = 0.22f))
            val part = (score - i).coerceIn(0.0, 1.0).toFloat()
            if (part > 0) Box(Modifier.drawWithContent { drawContext.canvas.save(); drawContext.canvas.clipRect(0f, 0f, size.width * part, size.height); drawContent(); drawContext.canvas.restore() }) { Ico(Ic.star, 18.dp, Accent2) }
        }
    }
    Txt("on Audible", 13.sp, color = Muted, modifier = Modifier.padding(start = 6.dp))
}

@Composable
private fun Actions(id: String, d: BookDetail) {
    if (d.book.podcast) return
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 18.dp)) {
        val started = d.book.progress > 0 && d.book.progress < 1
        if (started) {
            Bar(d.book.progress.toFloat(), Modifier.fillMaxWidth(), 5.dp, PanelHi)
            Row(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) { Txt("${(d.book.progress * 100).toInt()}% done", 13.sp, color = Muted); Txt("${span(d.book.left)} left", 13.sp, color = Muted) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BigButton(if (started) "Carry on" else if (d.book.progress >= 1) "Listen again" else "Play", Modifier.weight(1f), Ic.play) { Books.play(id, d.book.title) }
            BookDownload(id, null, d.book.title, 24.dp)
        }
        SavedBooks.all[id]?.let { b -> Txt(if (b.done) "On this phone · ${bytes(b.size)}" else savedLine(b), 13.sp, 600, Hl, Modifier.fillMaxWidth().padding(top = 8.dp), align = TextAlign.Center) }
    }
}

/** One switch for the whole series: when a book ends, the next one starts. */
@Composable
private fun SeriesListen(id: String, s: InSeries) = Card(Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp)) {
    var on by remember(s.id) { mutableStateOf(Books.seriesOn(s.id)) }
    val next = load("b-next:$id:${Session.offline}") { listOfNotNull(Books.nextInSeries(id, s)) }.value
    val what = when { next == null -> s.name; next.isEmpty() -> "There's nothing after this one in your library yet"; on -> "Next: ${next[0].title}"; else -> "Carry on to ${next[0].title} when this one ends" }
    Toggle("Series listen", on, what) { on = it; Books.setSeries(s.id, it) }
}

/** Who wrote it and who reads it. Tapping a name shows their other books. */
@Composable
private fun People(d: BookDetail, nav: Nav) {
    val by = d.about.authors.ifEmpty { listOf("" to d.book.author) }.filter { it.second.isNotBlank() }
    val read = d.about.narrators.ifEmpty { listOf(d.narrator) }.filter { it.isNotBlank() }
    if (by.isEmpty() && read.isEmpty()) return
    val can = !Session.offline
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 22.dp).height(IntrinsicSize.Min)) {
        if (by.isNotEmpty()) Names("BY", by.map { (i, n) -> n to if (i.isNotBlank() && can) ({ nav.go(Page.BookList(n, "authors", i)) }) else null }, Modifier.weight(1f))
        if (by.isNotEmpty() && read.isNotEmpty()) Box(Modifier.width(1.dp).fillMaxHeight().background(Ink.copy(alpha = 0.2f)))
        if (read.isNotEmpty()) Names("READ BY", read.map { n -> n to if (d.about.narrators.isNotEmpty() && can) ({ nav.go(Page.BookList(n, "narrators", n)) }) else null }, Modifier.weight(1f))
    }
}

@Composable
private fun Names(what: String, names: List<Pair<String, (() -> Unit)?>>, modifier: Modifier) = Column(modifier.padding(horizontal = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    var all by remember { mutableStateOf(false) }
    Txt(what, 12.sp, 700, Muted)
    // A full cast can run to dozens.
    (if (all || names.size <= 3) names else names.take(2)).forEach { (n, go) -> Txt(n, 16.sp, 700, if (go != null) Hl else Ink, Modifier.clip(RoundedCornerShape(8.dp)).clickable(go != null) { go?.invoke() }.padding(horizontal = 6.dp, vertical = 5.dp), 2, TextAlign.Center) }
    if (!all && names.size > 3) Txt("and ${names.size - 2} more", 14.sp, 600, Muted, Modifier.clip(RoundedCornerShape(8.dp)).clickable { all = true }.padding(horizontal = 6.dp, vertical = 5.dp))
}

@Composable
private fun Summary(t: String) = Column(Modifier.fillMaxWidth()) {
    var all by remember { mutableStateOf(false) }
    var cut by remember { mutableStateOf(false) }
    Heading("Summary")
    androidx.compose.material3.Text(
        t.replace(Regex("\n{3,}"), "\n\n"), Modifier.padding(horizontal = 16.dp).clickable(cut || all) { all = !all }, Ink.copy(alpha = 0.88f), 15.sp, fontFamily = Inter, lineHeight = 22.sp, maxLines = if (all) 200 else 5,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, onTextLayout = { if (!all) cut = it.hasVisualOverflow },
    )
    if (cut || all) More(if (all) "Read less" else "Read more", all, Modifier.padding(start = 16.dp)) { all = !all }
}

@Composable
private fun More(t: String, open: Boolean, modifier: Modifier, onClick: () -> Unit) = Row(modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(vertical = 12.dp, horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { Txt(t, 15.sp, 700); Ico(if (open) Ic.up else Ic.down, 18.dp) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Genres(list: List<String>, nav: Nav) = FlowRow(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
    list.take(8).forEach { g -> Pill(g, false) { if (!Session.offline) nav.go(Page.BookList(g, "genres", g)) } }
}

@Composable
private fun Details(d: BookDetail, nav: Nav) {
    val a = d.about
    val rows = listOf("Released" to releaseDate(a.published), "Publisher" to a.publisher, "Language" to a.language, "Length" to if (d.duration > 0) span(d.duration) else "").filter { it.second.isNotBlank() }
    if (rows.size < 2) return
    Section("Details") {
        rows.forEach { (k, v) -> Row(Modifier.fillMaxWidth().padding(vertical = 7.dp)) { Txt(k, 14.sp, color = Muted, modifier = Modifier.width(104.dp)); Txt(v, 14.sp, 700, modifier = Modifier.weight(1f), lines = 3) } }
        // A book can be in more than one series; the first is already at the top.
        a.series.drop(1).forEach { s -> LinkRow(s.name, end = if (s.number.isNotBlank()) "Book ${s.number}" else null) { if (!Session.offline) nav.go(Page.BookList(s.name, "series", s.id)) } }
    }
}

@Composable
fun BookListScreen(title: String, what: String, value: String, nav: Nav) = Column {
    TopBar(title, nav)
    Loaded(load("b-list:$what:$value") { Books.filtered(what, value) }, empty = "Nothing here yet") { all ->
        CoverGrid(across = if (what == "series") Layout.bookColumns else Layout.columns) { items(all, key = { it.id }) { b -> GridCard(Books.cover(b.id), b.title, b.author) { nav.go(Page.BookPage(b.id, b.title)) } } }
    }
}
