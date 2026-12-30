package com.matazonic.mobile

import android.net.Uri
import androidx.media3.common.MediaItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

/** One message to or from a Chromecast: who it's from, who it's for, what it's about, and the words themselves. */
data class CastNote(val from: String, val to: String, val about: String, val text: String) {
    /** Packed the way Chromecasts expect, which is a small fixed set of numbered fields. */
    fun pack(): ByteArray {
        val o = ByteArrayOutputStream()
        fun number(v: Int) { var n = v; while (n > 0x7f) { o.write(n and 0x7f or 0x80); n = n ushr 7 }; o.write(n) }
        fun words(field: Int, s: String) { val b = s.toByteArray(); number(field shl 3 or 2); number(b.size); o.write(b) }
        number(1 shl 3); number(0); words(2, from); words(3, to); words(4, about); number(5 shl 3); number(0); words(6, text)
        return o.toByteArray()
    }
    companion object {
        fun unpack(b: ByteArray): CastNote {
            var i = 0; val s = HashMap<Int, String>()
            fun number(): Long { var v = 0L; var shift = 0; while (true) { val x = b[i++].toInt(); v = v or ((x and 0x7f).toLong() shl shift); if (x and 0x80 == 0) return v; shift += 7; if (shift > 63) throw IOException("Not a cast message") } }
            while (i < b.size) {
                val tag = number().toInt()
                when (tag and 7) {
                    0 -> number()
                    2 -> { val n = number().toInt(); if (n < 0 || n > b.size - i) throw IOException("Not a cast message"); s[tag ushr 3] = String(b, i, n); i += n }
                    else -> throw IOException("Not a cast message")
                }
            }
            return CastNote(s[2].orEmpty(), s[3].orEmpty(), s[4].orEmpty(), s[6].orEmpty())
        }
    }
}

/** A sound for something else to play: where it is, what kind it is, and its picture. */
internal class Handed(val url: String, val mime: String, val art: String?)

/** Puts this item where a speaker or Chromecast can fetch it. [convert] asks the server for MP3; [always] does so even when the original is on the phone. */
internal suspend fun Relay.hand(item: MediaItem, convert: Boolean, always: Boolean, name: String): Handed = withContext(Dispatchers.IO) {
    val song = Player.song(item.mediaId)
    val saved = song != null && Downloads.file(song.id) != null && !(convert && always && Session.api != null)
    val source = when {
        song == null -> item.localConfiguration?.uri ?: item.requestMetadata.mediaUri
        saved -> Uri.fromFile(Downloads.file(song.id))
        // Always from the beginning, so the other end can skip about in it.
        else -> Session.api?.streamUrl(song.id, if (convert) 320 else 0)?.let(Uri::parse)
    } ?: throw CastException("There's nothing to send to $name")
    val (url, mime) = offer(source, if (convert && !saved) "mp3" else song?.let { Downloads.done[it.id]?.suffix ?: it.suffix })
    Handed(url, mime, item.mediaMetadata.artworkUri?.let(::picture))
}

/** A Chromecast, a TV with one built in, or a Google speaker. It's handed one song at a time, through this phone. */
class ChromeLink(private val dev: CastDevice, private val relay: Relay) : CastLink {
    override val keepsQueue = false
    private var mp3 = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val door = Mutex()
    private val ids = AtomicInteger(1)
    private val waiting = ConcurrentHashMap<Int, CompletableDeferred<JSONObject>>()
    @Volatile private var socket: Socket? = null
    @Volatile private var heardAt = 0L
    /** Google's own simple player, once it's running for us. */
    @Volatile private var session: String? = null
    @Volatile private var player: String? = null
    /** Set when somebody else starts something there. */
    @Volatile private var taken = false
    @Volatile private var media: JSONObject? = null
    @Volatile private var mediaId = 0
    @Volatile private var volume = -1

    // ---------------------------------------------------------------- talking
    private fun send(s: Socket, about: String, to: String, o: JSONObject) {
        val b = CastNote(ME, to, about, o.toString()).pack()
        synchronized(s) { s.getOutputStream().run { write(byteArrayOf((b.size ushr 24).toByte(), (b.size ushr 16).toByte(), (b.size ushr 8).toByte(), b.size.toByte()) + b); flush() } }
    }

    private fun shut(s: Socket) {
        runCatching { s.close() }
        if (socket === s) { socket = null; player = null; waiting.values.forEach { it.completeExceptionally(IOException("Lost touch")) }; waiting.clear() }
    }

