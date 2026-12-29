package com.matazonic.mobile

import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

data class BookLibrary(val id: String, val name: String, val podcasts: Boolean)
data class Book(
    val id: String, val title: String, val author: String, val podcast: Boolean,
    val progress: Double = 0.0, val left: Double = 0.0, val episodeId: String? = null, val episodeTitle: String? = null,
    /** When it was added to the server, in ms, and the year it came out. 0 when unknown. */
    val added: Long = 0, val year: Int = 0,
    /** Its number in the series being looked at, when the server says. */
    val number: String = "",
)
data class Episode(val id: String, val title: String, val duration: Double, val bookId: String = "", val podcast: String = "")
data class Author(val id: String, val name: String, val books: Int, val picture: String?)
data class Series(val id: String, val name: String, val books: List<Book>)
data class Bookmark(val bookId: String, val title: String, val time: Double)
data class Chapter(val title: String, val start: Double, val end: Double)
data class BookDetail(val book: Book, val description: String, val narrator: String, val duration: Double, val chapters: List<Chapter>, val episodes: List<Episode>, val about: BookAbout = BookAbout())
data class NowBook(val id: String, val episodeId: String?, val title: String, val author: String, val duration: Double, val chapters: List<Chapter>)

/** The chapter playing at a time, or -1 if the book has none. */
fun chapterAt(chapters: List<Chapter>, t: Double): Int =
    if (chapters.isEmpty()) -1 else chapters.indexOfLast { it.start <= t + 0.05 }.coerceAtLeast(0)

/** Which file of a multi-file book holds this time. */
fun fileAt(starts: List<Double>, t: Double): Int = starts.indexOfLast { it <= t }.coerceAtLeast(0)

/** What a place is saved under: the book, or the podcast and its episode. */
fun placeKey(id: String, episodeId: String?) = if (episodeId.isNullOrBlank()) id else "$id/$episodeId"

/** Where a skip lands in a book of one or more files: which file, and how far into it in ms. */
fun bookTarget(starts: List<Double>, index: Int, positionMs: Long, seconds: Int): Pair<Int, Long> {
    val t = (starts.getOrElse(index) { 0.0 } + positionMs / 1000.0 + seconds).coerceAtLeast(0.0)
    val i = fileAt(starts, t)
    return i to ((t - starts.getOrElse(i) { 0.0 }) * 1000).toLong()
}

/** The first book after this one in the series that isn't finished, leaving out other editions of the same book. */
fun nextAfter(all: List<Book>, id: String, done: Set<String>): Book? {
    val i = all.indexOfFirst { it.id == id }; if (i < 0) return null
    val me = all[i]
    return all.drop(i + 1).firstOrNull { it.id !in done && bare(it.title) != bare(me.title) && !(it.number.isNotBlank() && it.number == me.number) }
}

/** Which book a queue item belongs to: "abs:<book>:<file>". */
fun bookOf(mediaId: String?): String? = mediaId?.takeIf { it.startsWith("abs:") }?.removePrefix("abs:")?.substringBeforeLast(':')

/** Audiobookshelf: audiobooks and podcasts, with your place kept in sync with the server. */
object Books {
    private val prefs get() = Session.prefs
    private val json = "application/json".toMediaType()
    private val base get() = normalizeServer(prefs.absServer)

    /** The reply's code and text. Only a lost connection throws. */
    fun address(path: String) = base + path
    private fun ask(method: String, path: String, body: JSONObject? = null): Pair<Int, String> =
        Subsonic.http.newCall(Request.Builder().url(base + path).method(method, body?.toString()?.toRequestBody(json)).build()).execute().use { it.code to it.body?.string().orEmpty() }

    private fun raw(path: String, body: JSONObject?): String {
        val (code, text) = ask(if (body != null) "POST" else "GET", path, body)
        if (code == 401) throw SubsonicException("Audiobooks signed you out. Sign in again in Settings.")
        if (code !in 200..299) throw SubsonicException("The audiobook server replied $code")
        return text
    }

    private fun call(path: String, body: JSONObject? = null): JSONObject {
        val t = raw(path, body)
        return if (t.trimStart().startsWith("{")) JSONObject(t) else JSONObject()
    }

    /** Signs in and keeps only the session token, never the password. */
    suspend fun login(server: String, user: String, password: String) = withContext(Dispatchers.IO) {
        val url = normalizeServer(server)
        val req = Request.Builder().url("$url/login").header("x-return-tokens", "true")
            .post(JSONObject().put("username", user).put("password", password).toString().toRequestBody(json)).build()
        val (token, refresh) = Subsonic.http.newCall(req).execute().use { r ->
            if (r.code == 401) throw SubsonicException("Wrong username or password for audiobooks")
            if (!r.isSuccessful) throw SubsonicException("The audiobook server replied ${r.code}")
            val u = JSONObject(r.body?.string().orEmpty()).optJSONObject("user") ?: throw SubsonicException("That doesn't look like an Audiobookshelf server")
            // Newer servers: an hour-long pass and a key to renew it. Older ones: one token that lasts.
            val key = with(BookAuth) { u.text("refreshToken") }; val pass = with(BookAuth) { u.text("accessToken") }
            if (key.isNotBlank() && pass.isNotBlank()) pass to key else with(BookAuth) { u.text("token") }.ifBlank { pass } to ""
        }
        if (token.isBlank()) throw SubsonicException("The audiobook server didn't sign you in")
        if (prefs.absUser != user || normalizeServer(prefs.absServer) != url) forget()
        prefs.absServer = url; prefs.absUser = user; prefs.saveBookPass(token, refresh)
    }

