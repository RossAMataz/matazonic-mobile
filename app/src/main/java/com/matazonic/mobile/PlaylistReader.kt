package com.matazonic.mobile

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** A song on someone else's list: just its name, never its sound. */
data class Wanted(val title: String, val artist: String, val seconds: Int = 0, val album: String = "")

/** @param cut what to say when the service only showed part of the list. @param picture the address of its cover. */
data class SongList(val name: String, val songs: List<Wanted>, val cut: String? = null, val picture: String? = null)

/** Reads the song names from a public playlist link, the same page anyone sees without signing in, or from a playlist file. */
object PlaylistReader {
    // Its own client, so nothing of yours is ever sent to these sites.
    private val http by lazy { OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build() }
    private const val BROWSER = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0 Mobile Safari/537.36"
    private const val HUGE = 12L * 1024 * 1024

    /** Page address to (final address, text). Swapped out in tests. */
    internal var fetch: (String) -> Pair<String, String> = { u ->
        http.newCall(Request.Builder().url(u).header("User-Agent", BROWSER).header("Accept-Language", "en-GB,en").build()).execute().use { r ->
            if (r.code == 404) throw SubsonicException("That playlist wasn't found. Check it's set to public.")
            if (!r.isSuccessful) throw SubsonicException("${r.request.url.host} wouldn't show that playlist (${r.code}). Check it's public, or use a file instead.")
            val src = r.body!!.source()
            if (src.request(HUGE)) throw SubsonicException("That page is too big to read")
            r.request.url.toString() to src.buffer.clone().readUtf8()
        }
    }

    /** The playlist's cover, or null if it can't be had. */
    internal var fetchPicture: (String) -> Pair<ByteArray, String>? = { u ->
        http.newCall(Request.Builder().url(u).header("User-Agent", BROWSER).build()).execute().use { r ->
            val src = r.body?.source(); val type = r.body?.contentType()?.let { "${it.type}/${it.subtype}" }.orEmpty()
            if (!r.isSuccessful || src == null || type !in setOf("image/jpeg", "image/png", "image/webp", "image/gif") || src.request(8L * 1024 * 1024)) null else src.buffer.clone().readByteArray() to type
        }
    }

    enum class Service(val label: String) { Spotify("Spotify"), YouTube("YouTube Music"), Deezer("Deezer"), Apple("Apple Music"), Tidal("TIDAL") }

    /** The first web address in some shared text. */
    fun linkIn(text: String): String? = Regex("https?://\\S+").find(text)?.value?.trimEnd('.', ',', ')', '"')

    private fun HttpUrl.on(vararg hosts: String) = hosts.any { host == it || host.endsWith(".$it") }
    private fun HttpUrl.after(word: String) = pathSegments.indexOf(word).takeIf { it >= 0 }?.let { pathSegments.getOrNull(it + 1) }?.takeIf { it.isNotBlank() }

    /** Which service a link is for, and the playlist's id there. */
    fun which(link: String): Pair<Service, String>? {
        val u = link.toHttpUrlOrNull() ?: return null
        return when {
            u.on("spotify.com") -> u.after("playlist")?.let { Service.Spotify to "playlist/$it" } ?: u.after("album")?.let { Service.Spotify to "album/$it" }
            u.on("youtube.com", "youtu.be") -> u.queryParameter("list")?.takeIf { it.isNotBlank() }?.let { Service.YouTube to it }
            u.on("deezer.com") -> u.after("playlist")?.takeIf { it.all(Char::isDigit) }?.let { Service.Deezer to it }
            u.on("music.apple.com") -> if ("playlist" in u.pathSegments || "album" in u.pathSegments) Service.Apple to link else null
            u.on("tidal.com") -> u.after("playlist")?.let { Service.Tidal to it }
            else -> null
        }
    }

    private val short = listOf("spotify.link", "spotify.app.link", "link.deezer.com", "deezer.page.link", "dzr.page.link")

