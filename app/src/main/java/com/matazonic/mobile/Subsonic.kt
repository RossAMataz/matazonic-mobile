package com.matazonic.mobile

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

data class Library(val id: String, val name: String)

data class Artist(val id: String, val name: String, val coverArt: String?, val albumCount: Int, val mbid: String = "")

data class Genre(val name: String, val albumCount: Int)

/** A song with its play stats (from Navidrome's own API). */
data class SongStat(val song: Song, val playCount: Int, val playDate: String)

data class RadioStation(val id: String, val name: String, val streamUrl: String, val homePage: String)

data class ArtistInfo(val bio: String, val imageUrl: String?, val similar: List<Artist> = emptyList(), val mbid: String = "")

data class LyricLine(val startMs: Long?, val text: String)

data class SearchResult(val artists: List<Artist>, val albums: List<Album>, val songs: List<Song>)

data class Playlist(
    val id: String, val name: String, val songCount: Int, val duration: Int, val coverArt: String?, val owner: String,
    /** One the server fills by itself from rules, or somebody else's. */
    val fixed: Boolean = false,
)

/** The queue the server is holding, and which app left it there. */
data class SharedQueue(val songs: List<Song>, val index: Int, val position: Long, val by: String, val changed: String)

data class Album(
    val id: String,
    val name: String,
    val artist: String,
    val coverArt: String?,
    val year: Int,
    val created: String,
    val played: String,
    val playCount: Int,
    val songCount: Int,
    val artistId: String = "",
    val genre: String = "",
    /** "Album", "EP", "Live" and so on, from the music files' tags. */
    val types: List<String> = emptyList(),
    val compilation: Boolean = false,
    val starred: Boolean = false,
    /** The day it came out, like 20261204. Zeros where the month or day isn't known. */
    val released: Int = 0,
)

data class Song(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val coverArt: String?,
    val duration: Int,
    val track: Int,
    val year: Int = 0,
    val suffix: String = "",
    val bitRate: Int = 0,
    val samplingRate: Int = 0,
    val trackGain: Double? = null,
    val albumGain: Double? = null,
    val trackPeak: Double? = null,
    val albumPeak: Double? = null,
    val starred: Boolean = false,
    val artistId: String = "",
    val albumId: String = "",
    val genre: String = "",
    val rating: Int = 0,
    val bitDepth: Int = 0,
    /** A download made smaller than the original. */
    val converted: Boolean = false,
    /** Which disc of the album, or 0 when unknown. */
    val disc: Int = 0,
    /** Who the album is by, when the server says. */
    val albumArtist: String = "",
    val playCount: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("title", title); put("artist", artist); put("album", album); put("coverArt", coverArt ?: "")
        put("duration", duration); put("track", track); put("year", year); put("suffix", suffix); put("bitRate", bitRate)
        put("samplingRate", samplingRate); put("starred", starred); put("artistId", artistId); put("albumId", albumId); put("genre", genre); put("rating", rating); put("bitDepth", bitDepth); put("converted", converted); put("disc", disc)
        trackGain?.let { put("tg", it) }; albumGain?.let { put("ag", it) }; trackPeak?.let { put("tp", it) }; albumPeak?.let { put("ap", it) }
    }

    companion object {
        fun fromJson(o: JSONObject) = Song(
            id = o.optString("id"), title = o.optString("title"), artist = o.optString("artist"), album = o.optString("album"),
            coverArt = o.optString("coverArt").ifEmpty { null }, duration = o.optInt("duration"), track = o.optInt("track"),
            year = o.optInt("year"), suffix = o.optString("suffix"), bitRate = o.optInt("bitRate"), samplingRate = o.optInt("samplingRate"),
            trackGain = o.optDouble("tg").takeIf { !it.isNaN() }, albumGain = o.optDouble("ag").takeIf { !it.isNaN() },
            trackPeak = o.optDouble("tp").takeIf { !it.isNaN() }, albumPeak = o.optDouble("ap").takeIf { !it.isNaN() },
            starred = o.optBoolean("starred"), artistId = o.optString("artistId"), albumId = o.optString("albumId"), genre = o.optString("genre"),
            rating = o.optInt("rating"), bitDepth = o.optInt("bitDepth"), converted = o.optBoolean("converted"), disc = o.optInt("disc"),
        )
    }
}

/** Album order: disc by disc, then by track. */
val albumOrder: Comparator<Song> = compareBy({ it.disc }, { it.track })

/** Hearts changed on this phone since the lists were loaded, so every list agrees. */
object Stars { val changed = androidx.compose.runtime.mutableStateMapOf<String, Boolean>() }
val Song.loved: Boolean get() = Stars.changed[id] ?: starred

class SubsonicException(message: String) : Exception(message)

