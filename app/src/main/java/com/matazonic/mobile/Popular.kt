package com.matazonic.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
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
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/** A book in the chart. "mine" is the copy on your own server, if you have one; "near" is anything there that might be it, or is by the same author. */
data class PopularBook(val id: String, val title: String, val author: String, val art: String, val genres: List<String>, val released: String, val link: String, val mine: Book? = null, val near: List<Book> = emptyList())

/** What people in the UK are listening to: Apple Books' public chart of audiobooks, which needs no account. */
object Popular {
    const val ACROSS = 3
    const val DOWN = 5
    /** Only the tests change this. */
    var address = "https://rss.marketingtools.apple.com/api/v2/gb/audio-books/top/25/audio-books.json"

    fun parse(json: String): List<PopularBook> = (JSONObject(json).getJSONObject("feed").optJSONArray("results") ?: JSONArray()).objects().map { o ->
        PopularBook(
            o.optString("id"), o.optString("name").replace(Regex("\\s*\\((un)?abridged\\)", RegexOption.IGNORE_CASE), "").trim(), o.optString("artistName"),
            // The chart gives tiny covers; the same address serves bigger ones, and as JPEGs they're a fraction of the size.
            o.optString("artworkUrl100").replace(Regex("/\\d+x\\d+(bb)?\\.\\w+$"), "/400x400bb.jpg"),
            (o.optJSONArray("genres") ?: JSONArray()).objects().map { it.optString("name") }.filter { it.isNotBlank() && it != "Audiobooks" }, o.optString("releaseDate"), o.optString("url"),
        )
    }.filter { it.title.isNotBlank() }.distinctBy { it.id }

    /** The top of the chart, with the ones already in your libraries matched up. */
    suspend fun chart(libs: List<BookLibrary>): List<PopularBook> {
        val top = withContext(Dispatchers.IO) {
            Subsonic.http.newCall(Request.Builder().url(address).build()).execute().use { r ->
                if (!r.isSuccessful) throw java.io.IOException("The chart replied ${r.code}")
                parse(r.body?.string().orEmpty())
            }
        }.take(ACROSS * DOWN)
        // Not being able to check your library is no reason to hide the chart.
        val mine = libs.filter { !it.podcasts }.flatMap { l -> runCatching { Books.items(l, limit = 10_000) }.getOrDefault(emptyList()) }
        return withContext(Dispatchers.Default) { top.map { it.matched(mine) } }
    }
}

/** "J. K. Rowling", "JK Rowling" and "Rowling, J.K." all come out the same. */
private fun nameParts(s: String): Set<String> {
    val out = mutableListOf<String>(); var initials = ""
    bare(s).split(' ').forEach { if (it.length == 1) initials += it else { if (initials.isNotEmpty()) out += initials; initials = ""; if (it.isNotEmpty()) out += it } }
    if (initials.isNotEmpty()) out += initials
    return out.toSet()
}
private fun sameAuthor(chart: String, mine: String): Boolean { val m = nameParts(mine); return chart.split(",", "&", " and ").map(::nameParts).any { it.isNotEmpty() && m.containsAll(it) } }

/** A title without "The" or a leading track or book number. The first Harry Potter goes by its UK name. */
private fun core(s: String) = bare(s.replace("'", "").replace("’", "").replace("&", " and ")).replace(Regex("^(book )?\\d+ (?=\\D)"), "").replace(Regex("^(the|a|an) "), "").replace("sorcerers stone", "philosophers stone")

/** Whether a title from your library names this book, however it's been filed: "Hawthorne 1 - The Word Is Murder", "The Word Is Murder (Unabridged)"... */
private fun sameTitle(chart: String, mine: String): Boolean {
    val want = core(chart.substringBefore(':').substringBefore(" (")); if (want.isBlank()) return false
    if (core(mine) == want || mine.split(":", " - ", " – ", " (", "[", ",", ")").any { core(it) == want }) return true
    // Inside a longer title only when it's several words, or "Michael" would match anything with a Michael in it.
    return want.count { it == ' ' } >= 2 && " ${core(mine)} ".contains(" $want ")
}

internal fun PopularBook.matched(library: List<Book>): PopularBook {
    val byTitle = library.filter { sameTitle(title, it.title) }
    val best = byTitle.filter { sameAuthor(author, it.author) }.let { l -> l.firstOrNull { sameBook(title, listOf(author), it.title, it.author) } ?: l.minByOrNull { it.title.length } }
    // The same title under another name could be a different book, so that's for you to say.
    return copy(mine = best, near = if (best != null) emptyList() else (byTitle + library.filter { sameAuthor(author, it.author) }).distinctBy { it.id }.take(12))
}