    suspend fun link(text: String): SongList = withContext(Dispatchers.IO) {
        val link = linkIn(text) ?: throw SubsonicException("Paste a playlist link that starts with https://")
        val u = link.toHttpUrlOrNull() ?: throw SubsonicException("That link doesn't look right")
        // Share buttons often give a short link that leads to the real one.
        val found = which(link) ?: (if (u.host in short) which(fetch(link).first) else null) ?: throw SubsonicException(
            if (u.on("spotify.com", "youtube.com", "youtu.be", "deezer.com", "music.apple.com", "tidal.com") || u.host in short) "That isn't a playlist link. Open the playlist, then use Share and Copy link."
            else "Links from ${u.host} can't be read yet. Save the playlist as a CSV or M3U file and choose that instead.")
        val (service, id) = found
        val list = try {
            when (service) {
                Service.Spotify -> spotify(id)
                Service.YouTube -> youTube(fetch("https://music.youtube.com/playlist?list=${java.net.URLEncoder.encode(id, "UTF-8")}").second)
                Service.Deezer -> deezer(id)
                Service.Apple -> apple(fetch(id).second)
                Service.Tidal -> tidal(fetch("https://embed.tidal.com/playlists/$id").second)
            }
        } catch (e: SubsonicException) { throw e } catch (e: java.io.IOException) { throw SubsonicException("Couldn't reach ${service.label}. Check you're online.") }
        catch (e: Exception) { throw SubsonicException("${service.label} has changed how it shows playlists, so this link can't be read. Use a file instead.") }
        if (list.songs.isEmpty()) throw SubsonicException("No songs could be read from that link. Check the playlist is public, or use a file instead.")
        list.copy(name = list.name.ifBlank { "${service.label} playlist" })
    }

    // ---------------------------------------------------------------- the services

    private fun between(s: String, from: String, to: String): String? { val a = s.indexOf(from); if (a < 0) return null; val b = s.indexOf(to, a + from.length); return if (b < 0) null else s.substring(a + from.length, b) }
    /** The contents of a script tag with this id. */
    private fun script(page: String, id: String): String? { val at = Regex("<script[^>]*id=\"?$id\"?[^>]*>").find(page) ?: return null; val end = page.indexOf("</script>", at.range.last); return if (end < 0) null else page.substring(at.range.last + 1, end) }

    private fun cutShort(shown: Int, of: Int?, label: String) = "$label only shows the first $shown songs${if (of != null) " of $of" else ""} by link. For the rest, choose a file instead."

    private fun spotify(id: String): SongList {
        val s = spotifyPage(fetch("https://open.spotify.com/embed/$id").second)
        if (s.songs.size < 100) return s
        val all = runCatching { Regex("music:song_count\" content=\"(\\d+)").find(fetch("https://open.spotify.com/$id").second)?.groupValues?.get(1)?.toInt() }.getOrNull()
        return if (all != null && all <= s.songs.size) s else s.copy(cut = cutShort(s.songs.size, all, "Spotify"))
    }

    internal fun spotifyPage(page: String): SongList {
        val e = JSONObject(script(page, "__NEXT_DATA__") ?: return SongList("", emptyList())).getJSONObject("props").getJSONObject("pageProps")
            // A private or missing playlist has a page, but nothing on it.
            .optJSONObject("state")?.optJSONObject("data")?.optJSONObject("entity") ?: return SongList("", emptyList())
        val art = (e.optJSONObject("coverArt")?.optJSONArray("sources") ?: JSONArray()).objects().maxByOrNull { it.optInt("width") }?.optString("url")
        return SongList(e.optString("name").ifBlank { e.optString("title") }, picture = picture(art), songs = (e.optJSONArray("trackList") ?: JSONArray()).objects().filter { it.optString("entityType", "track") == "track" }
            .map { Wanted(it.optString("title"), it.optString("subtitle").replace('\u00a0', ' '), it.optInt("duration") / 1000) })
    }

