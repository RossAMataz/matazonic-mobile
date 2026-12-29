package com.matazonic.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * What goes in a playlist that fills itself. Navidrome keeps the rules and does the work, so it stays up to date and shows up in
 * every app you use, the TV included.
 */
data class SmartRules(
    val genres: List<String> = emptyList(),
    val artist: String = "",
    /** 0 = any year. */
    val from: Int = 0, val to: Int = 0,
    val loved: Boolean = false,
    /** At least this many stars, 0 = don't mind. */
    val stars: Int = 0,
    /** -1 = never played, 0 = don't mind, otherwise at least this many plays. */
    val plays: Int = 0,
    /** Days: not played for this long, played within, added within. 0 = don't mind. */
    val rested: Int = 0, val recent: Int = 0, val added: Int = 0,
    val hiRes: Boolean = false,
    /** Library ids, empty = all of them. */
    val libraries: List<String> = emptyList(),
    val sort: String = "random",
    val limit: Int = 100,
) {
    fun toJson(): JSONObject {
        fun rule(op: String, field: String, v: Any) = JSONObject().put(op, JSONObject().put(field, v))
        fun any(field: String, all: List<Any>) = JSONObject().put("any", JSONArray(all.map { rule("is", field, it) }))
        val all = buildList {
            if (genres.isNotEmpty()) add(any("genre", genres))
            if (libraries.isNotEmpty()) add(any("library_id", libraries.map { it.toIntOrNull() ?: it }))
            if (artist.isNotBlank()) add(rule("contains", "artist", artist.trim()))
            if (from > 0 || to > 0) add(rule("inTheRange", "year", JSONArray(listOf(from.coerceAtLeast(1), if (to > 0) to else 9999))))
            if (loved) add(rule("is", "loved", true))
            if (stars > 0) add(rule("gt", "rating", stars - 1))
            if (plays < 0) add(rule("is", "playcount", 0)) else if (plays > 0) add(rule("gt", "playcount", plays - 1))
            if (rested > 0) add(rule("notInTheLast", "lastplayed", rested))
            if (recent > 0) add(rule("inTheLast", "lastplayed", recent))
            if (added > 0) add(rule("inTheLast", "dateadded", added))
            if (hiRes) add(rule("gt", "bitdepth", 16))
            // The server wants at least one rule, and everything passes this one.
            if (isEmpty()) add(rule("gt", "duration", 0))
        }
        return JSONObject().put("all", JSONArray(all)).put("sort", sort).put("limit", limit)
    }

    /** "Rock or Metal · 1990 to 1999 · Favourites" */
    fun words(libs: List<Library> = emptyList()): String = buildList {
        if (genres.isNotEmpty()) add(genres.joinToString(" or "))
        if (artist.isNotBlank()) add(artist)
        if (from > 0 && to > 0) add(if (from == to) "$from" else "$from to $to") else if (from > 0) add("$from onwards") else if (to > 0) add("Up to $to")
        if (loved) add("Favourites")
        if (stars > 0) add(if (stars == 5) "5 stars" else "$stars stars and up")
        if (plays < 0) add("Never played") else if (plays > 0) add("Played $plays times or more")
        if (rested > 0) add("Not played for ${Smart.span(rested)}")
        if (recent > 0) add("Played in the last ${Smart.span(recent)}")
        if (added > 0) add("Added in the last ${Smart.span(added)}")
        if (hiRes) add("Hi-res")
        if (libraries.isNotEmpty()) add(libs.filter { it.id in libraries }.joinToString(" or ") { it.name }.ifBlank { "Chosen libraries" })
    }.joinToString(" · ").ifBlank { "Anything in your library" }

    companion object {
        /** Null for rules made somewhere else that this app can't show properly, so it never spoils them. */
        fun of(o: JSONObject): SmartRules? = runCatching {
            var r = SmartRules(sort = o.optString("sort", "random"), limit = o.optInt("limit"))
            if (Smart.sorts.none { it.first == r.sort } || o.keys().asSequence().any { it !in setOf("all", "sort", "limit") }) return null
            for (x in o.getJSONArray("all").objects()) {
                val op = x.keys().asSequence().single()
                if (op == "any") {
                    val each = x.getJSONArray("any").objects().map { it.getJSONObject("is").let { i -> val k = i.keys().asSequence().single(); k to i.get(k).toString() } }
                    when (each.map { it.first }.distinct().single()) { "genre" -> r = r.copy(genres = each.map { it.second }); "library_id" -> r = r.copy(libraries = each.map { it.second }); else -> return null }
                    continue
                }
                val f = x.getJSONObject(op); val k = f.keys().asSequence().single()
                r = when ("$op $k") {
                    "contains artist" -> r.copy(artist = f.getString(k))
                    "inTheRange year" -> f.getJSONArray(k).let { a -> r.copy(from = a.getInt(0).let { if (it <= 1) 0 else it }, to = a.getInt(1).let { if (it >= 9999) 0 else it }) }
                    "is loved" -> if (f.getBoolean(k)) r.copy(loved = true) else return null
                    "gt rating" -> r.copy(stars = f.getInt(k) + 1)
                    "is playcount" -> if (f.getInt(k) == 0) r.copy(plays = -1) else return null
                    "gt playcount" -> r.copy(plays = f.getInt(k) + 1)
                    "notInTheLast lastplayed" -> r.copy(rested = f.getInt(k))
                    "inTheLast lastplayed" -> r.copy(recent = f.getInt(k))
                    "inTheLast dateadded" -> r.copy(added = f.getInt(k))
                    "gt bitdepth" -> if (f.getInt(k) == 16) r.copy(hiRes = true) else return null
                    "gt duration" -> r
                    else -> return null
                }
            }
            r
        }.getOrNull()
    }
}

