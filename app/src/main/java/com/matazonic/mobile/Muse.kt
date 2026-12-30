package com.matazonic.mobile

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.util.concurrent.TimeUnit

/** AudioMuse answers on port 8000 unless it's been put behind a proper web address. */
fun museAddress(s: String): String = if (s.isBlank()) "" else normalizeServer(s).let { a ->
    val u = runCatching { java.net.URI(a) }.getOrNull()
    if (a.startsWith("http://") && u != null && u.port == -1 && u.path.isNullOrEmpty()) "$a:8000" else a
}

/** The same recording turns up on albums, singles and compilations. This keeps the first of each. */
fun oneOfEach(list: List<Song>): List<Song> = list.distinctBy { plainTitle(it.title) + "|" + it.artist.lowercase() }
/** "Song (Remastered 2011) [Live]" -> "song" */
fun plainTitle(t: String) = t.replace(Regex("[(\\[].*?[)\\]]"), " ").replace(Regex("\\s+-\\s+(\\d{4}\\s+)?(remaster|single|radio|mono|stereo).*", RegexOption.IGNORE_CASE), "").trim().lowercase().ifBlank { t.lowercase() }

/**
 * AudioMuse-AI, a program on your own server that has listened to the music itself. It knows what sounds like what, and can find
 * music from a description. It's optional: everything that uses it either has another way or says it's needed.
 */
object Muse {
    enum class Mood(val label: String, val code: String) { Happy("Happy", "happy"), Mellow("Mellow", "relaxed"), Sad("Sad", "sad"), Fierce("Fierce", "aggressive"), Dance("Dancing", "danceable") }

    /** Goes up when the address or token changes, so screens notice. */
    var version by mutableIntStateOf(0)
    val on: Boolean get() { version; return Session.prefs.museServer.isNotBlank() }

    // Without the part that looks after the audiobook sign-in, which has nothing to do with this.
    // Redirects mean it wants somebody to sign in or finish setting it up, so they're reported rather than followed.
    private val http = Subsonic.http.newBuilder().apply { interceptors().remove(BookAuth) }.readTimeout(45, TimeUnit.SECONDS).followRedirects(false).build()
    @Volatile private var root = ""
    private val roots get() = listOf(Session.prefs.museServer, Session.prefs.museAway).map(::museAddress).filter { it.isNotBlank() }.distinct()

    private fun at(base: String, token: String, path: String, params: List<Pair<String, String>>, body: JSONObject?): Any {
        val q = params.joinToString("&") { "${it.first}=${Uri.encode(it.second)}" }
        val r = Request.Builder().url("$base/api/$path" + if (q.isEmpty()) "" else "?$q")
        if (token.isNotBlank()) r.header("Authorization", "Bearer $token")
        // Exactly this type, with nothing after it.
        if (body != null) r.post(body.toString().toByteArray().toRequestBody("application/json".toMediaType()))
        http.newCall(r.build()).execute().use { a ->
            val text = a.body?.string().orEmpty()
            val v = try { JSONTokener(text).nextValue() } catch (_: JSONException) { null }
            val o = v as? JSONObject
            if (a.code == 401) throw SubsonicException(if (token.isBlank()) "AudioMuse needs its API token" else "AudioMuse didn't accept the API token")
            if (a.code == 403 || a.code in 300..399) throw SubsonicException("AudioMuse hasn't been set up yet. Open its page on your server first.")
            if (!a.isSuccessful) throw SubsonicException(when (o?.optInt("error_code")) {
                3002 -> "AudioMuse hasn't listened to enough of your music yet. Try again when its analysis has got further."
                1004 -> "AudioMuse couldn't find anything for that. It may not have listened to that song yet."
                else -> o?.optString("error_message")?.takeIf { it.isNotBlank() }?.let { "AudioMuse: $it" } ?: "AudioMuse replied ${a.code}"
            })
            return if (v is JSONObject || v is JSONArray) v else throw SubsonicException("That address isn't AudioMuse")
        }
    }