    private fun deezer(id: String): SongList {
        val head = JSONObject(fetch("https://api.deezer.com/playlist/$id").second)
        if (head.has("error")) throw SubsonicException("Deezer couldn't find that playlist. Check it's set to public.")
        val songs = mutableListOf<Wanted>()
        for (page in 0 until 50) {
            val o = JSONObject(fetch("https://api.deezer.com/playlist/$id/tracks?limit=100&index=${page * 100}").second)
            val got = (o.optJSONArray("data") ?: JSONArray()).objects()
            songs += got.map { Wanted(it.optString("title"), it.optJSONObject("artist")?.optString("name").orEmpty(), it.optInt("duration"), it.optJSONObject("album")?.optString("title").orEmpty()) }
            if (got.isEmpty() || !o.has("next")) break
        }
        return SongList(head.optString("title"), songs, picture = picture(head.optString("picture_xl")))
    }

    internal fun apple(page: String): SongList {
        val raw = (script(page, "serialized-server-data") ?: return SongList("", emptyList())).trim()
        val data = if (raw.startsWith("[")) JSONArray(raw) else JSONObject(raw).getJSONArray("data")
        val sections = data.getJSONObject(0).getJSONObject("data").getJSONArray("sections").objects()
        val head = sections.firstOrNull { it.optString("itemKind") == "containerDetailHeaderLockup" }?.optJSONArray("items")?.optJSONObject(0)
        val name = head?.optString("title").orEmpty()
        val art = head?.optJSONObject("artwork")?.let { it.optJSONObject("dictionary") ?: it }?.optString("url")?.replace("{w}", "1000")?.replace("{h}", "1000")?.replace("{c}", "bb")?.replace("{f}", "jpg")
        return SongList(picture = picture(art), name = name.ifBlank { between(page, "property=\"og:title\" content=\"", "\"")?.let(::plain).orEmpty() }, songs = sections.filter { it.optString("itemKind") == "trackLockup" }.flatMap { (it.optJSONArray("items") ?: JSONArray()).objects() }.map {
            Wanted(it.optString("title"), it.optString("artistName"), it.optInt("duration") / 1000, it.optJSONArray("tertiaryLinks")?.optJSONObject(0)?.optString("title").orEmpty())
        })
    }

    internal fun tidal(page: String): SongList {
        fun slot(item: String, name: String) = Regex("slot=\"?$name\"?>(.*?)</(?:span|time)>", RegexOption.DOT_MATCHES_ALL).find(item)?.groupValues?.get(1)?.let(::plain).orEmpty()
        val songs = page.split("<list-item").drop(1).map { it.substringBefore("</list-item>") }.map { Wanted(slot(it, "title"), slot(it, "artist"), seconds(slot(it, "duration"))) }.filter { it.title.isNotBlank() }
        val name = Regex("<h1[^>]*>(.*?)</h1>", RegexOption.DOT_MATCHES_ALL).find(page)?.groupValues?.get(1)?.let(::plain).orEmpty()
        return SongList(name, songs, if (songs.isNotEmpty() && songs.size % 50 == 0) "TIDAL may only have shown the first ${songs.size} songs. If any are missing, choose a file instead." else null, picture(Regex("https://resources\\.tidal\\.com/images/[0-9a-f/]+/640x640\\.jpg").find(page.substringBefore("<list-item"))?.value))
    }