fun normalizeServer(s: String): String = s.trim().trimEnd('/').let {
    val withScheme = if (it.startsWith("http://") || it.startsWith("https://")) it else "http://$it"
    // Tailscale addresses (Funnel / Serve) only answer over https.
    val host = runCatching { java.net.URI(withScheme).host }.getOrNull() ?: ""
    if (withScheme.startsWith("http://") && host.endsWith(".ts.net")) "https://" + withScheme.removePrefix("http://") else withScheme
}

/** Subsonic token authentication: md5(password + salt), so the password itself is never sent. */
fun subsonicToken(password: String, salt: String): String =
    MessageDigest.getInstance("MD5").digest((password + salt).toByteArray()).joinToString("") { "%02x".format(it) }

/** Minimal Subsonic / OpenSubsonic client for Navidrome, with a home and an away address. */
class Subsonic(
    server: String, private val user: String, private val pass: String, away: String = "", fixedSalt: String = "",
    /** Kids profile: limit everything to these libraries. */
    val allowed: Set<String> = emptySet(),
) {
    private val roots = listOf(server, away).filter { it.isNotBlank() }.map(::normalizeServer).distinct()

    /** The address currently in use. */
    @Volatile var root: String = roots.first()
        private set
    val usingAway: Boolean get() = roots.size > 1 && root != roots.first()

    // A salt saved with the profile keeps cover-art links identical between launches, so the artwork cache works.
    private val salt = fixedSalt.ifBlank { UUID.randomUUID().toString().replace("-", "").take(12) }
    private val token = subsonicToken(pass, salt)

    companion object {
        val http: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .addInterceptor(BookAuth)
            .build()
    }

    fun url(method: String, params: List<Pair<String, String>> = emptyList(), base: String = root): String {
        val q = params.joinToString("") { "&${it.first}=${Uri.encode(it.second)}" }
        return "$base/rest/$method?u=${Uri.encode(user)}&t=$token&s=$salt&v=1.16.1&c=MatazonicMobile&f=json$q"
    }

    private fun callAt(base: String, method: String, params: List<Pair<String, String>>): JSONObject =
        http.newCall(Request.Builder().url(url(method, params, base)).build()).execute().use { r ->
            if (!r.isSuccessful) throw SubsonicException("Server replied ${r.code}")
            val body = JSONObject(r.body?.string() ?: "{}").optJSONObject("subsonic-response")
                ?: throw SubsonicException("That doesn't look like a Navidrome server")
            if (body.optString("status") != "ok") {
                throw SubsonicException(body.optJSONObject("error")?.optString("message") ?: "Unknown error")
            }
            body
        }

    /** Calls the current address; if it can't be reached, tries the other one and sticks with whichever works. */
    private suspend fun call(method: String, params: List<Pair<String, String>> = emptyList()): JSONObject =
        withContext(Dispatchers.IO) {
            try {
                callAt(root, method, params)
            } catch (e: IOException) {
                for (other in roots - root) {
                    try {
                        val res = callAt(other, method, params)
                        root = other
                        return@withContext res
                    } catch (_: IOException) { }
                }
                throw e
            }
        }

    /** Back on the home network? Switch back to the home address. */
    suspend fun preferHome() = withContext(Dispatchers.IO) {
        if (!usingAway) return@withContext
        runCatching { callAt(roots.first(), "ping", emptyList()); root = roots.first() }
    }

    suspend fun ping() { call("ping") }

    /** Like "navidrome 0.54.3", for the About page. */
    suspend fun serverVersion(): String = call("ping").let { "${it.optString("type")} ${it.optString("serverVersion").substringBefore(' ')}" }.trim()

    suspend fun libraries(all: Boolean = false): List<Library> =
        (call("getMusicFolders").optJSONObject("musicFolders")?.optJSONArray("musicFolder") ?: JSONArray())
            .objects().map { Library(it.optString("id"), it.optString("name")) }
            .filter { all || allowed.isEmpty() || it.id in allowed }

    /** For a kids profile, asks each allowed library in turn when no library was given. */
    private suspend fun <T> limited(folder: String?, fetch: suspend (String?) -> List<T>): List<T> =
        if (folder != null || allowed.isEmpty()) fetch(folder)
        else coroutineScope { allowed.map { async { fetch(it) } }.awaitAll() }.flatten()

    suspend fun albumList(type: String, size: Int, folder: String?, offset: Int = 0, extra: List<Pair<String, String>> = emptyList()): List<Album> {
        if (folder == null && allowed.isNotEmpty()) {
            val all = limited(null) { albumList(type, size, it, offset, extra) }.distinctBy { it.id }
            return when (type) {
                "newest" -> all.sortedByDescending { it.created }
                "recent" -> all.sortedByDescending { it.played }
                "frequent" -> all.sortedByDescending { it.playCount }
                "alphabeticalByName", "starred" -> all.sortedBy { it.name.lowercase() }
                "byYear" -> all.sortedBy { it.year }
                else -> all.shuffled()
            }.take(size)
        }
        val p = mutableListOf("type" to type, "size" to size.toString(), "offset" to offset.toString())
        if (folder != null) p += "musicFolderId" to folder
        p += extra
        return (call("getAlbumList2", p).optJSONObject("albumList2")?.optJSONArray("album") ?: JSONArray())
            .objects().map(::parseAlbum)
    }

    /**
     * Every album in a library, or in all of them, by name. The first ones are handed over as soon as they're here. Libraries the
     * profile can use are read one at a time, because their lists can't be joined up a page at a time.
     */
    suspend fun everyAlbum(folder: String?, soFar: suspend (List<Album>) -> Unit = {}): List<Album> = coroutineScope {
        val all = LinkedHashMap<String, Album>()
        for (f in if (folder != null) listOf(folder) else allowed.toList().ifEmpty { listOf(null) }) {
            suspend fun page(at: Int) = albumList("alphabeticalByName", 500, f, at)
            val first = page(0); first.forEach { all[it.id] = it }
            if (first.isEmpty()) continue
            soFar(all.values.toList())
            // Some servers send fewer at a time than they're asked for, so it's only the end when nothing comes back.
            var at = first.size; val step = first.size
            while (true) {
                val three = (0 until 3).map { i -> async { page(at + i * step) } }.awaitAll()
                three.forEach { p -> p.forEach { all[it.id] = it } }
                if (three.any { it.size < step }) break
                at += 3 * step
            }
        }
        all.values.toList()
    }

    suspend fun album(id: String): Pair<Album, List<Song>> {
        val o = call("getAlbum", listOf("id" to id)).getJSONObject("album")
        return parseAlbum(o) to (o.optJSONArray("song") ?: JSONArray()).objects().map(::parseSong)
    }

    suspend fun randomSongs(size: Int, folder: String?, genre: String? = null): List<Song> {
        if (folder == null && allowed.isNotEmpty()) return limited(null) { randomSongs(size, it, genre) }.shuffled().take(size)
        val p = mutableListOf("size" to size.toString())
        if (folder != null) p += "musicFolderId" to folder
        if (!genre.isNullOrBlank()) p += "genre" to genre
        return (call("getRandomSongs", p).optJSONObject("randomSongs")?.optJSONArray("song") ?: JSONArray())
            .objects().map(::parseSong)
    }

    suspend fun playlists(): List<Playlist> =
        (call("getPlaylists").optJSONObject("playlists")?.optJSONArray("playlist") ?: JSONArray())
            .objects().map(::parsePlaylist)

    suspend fun playlist(id: String): Pair<Playlist, List<Song>> {
        val o = call("getPlaylist", listOf("id" to id)).getJSONObject("playlist")
        return parsePlaylist(o) to (o.optJSONArray("entry") ?: JSONArray()).objects().map(::parseSong)
    }

    suspend fun addToPlaylist(playlistId: String, songIds: List<String>) {
        call("updatePlaylist", listOf("playlistId" to playlistId) + songIds.map { "songIdToAdd" to it })
    }

    suspend fun createPlaylist(name: String, songIds: List<String>) {
        call("createPlaylist", listOf("name" to name) + songIds.map { "songId" to it })
    }

    /** A new playlist of any length, sent a hundred songs at a time. Gives back its id. */
    suspend fun newPlaylist(name: String, songIds: List<String>): String? {
        val o = call("createPlaylist", listOf("name" to name) + songIds.take(100).map { "songId" to it }).optJSONObject("playlist")
        val id = o?.optString("id")?.takeIf { it.isNotBlank() } ?: playlists().filter { it.name == name }.maxByOrNull { if (it.songCount == songIds.take(100).size) 1 else 0 }?.id
        if (songIds.size > 100) { if (id == null) throw SubsonicException("Only the first 100 songs were saved"); songIds.drop(100).chunked(100).forEach { addToPlaylist(id, it) } }
        return id
    }

    /**
     * The server ranks every song with these words anywhere, album names included, and only sends the first few. "in the fire" can
     * be swamped by an album called Fire in the Booth, so the exact words are asked for as well and the closest names go first.
     */
    suspend fun search(query: String): SearchResult = coroutineScope {
        val q = query.replace("\"", " ").trim()
        val folders: List<String?> = allowed.toList().ifEmpty { listOf(null) }
        val exact = if (q.contains(' ')) folders.map { f -> async { try { searchIn("\"$q\"", f) } catch (e: java.io.IOException) { null } catch (e: SubsonicException) { null } } } else emptyList()
        val parts = folders.map { async { searchIn(q, it) } }.awaitAll().let { usual -> exact.awaitAll().filterNotNull() + usual }
        SearchResult(
            closest(q, parts.flatMap { it.artists }.distinctBy { it.id }) { it.name to "" }, closest(q, parts.flatMap { it.albums }.distinctBy { it.id }) { it.name to it.artist },
            closest(q, parts.flatMap { it.songs }.distinctBy { it.id }) { it.title to it.artist },
        )
    }

    private suspend fun searchIn(query: String, folder: String?): SearchResult {
        val p = mutableListOf("query" to query, "artistCount" to "12", "albumCount" to "20", "songCount" to "100")
        if (folder != null) p += "musicFolderId" to folder
        val o = call("search3", p)
            .optJSONObject("searchResult3") ?: return SearchResult(emptyList(), emptyList(), emptyList())
        return SearchResult(
            (o.optJSONArray("artist") ?: JSONArray()).objects().map(::parseArtist),
            (o.optJSONArray("album") ?: JSONArray()).objects().map(::parseAlbum),
            (o.optJSONArray("song") ?: JSONArray()).objects().map(::parseSong),
        )
    }

    suspend fun artist(id: String): Pair<Artist, List<Album>> {
        val o = call("getArtist", listOf("id" to id)).getJSONObject("artist")
        return parseArtist(o) to (o.optJSONArray("album") ?: JSONArray()).objects().map(::parseAlbum)
    }

    suspend fun artists(): List<Artist> = limited(null) { f ->
        (call("getArtists", if (f != null) listOf("musicFolderId" to f) else emptyList()).optJSONObject("artists")?.optJSONArray("index") ?: JSONArray()).objects()
            .flatMap { (it.optJSONArray("artist") ?: JSONArray()).objects().map(::parseArtist) }
    }.distinctBy { it.id }.sortedBy { it.name.lowercase() }

    suspend fun starredSongs(): List<Song> =
        (call("getStarred2").optJSONObject("starred2")?.optJSONArray("song") ?: JSONArray()).objects().map(::parseSong)

    suspend fun genres(): List<Genre> =
        (call("getGenres").optJSONObject("genres")?.optJSONArray("genre") ?: JSONArray()).objects()
            .map { Genre(it.optString("value"), it.optInt("albumCount")) }
            .filter { it.name.isNotBlank() && it.albumCount > 0 }
            .sortedBy { it.name.lowercase() }

    suspend fun radioStations(): List<RadioStation> =
        (call("getInternetRadioStations").optJSONObject("internetRadioStations")?.optJSONArray("internetRadioStation") ?: JSONArray())
            .objects().map { RadioStation(it.optString("id"), it.optString("name"), it.optString("streamUrl"), it.optString("homePageUrl")) }
            .filter { it.streamUrl.isNotBlank() }

    /** Biography and photo (Navidrome gets these from Last.fm / Spotify when set up). */
    suspend fun artistInfo(id: String): ArtistInfo {
        val o = call("getArtistInfo2", listOf("id" to id)).optJSONObject("artistInfo2") ?: return ArtistInfo("", null)
        val bio = o.optString("biography")
            .replace(Regex("<a [^>]*>.*?</a>\\.?"), "").replace(Regex("<[^>]+>"), "")
            .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").trim()
        val img = listOf("largeImageUrl", "mediumImageUrl").map { o.optString(it) }
            .firstOrNull { it.isNotBlank() && !it.contains("2a96cbd8b46e442fc41c2b86b821562f") }
        val like = (o.optJSONArray("similarArtist") ?: JSONArray()).objects().map(::parseArtist).filter { it.id.isNotBlank() && it.id != "-1" }
        return ArtistInfo(bio, img, like, o.optString("musicBrainzId"))
    }

    suspend fun song(id: String): Song = parseSong(call("getSong", listOf("id" to id)).getJSONObject("song"))

    suspend fun setRating(id: String, rating: Int) { call("setRating", listOf("id" to id, "rating" to rating.toString())) }

    suspend fun starAlbum(id: String, on: Boolean) { call(if (on) "star" else "unstar", listOf("albumId" to id)) }

    suspend fun star(id: String, on: Boolean) { call(if (on) "star" else "unstar", listOf("id" to id)) }

    /** Songs like this one, by how they sound if AudioMuse is connected or otherwise by what Last.fm knows (set up in Navidrome); falls back to random songs from the same genre. */
    suspend fun songRadio(song: Song, count: Int = 60): List<Song> {
        val similar = similar(song.id, count)
        val list = if (similar.size >= 5) similar else randomSongs(count, null, song.genre.ifBlank { null })
        return listOf(song) + list.filter { it.id != song.id }
    }

    private suspend fun similar(id: String, count: Int): List<Song> {
        if (Muse.on) try { Muse.similar(id, count).takeIf { it.size >= 5 }?.let { return it } } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { android.util.Log.w("Matazonic", "AudioMuse", e) }
        return listed(id, count)
    }

    private suspend fun listed(id: String, count: Int): List<Song> = runCatching {
        (call("getSimilarSongs", listOf("id" to id, "count" to count.toString())).optJSONObject("similarSongs")?.optJSONArray("song") ?: JSONArray()).objects().map(::parseSong)
    }.getOrDefault(emptyList())

    /** Music that goes with an album: songs like several of its own, with one of the album's coming round every so often. */
    suspend fun albumRadio(album: Album, songs: List<Song>, count: Int = 60): List<Song> = coroutineScope {
        val own = songs.map { it.id }.toSet(); val seeds = songs.shuffled()
        val like = seeds.take(4).map { s -> async { similar(s.id, 30) } }.awaitAll()
        val found = (0 until (like.maxOfOrNull { it.size } ?: 0)).flatMap { i -> like.mapNotNull { it.getOrNull(i) } }.filter { it.id !in own }.distinctBy { it.id }
        val rest = if (found.size >= 10) found else (found + randomSongs(count, null, album.genre.ifBlank { songs.firstOrNull { it.genre.isNotBlank() }?.genre })).filter { it.id !in own }.distinctBy { it.id }
        rest.take(count).chunked(5).flatMapIndexed { i, five -> listOfNotNull(seeds.getOrNull(i)) + five }.ifEmpty { seeds }
    }

    /** What other people play most by them (needs Last.fm set up in Navidrome). */
    suspend fun artistTop(name: String): List<Song> = runCatching {
        (call("getTopSongs", listOf("artist" to name, "count" to "10")).optJSONObject("topSongs")?.optJSONArray("song") ?: JSONArray()).objects().map(::parseSong)
    }.getOrDefault(emptyList())

    suspend fun artistRadio(artist: Artist, count: Int = 60): List<Song> {
        val similar = runCatching {
            (call("getSimilarSongs2", listOf("id" to artist.id, "count" to count.toString())).optJSONObject("similarSongs2")
                ?.optJSONArray("song") ?: JSONArray()).objects().map(::parseSong)
        }.getOrDefault(emptyList())
        if (similar.size >= 5) return similar
        val top = runCatching {
            (call("getTopSongs", listOf("artist" to artist.name, "count" to "50")).optJSONObject("topSongs")
                ?.optJSONArray("song") ?: JSONArray()).objects().map(::parseSong)
        }.getOrDefault(emptyList())
        if (top.isNotEmpty()) return top.shuffled()
        // Last resort: every song from the artist's albums.
        return artist(artist.id).second.take(10).flatMap { album(it.id).second }.shuffled().take(count)
    }

    /** Synced lyrics if the server has them (OpenSubsonic), otherwise plain lyrics. */
    suspend fun lyrics(song: Song): List<LyricLine> {
        val structured = runCatching {
            val list = call("getLyricsBySongId", listOf("id" to song.id)).optJSONObject("lyricsList")
                ?.optJSONArray("structuredLyrics") ?: JSONArray()
            val all = list.objects()
            val pick = all.firstOrNull { it.optBoolean("synced") } ?: all.firstOrNull()
            pick?.let { l ->
                val synced = l.optBoolean("synced")
                (l.optJSONArray("line") ?: JSONArray()).objects().map {
                    LyricLine(if (synced && it.has("start")) it.optLong("start") else null, it.optString("value"))
                }
            } ?: emptyList()
        }.getOrDefault(emptyList())
        if (structured.isNotEmpty()) return structured
        val plain = runCatching {
            call("getLyrics", listOf("artist" to song.artist, "title" to song.title)).optJSONObject("lyrics")?.optString("value") ?: ""
        }.getOrDefault("")
        return plain.lines().map { LyricLine(null, it) }.dropWhile { it.text.isBlank() }
    }

    // Navidrome's own API (the Subsonic one has no "most played songs" list).
    private var ndToken: String? = null

    /** Your most played songs, from these libraries or from all of them. */
    suspend fun topSongs(count: Int, libraries: Set<String> = emptySet()): List<SongStat> = songStats("playCount", "DESC", count, libraries).filter { it.playCount > 0 }

    private fun nativeToken(): String = ndToken ?: run {
        val body = JSONObject().put("username", user).put("password", pass).toString().toRequestBody("application/json".toMediaType())
        http.newCall(Request.Builder().url("$root/auth/login").post(body).build()).execute().use { r ->
            if (!r.isSuccessful) throw SubsonicException("Signing in to Navidrome failed (${r.code})")
            JSONObject(r.body?.string() ?: "{}").optString("token").ifEmpty { throw SubsonicException("No token") }
        }
    }.also { ndToken = it }

    /** Gives a playlist its own picture. Needs Navidrome 0.61 or newer; false when the server won't take it. */
    suspend fun setPlaylistPicture(id: String, picture: ByteArray, type: String): Boolean = withContext(Dispatchers.IO) {
        for (go in 0..1) {
            val body = okhttp3.MultipartBody.Builder().setType(okhttp3.MultipartBody.FORM).addFormDataPart("image", "cover." + type.substringAfter('/').replace("jpeg", "jpg"), picture.toRequestBody(type.toMediaType())).build()
            val code = http.newCall(Request.Builder().url("$root/api/playlist/${Uri.encode(id)}/image").header("x-nd-authorization", "Bearer ${nativeToken()}").post(body).build()).execute().use { it.code }
            if (code != 401) return@withContext code in 200..299
            ndToken = null // The sign-in had run out: once more with a new one.
        }
        false
    }

    /** Asks Navidrome's own API, signing in once more if the sign-in had run out. */
    private suspend fun native(method: String, path: String, body: JSONObject? = null): String = withContext(Dispatchers.IO) {
        for (go in 0..1) {
            // As plain bytes: with a character set after it, Navidrome takes the text for an M3U file and makes an empty playlist.
            val b = body?.toString()?.toByteArray()?.toRequestBody("application/json".toMediaType())
            val (code, text) = http.newCall(Request.Builder().url(root + path).header("x-nd-authorization", "Bearer ${nativeToken()}").method(method, b).build()).execute().use { it.code to it.body?.string().orEmpty() }
            if (code in 200..299) return@withContext text
            ndToken = null
            if (code != 401 || go == 1) throw SubsonicException("Server replied $code")
        }
        ""
    }

    /** Your own playlists that fill themselves, by id. Rules this app doesn't understand come back as null. */
    suspend fun smartPlaylists(): Map<String, SmartRules?> = JSONArray(native("GET", "/api/playlist?_start=0&_end=1000").ifBlank { "[]" }).objects()
        .filter { !it.isNull("rules") && it.optString("ownerName").equals(user, true) }.associate { it.optString("id") to SmartRules.of(it.getJSONObject("rules")) }

    /** Makes a playlist that fills itself, or changes one. Gives back its id. */
    suspend fun saveSmart(id: String?, name: String, rules: SmartRules): String {
        val body = JSONObject().put("name", name).put("rules", rules.toJson())
        if (id != null) {
            // Everything else about it stays as it was.
            val old = JSONObject(native("GET", "/api/playlist/${Uri.encode(id)}"))
            native("PUT", "/api/playlist/${Uri.encode(id)}", body.put("id", id).put("comment", old.optString("comment")).put("public", old.optBoolean("public")))
            return id
        }
        val made = JSONObject(native("POST", "/api/playlist", body)).optString("id")
        if (made.isBlank()) throw SubsonicException("The server didn't save the playlist")
        // Older servers save the name and quietly drop the rules.
        if (JSONObject(native("GET", "/api/playlist/${Uri.encode(made)}")).isNull("rules")) { deletePlaylist(made); throw SubsonicException("Smart playlists need a newer Navidrome") }
        return made
    }

    suspend fun deletePlaylist(id: String) { call("deletePlaylist", listOf("id" to id)) }

    /** Leaves your queue on the server for your other devices. Sent as a form, because a long one doesn't fit in an address. */
    suspend fun saveQueue(ids: List<String>, current: String, position: Long) = withContext(Dispatchers.IO) {
        val form = okhttp3.FormBody.Builder().apply { ids.forEach { add("id", it) } }.add("current", current).add("position", "$position").build()
        http.newCall(Request.Builder().url(url("savePlayQueue")).post(form).build()).execute().use { if (!it.isSuccessful) throw SubsonicException("Server replied ${it.code}") }
    }

    suspend fun sharedQueue(): SharedQueue? {
        val o = call("getPlayQueue").optJSONObject("playQueue") ?: return null
        val list = (o.optJSONArray("entry") ?: return null).objects().map(::parseSong)
        if (list.isEmpty()) return null
        return SharedQueue(list, list.indexOfFirst { it.id == o.optString("current") }.coerceAtLeast(0), o.optLong("position"), o.optString("changedBy"), o.optString("changed"))
    }

    /** Songs from Navidrome's own API, sorted by e.g. playCount, rating, createdAt or playDate. */
    suspend fun songStats(sort: String, order: String, count: Int, libraries: Set<String> = emptySet(), from: Int = 0): List<SongStat> = withContext(Dispatchers.IO) {
        val token = nativeToken()
        val req = Request.Builder()
            .url("$root/api/song?_start=$from&_end=${from + count}&_sort=$sort&_order=$order" + libraries.joinToString("") { "&library_id=" + Uri.encode(it) })
            .header("x-nd-authorization", "Bearer $token")
            .build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) { ndToken = null; throw SubsonicException("Top songs failed (${r.code})") }
            JSONArray(r.body?.string() ?: "[]").objects().map { o ->
                SongStat(Song(
                    id = o.optString("id"), title = o.optString("title"), artist = o.optString("artist"),
                    album = o.optString("album"), coverArt = o.optString("albumId").ifEmpty { null }?.let { "al-$it" },
                    duration = o.optDouble("duration", 0.0).toInt(), track = o.optInt("trackNumber"),
                    year = o.optInt("year"), suffix = o.optString("suffix"), bitRate = o.optInt("bitRate"),
                    artistId = o.optString("artistId"), albumId = o.optString("albumId"), genre = o.optString("genre"),
                    starred = o.optBoolean("starred"), rating = o.optInt("rating"), disc = o.optInt("discNumber"),
                ), o.optInt("playCount"), o.optString("playDate"))
            }
        }
    }

    fun streamUrl(id: String, maxBitRate: Int = 0, offsetSec: Int = 0): String {
        val p = mutableListOf("id" to id)
        if (maxBitRate > 0) { p += "maxBitRate" to maxBitRate.toString(); p += "format" to "mp3" }
        if (offsetSec > 0) p += "timeOffset" to offsetSec.toString()
        return url("stream", p)
    }

    suspend fun scrobble(id: String, submission: Boolean) {
        call("scrobble", listOf("id" to id, "submission" to submission.toString(), "time" to System.currentTimeMillis().toString()))
    }

    fun downloadUrl(id: String): String = url("download", listOf("id" to id))

    fun coverUrl(id: String?, size: Int = 400): String? = id?.let { url("getCoverArt", listOf("id" to it, "size" to size.toString())) }
}