/** Apple's cover, with somewhere else to turn if it can't be fetched. */
@Composable
private fun PopularCover(p: PopularBook, size: androidx.compose.ui.unit.Dp, radius: androidx.compose.ui.unit.Dp) {
    // Your own server's cover for a book you have; otherwise Apple's, then the small one the chart came with.
    val tries = remember(p) { listOfNotNull(p.mine?.let { Books.cover(it.id) }, p.art, p.art.replace("/400x400bb.jpg", "/100x100bb.png")).filter { it.isNotBlank() }.distinct() }
    var n by remember(p) { mutableIntStateOf(0) }
    Box(Modifier.size(size).clip(RoundedCornerShape(radius)).background(PanelHi), contentAlignment = Alignment.Center) {
        if (n >= tries.size) Txt(p.title, 14.sp, 800, Muted, Modifier.padding(10.dp), 4, TextAlign.Center)
        else coil.compose.AsyncImage(tries[n], null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop, onError = { e ->
            android.util.Log.w("Matazonic", "Popular cover failed", e.result.throwable)
            if (n == tries.lastIndex) Session.prefs.lastProblem = "Popular covers: ${e.result.throwable.javaClass.simpleName} ${e.result.throwable.message.orEmpty()}".take(300)
            n++
        })
    }
}

@Composable
internal fun PopularGrid(title: String, libs: List<BookLibrary>, v: Int, nav: Nav) {
    val l = load("b-popular:$v:${LocalDate.now()}") { Popular.chart(libs) }
    var open by remember { mutableStateOf<PopularBook?>(null) }
    RowHead(title)
    Txt("Today's top audiobooks in the UK, from Apple Books", 13.sp, color = Muted, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), lines = 2)
    val list = l.value
    if (list == null && l.error != null) Row(Modifier.padding(horizontal = 16.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Txt("Couldn't load the chart", 14.sp, color = Muted, modifier = Modifier.weight(1f)); BigButton("Try again", primary = false) { l.tries++ }
    } else Loaded(l, empty = "The chart is empty just now") { books ->
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            books.chunked(Popular.ACROSS).forEach { line ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    line.forEach { p -> PopularCard(p, Modifier.weight(1f)) { val b = p.mine; if (b != null) nav.go(Page.BookPage(b.id, b.title)) else open = p } }
                    repeat(Popular.ACROSS - line.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
    open?.let { PopularSheet(it, nav) { open = null } }
}

@Composable
private fun PopularCard(p: PopularBook, modifier: Modifier, onClick: () -> Unit) = BoxWithConstraints(modifier) {
    val w = maxWidth
    Column(Modifier.clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick)) {
        Box {
            PopularCover(p, w, 14.dp)
            if (p.mine != null) Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(26.dp).clip(CircleShape).background(Accent).semantics { contentDescription = "In your library" }, contentAlignment = Alignment.Center) { Ico(Ic.check, 15.dp, Look.onAccent) }
        }
        Txt(p.title, 13.sp, 700, modifier = Modifier.padding(top = 7.dp, start = 2.dp), lines = 2)
        Txt(p.author, 12.sp, color = Muted, modifier = Modifier.padding(top = 2.dp, start = 2.dp, bottom = 2.dp))
    }
}

/** A book that isn't on your server: what it is, and where to find out more. */
@Composable
private fun PopularSheet(p: PopularBook, nav: Nav, close: () -> Unit) = Sheet(close) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        PopularCover(p, 132.dp, 18.dp)
        Txt(p.title, 21.sp, 800, modifier = Modifier.padding(top = 16.dp), lines = 3, align = TextAlign.Center)
        Txt(p.author, 15.sp, 600, Hl, Modifier.padding(top = 4.dp), 2, TextAlign.Center)
        Txt((p.genres.take(2) + releaseDate(p.released)).filter { it.isNotBlank() }.joinToString("  ·  "), 13.sp, color = Muted, modifier = Modifier.padding(top = 8.dp), lines = 2, align = TextAlign.Center)
        Txt(if (p.near.isEmpty()) "This one isn't in your library" else "Couldn't find this exact book in your library", 13.sp, color = Muted, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
    }
    if (p.near.isNotEmpty()) {
        Txt("In your library", 16.sp, 800, modifier = Modifier.padding(start = 22.dp, bottom = 10.dp))
        androidx.compose.foundation.lazy.LazyRow(contentPadding = PaddingValues(horizontal = 22.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(p.near.size, key = { p.near[it].id }) { i -> val b = p.near[i]; CoverCard(Books.cover(b.id), b.title, b.author, 104.dp) { close(); nav.go(Page.BookPage(b.id, b.title)) } }
        }
        Spacer(Modifier.height(8.dp))
    }
    ReviewSite.entries.forEach { s -> SheetRow(Ic.star, "Reviews on ${s.label}") { close(); openPage(ctx, s.address(p.title, p.author)) } }
    if (p.link.startsWith("https://")) SheetRow(Ic.info, "See it on Apple Books") { close(); openPage(ctx, p.link) }
}