    internal fun youTube(page: String): SongList {
        // The page's own data, written inside it as quoted text. The biggest piece is the playlist.
        var best = ""; var at = page.indexOf("initialData.push(")
        while (at >= 0) {
            val start = page.indexOf("data: '", at); if (start < 0) break
            var i = start + 7; while (i < page.length && page[i] != '\'') i += if (page[i] == '\\') 2 else 1
            if (i - start > best.length) best = page.substring(start + 7, i.coerceAtMost(page.length))
            at = page.indexOf("initialData.push(", i.coerceAtMost(page.length))
        }
        if (best.isEmpty()) return SongList("", emptyList())
        val o = JSONObject(unquote(best))
        val shelf = findAll(o, "musicPlaylistShelfRenderer").firstOrNull() as? JSONObject ?: return SongList("", emptyList())
        fun JSONObject.words(k: String) = (optJSONObject(k)?.optJSONArray("runs") ?: JSONArray()).objects().joinToString("") { it.optString("text") }
        val songs = findAll(shelf, "musicResponsiveListItemRenderer").filterIsInstance<JSONObject>().map { r ->
            val cols = (r.optJSONArray("flexColumns") ?: JSONArray()).objects().mapNotNull { it.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.words("text") }
            val fixed = (r.optJSONArray("fixedColumns") ?: JSONArray()).objects().mapNotNull { it.optJSONObject("musicResponsiveListItemFixedColumnRenderer")?.words("text") }
            Wanted(cols.getOrElse(0) { "" }, cols.getOrElse(1) { "" }.removeSuffix(" - Topic").removeSuffix("VEVO"), (fixed + cols.drop(2)).firstNotNullOfOrNull { t -> seconds(t).takeIf { it > 0 } } ?: 0)
        }.filter { it.title.isNotBlank() }
        val name = (findAll(o, "musicResponsiveHeaderRenderer").firstOrNull() as? JSONObject)?.words("title").orEmpty()
        val more = findAll(shelf, "continuationItemRenderer").isNotEmpty() || findAll(shelf, "nextContinuationData").isNotEmpty()
        return SongList(name.ifBlank { between(page, "<title>", "</title>")?.let(::plain).orEmpty() }, songs, if (more) cutShort(songs.size, null, "YouTube Music") else null, picture(between(page, "property=\"og:image\" content=\"", "\"")?.let(::plain)))
    }

    private fun picture(url: String?) = url?.takeIf { it.startsWith("https://") && it.toHttpUrlOrNull() != null }

    private fun findAll(o: Any?, key: String, into: MutableList<Any> = mutableListOf()): List<Any> {
        when (o) {
            is JSONObject -> o.keys().forEach { k -> val v = o.get(k); if (k == key) into += v else findAll(v, key, into) }
            is JSONArray -> for (i in 0 until o.length()) findAll(o.get(i), key, into)
        }
        return into
    }