object Smart {
    val sorts = listOf(
        "random" to "Shuffled", "-playcount" to "Most played first", "lastplayed" to "Longest since played first", "-dateadded" to "Newest additions first",
        "-rating" to "Highest rated first", "-year" to "Newest music first", "year" to "Oldest music first", "title" to "By title",
    )
    /** Ready-made ones to start from. */
    val ideas = listOf(
        "Never played" to SmartRules(plays = -1), "Forgotten favourites" to SmartRules(loved = true, rested = 180), "Top rated" to SmartRules(stars = 4),
        "Fresh in" to SmartRules(added = 30, sort = "-dateadded"), "On repeat" to SmartRules(recent = 30, sort = "-playcount", limit = 50), "Hi-res shuffle" to SmartRules(hiRes = true),
    )
    /** 180 -> "6 months" */
    fun span(days: Int): String { val (n, w) = if (days % 365 == 0) days / 365 to "year" else if (days % 30 == 0) days / 30 to "month" else if (days % 7 == 0) days / 7 to "week" else days to "day"; return if (n == 1) w else "$n ${w}s" }
    /** After one has been made or changed, every list of playlists needs another look. */
    fun changed(id: String) { listOf("playlists", "smart", "playlist:$id").forEach { pageCache.remove(it) } }
}

/** Choosing what goes in. "id" is null for a new one. */
@Composable
fun SmartScreen(id: String?, title: String, nav: Nav) {
    val api = Session.api ?: return
    if (id == null) { SmartEditor(null, "", SmartRules(), nav); return }
    val l = load("smart") { api.smartPlaylists() }
    if (l.value == null) { Column { TopBar(title, nav); Loaded(l) {} }; return }
    val r = l.value?.get(id)
    if (r == null) Column { TopBar(title, nav); Note("These rules were made in another app and use things Matazonic can't show, so it leaves them alone.") } else SmartEditor(id, title, r, nav)
}

