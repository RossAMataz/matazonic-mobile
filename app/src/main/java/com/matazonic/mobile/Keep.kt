package com.matazonic.mobile

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** About how big a song is once it's on the phone. */
fun sizeOf(s: Song, quality: Int): Long = (if (quality > 0 && (s.suffix != "mp3" || s.bitRate == 0 || s.bitRate > quality)) quality else s.bitRate.takeIf { it > 0 } ?: if (s.suffix == "mp3") 320 else 1000) * 125L * s.duration.coerceAtLeast(1)

/** As many as fit, in order. A song that's too big for the space left doesn't stop smaller ones after it. */
fun fitting(songs: List<Song>, room: Long, quality: Int): List<Song> { var left = room; return songs.filter { s -> val z = sizeOf(s, quality); (z <= left).also { if (it) left -= z } } }

/**
 * Smart downloads: keeps your favourites, most played and chosen playlists on the phone by itself, and lets go of what's no longer
 * wanted. Anything you downloaded yourself is never touched.
 */
object Keep {
    private val file get() = File(Session.app.filesDir, "kept.json")
    /** What this put on the phone, and what you've since told it you don't want. */
    var songs: Set<String> = emptySet(); private set
    var books: Set<String> = emptySet(); private set
    private var unwanted: Set<String> = emptySet()
    var busy by mutableStateOf(false); private set
    var problem by mutableStateOf<String?>(null); private set
    private val one = Mutex()

    val music: Boolean get() = Session.prefs.run { keepFavourites || keepTop > 0 || keepNew > 0 || keepLists.isNotEmpty() }
    val on: Boolean get() = music || Session.prefs.keepBooks

    fun load() {
        fun JSONObject.set(k: String) = optJSONArray(k)?.let { a -> (0 until a.length()).map(a::getString).toSet() } ?: emptySet()
        val o = runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())
        songs = o.set("songs"); books = o.set("books"); unwanted = o.set("unwanted")
    }
    private fun save() { runCatching { file.writeText(JSONObject().put("songs", JSONArray(songs)).put("books", JSONArray(books)).put("unwanted", JSONArray(unwanted)).toString()) } }

    /** You asked for these yourself, so they're yours now and stay put. */
    fun mine(ids: Collection<String>) { val s = ids.toSet(); if (songs.any(s::contains) || unwanted.any(s::contains)) { songs = songs - s; unwanted = unwanted - s; save() } }
    /** You took these off the phone, so they aren't fetched again. */
    fun dropped(ids: Collection<String>) { val s = ids.filter { it in songs }; if (s.isNotEmpty()) { songs = songs - s.toSet(); unwanted = unwanted + s; save() } }
    fun droppedBook(key: String) { if (key in books) { books = books - key; unwanted = unwanted + key; save() } }
    /** Everything was cleared, so it shouldn't all come straight back. */
    fun off() { Session.prefs.apply { keepFavourites = false; keepTop = 0; keepNew = 0; keepLists = emptyMap() }; songs = emptySet(); save() }
    fun forget() { off(); Session.prefs.keepBooks = false; books = emptySet(); unwanted = emptySet(); save() }

    /** Works out what should be here, fetches what's missing and lets go of the rest. If the server can't answer, nothing changes. */
    suspend fun sync(): Boolean = one.withLock {
        val api = Session.api; val p = Session.prefs
        if (Session.offline || (api == null && !p.booksOn)) return false
        busy = true; problem = null
        try {
            if (api != null && (music || songs.isNotEmpty())) {
                val want = LinkedHashMap<String, Song>()
                fun add(l: List<Song>) = l.forEach { if (it.id !in unwanted) want.putIfAbsent(it.id, it) }
                if (p.keepFavourites) add(api.starredSongs())
                p.keepLists.keys.forEach { id ->
                    try { add(api.playlist(id).second) } catch (e: SubsonicException) { if (e.message?.contains("not found", true) == true) p.keepLists -= id else throw e }
                }
                if (p.keepTop > 0) add(api.topSongs(p.keepTop).map { it.song })
                if (p.keepNew > 0) Music(api) { p.libraries }.albums("newest", p.keepNew).forEach { add(api.album(it.id).second) }
                withContext(Dispatchers.Main) {
                    // Your own downloads are already here and don't use up the allowance.
                    val others = want.values.filter { it.id in songs || !(Downloads.has(it.id) || Downloads.waiting.any { w -> w.id == it.id }) }
                    val free = Session.app.filesDir.usableSpace - 1_000_000_000L + songs.sumOf { Downloads.file(it)?.length() ?: 0L }
                    val room = if (p.keepMb > 0) minOf(p.keepMb * 1_000_000L, free) else free
                    val keep = fitting(others, room, p.downloadQuality)
                    val ids = keep.map { it.id }.toSet()
                    val playing = Player.current?.id
                    val gone = songs.filter { it !in ids && it != playing }
                    songs = ids + songs.filter { it == playing }
                    save()
                    if (gone.isNotEmpty()) Downloads.remove(gone, byHand = false)
                    val new = keep.filter { s -> !Downloads.has(s.id) && Downloads.waiting.none { it.id == s.id } }
                    if (new.isNotEmpty()) Downloads.add(new, quiet = true, byHand = false)
                }
            }
            if (p.booksOn && (p.keepBooks || books.isNotEmpty())) {
                val going = if (p.keepBooks) Books.inProgress().filter { !it.podcast }.take(3) else emptyList()
                withContext(Dispatchers.Main) {
                    val keys = going.map { it.id }.toSet()
                    val gone = books.filter { it !in keys && Books.now?.id != it }
                    books = books - gone.toSet() + keys.filter { it !in SavedBooks.all && it !in unwanted }
                    save()
                    gone.forEach { SavedBooks.remove(it, byHand = false) }
                    going.filter { it.id in books }.forEach { SavedBooks.add(it.id, null, it.title, quiet = true) }
                }
            }
            p.keepAt = System.currentTimeMillis()
            true
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { android.util.Log.w("Matazonic", "Smart downloads", e); problem = friendly(e); false } finally { busy = false }
    }

    private fun net() = Constraints.Builder().setRequiredNetworkType(if (Session.prefs.downloadOnWifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).build()

    /** A look twice a day, and one soon after a choice changes. */
    fun schedule(soon: Boolean = false) {
        val w = WorkManager.getInstance(Session.app)
        if (!on && songs.isEmpty() && books.isEmpty()) { w.cancelUniqueWork("keep"); return }
        w.enqueueUniquePeriodicWork("keep", ExistingPeriodicWorkPolicy.UPDATE, PeriodicWorkRequestBuilder<KeepWorker>(12, TimeUnit.HOURS).setConstraints(net()).setInitialDelay(6, TimeUnit.HOURS).build())
        if (soon || System.currentTimeMillis() - Session.prefs.keepAt > 6 * 3_600_000L) w.enqueueUniqueWork("keep-now", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<KeepWorker>().setConstraints(net()).setInitialDelay(if (soon) 5 else 0, TimeUnit.SECONDS).build())
    }
}

class KeepWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result { Session.ready(applicationContext); return if (Keep.sync() || runAttemptCount >= 3) Result.success() else Result.retry() }
}
