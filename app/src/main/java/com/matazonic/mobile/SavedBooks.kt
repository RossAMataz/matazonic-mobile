package com.matazonic.mobile

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/** One sound file of a book: where it is on the server, its name here, when it starts in the book (seconds) and its size. */
data class BookFile(val url: String, val name: String, val start: Double, val size: Long)

/** A book or podcast episode that's on the phone, or on its way. */
data class SavedBook(
    val id: String, val episodeId: String?, val title: String, val author: String, val podcast: String, val description: String, val narrator: String,
    val duration: Double, val chapters: List<Chapter>, val files: List<BookFile>, val done: Boolean = false,
    /** Genres, publisher and so on, for the book's page. */
    val about: String = "",
) {
    val key get() = placeKey(id, episodeId)
    val info: BookAbout get() = runCatching { BookAbout.of(JSONObject(about)) }.getOrDefault(BookAbout())
    val size get() = files.sumOf { it.size }
    fun toJson(): JSONObject = JSONObject().put("id", id).put("episode", episodeId ?: "").put("title", title).put("author", author).put("podcast", podcast).put("description", description).put("narrator", narrator)
        .put("duration", duration).put("done", done).put("about", about).put("chapters", JSONArray(chapters.map { JSONObject().put("title", it.title).put("start", it.start).put("end", it.end) }))
        .put("files", JSONArray(files.map { JSONObject().put("url", it.url).put("name", it.name).put("start", it.start).put("size", it.size) }))
    companion object {
        fun fromJson(o: JSONObject) = SavedBook(
            o.getString("id"), o.optString("episode").ifBlank { null }, o.optString("title"), o.optString("author"), o.optString("podcast"), o.optString("description"), o.optString("narrator"),
            o.optDouble("duration", 0.0), (o.optJSONArray("chapters") ?: JSONArray()).objects().map { Chapter(it.optString("title"), it.optDouble("start", 0.0), it.optDouble("end", 0.0)) },
            (o.optJSONArray("files") ?: JSONArray()).objects().map { BookFile(it.getString("url"), it.getString("name"), it.optDouble("start", 0.0), it.optLong("size")) }, o.optBoolean("done"), o.optString("about"),
        )
    }
}

/** Audiobooks and podcast episodes kept on the phone, so they play without a connection. */
object SavedBooks {
    private val dir get() = File(Session.app.filesDir, "books")
    private val index get() = File(Session.app.filesDir, "books.json")
    /** Everything saved or still downloading, by its key. */
    val all = mutableStateMapOf<String, SavedBook>()
    /** How far along each download is, 0 to 1. */
    val progress = mutableStateMapOf<String, Float>()
    /** Being asked for right now, before the download itself starts. */
    val asking = mutableStateMapOf<String, Boolean>()

    private fun folder(key: String) = File(dir, key.replace(Regex("[^A-Za-z0-9_-]"), "_"))

    fun load() {
        all.clear()
        val a = runCatching { JSONArray(index.readText()) }.getOrNull() ?: return
        a.objects().mapNotNull { runCatching { SavedBook.fromJson(it) }.getOrNull() }.forEach { b ->
            // A file that has gone missing gets fetched again.
            all[b.key] = if (b.done && b.files.any { !File(folder(b.key), it.name).exists() }) b.copy(done = false) else b
        }
        if (all.values.any { !it.done }) start()
    }

    @Synchronized
    private fun save() {
        val tmp = File(index.path + ".tmp")
        runCatching { tmp.writeText(JSONArray(all.values.map { it.toJson() }).toString()); tmp.renameTo(index) }
    }

    /** A book that's completely on the phone, or null. */
    fun get(key: String): SavedBook? = all[key]?.takeIf { it.done }
    val finished: List<SavedBook> get() = all.values.filter { it.done }.sortedBy { it.title.lowercase() }
    fun next(): SavedBook? = all.values.firstOrNull { !it.done }

    /** The phone's own copy of one file of a book, if the whole book is here. */
    fun file(key: String, url: String): File? = get(key)?.files?.firstOrNull { it.url == url }?.let { File(folder(key), it.name) }?.takeIf { it.exists() }
    /** The saved cover, for showing without a connection. */
    fun cover(id: String): String? = all.values.firstOrNull { it.id == id && it.done }?.let { File(folder(it.key), "cover.jpg") }?.takeIf { it.exists() }?.let { Uri.fromFile(it).toString() }
    fun size(): Long = dir.walk().filter { it.isFile }.sumOf { it.length() }