    /** Opens the line if it's down, and picks up with our player again if it's still running. */
    private suspend fun line(): Socket = door.withLock {
        socket?.let { return@withLock it }
        withContext(Dispatchers.IO) {
            val at = dev.address.removePrefix(PRE); val host = at.substringBeforeLast(':'); val port = at.substringAfterLast(':').toInt()
            val raw = Socket().apply { tcpNoDelay = true; connect(InetSocketAddress(host, port), 4000); soTimeout = 20_000 }
            val s = try { tls.socketFactory.createSocket(raw, host, port, true).also { (it as javax.net.ssl.SSLSocket).startHandshake() } } catch (e: Exception) { raw.close(); throw IOException(e) }
            socket = s; heardAt = System.currentTimeMillis()
            thread(isDaemon = true, name = "chromecast") {
                try {
                    val i = DataInputStream(s.getInputStream())
                    while (true) { val n = i.readInt(); if (n !in 0..1_000_000) break; val b = ByteArray(n); i.readFully(b); heardAt = System.currentTimeMillis(); hear(s, CastNote.unpack(b)) }
                } catch (_: Exception) { } finally { shut(s) }
            }
            scope.launch { while (isActive && socket === s) { delay(5000); try { send(s, BEAT, HOME, JSONObject().put("type", "PING")) } catch (_: IOException) { shut(s) } } }
            send(s, LINE, HOME, JSONObject().put("type", "CONNECT"))
            if (session != null) { val r = ask(s, HOUSE, HOME, JSONObject().put("type", "GET_STATUS")); if (join(s, r)) ask(s, MEDIA, player!!, JSONObject().put("type", "GET_STATUS")) }
            s
        }
    }

    private fun hear(s: Socket, n: CastNote) {
        val o = runCatching { JSONObject(n.text) }.getOrNull() ?: return
        when (o.optString("type")) {
            "PING" -> { send(s, BEAT, n.from, JSONObject().put("type", "PONG")); return }
            "CLOSE" -> { if (n.from == player) player = null; return }
            // It may ask whoever's at the TV first. The real answer follows.
            "LAUNCH_STATUS" -> return
            "RECEIVER_STATUS" -> o.optJSONObject("status")?.let { st ->
                st.optJSONObject("volume")?.let { v -> volume = if (v.optString("controlType") == "fixed") -1 else Math.round(v.optDouble("level", 0.0) * 100).toInt() }
                if (session != null) taken = st.optJSONArray("applications")?.objects()?.none { it.optString("sessionId") == session } ?: true
            }
            "MEDIA_STATUS" -> if (n.from == player) o.optJSONArray("status")?.let { a ->
                if (a.length() > 0) { val m = a.getJSONObject(0); if (m.optInt("mediaSessionId") >= mediaId) { mediaId = m.optInt("mediaSessionId"); media = m } }
                else media = media?.let { JSONObject(it.toString()).put("playerState", "IDLE") }
            }
        }
        waiting.remove(o.optInt("requestId"))?.complete(o)
    }

    private suspend fun ask(s: Socket, about: String, to: String, o: JSONObject, ms: Long = 6000): JSONObject {
        val id = ids.getAndIncrement(); val d = CompletableDeferred<JSONObject>(); waiting[id] = d
        try { withContext(Dispatchers.IO) { send(s, about, to, o.put("requestId", id)) }; return withTimeoutOrNull(ms) { d.await() } ?: throw IOException("No answer from ${dev.name}") } finally { waiting.remove(id) }
    }

    /** Finds our player among what's running there, and opens a line to it. */
    private fun join(s: Socket, status: JSONObject): Boolean {
        val app = status.optJSONObject("status")?.optJSONArray("applications")?.objects()?.firstOrNull { it.optString("appId") == APP && (session == null || it.optString("sessionId") == session) } ?: return false
        val id = app.optString("transportId").ifBlank { return false }
        session = app.optString("sessionId"); taken = false
        if (player != id) { player = id; send(s, LINE, id, JSONObject().put("type", "CONNECT")) }
        return true
    }

    private suspend fun open(): Socket {
        val s = line()
        if (player != null && !taken) return s
        session = null; player = null; media = null; mediaId = 0
        val r = ask(s, HOUSE, HOME, JSONObject().put("type", "LAUNCH").put("appId", APP), 30_000)
        if (r.optString("type") == "LAUNCH_ERROR") throw CastException("${dev.name} wouldn't start playing")
        for (i in 0..20) { if (withContext(Dispatchers.IO) { join(s, if (i == 0) r else ask(s, HOUSE, HOME, JSONObject().put("type", "GET_STATUS"))) }) return s; delay(500) }
        throw CastException("${dev.name} took too long to start")
    }

    private suspend fun tell(type: String, more: JSONObject.() -> Unit = {}): JSONObject {
        val s = line(); val p = player ?: throw CastException("${dev.name} has stopped playing")
        return ask(s, MEDIA, p, JSONObject().put("type", type).put("mediaSessionId", mediaId).apply(more))
    }

