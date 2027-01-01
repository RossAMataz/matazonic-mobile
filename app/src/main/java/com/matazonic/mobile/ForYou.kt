package com.matazonic.mobile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.time.Instant
import kotlin.math.pow

/** One thing in "Picked for you", with the reason it's there. */
sealed interface Suggestion {
    val why: String
    /** The songs you keep going back to. */
    data class OnRepeat(val songs: List<Song>, override val why: String) : Suggestion
    /** Someone you've been playing, mixed with others like them. */
    data class Mix(val artist: Artist, override val why: String) : Suggestion
    /** Someone you haven't been playing, who goes with someone you have. */
    data class Meet(val artist: Artist, override val why: String) : Suggestion
    /** An album you've never played, by someone you have. */
    data class Unheard(val album: Album, override val why: String) : Suggestion
}

/** The artists you've been playing, the ones you've played most and latest first. Last week counts for about twice as much as three weeks ago. */
fun lately(plays: List<SongStat>, now: Instant, days: Int = 60): List<Artist> = plays
    .filter { it.playCount > 0 && it.song.artistId.isNotBlank() && !it.song.artist.equals("Various Artists", true) }
    .mapNotNull { p -> daysSince(p.playDate, now)?.takeIf { it <= days }?.let { p to minOf(p.playCount, 10) * 0.5.pow(it / 14.0) } }
    .groupBy { it.first.song.artistId }.entries.sortedByDescending { e -> e.value.sumOf { it.second } }
    .map { (id, l) -> Artist(id, l.first().first.song.artist, "ar-" + id.removePrefix("ar-"), 0) }

/** One from each list in turn, so the row isn't all of one sort. */
internal fun <T> turns(lists: List<List<T>>): List<T> = (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { i -> lists.mapNotNull { it.getOrNull(i) } }

private suspend fun <T> orNone(f: suspend () -> List<T>): List<T> = try { f() } catch (e: CancellationException) { throw e } catch (e: Exception) { android.util.Log.w("Matazonic", "Picked for you", e); emptyList() }

/** What to put in front of you, going by what you've had on lately. Empty until something's been played. */
suspend fun Music.pickedForYou(now: Instant = Instant.now()): List<Suggestion> = coroutineScope {
    val plays = lastPlayed(300)
    val mine = lately(plays, now)
    if (mine.isEmpty()) return@coroutineScope emptyList()
    val loved = plays.filter { it.playCount > 1 && (daysSince(it.playDate, now) ?: 999) <= 30 }.sortedByDescending { it.playCount }.take(30).map { it.song }
    val repeat = if (loved.size >= 8) listOf(Suggestion.OnRepeat(loved, "What you keep going back to")) else emptyList()
    val known = mine.map { it.id }.toSet()
    val top = mine.take(4)
    val meet = top.map { a -> async { orNone { api.artistInfo(a.id).similar.filter { it.id !in known }.take(3).map { Suggestion.Meet(it, "Goes with ${a.name}") } } } }.awaitAll()
    val met = turns(meet).distinctBy { it.artist.id }.take(4)
    // Without Last.fm the server can't say who's alike, so it's albums of theirs you've yet to play instead.
    val unheard = if (met.size >= 2) emptyList() else turns(top.take(3).map { a -> async { orNone { api.artist(a.id).second.filter { it.playCount == 0 }.shuffled().take(2).map { Suggestion.Unheard(it, "You haven't played this yet") } } } }.awaitAll()).distinctBy { it.album.id }.take(4)
    repeat + turns(listOf(top.map { Suggestion.Mix(it, "You've been playing them") }, met + unheard))
}

@Composable
fun ForYouRow(title: String, music: Music, sel: String, w: Dp, nav: Nav) {
    // A new look every hour, so it keeps up with what you play.
    val picks = load("row:${Kind.ForYou}:${System.currentTimeMillis() / 3_600_000}:$sel") { music.pickedForYou() }.value.orEmpty()
    if (picks.isEmpty()) return
    RowHead(title)
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        items(picks, key = { when (it) { is Suggestion.OnRepeat -> "repeat"; is Suggestion.Mix -> "mix${it.artist.id}"; is Suggestion.Meet -> "meet${it.artist.id}"; is Suggestion.Unheard -> "al${it.album.id}" } }) { p ->
            when (p) {
                is Suggestion.OnRepeat -> CoverCard(R.drawable.mix_nownum, "On repeat", p.why, w) { Player.play(p.songs, shuffle = true) }
                is Suggestion.Mix -> CoverCard(music.api.coverUrl(p.artist.coverArt), "${p.artist.name} mix", p.why, w) { Player.playFrom(message = "Mixing ${p.artist.name}…", chosen = true) { it.artistRadio(p.artist) } }
                is Suggestion.Meet -> CoverCard(music.api.coverUrl(p.artist.coverArt ?: p.artist.id), p.artist.name, p.why, w, round = true) { nav.go(Page.ArtistPage(p.artist.id, p.artist.name)) }
                is Suggestion.Unheard -> CoverCard(music.api.coverUrl(p.album.coverArt), p.album.name, p.why, w, onLong = { albumMenu = p.album }, badge = albumBadge(p.album)) { nav.go(Page.AlbumPage(p.album.id, p.album.name)) }
            }
        }
    }
}
