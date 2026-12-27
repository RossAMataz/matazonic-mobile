package com.matazonic.mobile

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Ways to order a book library. */
enum class BookOrder(val label: String) {
    Title("Title, A to Z"), Author("Author, A to Z"), Added("Latest added"), AddedOld("Oldest added"), Published("Newest released"), PublishedOld("Oldest released"), Longest("Longest first"), Shortest("Shortest first"), Random("Surprise me");

    /** The name each book is filed under, when there are letters down the side. */
    fun letters(b: Book, bySurname: Boolean): String? = when (this) { Title -> b.title; Author -> authorKey(b, bySurname); else -> null }

    /** Books that don't have the date or length being sorted by always go last. */
    fun sort(all: List<Book>, bySurname: Boolean, seed: Int = 0): List<Book> {
        fun <T : Comparable<T>> by(down: Boolean, zero: T, of: (Book) -> T): List<Book> {
            val (some, none) = byLetter(all) { it.title }.partition { of(it) != zero }
            return (if (down) some.sortedByDescending(of) else some.sortedBy(of)) + none
        }
        return when (this) {
            Title -> byLetter(all) { it.title }
            Author -> byLetter(byLetter(all) { it.title }) { authorKey(it, bySurname) }
            Added -> by(true, 0L) { it.added }; AddedOld -> by(false, 0L) { it.added }
            Published -> by(true, 0) { it.year }; PublishedOld -> by(false, 0) { it.year }
            Longest -> by(true, 0.0) { it.left }; Shortest -> by(false, 0.0) { it.left }
            Random -> all.shuffled(kotlin.random.Random(seed))
        }
    }

    companion object { fun of(name: String) = entries.firstOrNull { it.name == name } ?: Title }
}

private fun authorKey(b: Book, bySurname: Boolean): String { val first = b.author.substringBefore(',').trim(); return if (bySurname) surnameFirst(first) else first }

/** One cover in the grid: a book, or a whole series when they are collapsed. */
class Tile(val book: Book, val series: Series? = null) { val key = series?.let { "series:${it.id}" } ?: book.id }

/**
 * Puts each series behind one cover, where it sorts by the series' name, its newest (or oldest) book and its whole length.
 * A book in two series goes with the bigger one, a series with only one book here stays a book, and no book is left out.
 */
fun collapse(all: List<Book>, series: List<Series>, order: BookOrder): List<Tile> {
    val here = all.associateBy { it.id }; val taken = HashSet<String>(); val out = ArrayList<Tile>()
    series.map { s -> Series(s.id, s.name, s.books.mapNotNull { here[it.id] }.distinctBy { it.id }) }.filter { it.books.size > 1 }.sortedByDescending { it.books.size }.forEach { s ->
        if (s.books.all { it.id in taken }) return@forEach
        taken += s.books.map { it.id }
        val added = s.books.map { it.added }.filter { it > 0 }; val years = s.books.map { it.year }.filter { it > 0 }
        out += Tile(s.books.first().copy(id = "series:${s.id}", title = s.name, left = s.books.sumOf { it.left },
            added = (if (order == BookOrder.AddedOld) added.minOrNull() else added.maxOrNull()) ?: 0, year = (if (order == BookOrder.PublishedOld) years.minOrNull() else years.maxOrNull()) ?: 0), s)
    }
    return out + all.filter { it.id !in taken }.map { Tile(it) }
}

/** A whole book library, in the order and size you choose. */
@Composable
fun BooksGrid(lib: BookLibrary, nav: Nav) = Loaded(load("b-items:${lib.id}") { Books.items(lib) }, empty = "Nothing in this library yet") { all ->
    var order by remember { mutableStateOf(BookOrder.of(Session.prefs.bookOrder)) }
    var seed by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf((System.nanoTime() % 100_000).toInt()) }
    var ordering by remember { mutableStateOf(false) }
    var sizing by remember { mutableStateOf(false) }
    val bySurname = Session.prefs.authorsBySurname
    var collapsed by remember { mutableStateOf(Session.prefs.collapseSeries) }
    val together = collapsed && !lib.podcasts
    val across = Layout.bookColumns
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("${order.label} ▾", false) { ordering = true }
            if (!lib.podcasts) Pill("Collapse series", collapsed) { collapsed = !collapsed; Session.prefs.collapseSeries = collapsed }
            Pill("$across across ▾", false) { sizing = true }
            Txt(if (lib.podcasts) "${all.size}" else if (all.size == 1) "1 book" else "${all.size} books", 13.sp, color = Muted)
        }
        val show: @Composable (List<Series>) -> Unit = { series ->
            val tiles = remember(all, series, order, seed, bySurname) { val t = collapse(all, series, order).associateBy { it.book.id }; order.sort(t.values.map { it.book }, bySurname, seed).map { t.getValue(it.id) } }
            val names = remember(tiles) { tiles.mapNotNull { order.letters(it.book, bySurname) } }
            val letters = remember(names) { names.size == tiles.size && needsLetters(names) }
            // A new order starts from the top.
            key(order, seed) {
            val grid = rememberLazyGridState()
            Box(Modifier.fillMaxSize()) {
                // The letters take the place of the margin on that side.
                CoverGrid(grid, Modifier.padding(end = if (letters) 16.dp else 0.dp), across) { items(tiles, key = { it.key }) { t ->
                    val s = t.series
                    if (s == null) GridCard(Books.cover(t.book.id), t.book.title, t.book.author) { nav.go(Page.BookPage(t.book.id, t.book.title)) }
                    else GridCard(Books.cover(s.books.first().id), s.name, t.book.author, count = s.books.size) { nav.go(Page.BookList(s.name, "series", s.id)) }
                } }
                if (letters) Letters(names, grid)
            }
            }
        }
        if (together) Loaded(load("b-series:${lib.id}") { Books.series(lib) }) { show(it) } else show(emptyList())
    }
    if (ordering) Sheet({ ordering = false }) {
        Txt("Order", 18.sp, 800, modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp))
        BookOrder.entries.forEach { o -> SheetRow(null, o.label, o == order) { if (o == BookOrder.Random) seed++; order = o; Session.prefs.bookOrder = o.name; ordering = false } }
    }
    if (sizing) Sheet({ sizing = false }) {
        Txt("Covers across", 18.sp, 800, modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp))
        (2..5).forEach { n -> SheetRow(null, "$n", n == across) { Layout.bookColumns = n; Session.prefs.bookColumns = n; sizing = false } }
    }
}