    /** The phone's own copy when the book is downloaded, otherwise the server's. */
    fun cover(id: String, width: Int = 400): String = SavedBooks.cover(id) ?: coverAddress(id, width)
    fun coverAddress(id: String, width: Int): String = "$base/api/items/$id/cover?width=$width"

    suspend fun libraries(): List<BookLibrary> = withContext(Dispatchers.IO) {
        (call("/api/libraries").optJSONArray("libraries") ?: JSONArray()).objects()
            .map { BookLibrary(it.getString("id"), it.optString("name"), it.optString("mediaType") == "podcast") }
    }

    private fun parse(o: JSONObject): Book {
        val media = o.optJSONObject("media") ?: JSONObject()
        val md = media.optJSONObject("metadata") ?: JSONObject()
        val pod = o.optString("mediaType") == "podcast"
        val ep = o.optJSONObject("recentEpisode")
        return Book(
            o.getString("id"), md.optString("title", "Untitled"), md.optString(if (pod) "author" else "authorName"), pod,
            left = media.optDouble("duration", 0.0).takeIf { !it.isNaN() } ?: 0.0,
            episodeId = ep?.optString("id"), episodeTitle = ep?.optString("title"),
            number = md.optJSONObject("series")?.let { s -> with(BookAuth) { s.text("sequence") } }.orEmpty(),
            added = o.optLong("addedAt"), year = Regex("\\d{4}").find(md.optString("publishedYear").ifBlank { md.optString("releaseDate") })?.value?.toInt() ?: 0,
        )
    }

