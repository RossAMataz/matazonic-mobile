package com.matazonic.mobile

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Songs the app chose for you, in a radio or when a queue ran out, change as you skip and heart. Anything you put in the queue
 * yourself is never touched.
 */
object Flow {
    private val scope = MainScope()
    private val mine = HashSet<String>()
    private val liked = ArrayDeque<Song>()
    private val passed = ArrayDeque<Song>()
    private var job: Job? = null

    /** You've started something new. */
    fun fresh() { job?.cancel(); mine.clear(); liked.clear(); passed.clear() }
    fun chose(list: List<Song>) { list.forEach { mine += it.id } }
    fun chosen(id: String) = id in mine

    fun finished(s: Song) { if (mine.isEmpty()) return; liked.remove(s); liked.addLast(s); if (liked.size > 8) liked.removeFirst() }
    fun loved(s: Song) { if (mine.isEmpty()) return; finished(s); change(s) }
    fun skipped(s: Song) { if (mine.isEmpty()) return; liked.remove(s); passed.addLast(s); if (passed.size > 8) passed.removeFirst(); change(s) }

    /** What to put in next: songs near the ones you've enjoyed, and away from the ones you've skipped. */
    suspend fun more(api: Subsonic, seed: Song, have: Set<String>, count: Int): List<Song> {
        val like = liked.takeLast(4).ifEmpty { listOf(seed) }; val not = passed.takeLast(3)
        val got = if (Muse.on && (like.size > 1 || not.isNotEmpty())) try { Muse.blend(like.map { it.id }, not.map { it.id }, count * 2) } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() } else emptyList()
        return weed((if (got.size >= 5) got else api.songRadio(like.last(), count * 2)).filter { it.id !in have }, passed, liked).take(count)
    }

    /** Leaves out anyone you've skipped twice, and a kind of music you've skipped three times, unless you've also enjoyed some of it. */
    fun weed(list: List<Song>, passed: Collection<Song>, liked: Collection<Song>): List<Song> {
        val okArtists = liked.map { it.artist.lowercase() }.toSet(); val okKinds = liked.map { it.genre.lowercase() }.toSet()
        val noArtists = passed.groupingBy { it.artist.lowercase() }.eachCount().filter { it.value >= 2 }.keys - okArtists
        val noKinds = passed.filter { it.genre.isNotBlank() }.groupingBy { it.genre.lowercase() }.eachCount().filter { it.value >= 3 }.keys - okKinds
        val gone = passed.map { it.id }.toSet()
        return list.filter { it.id !in gone && it.artist.lowercase() !in noArtists && it.genre.lowercase() !in noKinds }
    }

    private fun change(because: Song) {
        if (!Session.prefs.smartQueue || Session.offline) return
        job?.cancel()
        // Someone skipping several in a row only needs the queue sorting out once.
        job = scope.launch {
            delay(1500)
            val api = Session.api ?: return@launch
            val coming = Player.coming()?.takeIf { it.isNotEmpty() } ?: return@launch
            val new = if (Muse.on) try { more(api, because, coming.toSet() + Player.gone(), coming.size.coerceIn(10, 30)) } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() } else emptyList()
            // Without AudioMuse there's nothing better to put in, so it only takes out what you're clearly not after.
            val keep = if (new.size >= 5) new else weed(coming.mapNotNull(Player::song), passed, liked)
            if (keep.map { it.id } == coming || keep.isEmpty()) return@launch
            chose(keep); Player.swapComing(keep)
            Player.toast = "Changing what's coming up"
        }
    }
}