/** Applies the library picker: asks each selected library and merges the answers. */
class Music(val api: Subsonic, private val selected: () -> Set<String>) {
    private suspend fun <T> perLibrary(fetch: suspend (String?) -> List<T>): List<List<T>> {
        val sel = selected()
        return if (sel.isEmpty()) listOf(fetch(null))
        else coroutineScope { sel.map { async { fetch(it) } }.awaitAll() }
    }

    suspend fun albums(type: String, size: Int = 30): List<Album> {
        val lists = perLibrary { api.albumList(type, size, it) }
        if (lists.size == 1) return lists[0]
        val all = lists.flatten().distinctBy { it.id }
        return when (type) {
            "newest" -> all.sortedByDescending { it.created }
            "recent" -> all.sortedByDescending { it.played }
            "frequent" -> all.sortedByDescending { it.playCount }
            "starred" -> all.sortedBy { it.name.lowercase() }
            else -> all.shuffled()
        }.take(size)
    }

    /** Your newest music by the day it came out: albums, EPs and singles alike. */
    suspend fun latest(size: Int, today: java.time.LocalDate = java.time.LocalDate.now()): List<Album> {
        // The server only sorts by year, so this year and last are fetched whole and put in order here.
        suspend fun years(from: Int, to: Int, folder: String?, most: Int): List<Album> {
            val got = ArrayList<Album>()
            while (got.size < most) { val p = api.albumList("byYear", 500, folder, got.size, listOf("fromYear" to "$from", "toYear" to "$to")); got += p; if (p.size < 500) break }
            return got
        }
        val folders = selected().ifEmpty { api.allowed }.toList().ifEmpty { listOf(null) }
        suspend fun across(from: Int, to: Int, most: Int) = coroutineScope { folders.map { async { years(from, to, it, most) } }.awaitAll() }.flatten()
        val new = across(today.year + 1, today.year - 1, 3000)
        val all = if (new.size >= size) new else new + across(today.year - 2, 0, size)
        // Anything dated well into the future has a mistake in its tags.
        val limit = today.plusDays(7).let { it.year * 10_000 + it.monthValue * 100 + it.dayOfMonth }
        return all.distinctBy { it.id }.filter { it.released <= limit }.sortedWith(compareByDescending<Album> { it.released }.thenByDescending { it.created }).take(size)
    }