    fun add(id: String, episodeId: String?, title: String, quiet: Boolean = false) {
        val key = placeKey(id, episodeId)
        if (key in all || key in asking) return
        asking[key] = true
        Background.run(null) {
            try {
                val b = Books.forDownload(id, episodeId)
                val room = Session.app.filesDir.usableSpace - 200_000_000L
                if (b.size > room) throw SubsonicException("There isn't enough space for $title. It needs ${bytes(b.size)}.")
                all[key] = b; save(); start()
                if (!quiet) Player.toast = if (Session.prefs.downloadOnWifiOnly && Session.metered()) "$title will download on Wi-Fi" else "Downloading $title"
            } catch (e: Exception) { if (!quiet) throw e } finally { asking.remove(key) }
        }
    }

    fun remove(key: String, byHand: Boolean = true) {
        if (byHand) Keep.droppedBook(key)
        if (Player.isBook && Books.now?.let { placeKey(it.id, it.episodeId) } == key && get(key) != null) Player.stopAll()
        all.remove(key); progress.remove(key); save()
        folder(key).deleteRecursively()
    }
    fun clear() {
        WorkManager.getInstance(Session.app).cancelUniqueWork("books")
        all.clear(); progress.clear(); dir.deleteRecursively(); index.delete()
    }

    fun start(restart: Boolean = false) {
        val net = if (Session.prefs.downloadOnWifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
        WorkManager.getInstance(Session.app).enqueueUniqueWork(
            "books", if (restart) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<BookWorker>().setConstraints(Constraints.Builder().setRequiredNetworkType(net).build()).setBackoffCriteria(BackoffPolicy.LINEAR, 15, TimeUnit.SECONDS).build(),
        )
    }

    /** Fetches what's missing of a book. A file cut off part-way carries on from where it stopped. */
    fun fetch(b: SavedBook, stopped: () -> Boolean, tell: (Float) -> Unit) {
        val to = folder(b.key).apply { mkdirs() }
        val total = b.size.coerceAtLeast(1)
        var got = b.files.sumOf { File(to, it.name).length() }
        fun gone() = b.key !in all
        b.files.forEach { f ->
            val whole = File(to, f.name)
            if (whole.exists()) return@forEach
            val part = File(to, f.name + ".part")
            var have = part.length()
            val req = Request.Builder().url(Books.address(f.url)).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
            Subsonic.http.newCall(req).execute().use { r ->
                if (r.code == 416) { part.delete(); throw IOException("Starting this file again") }
                if (r.code in 400..499 && r.code != 408 && r.code != 429) throw SubsonicException("The audiobook server replied ${r.code}")
                if (!r.isSuccessful) throw IOException("Server replied ${r.code}")
                if (r.code != 206) have = 0
                val body = r.body ?: throw IOException("Empty")
                val expect = body.contentLength().let { if (it >= 0) it + have else -1 }
                got += have
                body.byteStream().use { i ->
                    FileOutputStream(part, have > 0).use { o ->
                        val buf = ByteArray(128 * 1024)
                        while (true) {
                            if (stopped() || gone()) throw IOException("Stopped")
                            val n = i.read(buf); if (n < 0) break
                            o.write(buf, 0, n); have += n; got += n
                            tell((got.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                }
                if (expect >= 0 && have != expect) throw IOException("Cut short")
            }
            if (!part.renameTo(whole)) throw IOException("Couldn't save the file")
        }
        val art = File(to, "cover.jpg")
        if (!art.exists()) runCatching {
            Subsonic.http.newCall(Request.Builder().url(Books.coverAddress(b.id, 800)).build()).execute().use { r -> if (r.isSuccessful) { val x = r.body!!.bytes(); if (x.isNotEmpty()) art.writeBytes(x) } }
        }
    }
    fun finish(b: SavedBook) { if (b.key in all) { all[b.key] = b.copy(done = true); progress.remove(b.key); save() } else folder(b.key).deleteRecursively() }
}

/** 1234567890 -> "1.2 GB" */
fun bytes(b: Long) = if (b >= 1_000_000_000) "%.1f GB".format(b / 1e9) else "${b / 1_000_000} MB"

/** Downloads books one after another, with a notification so Android lets long ones finish. */
class BookWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    private fun info(b: SavedBook, part: Float): ForegroundInfo {
        val ctx = applicationContext
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("downloads", "Audiobook downloads", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(ctx, 8, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, "downloads").setSmallIcon(R.drawable.ic_note).setContentTitle("Downloading ${b.title}").setContentIntent(open)
            .setProgress(100, (part * 100).toInt(), false).setOngoing(true).setOnlyAlertOnce(true).setSilent(true).build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(8, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(8, n)
    }

    override suspend fun doWork(): Result {
        while (true) {
            val b = withContext(Dispatchers.Main) { SavedBooks.next() } ?: return Result.success()
            // Android can refuse this when the app isn't on screen. The download still runs, in shorter goes.
            runCatching { setForeground(info(b, SavedBooks.progress[b.key] ?: 0f)) }
            try {
                withContext(Dispatchers.IO) {
                    val job = this
                    var shown = -1; var told = 0
                    SavedBooks.fetch(b, { !job.isActive }) { f ->
                        val pc = (f * 100).toInt()
                        if (pc != shown && b.key in SavedBooks.all) { shown = pc; SavedBooks.progress[b.key] = f }
                        if (pc >= told + 5) { told = pc; runCatching { setForegroundAsync(info(b, f)) } }
                    }
                }
                withContext(Dispatchers.Main) { SavedBooks.finish(b) }
            } catch (e: SubsonicException) {
                withContext(Dispatchers.Main) { SavedBooks.remove(b.key); Player.toast = "Couldn't download ${b.title}. ${e.message}" }
            } catch (e: IOException) {
                if (b.key !in SavedBooks.all) continue
                if (applicationContext.filesDir.usableSpace < 50_000_000L) {
                    withContext(Dispatchers.Main) { SavedBooks.remove(b.key); Player.toast = "Your phone ran out of space for ${b.title}" }
                    continue
                }
                return Result.retry()
            }
        }
    }
}

// ---------------------------------------------------------------- on screen
/** Arrow to download, a percentage on the way (tap to stop), and a tick once it's here (tap to remove). */
@Composable
fun BookDownload(id: String, episodeId: String?, title: String, size: androidx.compose.ui.unit.Dp = 22.dp) {
    val key = placeKey(id, episodeId)
    val b = SavedBooks.all[key]
    var ask by remember { mutableStateOf(false) }
    when {
        b == null && key in SavedBooks.asking -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { Txt("…", 16.sp, 800, Hl) }
        b == null -> IcoBtn(Ic.download, "Download $title", size) { SavedBooks.add(id, episodeId, title) }
        b.done -> IcoBtn(Ic.check, "$title is on this phone", size, Hl) { ask = true }
        else -> { val pc = "${((SavedBooks.progress[key] ?: 0f) * 100).toInt()}%"
            Box(Modifier.size(48.dp).clip(CircleShape).semantics { contentDescription = "Downloading $title, $pc" }.clickable(onClickLabel = "Stop") { ask = true }, contentAlignment = Alignment.Center) { Txt(pc, 13.sp, 800, Hl) } }
    }
    if (ask) RemoveBook(b, { ask = false })
}

@Composable
fun RemoveBook(b: SavedBook?, close: () -> Unit) {
    if (b == null) return
    Confirm(if (b.done) "Remove this download?" else "Stop this download?", "${b.title} will still be on your server, and your place is kept.", if (b.done) "Remove" else "Stop", "Keep", onNo = close) { close(); SavedBooks.remove(b.key) }
}

/** What a download is doing, in words. */
@Composable
fun savedLine(b: SavedBook): String = when {
    b.done -> listOf(b.author, bytes(b.size)).filter { it.isNotBlank() }.joinToString(" · ")
    Session.prefs.downloadOnWifiOnly && Session.metered() -> "Waiting for Wi-Fi · ${bytes(b.size)}"
    else -> "Downloading ${((SavedBooks.progress[b.key] ?: 0f) * 100).toInt()}% of ${bytes(b.size)}"
}

@Composable
fun SavedBookRow(b: SavedBook, nav: Nav) {
    var ask by remember { mutableStateOf(false) }
    ItemRow(Books.cover(b.id), b.title, savedLine(b), end = {
        if (b.done) IcoBtn(Ic.play, "Play ${b.title}", 18.dp, Accent2) { Books.play(b.id, b.title, b.episodeId) }
        IcoBtn(Ic.close, if (b.done) "Remove ${b.title}" else "Stop downloading ${b.title}", 18.dp, Muted) { ask = true }
    }) { nav.go(Page.BookPage(b.id, if (b.episodeId == null) b.title else b.podcast)) }
    if (ask) RemoveBook(b) { ask = false }
}