@Composable
private fun SmartEditor(id: String?, title: String, start: SmartRules, nav: Nav) = Column(Modifier.fillMaxSize().imePadding()) {
    val api = Session.api ?: return
    var name by remember { mutableStateOf(title) }
    var r by remember { mutableStateOf(start) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pick by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val genres = load("genres") { api.genres() }.value.orEmpty()
    val libs = load("libs") { api.libraries() }.value.orEmpty()
    TopBar(if (id == null) "New smart playlist" else "Edit rules", nav)
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 20.dp)) {
        Txt("It fills itself and stays up to date, on every device. A song has to match everything you choose.", 14.sp, color = Muted, lines = 3, modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp))
        Box(Modifier.padding(horizontal = 16.dp)) { Field("Name", name) { name = it.take(80) } }
        if (id == null) {
            Txt("Start from an idea", 14.sp, 700, Muted, Modifier.padding(start = 18.dp, top = 16.dp, bottom = 6.dp))
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Smart.ideas.chunked(2).forEach { two -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { two.forEach { (n, x) ->
                    Box(Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(18.dp)).background(if (r == x) Accent else PanelHi.half()).clickable { if (name.isBlank() || Smart.ideas.any { it.first == name }) name = n; r = x }.padding(horizontal = 14.dp), contentAlignment = Alignment.CenterStart) { Txt(n, 14.sp, 700, if (r == x) Look.onAccent else Ink) }
                } } }
            }
        }
        Section("Music") {
            LinkRow("Genres", end = if (r.genres.isEmpty()) "Any" else if (r.genres.size == 1) r.genres[0] else "${r.genres.size} chosen") { pick = "genres" }
            if (libs.size > 1) LinkRow("Libraries", end = if (r.libraries.isEmpty()) "All" else libs.filter { it.id in r.libraries }.let { if (it.size == 1) it[0].name else "${r.libraries.size} chosen" }) { pick = "libs" }
            Box(Modifier.padding(vertical = 6.dp)) { Field("Artist", r.artist, "Any artist") { r = r.copy(artist = it) } }
            Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                fun year(t: String) = t.filter(Char::isDigit).take(4).toIntOrNull() ?: 0
                Box(Modifier.weight(1f)) { Field("From year", if (r.from > 0) "${r.from}" else "", "Any", type = androidx.compose.ui.text.input.KeyboardType.Number) { r = r.copy(from = year(it)) } }
                Box(Modifier.weight(1f)) { Field("To year", if (r.to > 0) "${r.to}" else "", "Any", type = androidx.compose.ui.text.input.KeyboardType.Number) { r = r.copy(to = year(it)) } }
            }
            Toggle("Hi-res only", r.hiRes, "24-bit songs") { r = r.copy(hiRes = it) }
        }
        fun times(vararg d: Int, any: String = "Don't mind") = listOf(0 to any) + d.map { it to Smart.span(it).let { s -> if (s[0].isDigit()) s else "1 $s" } }
        Section("Your listening") {
            Toggle("Only favourites", r.loved, "Songs you've given a heart") { r = r.copy(loved = it) }
            Choice("Stars", r.stars, listOf(0 to "Don't mind", 5 to "5 stars", 4 to "4 and up", 3 to "3 and up", 2 to "2 and up", 1 to "Any rating")) { r = r.copy(stars = it) }
            Choice("Plays", r.plays, listOf(0 to "Don't mind", -1 to "Never played", 1 to "At least once", 3 to "3 or more", 5 to "5 or more", 10 to "10 or more", 25 to "25 or more")) { r = r.copy(plays = it, recent = if (it < 0) 0 else r.recent) }
            Choice("Not played for", r.rested, times(7, 30, 90, 180, 365, 730)) { r = r.copy(rested = it) }
            Choice("Played in the last", r.recent, times(7, 30, 90, 180, 365)) { r = r.copy(recent = it, plays = if (it > 0) r.plays.coerceAtLeast(0) else r.plays) }
            Choice("Added in the last", r.added, times(7, 14, 30, 90, 180, 365)) { r = r.copy(added = it) }
        }
        Section("The list") {
            Choice("Order", r.sort, Smart.sorts, if (r.sort == "random") "A different mix each time you open it" else null) { r = r.copy(sort = it) }
            Choice("How many songs", r.limit, (listOf(25, 50, 100, 200, 500) + r.limit).distinct().sorted().map { it to if (it == 0) "No limit" else "$it" }) { r = r.copy(limit = it) }
        }
        Txt(r.words(libs), 14.sp, 600, Hl, Modifier.padding(horizontal = 18.dp, vertical = 12.dp), lines = 5)
        error?.let { Txt(it, 14.sp, 600, Accent2, Modifier.padding(horizontal = 18.dp), 4) }
    }
    BigButton(if (busy) "Saving…" else if (id == null) "Create" else "Save", Modifier.padding(16.dp).fillMaxWidth(), enabled = !busy && name.isNotBlank()) {
        if (r.from > 0 && r.to in 1 until r.from) { error = "The first year is after the last one"; return@BigButton }
        busy = true; error = null
        scope.launch {
            try { val made = api.saveSmart(id, name.trim(), r); Smart.changed(made); nav.back(); if (id != null) nav.back(); nav.go(Page.PlaylistPage(made, name.trim())) } catch (e: Exception) { error = friendly(e) }
            busy = false
        }
    }
    if (pick == "genres") Several("Genres", genres.map { it.name to it.name }, r.genres, { pick = "" }) { r = r.copy(genres = it) }
    if (pick == "libs") Several("Libraries", libs.map { it.id to it.name }, r.libraries, { pick = "" }) { r = r.copy(libraries = it) }
}

/** Ticking any number of things in a list. */
@Composable
internal fun Several(title: String, all: List<Pair<String, String>>, chosen: List<String>, close: () -> Unit, change: (List<String>) -> Unit) = Sheet(close) {
    Row(Modifier.padding(horizontal = 22.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) { Txt(title, 20.sp, 800, modifier = Modifier.weight(1f)); if (chosen.isNotEmpty()) Txt("Clear", 15.sp, 700, Hl, Modifier.clip(RoundedCornerShape(10.dp)).clickable { change(emptyList()) }.padding(10.dp)) }
    var find by remember { mutableStateOf("") }
    if (all.size > 20) Box(Modifier.padding(horizontal = 22.dp, vertical = 4.dp)) { Field("Find", find) { find = it } }
    // Chosen ones start at the top, but don't jump about while you're ticking.
    val order = remember(all.size) { all.sortedBy { it.first !in chosen } }
    LazyColumn(Modifier.heightIn(max = 420.dp)) { items(order.filter { it.second.contains(find.trim(), true) }, key = { it.first }) { (k, n) -> SheetRow(null, n, k in chosen) { change(if (k in chosen) chosen - k else chosen + k) } } }
    BigButton("Done", Modifier.padding(horizontal = 22.dp, vertical = 10.dp).fillMaxWidth(), onClick = close)
}
