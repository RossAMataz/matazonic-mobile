package com.matazonic.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate

/** An artist or album with how many times it was played. */
data class Tally(val name: String, val sub: String, val art: String?, val plays: Int)

class MusicYear(
    val year: Int, val seconds: Double, val plays: Int, val songs: List<SongStat>, val artists: List<Tally>, val artistCount: Int, val albums: List<Tally>, val genres: List<Pair<String, Int>>, val decade: Int?,
    /** False while songs you also played in earlier years bring those plays with them. */
    val exact: Boolean,
) { val empty get() = songs.size < 3 }

/**
 * Puts a year of music together. The server only knows how often each song has been played in total and when it was last played, so
 * the counts from the end of the year before are taken off when they're known.
 */
fun musicYear(year: Int, all: List<SongStat>, before: Map<String, Int>?): MusicYear {
    val mine = all.filter { it.playDate.startsWith("$year") }.map { it.copy(playCount = it.playCount - (before?.get(it.song.id) ?: 0)) }.filter { it.playCount > 0 }.sortedByDescending { it.playCount }
    fun <K> tally(by: (Song) -> K, make: (List<SongStat>, Int) -> Tally) = mine.groupBy { by(it.song) }.map { (_, l) -> make(l, l.sumOf { it.playCount }) }.sortedByDescending { it.plays }
    val artists = tally({ it.artist }) { l, n -> l[0].song.let { s -> Tally(s.artist, if (l.size == 1) "1 song" else "${l.size} songs", if (s.artistId.isNotBlank()) "ar-${s.artistId}" else s.coverArt, n) } }.filter { it.name.isNotBlank() }
    val albums = tally({ it.albumId.ifBlank { it.album } }) { l, n -> Tally(l[0].song.album, l.map { it.song.artist }.distinct().let { if (it.size > 2) "Various artists" else it.joinToString(" & ") }, l[0].song.coverArt, n) }.filter { it.name.isNotBlank() }
    return MusicYear(
        year, mine.sumOf { it.playCount.toDouble() * it.song.duration }, mine.sumOf { it.playCount }, mine, artists.take(5), artists.size, albums.take(5),
        mine.filter { it.song.genre.isNotBlank() }.groupBy { it.song.genre }.map { (g, l) -> g to l.sumOf { it.playCount } }.sortedByDescending { it.second }.take(3),
        mine.filter { it.song.year > 1900 }.groupBy { it.song.year / 10 * 10 }.maxByOrNull { (_, l) -> l.sumOf { it.playCount } }?.key, before != null,
    )
}

/** Keeps each year's plays on the phone. Without this, playing an old song again in January would take it out of last year. */
object Years {
    private val dir get() = File(Session.app.filesDir, "years").apply { mkdirs() }
    private fun file(y: Int) = File(dir, "$y.json")
    private fun read(y: Int) = runCatching { JSONObject(file(y).readText()) }.getOrNull()?.takeIf { it.optString("user") == Session.prefs.user }

    fun counts(y: Int): Map<String, Int>? = read(y)?.optJSONObject("counts")?.let { o -> o.keys().asSequence().associateWith(o::getInt) }

    /** Everything played since the year began, newest first, a page at a time. */
    private suspend fun fetch(api: Subsonic, y: Int): List<SongStat> {
        val got = ArrayList<SongStat>()
        for (page in 0 until 20) {
            val l = api.songStats("playDate", "DESC", 500, from = page * 500)
            got += l.filter { it.playDate >= "$y" && it.playCount > 0 }
            if (l.size < 500 || l.last().playDate < "$y") break
        }
        return got.distinctBy { it.song.id }
    }

    suspend fun of(api: Subsonic, year: Int, today: LocalDate = LocalDate.now()): MusicYear = withContext(Dispatchers.IO) {
        val before = counts(year - 1)
        val saved = read(year)?.optJSONArray("plays")?.objects()?.map { SongStat(Song.fromJson(it.getJSONObject("song")), it.optInt("n"), it.optString("on")) }
        if (year < today.year && saved != null) return@withContext musicYear(year, saved, before)
        val now = fetch(api, year)
        if (year == today.year) note(api, year, now)
        musicYear(year, now, before)
    }

    private suspend fun note(api: Subsonic, year: Int, plays: List<SongStat>) {
        // Totals for every song that has ever been played, to take off next year's.
        val counts = JSONObject()
        for (page in 0 until 20) { val l = api.songStats("playCount", "DESC", 500, from = page * 500); l.forEach { if (it.playCount > 0) counts.put(it.song.id, it.playCount) }; if (l.size < 500 || l.last().playCount == 0) break }
        val o = JSONObject().put("user", Session.prefs.user).put("at", System.currentTimeMillis()).put("counts", counts)
            .put("plays", JSONArray(plays.map { JSONObject().put("song", it.song.toJson()).put("n", it.playCount).put("on", it.playDate) }))
        val tmp = File(dir, "$year.tmp"); runCatching { tmp.writeText(o.toString()); tmp.renameTo(file(year)) }
    }