    /** Uses whichever address answered last, and tries the other if it stops. */
    private suspend fun call(path: String, params: List<Pair<String, String>> = emptyList(), body: JSONObject? = null): Any = withContext(Dispatchers.IO) {
        val all = roots; if (all.isEmpty()) throw SubsonicException("AudioMuse isn't connected")
        val order = all.sortedBy { if (it == root) 0 else 1 }
        var last: IOException? = null
        for (r in order) try { return@withContext at(r, Session.prefs.museToken, path, params, body).also { root = r } } catch (e: IOException) { last = e }
        throw last!!
    }

    /** Tries an address before it's saved. Says which version answered and how much it has listened to. */
    suspend fun check(server: String = Session.prefs.museServer, token: String = Session.prefs.museToken): String = withContext(Dispatchers.IO) {
        val base = museAddress(server)
        val v = (at(base, token, "version", emptyList(), null) as? JSONObject)?.optString("app_version").orEmpty()
        if (v.isBlank()) throw SubsonicException("That address isn't AudioMuse")
        val n = (runCatching { at(base, token, "clap/stats", emptyList(), null) }.getOrNull() as? JSONObject)?.optInt("song_count") ?: 0
        "AudioMuse ${v.removePrefix("v")} · " + if (n > 0) "${"%,d".format(n)} songs ready" else "still listening to your music"
    }

    private fun ids(a: Any?): List<String> = ((a as? JSONArray) ?: JSONArray()).objects().map { it.optString("item_id") }.filter { it.isNotBlank() }.distinct()

    private val known = java.util.Collections.synchronizedMap(object : LinkedHashMap<String, Song>(256, 0.75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Song>?) = size > 3000 })
    fun forget() { known.clear(); root = "" }
    /** On a new network: start from the home address again. */
    fun retry() { root = "" }

    /** AudioMuse only sends names, so the rest comes from Navidrome. Songs that aren't there any more are left out. */
    private suspend fun songs(ids: List<String>): List<Song> = coroutineScope {
        val api = Session.api ?: return@coroutineScope emptyList()
        val gate = Semaphore(8)
        ids.map { id -> async {
            known[id] ?: gate.withPermit { try { api.song(id) } catch (e: CancellationException) { throw e } catch (_: SubsonicException) { null } }?.also { known[id] = it }
        } }.awaitAll().filterNotNull()
    }

    suspend fun similar(id: String, count: Int): List<Song> = oneOfEach(songs(ids(call("similar_tracks", listOf("item_id" to id, "n" to "$count", "eliminate_duplicates" to "true"))))).filter { it.id != id }

    /** Music that sounds like the words: "rainy day piano". */
    suspend fun describe(words: String, count: Int = 60): List<Song> = oneOfEach(songs(ids((call("clap/search", body = JSONObject().put("query", words).put("limit", count)) as JSONObject).optJSONArray("results"))))

    /** A run of songs that changes little by little from one song to another, or towards a mood. Both ends are included. */
    suspend fun journey(from: Song, to: Song?, mood: Mood?, steps: Int): List<Song> {
        val end = if (to != null) "end_song_id" to to.id else "end_mood" to mood!!.code
        val got = songs(ids((call("find_path", listOf("start_song_id" to from.id, end, "max_steps" to "$steps", "path_fix_size" to "true")) as JSONObject).optJSONArray("path")))
        return oneOfEach(listOf(from) + got.filter { it.id != from.id && it.id != to?.id } + listOfNotNull(to))
    }

    /** Somewhere between all the songs you like, and away from the ones you don't. */
    suspend fun blend(like: List<String>, not: List<String>, count: Int): List<Song> {
        val items = JSONArray(); like.forEach { items.put(JSONObject().put("id", it).put("op", "ADD").put("type", "song")) }; not.forEach { items.put(JSONObject().put("id", it).put("op", "SUBTRACT").put("type", "song")) }
        return oneOfEach(songs(ids((call("alchemy", body = JSONObject().put("items", items).put("n", count)) as JSONObject).optJSONArray("results"))))
    }
}