    /** Undoes JavaScript's \x22-style quoting. */
    internal fun unquote(s: String) = buildString(s.length) {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c != '\\' || i + 1 >= s.length) { append(c); i++; continue }
            when (val n = s[i + 1]) {
                'x' -> { append(s.substring(i + 2, i + 4).toInt(16).toChar()); i += 4 }
                'u' -> { append(s.substring(i + 2, i + 6).toInt(16).toChar()); i += 6 }
                'n' -> { append('\n'); i += 2 }; 't' -> { append('\t'); i += 2 }; 'r' -> { append('\r'); i += 2 }
                else -> { append(n); i += 2 }
            }
        }
    }

    /** Web page text without its tags and codes. */
    internal fun plain(s: String): String = Regex("&(#x?[0-9a-fA-F]+|amp|lt|gt|quot|apos|nbsp);").replace(s.replace(Regex("<[^>]*>"), "")) { m ->
        when (val c = m.groupValues[1]) {
            "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; "nbsp" -> " "
            else -> runCatching { String(Character.toChars(if (c.startsWith("#x")) c.drop(2).toInt(16) else c.drop(1).toInt())) }.getOrDefault("")
        }
    }.replace(Regex("\\s+"), " ").trim()

    /** "3:29" or "1:02:03". */
    internal fun seconds(t: String): Int = if (!Regex("\\d+(:\\d\\d){1,2}").matches(t.trim())) 0 else t.trim().split(':').fold(0) { a, b -> a * 60 + b.toInt() }

    // ---------------------------------------------------------------- files

    /** CSV, TSV, M3U, XSPF, or plain "Artist - Title" lines. */
    fun file(name: String, text: String): SongList {
        val t = text.removePrefix("\uFEFF"); val title = name.substringBeforeLast('.').replace('_', ' ').trim()
        val songs = when {
            t.contains("<playlist", true) && t.contains("<track", true) -> xspf(t)
            t.trimStart().startsWith("#EXTM3U") || name.endsWith(".m3u", true) || name.endsWith(".m3u8", true) -> m3u(t)
            else -> table(t) ?: t.lines().mapNotNull(::line)
        }.filter { it.title.isNotBlank() }
        if (songs.isEmpty()) throw SubsonicException("No songs could be read from that file. It needs to be CSV, TSV, M3U, XSPF, or a text file with Artist - Title on each line.")
        return SongList(title.ifBlank { "Imported playlist" }, songs)
    }

    private fun line(l: String): Wanted? {
        val s = l.trim().replace(Regex("^\\d{1,4}[.)]\\s+"), ""); if (s.isBlank() || s.startsWith("#")) return null
        val p = s.split(Regex("\\s+[-–—]\\s+"), 2)
        return if (p.size == 2) Wanted(p[1], p[0]) else Wanted(s, "")
    }

    private fun m3u(t: String): List<Wanted> {
        val out = mutableListOf<Wanted>(); var info: Wanted? = null
        t.lines().map { it.trim() }.forEach { l ->
            when {
                l.startsWith("#EXTINF:") -> info = line(l.substringAfter(','))?.copy(seconds = l.removePrefix("#EXTINF:").takeWhile { it.isDigit() }.toIntOrNull() ?: 0)
                l.isBlank() || l.startsWith("#") -> Unit
                else -> { (info ?: line(l.replace('\\', '/').substringAfterLast('/').substringBeforeLast('.').replace(Regex("^\\d{1,3}\\s*[-.]?\\s+"), "")))?.let { out += it }; info = null }
            }
        }
        return out
    }

    private fun xspf(t: String): List<Wanted> = t.split(Regex("<track>", RegexOption.IGNORE_CASE)).drop(1).map { it.substringBefore("</track>") }.map { x ->
        fun tag(n: String) = between(x, "<$n>", "</$n>")?.let(::plain).orEmpty()
        Wanted(tag("title"), tag("creator"), (tag("duration").toLongOrNull() ?: 0L).div(1000).toInt(), tag("album"))
    }

    /** Null when the first line doesn't name a song column. */
    private fun table(t: String): List<Wanted>? {
        val first = t.lineSequence().firstOrNull { it.isNotBlank() } ?: return null
        val split = listOf('\t', ';', ',').maxByOrNull { c -> first.count { it == c } }!!
        val rows = cells(t, split); val head = rows.firstOrNull()?.map { it.trim().lowercase() } ?: return null
        fun col(vararg names: String) = names.firstNotNullOfOrNull { n -> head.indexOf(n).takeIf { it >= 0 } }
        val title = col("track name", "title", "track", "song", "name", "song name", "track title") ?: return null
        val artist = col("artist name(s)", "artist name", "artist", "artists", "artist names", "creator"); val album = col("album name", "album", "album title")
        val ms = col("track duration (ms)", "duration (ms)", "duration_ms", "durationms"); val sec = col("duration", "length", "time", "duration (s)", "seconds")
        return rows.drop(1).filter { it.size > title }.map { r ->
            fun at(i: Int?) = i?.let(r::getOrNull)?.trim().orEmpty()
            Wanted(at(title), at(artist), at(ms).toDoubleOrNull()?.div(1000)?.toInt() ?: at(sec).let { s -> seconds(s).takeIf { it > 0 } ?: s.toDoubleOrNull()?.toInt()?.let { if (it > 20_000) it / 1000 else it } ?: 0 }, at(album))
        }
    }

    private fun cells(t: String, split: Char): List<List<String>> {
        val rows = mutableListOf<List<String>>(); var row = mutableListOf<String>(); val cell = StringBuilder(); var quoted = false; var i = 0
        fun endRow() { row += cell.toString(); cell.clear(); if (row.any { it.isNotBlank() }) rows += row; row = mutableListOf() }
        while (i < t.length) {
            val c = t[i]
            when {
                quoted && c == '"' && t.getOrNull(i + 1) == '"' -> { cell.append('"'); i++ }
                c == '"' && (quoted || cell.isEmpty()) -> quoted = !quoted
                quoted -> cell.append(c)
                c == split -> { row += cell.toString(); cell.clear() }
                c == '\n' -> endRow()
                c != '\r' -> cell.append(c)
            }
            i++
        }
        endRow(); return rows
    }
}