    /** Now and then while the app is open on Wi-Fi: weekly, and daily in December. */
    fun keepUp(today: LocalDate = LocalDate.now()) {
        val api = Session.api ?: return
        if (Session.offline || Session.metered()) return
        MainScope().launch(Dispatchers.IO) {
            val age = System.currentTimeMillis() - file(today.year).let { if (read(today.year) == null) 0L else it.lastModified() }
            if (age > (if (today.monthValue == 12) 1 else 7) * 86_400_000L) runCatching { note(api, today.year, fetch(api, today.year)) }
        }
    }
    fun forget() { dir.deleteRecursively() }
}

/** The home row. */
@Composable
fun MusicYearRow(nav: Nav) { val y = reviewYear(); Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) { ReviewTile("My $y in music", "Top songs, artists and albums", Modifier.weight(1f)) { nav.musicReview = y } } }

private fun plays(n: Int) = if (n == 1) "1 play" else "%,d plays".format(n)

/** Only the pages there's something to say on. */
internal fun musicCards(r: MusicYear): List<ReviewCard> = buildList {
    val api = Session.api
    fun art(id: String?, size: Int = 300) = api?.coverUrl(id, size)
    if (r.empty) { add(ReviewCard("empty") { Sun(170.dp); Big("Nothing yet for ${r.year}", 28); Small("Play some music and your year will start filling up here.") }); return@buildList }
    val covers = r.albums.mapNotNull { art(it.art) }
    add(ReviewCard("intro") { Covers(covers); Small("Matazonic presents"); Big("Your ${r.year}\nin music", 44) })
    add(ReviewCard("time") {
        Sun(170.dp); Small("You listened for"); Big("%,d minutes".format((r.seconds / 60).toLong()), 42)
        if (r.seconds >= 86400) Small("That's ${"%.1f".format(r.seconds / 86400).removeSuffix(".0")} full days of music.") else Small("That's ${hours(r.seconds)} of music.")
        Small("${"%,d".format(r.songs.size)} different songs by ${"%,d".format(r.artistCount)} artists.")
        if (!r.exact) Small("Songs you already played before ${r.year} count those plays too.")
    })
    r.songs.first().let { s -> add(ReviewCard("song") { Small("Your song of the year"); Spacer(Modifier.height(14.dp)); Cover(art(s.song.coverArt, 800), 230.dp, 24.dp); Big(s.song.title, 28); Small("${s.song.artist} · ${plays(s.playCount)}") }) }
    add(ReviewCard("songs") { Small("Your top songs"); Tops(r.songs.take(5).map { Tally(it.song.title, it.song.artist, it.song.coverArt, it.playCount) }) })
    add(ReviewCard("artists") { r.artists.firstOrNull()?.let { a -> Small("Your artist of the year"); Spacer(Modifier.height(10.dp)); Cover(art(a.art, 800), 170.dp, 85.dp); Big(a.name, 30) }; Tops(r.artists.drop(1).take(4), round = true, from = 2) })
    if (r.albums.size > 1) add(ReviewCard("albums") { Small("Your top albums"); Tops(r.albums) })
    if (r.genres.isNotEmpty()) add(ReviewCard("genres") {
        Small("Your sound was"); Big(r.genres[0].first, 44)
        if (r.genres.size > 1) Small("with plenty of ${r.genres.drop(1).joinToString(" and ") { it.first }}.")
        r.decade?.let { Spacer(Modifier.height(24.dp)); Small("Your decade was the"); Big(if (it in 1920..1999) "${it % 100}s" else "${it}s", 40) }
    })
    add(ReviewCard("summary") {
        Wordmark(24.sp); Big("My ${r.year} in music", 32); Covers(covers, 84); Spacer(Modifier.height(10.dp))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(PanelHi.copy(alpha = PanelHi.alpha.coerceAtMost(0.85f))).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Line("Listened", "%,d minutes".format((r.seconds / 60).toLong())); Line("Top song", r.songs.first().song.title); r.artists.firstOrNull()?.let { Line("Top artist", it.name) }
            r.albums.firstOrNull()?.let { Line("Top album", it.name) }; r.genres.firstOrNull()?.let { Line("Top genre", it.first) }
        }
    })
}

@Composable
private fun Tops(list: List<Tally>, round: Boolean = false, from: Int = 1) = Column(Modifier.fillMaxWidth().padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    list.forEachIndexed { i, t ->
        val first = i + from == 1; val z = if (first) 72.dp else 52.dp
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt("${i + from}", if (first) 26.sp else 19.sp, 800, if (first) Hl else Ink, Modifier.width(34.dp))
            Cover(Session.api?.coverUrl(t.art, 300), z, if (round) z / 2 else 12.dp)
            Column(Modifier.weight(1f).padding(start = 14.dp)) { Txt(t.name, if (first) 19.sp else 16.sp, 800, lines = if (first) 2 else 1); Txt("${t.sub} · ${plays(t.plays)}", 13.sp, color = if (Look.palette.dark) Ink.copy(alpha = 0.8f) else Muted) }
        }
    }
}

/** The year's fifty most played songs, as a playlist you can keep. */
suspend fun saveYear(r: MusicYear) { Session.api!!.newPlaylist("My top songs of ${r.year}", r.songs.take(50).map { it.song.id }); pageCache.remove("playlists") }