    /** Songs in the order you last played them. */
    suspend fun lastPlayed(count: Int): List<SongStat> = api.songStats("playDate", "DESC", count, selected()).filter { it.playCount > 0 }

    /** Albums released between two years (e.g. a decade). */
    suspend fun albumsBetween(from: Int, to: Int, size: Int = 60): List<Album> =
        perLibrary { api.albumList("byYear", size, it, extra = listOf("fromYear" to "$from", "toYear" to "$to")) }
            .flatten().distinctBy { it.id }.shuffled().take(size)

    suspend fun topSongs(count: Int): List<SongStat> = api.topSongs(count, selected())

    /**
     * Songs you've played a lot but not for a good while, with when that was. A newer library, where nothing is old enough yet,
     * is filled up with songs that have never been played.
     */
    suspend fun forgotten(count: Int): List<Pair<Song, String>> {
        val today = java.time.Instant.now()
        val played = runCatching { api.topSongs(500, selected()) }.getOrDefault(emptyList()).mapNotNull { s -> daysSince(s.playDate, today)?.let { s.song to it } }
        val old = listOf(180, 90, 45).map { d -> played.filter { it.second >= d } }.firstOrNull { it.size >= 10 } ?: played.filter { it.second >= 45 }
        val back = old.take(count * 2).shuffled().take(count).map { (s, d) -> s to "Last played ${ago(d)}" }
        if (back.size >= 10) return back
        val have = back.map { it.first.id }.toSet()
        return back + randomSongs(200).filter { it.playCount == 0 && it.id !in have }.distinctBy { it.id }.take(count - back.size).map { it to "Not played yet" }
    }

