package com.matazonic.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage

private val particles = setOf("de", "del", "der", "di", "du", "la", "le", "van", "von")
private val endings = setOf("jr", "sr", "ii", "iii", "iv", "phd", "md")

/** "James Patterson" as "Patterson James", for sorting. "Ursula K. Le Guin" goes under L and "Martin Luther King Jr." under K. */
fun surnameFirst(name: String): String {
    val w = name.trim().split(Regex("\\s+"))
    fun plain(s: String) = s.lowercase().filter(Char::isLetter)
    var end = w.size
    while (end > 1 && plain(w[end - 1]) in endings) end--
    var start = end - 1
    while (start > 1 && plain(w[start - 1]) in particles) start--
    if (start < 1) return name.trim()
    return (w.subList(start, end) + w.subList(0, start)).joinToString(" ")
}

/** Everyone who wrote something in your book libraries, with A to Z down the side. */
@Composable
fun AuthorsScreen(nav: Nav) = Column {
    TopBar("Authors", nav)
    var bySurname by remember { mutableStateOf(Session.prefs.authorsBySurname) }
    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(false to "First name", true to "Surname").forEach { (s, t) -> Pill(t, bySurname == s) { bySurname = s; Session.prefs.authorsBySurname = s } }
    }
    Loaded(load("b-authors${Session.booksVersion}") { Books.authors() }, empty = "No authors yet") { all ->
        fun key(a: Author) = if (bySurname) surnameFirst(a.name) else a.name
        val sorted = remember(all, bySurname) { byLetter(all) { key(it) } }
        val names = remember(sorted) { sorted.map { key(it) } }
        val letters = remember(names) { needsLetters(names) }
        val list = rememberSaveable(bySurname, saver = LazyListState.Saver) { LazyListState() }
        Box(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize().padding(end = if (letters) 30.dp else 0.dp), list, contentPadding = PaddingValues(top = 6.dp, bottom = 20.dp)) {
                items(sorted, key = { it.id }) { a -> AuthorRow(a) { nav.go(Page.BookList(a.name, "authors", a.id)) } }
            }
            if (letters) Letters(names, list)
        }
    }
}

@Composable
private fun AuthorRow(a: Author, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Box(Modifier.size(50.dp).clip(CircleShape).background(PanelHi), contentAlignment = Alignment.Center) {
        Ico(Ic.person, 24.dp, Muted)
        a.picture?.let { AsyncImage(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
    Column(Modifier.padding(start = 12.dp).weight(1f)) {
        Txt(a.name, 15.sp, 700)
        if (a.books > 0) Txt(if (a.books == 1) "1 book" else "${a.books} books", 13.sp, color = Muted, modifier = Modifier.padding(top = 2.dp))
    }
}