    // ---------------------------------------------------------------- playing
    override suspend fun load(items: List<MediaItem>, index: Int, posMs: Long, play: Boolean) {
        val item = items[index]; val m = item.mediaMetadata; val song = Player.song(item.mediaId)
        val h = relay.hand(item, mp3 || song?.let(::awkward) == true, true, dev.name)
        val s = open()
        val about = JSONObject().put("metadataType", 3).put("title", m.title?.toString().orEmpty()).put("artist", m.artist?.toString().orEmpty()).put("albumName", m.albumTitle?.toString().orEmpty())
        h.art?.let { about.put("images", JSONArray().put(JSONObject().put("url", it))) }
        val what = JSONObject().put("contentId", h.url).put("streamType", "BUFFERED").put("contentType", h.mime).put("metadata", about)
        song?.duration?.takeIf { it > 0 }?.let { what.put("duration", it) }
        media = null
        val r = ask(s, MEDIA, player ?: throw IOException("Lost touch"), JSONObject().put("type", "LOAD").put("media", what).put("autoplay", play).put("currentTime", posMs / 1000.0), 25_000)
        when (r.optString("type")) { "MEDIA_STATUS" -> {}; "LOAD_CANCELLED" -> {}; else -> throw CastException("${dev.name} couldn't play this") }
    }
    /** Kinds a Chromecast can't open, so there's no point trying the original. */
    private fun awkward(s: Song) = s.samplingRate > 96_000 || s.suffix.lowercase() in setOf("wma", "aif", "aiff", "ape", "wv", "dsf", "dff", "alac", "mpc") || (s.suffix.lowercase() == "m4a" && s.bitRate > 500)

    override suspend fun play() { tell("PLAY") }
    override suspend fun pause() { tell("PAUSE") }
    override suspend fun stop() { if (player != null && mediaId > 0) tell("STOP") }
    override suspend fun seek(ms: Long) { tell("SEEK") { put("currentTime", ms / 1000.0) } }
    override suspend fun setVolume(v: Int) { if (volume >= 0) ask(line(), HOUSE, HOME, JSONObject().put("type", "SET_VOLUME").put("volume", JSONObject().put("level", v / 100.0))) }

    override suspend fun poll(): Heard {
        val s = line()
        if (taken) throw CastException("${dev.name} is playing something else now")
        val p = player ?: throw CastException("${dev.name} has stopped playing")
        ask(s, MEDIA, p, JSONObject().put("type", "GET_STATUS"))
        val m = media ?: return Heard(false, false, null, 0, 0, volume)
        val state = m.optString("playerState"); val why = m.optString("idleReason")
        return Heard(state == "PLAYING" || state == "BUFFERING", state == "IDLE", null, (m.optDouble("currentTime", 0.0) * 1000).toLong(), ((m.optJSONObject("media")?.optDouble("duration", 0.0) ?: 0.0) * 1000).toLong(), volume, ended = state == "IDLE" && why == "FINISHED", broken = state == "IDLE" && why == "ERROR")
    }

    override fun simpler(): Boolean { if (mp3) return false; mp3 = true; return true }
    override fun close() {
        val s = socket; val mine = session.takeIf { !taken }
        scope.launch {
            // Leaves the TV as it was, not sitting on a finished song.
            if (s != null) { if (mine != null) withTimeoutOrNull(3000) { runCatching { ask(s, HOUSE, HOME, JSONObject().put("type", "STOP").put("sessionId", mine)) } }; shut(s) }
            relay.close(); scope.cancel()
        }
    }

    companion object {
        const val PRE = "cast://"
        private const val APP = "CC1AD845"
        private const val ME = "sender-0"
        private const val HOME = "receiver-0"
        private const val NS = "urn:x-cast:com.google.cast."
        private const val LINE = NS + "tp.connection"; private const val BEAT = NS + "tp.heartbeat"; private const val HOUSE = NS + "receiver"; private const val MEDIA = NS + "media"
        /** Every Chromecast signs its own certificate, so there's nobody to check it with. Only used for these, on your own Wi-Fi, and no sign-in details are ever sent. */
        private val tls by lazy {
            @Suppress("CustomX509TrustManager") val anyone = object : X509TrustManager {
                @Suppress("TrustAllX509TrustManager") override fun checkClientTrusted(c: Array<X509Certificate>, a: String) {}
                @Suppress("TrustAllX509TrustManager") override fun checkServerTrusted(c: Array<X509Certificate>, a: String) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            SSLContext.getInstance("TLS").apply { init(null, arrayOf(anyone), null) }
        }
    }
}
