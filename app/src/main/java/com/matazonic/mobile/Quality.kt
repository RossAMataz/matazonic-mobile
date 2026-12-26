package com.matazonic.mobile

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/** The sunset badges, best first. */
enum class Quality(@DrawableRes val full: Int, @DrawableRes val small: Int, val says: String) {
    Gold(R.drawable.q_gold, R.drawable.q_gold_small, "24-bit, 96 kHz or higher"),
    Silver(R.drawable.q_silver, R.drawable.q_silver_small, "24-bit, below 96 kHz"),
    Neon(R.drawable.q_neon, R.drawable.q_neon_small, "16-bit lossless"),
}

private val lossless = setOf("flac", "alac", "wav", "aif", "aiff", "ape", "wv")

/** No badge for MP3s and the like, for downloads made smaller, or when the server doesn't say. */
val Song.tier: Quality?
    get() = when {
        converted || suffix.lowercase() !in lossless -> null
        bitDepth >= 24 -> if (samplingRate >= 96_000) Quality.Gold else Quality.Silver
        bitDepth == 16 -> Quality.Neon
        else -> null
    }

/** An album is only as good as its lowest-quality song. */
fun albumTier(songs: List<Song>): Quality? = if (songs.isEmpty() || songs.any { it.tier == null }) null else songs.maxOf { it.tier!! }

/** Covers and song lists leave 16-bit out unless you ask for it, so gold and silver stand out. */
fun Quality?.onCovers(): Quality? = this?.takeIf { Layout.badges && (it != Quality.Neon || Layout.neonCovers) }

/** What each album turned out to be. The server only says song by song, so each album is looked up once and remembered. */
object Qualities {
    private const val KEEP = 14 * 86_400_000L
    private data class Known(val songs: Int, val tier: Quality?, val at: Long)

    private val known = mutableStateMapOf<String, Known>()
    private val few = Semaphore(2)
    private var server: String? = null
    private val file get() = File(Session.app.filesDir, "quality.json")

    /** Reads what was remembered, unless it belongs to another server. */
    private fun ready() {
        val now = Session.prefs.server
        if (server == now) return
        server = now; known.clear()
        runCatching {
            val o = JSONObject(file.readText())
            if (o.optString("server") != now) return
            val all = o.getJSONObject("albums")
            all.keys().forEach { id -> val p = all.getString(id).split("|"); known[id] = Known(p[0].toInt(), Quality.entries.firstOrNull { it.name == p[1] }, p[2].toLong()) }
        }
    }

    fun of(a: Album): Quality? = known[a.id]?.takeIf { it.songs == a.songCount }?.tier

    fun learn(a: Album, songs: List<Song>) {
        ready()
        val new = Known(a.songCount, albumTier(songs), System.currentTimeMillis())
        // A lossless file with no bit depth means the server hasn't scanned for it yet: ask again next time.
        if (songs.any { it.suffix.lowercase() in lossless && it.bitDepth == 0 }) return
        known[a.id] = new
    }

    suspend fun find(a: Album) {
        ready()
        known[a.id]?.let { if (it.songs == a.songCount && System.currentTimeMillis() - it.at < KEEP) return }
        val api = Session.api ?: return
        if (Session.offline) return
        delay(250) // Covers that are only scrolled past aren't looked up.
        try { val (_, songs) = few.withPermit { api.album(a.id) }; learn(a, songs) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { return }
        save()
    }

    suspend fun save() {
        val o = JSONObject().put("server", server.orEmpty()).put("albums", JSONObject().apply { known.forEach { (id, k) -> put(id, "${k.songs}|${k.tier?.name ?: "-"}|${k.at}") } })
        withContext(Dispatchers.IO) { synchronized(this@Qualities) { runCatching { val t = File(file.path + ".new"); t.writeText(o.toString()); t.renameTo(file) } } }
    }

    fun clear() { known.clear(); server = null; file.delete() }
}

/** The badge for an album's cover, looked up the first time it's shown. */
@Composable
fun albumBadge(a: Album): Quality? {
    if (!Layout.badges) return null
    LaunchedEffect(a.id, a.songCount, Session.api) { Qualities.find(a) }
    return Qualities.of(a).onCovers()
}

@Composable
fun QualityBadge(q: Quality, size: Dp, modifier: Modifier = Modifier) =
    Image(ImageBitmap.imageResource(if (size >= 44.dp) q.full else q.small), q.says, modifier.size(size), filterQuality = FilterQuality.High)