    suspend fun topAlbums(count: Int): List<Album> = albums("frequent", count).filter { it.playCount > 0 }

    suspend fun randomSongs(size: Int = 100): List<Song> =
        perLibrary { api.randomSongs(size, it) }.flatten().shuffled().take(size)
}

/** Whole days since a date the server gave, or null if it isn't one. */
fun daysSince(date: String, now: java.time.Instant): Int? = runCatching { java.time.OffsetDateTime.parse(date).toInstant() }.getOrNull()?.takeIf { it.epochSecond > 0 }?.let { java.time.Duration.between(it, now).toDays().toInt() }

/** 100 -> "3 months ago" */
fun ago(days: Int): String {
    val (k, w) = if (days >= 365) days / 365 to "year" else if (days >= 60) days / 30 to "month" else if (days >= 14) days / 7 to "week" else days.coerceAtLeast(1) to "day"
    return if (k == 1) "a $w ago" else "$k ${w}s ago"
}

fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

private fun parseAlbum(o: JSONObject) = Album(
    id = o.optString("id"),
    name = o.optString("name").ifEmpty { o.optString("title") },
    artist = o.optString("artist"),
    coverArt = o.optString("coverArt").ifEmpty { null },
    year = o.optInt("year"),
    created = o.optString("created"),
    played = o.optString("played"),
    playCount = o.optInt("playCount"),
    songCount = o.optInt("songCount"),
    artistId = o.optString("artistId"),
    genre = o.optString("genre"),
    types = o.optJSONArray("releaseTypes")?.let { a -> (0 until a.length()).map(a::optString) } ?: emptyList(),
    compilation = o.optBoolean("isCompilation"),
    starred = o.has("starred"),
    released = releaseDay(o),
)

