package com.matazonic.mobile

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import coil.imageLoader
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** An album on the phone: all of it, or just the songs you saved. */
data class SavedAlbum(val key: String, val name: String, val artist: String, val songs: List<Song>)

/** Songs kept on the phone (the original files), so they play without a connection. */
object Downloads {
    private val dir get() = File(Session.app.filesDir, "music").apply { mkdirs() }
    private val index get() = File(Session.app.filesDir, "downloads.json")

    /** Finished downloads by song id, oldest first. */
    val done = mutableStateMapOf<String, Song>()
    /** Still to fetch. */
    val waiting = mutableStateListOf<Song>()

    fun load() {
        val o = runCatching { JSONObject(index.readText()) }.getOrNull() ?: return
        (o.optJSONArray("done") ?: JSONArray()).objects().map(Song::fromJson).forEach { if (fileFor(it).exists()) done[it.id] = it }
        waiting.addAll((o.optJSONArray("waiting") ?: JSONArray()).objects().map(Song::fromJson).filter { it.id !in done })
        if (waiting.isNotEmpty()) start()
    }

    @Synchronized
    private fun save() {
        val o = JSONObject().put("done", JSONArray(done.values.map { it.toJson() })).put("waiting", JSONArray(waiting.map { it.toJson() }))
        val tmp = File(index.path + ".tmp")
        runCatching { tmp.writeText(o.toString()); tmp.renameTo(index) }
    }

    private fun safe(id: String) = id.replace(Regex("[^A-Za-z0-9_-]"), "_")
    private fun fileFor(s: Song) = File(dir, safe(s.id) + "." + s.suffix.replace(Regex("[^A-Za-z0-9]"), "").ifBlank { "audio" })

    /** Finished downloads grouped by album, in track order. */
    fun albums(): List<SavedAlbum> = done.values.groupBy { it.albumId.ifBlank { it.album } }
        .map { (k, v) -> SavedAlbum(k, v[0].album.ifBlank { "Other songs" }, v.map { it.artist }.distinct().singleOrNull() ?: "Various artists", v.sortedWith(albumOrder)) }.sortedBy { it.name.lowercase() }
    fun album(key: String): SavedAlbum? = albums().firstOrNull { it.key == key }
    /** Songs saved before the app knew about discs: ask the server once, for albums where track numbers repeat. */
    fun findDiscs() {
        val api = Session.api ?: return
        if (Session.offline) return
        val mixed = albums().filter { a -> a.songs.any { it.disc == 0 && it.albumId.isNotBlank() } && a.songs.groupBy { it.track }.any { it.value.size > 1 } }
        if (mixed.isNotEmpty()) MainScope().launch {
            mixed.forEach { a ->
                val discs = runCatching { api.album(a.songs[0].albumId).second.associate { it.id to it.disc.coerceAtLeast(1) } }.getOrNull() ?: return@forEach
                a.songs.forEach { s -> val d = discs[s.id]; if (d != null) done[s.id]?.let { done[s.id] = it.copy(disc = d) } }
            }
            save()
        }
    }
    /** Keeps the heart right on a saved song. */
    fun star(id: String, on: Boolean) { done[id]?.let { done[id] = it.copy(starred = on); save() } }

    fun has(id: String) = id in done
    fun file(id: String): File? = done[id]?.let(::fileFor)?.takeIf { it.exists() }
    fun size(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L

    fun add(list: List<Song>, quiet: Boolean = false, byHand: Boolean = true) {
        if (byHand) Keep.mine(list.map { it.id })
        val new = list.filter { s -> s.id !in done && waiting.none { it.id == s.id } }
        if (new.isEmpty()) { if (!quiet) Player.toast = "Already on this phone"; return }
        // A smaller download is an MP3, whatever the original was.
        val q = Session.prefs.downloadQuality
        waiting.addAll(new.map { if (q > 0 && (it.suffix != "mp3" || it.bitRate > q)) it.copy(suffix = "mp3", bitRate = q, bitDepth = 0, samplingRate = 0, converted = true) else it })
        save(); start()
        if (quiet) return
        val what = new.singleOrNull()?.title ?: "${new.size} songs"
        Player.toast = if (Session.prefs.downloadOnWifiOnly && Session.metered()) "$what will download on Wi-Fi" else "Downloading $what"
    }

    fun remove(ids: Collection<String>, byHand: Boolean = true) {
        if (byHand) Keep.dropped(ids)
        ids.forEach { id -> done.remove(id)?.let { fileFor(it).delete() } }
        waiting.removeAll { it.id in ids }
        save()
    }

    fun clear() {
        WorkManager.getInstance(Session.app).cancelUniqueWork("downloads")
        done.clear(); waiting.clear(); Keep.off()
        dir.deleteRecursively(); index.delete()
    }

    fun start() {
        val net = if (Session.prefs.downloadOnWifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
        WorkManager.getInstance(Session.app).enqueueUniqueWork(
            "downloads", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<DownloadWorker>().setConstraints(Constraints.Builder().setRequiredNetworkType(net).build()).build(),
        )
    }

    /** Fetches one song. The part-file is only renamed once it's complete. */
    fun fetch(api: Subsonic, s: Song, stopped: () -> Boolean) {
        val part = File(dir, safe(s.id) + ".part")
        Subsonic.http.newCall(Request.Builder().url(if (s.converted) api.streamUrl(s.id, s.bitRate) else api.downloadUrl(s.id)).build()).execute().use { r ->
            if (!r.isSuccessful) throw SubsonicException("Server replied ${r.code}")
            val body = r.body ?: throw IOException("Empty")
            val type = body.contentType()?.toString().orEmpty()
            if (type.contains("json") || type.contains("xml")) throw SubsonicException("Downloads aren't allowed for this login")
            body.byteStream().use { i ->
                part.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (stopped()) { part.delete(); throw IOException("Stopped") }
                        val n = i.read(buf); if (n < 0) break
                        o.write(buf, 0, n)
                    }
                }
            }
        }
        if (!part.renameTo(fileFor(s))) throw IOException("Couldn't save the file")
    }

    fun finished(s: Song) { waiting.removeAll { it.id == s.id }; done[s.id] = s; save() }
    fun failed(s: Song) { waiting.removeAll { it.id == s.id }; save() }
}

/** Works through the download list; Android restarts it if the connection drops. */
class DownloadWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        val api = Session.api ?: return Result.failure()
        while (true) {
            val s = withContext(Dispatchers.Main) { Downloads.waiting.firstOrNull() } ?: return Result.success()
            try {
                withContext(Dispatchers.IO) {
                    val job = this
                    Downloads.fetch(api, s) { !job.isActive }
                }
                // Keep its artwork for offline use too.
                listOf(400, 800).forEach { z -> api.coverUrl(s.coverArt, z)?.let { applicationContext.imageLoader.enqueue(ImageRequest.Builder(applicationContext).data(it).build()) } }
                withContext(Dispatchers.Main) { if (Downloads.waiting.any { it.id == s.id }) Downloads.finished(s) }
            } catch (e: SubsonicException) {
                withContext(Dispatchers.Main) { Downloads.failed(s); Player.toast = "Couldn't download ${s.title}. ${e.message}" }
            } catch (e: IOException) {
                return Result.retry()
            }
        }
    }
}