    /** The authors, genres and series a library has, as (id, name). */
    suspend fun choices(lib: BookLibrary, what: String): List<Pair<String, String>> = withContext(Dispatchers.IO) {
        val a = call("/api/libraries/${lib.id}/filterdata").optJSONArray(what) ?: JSONArray()
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i)
            if (o != null) o.optString("id") to o.optString("name") else a.optString(i).takeIf { it.isNotBlank() }?.let { it to it }
        }.sortedBy { it.second.lowercase() }
    }

    /** Books by one author, in one genre or in one series, from every book library. */
    suspend fun filtered(what: String, value: String, limit: Int = 1000, random: Boolean = false): List<Book> {
        val v = Uri.encode(android.util.Base64.encodeToString(value.toByteArray(), android.util.Base64.NO_WRAP))
        return libraries().filter { !it.podcasts }.flatMap { items(it, filter = "$what.$v", limit = limit, random = random) }
    }

    /** The server's version, for the About page. */
    suspend fun version(): String = withContext(Dispatchers.IO) { call("/status").optString("serverVersion") }

    suspend fun items(lib: BookLibrary, newest: Boolean = false, limit: Int = 1000, filter: String? = null, random: Boolean = false): List<Book> = withContext(Dispatchers.IO) {
        val sort = if (newest) "addedAt&desc=1" else if (random) "random" else if (filter?.startsWith("series.") == true) "sequence" else "media.metadata.title"
        val all = LinkedHashMap<String, Book>()
        // Everything is asked for a thousand at a time, so a big library isn't cut short.
        for (page in 0 until if (limit < 1000 || random) 1 else 50) {
            val got = (call("/api/libraries/${lib.id}/items?limit=$limit&page=$page&sort=$sort&minified=1" + (filter?.let { "&filter=$it" } ?: "")).optJSONArray("results") ?: JSONArray()).objects().map(::parse)
            val before = all.size
            got.forEach { all[it.id] = it }
            if (got.size < limit || all.size == before) break
        }
        all.values.toList()
    }

    /** Books and episodes you've started but not finished. */
    suspend fun inProgress(): List<Book> = withContext(Dispatchers.IO) {
        flush()
        val a = (call("/api/me/items-in-progress").optJSONArray("libraryItems") ?: JSONArray()).objects()
        val prog = (call("/api/me").optJSONArray("mediaProgress") ?: JSONArray()).objects()
        a.map(::parse).map { b ->
            val p = prog.firstOrNull { it.optString("libraryItemId") == b.id && (b.episodeId == null || it.optString("episodeId") == b.episodeId) }
            if (p == null) b else b.copy(progress = p.optDouble("progress", 0.0), left = (p.optDouble("duration", 0.0) - p.optDouble("currentTime", 0.0)).coerceAtLeast(0.0))
        }
    }

    suspend fun series(lib: BookLibrary): List<Series> = withContext(Dispatchers.IO) {
        val all = LinkedHashMap<String, Series>()
        // A page at a time, so a big library isn't cut short.
        for (page in 0 until 50) {
            val got = (call("/api/libraries/${lib.id}/series?limit=300&page=$page&sort=name&minified=1").optJSONArray("results") ?: JSONArray()).objects()
                .map { s -> Series(s.getString("id"), s.optString("name"), (s.optJSONArray("books") ?: JSONArray()).objects().map(::parse)) }
            val before = all.size
            got.forEach { all[it.id] = it }
            if (got.size < 300 || all.size == before) break
        }
        byLetter(all.values.toList()) { it.name }
    }

    /** Everyone with a book in the book libraries. */
    suspend fun authors(): List<Author> = libraries().filter { !it.podcasts }.flatMap { lib ->
        withContext(Dispatchers.IO) {
            val o = call("/api/libraries/${lib.id}/authors")
            (o.optJSONArray("authors") ?: o.optJSONArray("results") ?: JSONArray()).objects().map { a ->
                val id = a.getString("id")
                Author(id, a.optString("name"), a.optInt("numBooks"), if (a.isNull("imagePath") || a.optString("imagePath").isBlank()) null else "$base/api/authors/$id/image?width=200")
            }
        }
    }.filter { it.name.isNotBlank() }.distinctBy { it.id }

    suspend fun newEpisodes(lib: BookLibrary): List<Episode> = withContext(Dispatchers.IO) {
        (call("/api/libraries/${lib.id}/recent-episodes?limit=8").optJSONArray("episodes") ?: JSONArray()).objects().map {
            Episode(
                it.getString("id"), it.optString("title"), it.optDouble("duration", 0.0).takeIf { d -> !d.isNaN() } ?: 0.0,
                it.optString("libraryItemId"), it.optJSONObject("podcast")?.optJSONObject("metadata")?.optString("title").orEmpty(),
            )
        }
    }

    suspend fun detail(id: String): BookDetail {
        if (Session.offline) return savedDetail(id) ?: throw SubsonicException("This isn't on your phone. Turn off offline mode to see it.")
        return try { serverDetail(id) } catch (e: java.io.IOException) { savedDetail(id) ?: throw e }
    }

    /** A downloaded book's page, or a podcast's with just the episodes that are here. */
    private fun savedDetail(id: String): BookDetail? {
        val mine = SavedBooks.finished.filter { it.id == id }
        val b = mine.firstOrNull() ?: return null
        if (b.episodeId != null) return BookDetail(Book(id, b.podcast, "", true), "", "", 0.0, emptyList(), mine.map { Episode(it.episodeId!!, it.title, it.duration, id, it.podcast) }, b.info)
        val t = places().optJSONObject(b.key)?.optDouble("t") ?: 0.0
        return BookDetail(Book(id, b.title, b.author, false, if (b.duration > 0) t / b.duration else 0.0, (b.duration - t).coerceAtLeast(0.0)), b.description, b.narrator, b.duration, b.chapters, emptyList(), b.info)
    }

    /** Everything needed to keep a book or episode on the phone. */
    suspend fun forDownload(id: String, episodeId: String?): SavedBook = withContext(Dispatchers.IO) {
        if (call("/api/me").optJSONObject("permissions")?.optBoolean("download", true) == false) throw SubsonicException("Downloads aren't allowed for this audiobook login")
        describe(id, episodeId)
    }

    /** A book's files, chapters and so on, with the server's place in it noted down. */
    private suspend fun describe(id: String, episodeId: String?): SavedBook = withContext(Dispatchers.IO) {
        val media = call("/api/items/$id?expanded=1").getJSONObject("media")
        val md = media.optJSONObject("metadata") ?: JSONObject()
        fun text(k: String) = md.optString(k).takeIf { it != "null" }.orEmpty()
        val ep = episodeId?.let { e -> (media.optJSONArray("episodes") ?: JSONArray()).objects().firstOrNull { it.optString("id") == e } ?: throw SubsonicException("That episode isn't on the server any more") }
        val tracks = if (ep != null) listOfNotNull(ep.optJSONObject("audioTrack")) else (media.optJSONArray("tracks") ?: JSONArray()).objects()
        if (tracks.isEmpty()) throw SubsonicException("There's no sound to download here")
        val files = tracks.mapIndexed { i, t ->
            val m = t.optJSONObject("metadata")
            val ext = m?.optString("ext").orEmpty().replace(Regex("[^A-Za-z0-9]"), "").ifBlank { "audio" }
            BookFile(t.getString("contentUrl"), "$i.$ext", t.optDouble("startOffset", 0.0).takeIf { !it.isNaN() } ?: 0.0, m?.optLong("size") ?: 0L)
        }
        val dur = tracks.sumOf { it.optDouble("duration", 0.0).takeIf { d -> !d.isNaN() } ?: 0.0 }
        val key = placeKey(id, episodeId)
        // Bring the server's place along, so it's right even if the first listen is offline.
        runCatching { progress(key) }.getOrNull()?.takeIf { !it.optBoolean("isFinished") }?.let { p ->
            edit { o -> if ((o.optJSONObject(key)?.optLong("at") ?: 0L) < p.optLong("lastUpdate")) o.put(key, JSONObject().put("t", p.optDouble("currentTime", 0.0)).put("at", p.optLong("lastUpdate")).put("dur", dur).put("sent", true)) }
        }
        if (ep != null) SavedBook(id, episodeId, ep.optString("title"), text("title"), text("title"), "", "", dur, parseChapters(ep.optJSONArray("chapters")), files)
        else SavedBook(id, null, text("title"), text("authorName"), "", plain(text("description")), text("narratorName"), dur, parseChapters(media.optJSONArray("chapters")), files, about = BookAbout.of(md).toJson().toString())
    }
    private fun plain(html: String) = html.replace(Regex("</p>\\s*(?=<)"), "\n\n").replace(Regex("<br ?/?>|</p>"), "\n").replace(Regex("<[^>]+>"), "").replace("&amp;", "&").replace("&nbsp;", " ").trim()

    private suspend fun serverDetail(id: String): BookDetail = withContext(Dispatchers.IO) {
        val o = call("/api/items/$id?expanded=1&include=progress")
        val media = o.getJSONObject("media")
        val md = media.optJSONObject("metadata") ?: JSONObject()
        val p = o.optJSONObject("userMediaProgress")
        val dur = media.optDouble("duration", 0.0).takeIf { !it.isNaN() } ?: 0.0
        BookDetail(
            parse(o).copy(progress = p?.optDouble("progress", 0.0) ?: 0.0, left = (dur - (p?.optDouble("currentTime", 0.0) ?: 0.0)).coerceAtLeast(0.0)),
            md.optString("description").takeIf { it != "null" }.orEmpty().let(::plain),
            md.optString("narratorName").takeIf { it != "null" }.orEmpty(), dur, parseChapters(media.optJSONArray("chapters")),
            (media.optJSONArray("episodes") ?: JSONArray()).objects().sortedByDescending { it.optLong("publishedAt") }.map {
                val d = it.optJSONObject("audioFile")?.optDouble("duration") ?: it.optDouble("duration", 0.0)
                Episode(it.getString("id"), it.optString("title"), if (d.isNaN()) 0.0 else d, id)
            },
            BookAbout.of(md),
        )
    }

    /** Other books from your own library: the rest of the series, more by the author, and more of the same kind. */
    suspend fun more(id: String, a: BookAbout): List<Pair<String, List<Book>>> = coroutineScope {
        fun find(what: String, value: String?, random: Boolean = false) = async { if (value.isNullOrBlank()) emptyList() else runCatching { filtered(what, value, 30, random) }.getOrDefault(emptyList()).filter { it.id != id } }
        val series = find("series", a.series.firstOrNull()?.id); val author = find("authors", a.authors.firstOrNull()?.first, true); val genre = find("genres", a.genres.firstOrNull(), true)
        val s = series.await(); val seen = s.map { it.id }.toMutableSet()
        val w = author.await().filter { seen.add(it.id) }; val g = genre.await().filter { seen.add(it.id) }
        listOf("More in ${a.series.firstOrNull()?.name}" to s, "More by ${a.authors.firstOrNull()?.second}" to w.take(20), "You may also enjoy" to g.take(20)).filter { it.second.isNotEmpty() }
    }

    /**
     * The book's score on Audible, 0 to 5, looked up by your own server. Null when it isn't there: better none than another book's.
     */
    suspend fun rating(b: Book, a: BookAbout): Double? = withContext(Dispatchers.IO) {
        fun look(title: String, author: String) = JSONArray(raw("/api/search/books?provider=audible.uk&title=${Uri.encode(title)}&author=${Uri.encode(author)}", null).ifBlank { "[]" }).objects()
        val hit = if (a.asin.isNotBlank()) look(a.asin, "").firstOrNull { it.optString("asin").equals(a.asin, true) }
        else look(b.title, a.authors.firstOrNull()?.second ?: b.author).firstOrNull { sameBook(b.title, a.authors.map { x -> x.second }.ifEmpty { listOf(b.author) }, it.optString("title"), it.optString("author")) }
        hit?.optString("rating")?.toDoubleOrNull()?.takeIf { it > 0 && it <= 5 }
    }

    private fun parseChapters(a: JSONArray?) = (a ?: JSONArray()).objects().map { Chapter(it.optString("title"), it.optDouble("start", 0.0), it.optDouble("end", 0.0)) }

    suspend fun bookmarks(): List<Bookmark> = withContext(Dispatchers.IO) {
        (call("/api/me").optJSONArray("bookmarks") ?: JSONArray()).objects()
            .sortedByDescending { it.optLong("createdAt") }
            .map { Bookmark(it.optString("libraryItemId"), it.optString("title"), it.optDouble("time", 0.0)) }
    }

    suspend fun addBookmark(): String {
        val b = now ?: return "Nothing is playing"
        val t = time() ?: return "Nothing is playing"
        val ch = chapterAt(b.chapters, t).let { b.chapters.getOrNull(it)?.title } ?: b.title
        withContext(Dispatchers.IO) { raw("/api/me/item/${b.id}/bookmark", JSONObject().put("title", "$ch · ${clock(t)}").put("time", t.toInt())) }
        return "Bookmark added"
    }

    // ---------------------------------------------------------------- stats

    /** Listening recorded by the server, plus every book you've finished with its name and the day. */
    suspend fun stats(): ListeningStats = withContext(Dispatchers.IO) {
        val raw = call("/api/me/listening-stats")
        val done = (call("/api/me").optJSONArray("mediaProgress") ?: JSONArray()).objects()
            .filter { it.optBoolean("isFinished") && it.optLong("finishedAt") > 0 && (it.isNull("episodeId") || it.optString("episodeId").isBlank()) && it.optString("libraryItemId").isNotBlank() && !it.isNull("libraryItemId") }
            .distinctBy { it.optString("libraryItemId") }
        val named = HashMap<String, Book>()
        done.map { it.optString("libraryItemId") }.chunked(50).forEach { ids ->
            runCatching { call("/api/items/batch/get", JSONObject().put("libraryItemIds", JSONArray(ids))).optJSONArray("libraryItems")!!.objects().map(::parse).forEach { named[it.id] = it } }
        }
        // Books since removed from the server have no name to show, so they're left out.
        val read = done.mapNotNull { p -> named[p.optString("libraryItemId")]?.takeIf { !it.podcast }?.let { ReadBook(it.id, it.title, it.author, p.optDouble("duration", 0.0).takeIf { d -> d > 0 } ?: it.left, dayOf(p.optLong("finishedAt"))) } }
        parseStats(raw, read)
    }

    suspend fun year(year: Int): YearReview {
        val s = stats()
        val server = withContext(Dispatchers.IO) { runCatching { call("/api/me/stats/year/$year") }.getOrNull() }
        return yearReview(year, s, server?.takeIf { it.has("totalListeningTime") })
    }

    // ---------------------------------------------------------------- playing and syncing

    var now by mutableStateOf<NowBook?>(null)
        private set
    private var session: String? = null
    private var starts: List<Double> = emptyList()
    private var syncJob: Job? = null
    private val scope = MainScope()
    /** Listening time the server hasn't been told about yet, in seconds. */
    private var owed = 0.0
    /** False for a book put back from last time, until we've asked the server if you got further on another device. */
    private var checked = true
    private val sending = Mutex()
    private val flushing = Mutex()

    private fun open(id: String, episodeId: String?): JSONObject = call(
        "/api/items/$id/play" + (episodeId?.let { "/$it" } ?: ""),
        JSONObject()
            .put("deviceInfo", JSONObject().put("clientName", "Matazonic").put("deviceName", Build.MODEL))
            .put("forceDirectPlay", true).put("mediaPlayer", "exoplayer")
            .put("supportedMimeTypes", JSONArray(listOf("audio/mpeg", "audio/mp4", "audio/aac", "audio/flac", "audio/ogg", "audio/opus", "audio/x-m4b", "audio/webm"))),
    )

    private fun items(b: NowBook, urls: List<String>, starts: List<Double> = this.starts): List<MediaItem> = urls.mapIndexed { i, path ->
        // A downloaded copy always wins, so it plays without a connection.
        val u = SavedBooks.file(placeKey(b.id, b.episodeId), path)?.let(Uri::fromFile) ?: Uri.parse(base + path)
        MediaItem.Builder().setMediaId("abs:${b.id}:$i").setUri(u)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(u).build())
            .setMediaMetadata(
                MediaMetadata.Builder().setTitle(b.title).setArtist(b.author).setAlbumTitle(b.title).setArtworkUri(Uri.parse(cover(b.id, 800)))
                    .setExtras(Bundle().apply { putDouble("start", starts[i]) }).build()
            ).build()
    }

    /** A book ready for the player: its files, and which one to start in and where. */
    class Ready(val items: List<MediaItem>, val index: Int, val ms: Long, val live: Boolean)
    private fun ready(b: NowBook, urls: List<String>, from: Double, live: Boolean): Ready { val i = fileAt(starts, from); return Ready(items(b, urls), i, ((from - starts[i]) * 1000).toLong().coerceAtLeast(0), live) }

    fun play(id: String, title: String, episodeId: String? = null, at: Double? = null) {
        Player.toast = "Opening $title…"
        scope.launch {
            try {
                val r = open(id, title, episodeId, at)
                Player.toast = null
                Player.playItems(r.items, r.index, r.ms)
                // Without a session yet, that begins once it's really playing.
                if (r.live) startSync()
            } catch (e: Unplayable) { Player.toast = e.message } catch (e: Exception) { Player.toast = "Couldn't open $title. ${friendly(e)}" }
        }
    }
    class Unplayable(m: String) : Exception(m)

    /** Gets a book ready, from the phone when it's here, and otherwise with a play session on the server, which remembers where you got to. */
    suspend fun open(id: String, title: String, episodeId: String?, at: Double?): Ready {
        close()
        SavedBooks.get(placeKey(id, episodeId))?.let { return openSaved(it, at) }
        if (Session.offline) throw Unplayable("$title isn't on your phone. Turn off offline mode to stream it.")
        flush()
        val s = withContext(Dispatchers.IO) { open(id, episodeId) }
        val tracks = (s.optJSONArray("audioTracks") ?: JSONArray()).objects()
        if (tracks.isEmpty()) throw Unplayable("There's nothing to play in $title")
        starts = tracks.map { it.optDouble("startOffset", 0.0) }
        val b = NowBook(id, episodeId, s.optString("displayTitle", title), s.optString("displayAuthor"), s.optDouble("duration", 0.0), parseChapters(s.optJSONArray("chapters")))
        // A place the server still hasn't got is newer than the one it just gave us.
        val from = at ?: places().optJSONObject(placeKey(id, episodeId))?.takeIf { !it.optBoolean("sent") }?.optDouble("t") ?: s.optDouble("currentTime", 0.0)
        val urls = tracks.map { it.getString("contentUrl") }
        session = s.optString("id"); now = b; owed = 0.0; checked = true
        remember(b, urls)
        note(from)
        return ready(b, urls, from, true)
    }

    /** A downloaded book. The server is asked for a newer place, but never waited on for long. */
    private suspend fun openSaved(s: SavedBook, at: Double?): Ready {
        var asked = at != null
        var theirs: JSONObject? = null
        if (at == null && !Session.offline && prefs.booksOn) runCatching {
            val answer = scope.async { flush(); withContext(Dispatchers.IO) { progress(s.key) } }
            theirs = withTimeout(4_000) { answer.await() }; asked = true
        }
        val mine = places().optJSONObject(s.key)
        val place = theirs?.takeIf { it.optLong("lastUpdate") > (mine?.optLong("at") ?: 0L) }?.let { if (it.optBoolean("isFinished")) 0.0 else it.optDouble("currentTime", 0.0) } ?: mine?.optDouble("t") ?: 0.0
        // One that was finished starts again from the top.
        val from = at ?: if (s.duration > 0 && place > s.duration - 15) 0.0 else place
        val urls = s.files.map { it.url }
        val b = NowBook(s.id, s.episodeId, s.title, s.author, s.duration, s.chapters)
        starts = s.files.map { it.start }
        session = null; now = b; owed = 0.0; checked = asked
        remember(b, urls)
        if (asked) note(from)
        return ready(b, urls, from, false)
    }

    // ---------------------------------------------------------------- your place, kept on the phone too
    private val key get() = now?.let { placeKey(it.id, it.episodeId) }
    private fun places(): JSONObject = runCatching { JSONObject(prefs.bookPlaces) }.getOrDefault(JSONObject())

    @Synchronized
    private fun edit(change: (JSONObject) -> Unit) { val o = places(); change(o); prefs.bookPlaces = o.toString() }

    /** Writes down where you are, before the server is told. */
    private fun note(t: Double): Long {
        val b = now ?: return 0
        val at = System.currentTimeMillis()
        edit { it.put(placeKey(b.id, b.episodeId), JSONObject().put("t", t).put("at", at).put("dur", b.duration).put("sent", false)) }
        return at
    }

    /** The server has this place now. After that, only the last book's and downloaded ones are worth keeping. */
    private fun sent(k: String, at: Long) {
        val last = runCatching { JSONObject(prefs.savedBook).optString("key") }.getOrNull()
        edit { o ->
            o.optJSONObject(k)?.takeIf { it.optLong("at") == at }?.put("sent", true)
            o.keys().asSequence().toList().filter { it != last && it !in SavedBooks.all && o.getJSONObject(it).optBoolean("sent") }.forEach { o.remove(it) }
        }
    }

    /** What the server has for a book, or null if it has nothing. */
    private fun progress(k: String): JSONObject? {
        val (code, text) = ask("GET", "/api/me/progress/$k")
        if (code == 404) return null
        if (code !in 200..299) throw SubsonicException("The audiobook server replied $code")
        return JSONObject(text)
    }

    /** Sends any places the server missed while it couldn't be reached, unless it has a newer one from another device. */
    private suspend fun flush() = withContext(Dispatchers.IO) {
        if (!Session.offline) flushing.withLock {
            val o = places()
            o.keys().asSequence().toList().forEach { k ->
                val p = o.getJSONObject(k); val at = p.optLong("at")
                if (p.optBoolean("sent") || (session != null && k == key)) return@forEach
                runCatching {
                    val theirs = progress(k)
                    if (theirs == null || theirs.optLong("lastUpdate") < at) {
                        val t = p.optDouble("t", 0.0); val dur = p.optDouble("dur", 0.0)
                        val (code, _) = ask("PATCH", "/api/me/progress/$k", JSONObject().put("currentTime", t).put("duration", dur).put("progress", if (dur > 0) (t / dur).coerceIn(0.0, 1.0) else 0.0).put("lastUpdate", at))
                        // 404: the book has gone from the server, so there's nothing left to update.
                        if (code !in 200..299 && code != 404) throw SubsonicException("The audiobook server replied $code")
                    }
                    sent(k, at)
                }
            }
        }
    }

    /** Remembers this book so it's still there when the app is next opened. */
    private fun remember(b: NowBook, urls: List<String>) {
        prefs.savedBook = JSONObject().put("key", placeKey(b.id, b.episodeId)).put("id", b.id).put("episode", b.episodeId ?: "").put("title", b.title).put("author", b.author).put("duration", b.duration)
            .put("chapters", JSONArray(b.chapters.map { JSONObject().put("title", it.title).put("start", it.start).put("end", it.end) }))
            .put("urls", JSONArray(urls)).put("starts", JSONArray(starts)).toString()
        prefs.lastWasBook = true
    }

    /** Puts the last book back, paused where you left it. False if there isn't one to carry on with. */
    fun restore(): Boolean {
        val o = runCatching { JSONObject(prefs.savedBook) }.getOrNull() ?: return false
        if (SavedBooks.get(o.optString("key")) == null && (!prefs.booksOn || Session.offline)) return false
        val t = places().optJSONObject(o.optString("key"))?.optDouble("t") ?: return false
        val urls = o.optJSONArray("urls")?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()
        val from = o.optJSONArray("starts")?.let { a -> (0 until a.length()).map(a::getDouble) }.orEmpty()
        val dur = o.optDouble("duration", 0.0)
        if (urls.isEmpty() || urls.size != from.size || (dur > 0 && t > dur - 15)) return false
        starts = from
        val b = NowBook(o.optString("id"), o.optString("episode").ifBlank { null }, o.optString("title"), o.optString("author"), dur, parseChapters(o.optJSONArray("chapters")))
        session = null; now = b; owed = 0.0; checked = false
        val idx = fileAt(starts, t)
        Player.playItems(items(b, urls), idx, ((t - starts[idx]) * 1000).toLong().coerceAtLeast(0), start = false)
        scope.launch { runCatching { catchUp() } }
        return true
    }

    /** If you got further on another device since, move to there. */
    private suspend fun catchUp() {
        if (checked || Session.offline || !prefs.booksOn) return
        val b = now ?: return; val k = key ?: return
        flush()
        val p = withContext(Dispatchers.IO) { progress(k) }
        if (now !== b || checked) return
        checked = true
        val mine = places().optJSONObject(k)?.optLong("at") ?: 0L
        if (p == null || p.optBoolean("isFinished") || p.optLong("lastUpdate") <= mine) return
        val t = p.optDouble("currentTime", 0.0)
        if (abs(t - (time() ?: t)) > 5) seek(t)
    }

    /** A book put back from last time has no session yet, so get one when it starts playing. */
    private suspend fun attach() {
        if (Session.offline || !prefs.booksOn) return
        val b = now ?: return
        runCatching {
            catchUp()
            val s = withContext(Dispatchers.IO) { open(b.id, b.episodeId) }
            if (now === b && session == null) session = s.optString("id").ifBlank { null }
        }
    }

    // ---------------------------------------------------------------- series listen
    /** The next book in the series, already queued behind this one so the sound never stops. */
    class NextUp(val book: SavedBook, val from: Double)
    var next by mutableStateOf<NextUp?>(null)
        private set
    /** The book it's been settled that nothing follows. */
    private var alone: String? = null
    private var lastLook = 0L

    fun seriesOn(id: String) = id in prefs.seriesListen
    fun setSeries(id: String, on: Boolean) {
        prefs.seriesListen = if (on) prefs.seriesListen + id else prefs.seriesListen - id
        if (!on) stopAfterThis()
        alone = null; lastLook = 0
    }

    /** What would play after this book. Without a connection, only downloaded books count. */
    suspend fun nextInSeries(id: String, s: InSeries): Book? {
        if (!Session.offline) try {
            val all = filtered("series", s.id)
            val done = withContext(Dispatchers.IO) { (call("/api/me").optJSONArray("mediaProgress") ?: JSONArray()).objects().filter { it.optBoolean("isFinished") }.map { it.optString("libraryItemId") }.toSet() }
            return nextAfter(all, id, done)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { /* Fall back to what's on the phone. */ }
        val saved = SavedBooks.finished.filter { it.episodeId == null }.mapNotNull { b -> b.info.series.firstOrNull { it.id == s.id }?.let { b to it.number } }.sortedBy { Regex("\\d+(\\.\\d+)?").find(it.second)?.value?.toDoubleOrNull() ?: Double.MAX_VALUE }
        val places = places()
        val done = saved.map { it.first }.filter { b -> b.duration > 0 && (places.optJSONObject(b.key)?.optDouble("t") ?: 0.0) > b.duration - 15 }.map { it.id }.toSet()
        return nextAfter(saved.map { (b, n) -> Book(b.id, b.title, b.author, false, number = n) }, id, done)
    }

    private var looking = false
    private var startIt = false

    /** In the last few minutes of a book, queues the next one. */
    private fun lineUp(t: Double) {
        val b = now ?: return; val ms = System.currentTimeMillis()
        if (b.duration <= 0 || (b.duration - t) / prefs.bookSpeed > 180 || ms - lastLook < 20_000) return
        lastLook = ms; findNext()
    }

    /** The book has ended with nothing queued, because the server was slow or you jumped to the very end. Better late than never. */
    fun ended() { if (next == null) { startIt = true; if (!findNext()) startIt = false } }

    /** False when there's no point looking. */
    internal fun findNext(): Boolean {
        val b = now ?: return false
        if (looking) return true
        if (prefs.seriesListen.isEmpty() || next != null || alone == b.id || b.episodeId != null || Cast.active != null) return false
        looking = true
        scope.launch {
            try {
                val s = detail(b.id).about.series.firstOrNull { seriesOn(it.id) }
                val n = s?.let { nextInSeries(b.id, it) }
                if (n == null) { if (now === b) alone = b.id; return@launch }
                val book = SavedBooks.get(n.id) ?: describe(n.id, null)
                val c = Player.controller
                if (now !== b || next != null || alone == b.id || Cast.active != null || c == null || !seriesOn(s.id)) return@launch
                val place = places().optJSONObject(book.key)?.optDouble("t") ?: 0.0
                next = NextUp(book, if (book.duration > 0 && place > book.duration - 15) 0.0 else place)
                val at = c.mediaItemCount
                c.addMediaItems(items(nowBook(book), book.files.map { it.url }, book.files.map { it.start }))
                if (startIt && c.playbackState == androidx.media3.common.Player.STATE_ENDED) { c.seekTo(at, 0); crossed("abs:${book.id}:0"); c.prepare(); c.play() }
            } catch (e: Exception) { android.util.Log.w("Matazonic", "Next in the series", e) } finally { looking = false; startIt = false }
        }
        return true
    }
    private fun nowBook(s: SavedBook) = NowBook(s.id, s.episodeId, s.title, s.author, s.duration, s.chapters)

    /** Changed your mind: this book ends and nothing follows it. */
    fun stopAfterThis() {
        val n = next ?: return
        next = null; alone = now?.id
        val c = Player.controller ?: return
        val from = (0 until c.mediaItemCount).firstOrNull { bookOf(c.getMediaItemAt(it).mediaId) == n.book.id } ?: return
        c.removeMediaItems(from, c.mediaItemCount)
    }
    /** The sound is moving to another device, which only takes the book that's on. */
    fun dropNext() { next = null }

    /** The player has run on into the next book. The one before is finished. */
    fun crossed(mediaId: String?) {
        val n = next ?: return; val old = now ?: return; val c = Player.controller ?: return
        if (bookOf(mediaId) != n.book.id) return
        next = null; alone = null; lastLook = 0
        val k = placeKey(old.id, old.episodeId); val at = System.currentTimeMillis()
        edit { it.put(k, JSONObject().put("t", old.duration).put("at", at).put("dur", old.duration).put("sent", false)) }
        val l = Leaving(session, k, old.duration, at, owed)
        starts = n.book.files.map { it.start }
        val b = nowBook(n.book); now = b; session = null; owed = 0.0; checked = true
        remember(b, n.book.files.map { it.url }); note(n.from)
        val first = (0 until c.mediaItemCount).firstOrNull { bookOf(c.getMediaItemAt(it).mediaId) == b.id } ?: 0
        if (first > 0) c.removeMediaItems(0, first)
        if (n.from > 1) { val i = fileAt(starts, n.from); c.seekTo(i, ((n.from - starts[i]) * 1000).toLong()) }
        Player.toast = "Next in the series: ${b.title}"
        scope.launch {
            finish(l)
            withContext(Dispatchers.IO) { runCatching { ask("PATCH", "/api/me/progress/$k", JSONObject().put("isFinished", true)) } }
        }
    }

    /** Forgets the last book and every saved place, when someone signs out. */
    fun forget() { prefs.savedBook = ""; prefs.lastWasBook = false; prefs.bookPlaces = "{}" }

    /** Seconds into the whole book, across its files. */
    fun time(): Double? {
        val c = Player.controller ?: return null
        if (c.currentMediaItem?.mediaId?.startsWith("abs:") != true) return null
        return (starts.getOrNull(c.currentMediaItemIndex) ?: 0.0) + c.currentPosition / 1000.0
    }

    fun seek(t: Double) {
        val c = Player.controller ?: return
        val to = t.coerceIn(0.0, ((now?.duration ?: t) - 1).coerceAtLeast(0.0))
        val i = fileAt(starts, to)
        c.seekTo(i, ((to - starts.getOrElse(i) { 0.0 }) * 1000).toLong())
    }

    fun skip(seconds: Double) { time()?.let { seek(it + seconds) } }

    fun chapterStep(by: Int) {
        val b = now ?: return
        val t = time() ?: return
        val i = chapterAt(b.chapters, t)
        if (i < 0) { skip(by * 300.0); return }
        // Going back early in a chapter goes to the one before; later on it restarts this one.
        val target = if (by < 0 && t - b.chapters[i].start > 4) i else i + by
        b.chapters.getOrNull(target.coerceAtLeast(0))?.let { seek(it.start) }
    }

    /** Playback has begun: make sure your place is being kept. */
    fun started() { if (now != null) startSync() }

    /** While playing: writes your place down every 5 seconds and tells the server every 15. */
    private fun startSync() {
        if (syncJob?.isActive == true) return
        syncJob = scope.launch {
            var last = System.currentTimeMillis()
            var n = 0
            while (isActive) {
                if (session == null && Player.isPlaying && n % 6 == 0) attach()
                delay(5_000)
                val t = time() ?: break
                val ms = System.currentTimeMillis()
                val playing = Player.isPlaying
                if (playing && !Cast.onTv) owed += (ms - last) / 1000.0
                last = ms
                if (!playing) continue
                val at = note(t)
                lineUp(t)
                if (++n % 3 == 0) send(t, at)
            }
        }
    }

    private suspend fun send(t: Double, at: Long) = sending.withLock {
        val sid = session ?: return@withLock
        val k = key ?: return@withLock
        val seconds = owed
        val code = withContext(Dispatchers.IO) { runCatching { ask("POST", "/api/session/$sid/sync", JSONObject().put("currentTime", t).put("timeListened", seconds)).first }.getOrDefault(0) }
        if (session != sid) return@withLock
        if (code in 200..299) { owed = (owed - seconds).coerceAtLeast(0.0); sent(k, at) }
        // The server restarted and lost the session: the next round gets a new one.
        else if (code == 404) session = null
    }

    /** Saves your place straight away (e.g. on pause). */
    fun saveNow() {
        if (now == null) return
        val t = time() ?: return
        val at = note(t)
        scope.launch { send(t, at) }
    }

    private class Leaving(val session: String?, val key: String, val t: Double?, val at: Long, val owed: Double)

    /** Takes note of everything while the book is still loaded, because the next thing is about to replace it. */
    private fun leave(): Leaving? {
        val k = key ?: return null
        val t = if (session != null || syncJob?.isActive == true) time() else null
        val l = Leaving(session, k, t, if (t != null) note(t) else 0, owed)
        session = null; now = null; owed = 0.0; next = null; alone = null; lastLook = 0
        syncJob?.cancel(); syncJob = null
        return l
    }

    private suspend fun finish(l: Leaving?) {
        val sid = l?.session ?: return
        withContext(Dispatchers.IO) {
            val code = runCatching { ask("POST", "/api/session/$sid/close", l.t?.let { JSONObject().put("currentTime", it).put("timeListened", l.owed) } ?: JSONObject()).first }.getOrDefault(0)
            if (code in 200..299 && l.t != null) sent(l.key, l.at)
        }
    }

    /** Saves the final position and ends the session, when something else starts. */
    suspend fun close() = finish(leave())
    fun end() { val l = leave() ?: return; scope.launch { finish(l) } }
}

/** 3725 -> "1:02:05" */
fun clock(seconds: Double): String {
    val s = seconds.toLong().coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** 31200 -> "8h 40m" */
fun span(seconds: Double): String {
    val m = (seconds / 60).toLong().coerceAtLeast(0)
    return if (m >= 60) "${m / 60}h %02dm".format(m % 60) else "${m}m"
}