/** When the music first came out, so a new copy of an old album doesn't count as new. */
internal fun releaseDay(o: JSONObject): Int {
    fun day(k: String) = o.optJSONObject(k)?.let { d -> d.optInt("year").takeIf { it > 0 }?.let { it * 10_000 + d.optInt("month") * 100 + d.optInt("day") } }
    return day("originalReleaseDate") ?: day("releaseDate") ?: (o.optInt("year") * 10_000)
}

private fun parseSong(o: JSONObject) = Song(
    id = o.optString("id"),
    title = o.optString("title"),
    artist = o.optString("artist"),
    album = o.optString("album"),
    coverArt = o.optString("coverArt").ifEmpty { null },
    duration = o.optInt("duration"),
    track = o.optInt("track"),
    year = o.optInt("year"),
    suffix = o.optString("suffix"),
    bitRate = o.optInt("bitRate"),
    samplingRate = o.optInt("samplingRate"),
    trackGain = o.optJSONObject("replayGain")?.optDouble("trackGain")?.takeIf { !it.isNaN() },
    albumGain = o.optJSONObject("replayGain")?.optDouble("albumGain")?.takeIf { !it.isNaN() },
    trackPeak = o.optJSONObject("replayGain")?.optDouble("trackPeak")?.takeIf { !it.isNaN() && it > 0 },
    albumPeak = o.optJSONObject("replayGain")?.optDouble("albumPeak")?.takeIf { !it.isNaN() && it > 0 },
    starred = o.has("starred"),
    artistId = o.optString("artistId"),
    albumId = o.optString("albumId"),
    genre = o.optString("genre"),
    rating = o.optInt("userRating"),
    bitDepth = o.optInt("bitDepth"),
    disc = o.optInt("discNumber"),
    albumArtist = o.optString("displayAlbumArtist"),
    playCount = o.optInt("playCount"),
)

private fun parsePlaylist(o: JSONObject) = Playlist(
    id = o.optString("id"),
    name = o.optString("name"),
    songCount = o.optInt("songCount"),
    duration = o.optInt("duration"),
    coverArt = o.optString("coverArt").ifEmpty { null },
    owner = o.optString("owner"),
    fixed = o.optBoolean("readonly"),
)

private fun parseArtist(o: JSONObject) = Artist(
    id = o.optString("id"),
    name = o.optString("name"),
    coverArt = o.optString("coverArt").ifEmpty { null },
    albumCount = o.optInt("albumCount"),
    mbid = o.optString("musicBrainzId"),
)
