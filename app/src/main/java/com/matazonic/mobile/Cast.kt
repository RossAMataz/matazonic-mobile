package com.matazonic.mobile

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Somewhere else to play: a TV running Matazonic, a Chromecast, or a Wi-Fi speaker (DLNA). */
data class CastDevice(
    val name: String, val tv: Boolean,
    /** A TV's web address, or where a speaker takes its play commands. */
    val address: String,
    /** Where a speaker takes its volume commands. */
    val volume: String = "",
    /** Proof that this phone was paired with the TV. */
    val token: String = "",
) {
    /** A Chromecast, or a TV or speaker with one built in. */
    val chrome get() = address.startsWith(ChromeLink.PRE)
}

class CastException(message: String) : Exception(message)

/** Finds TVs and speakers, pairs with TVs, and moves the music there and back. */
object Cast {
    val http: OkHttpClient = OkHttpClient.Builder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()
    private val quick = http.newBuilder().connectTimeout(700, TimeUnit.MILLISECONDS).readTimeout(1500, TimeUnit.MILLISECONDS).build()
    private val scope = MainScope()
    private const val PORT = 8484

    val devices = mutableStateListOf<CastDevice>()
    var looking by mutableStateOf(false)
        private set
    /** Where it's playing now, or null for this phone. */
    var active by mutableStateOf<CastDevice?>(null)
    var volume by mutableIntStateOf(-1)
    var maxVolume by mutableIntStateOf(100)
    /** A TV that's showing a code to type in, and what it called this pairing. */
    var pairing by mutableStateOf<Pair<CastDevice, String>?>(null)
    var pairError by mutableStateOf<String?>(null)
    /** A TV counts plays and listening time itself, so the phone mustn't do it as well. */
    val onTv get() = active?.tv == true

    // ---------------------------------------------------------------- TVs this phone knows
    private fun saved(): List<CastDevice> = runCatching {
        JSONArray(Session.prefs.castTvs).objects().map { CastDevice(it.getString("name"), true, it.getString("address"), token = it.optString("token")) }
    }.getOrDefault(emptyList())
    private fun save(list: List<CastDevice>) { Session.prefs.castTvs = JSONArray(list.map { JSONObject().put("name", it.name).put("address", it.address).put("token", it.token) }).toString() }
    private fun remember(d: CastDevice) { save(saved().filter { it.address != d.address } + d); show(d) }
    /** The TV no longer knows this phone, so it needs pairing again. */
    fun unpaired(d: CastDevice) { save(saved().filter { it.address != d.address }); show(d.copy(token = "")) }

    private fun show(d: CastDevice) {
        val known = if (d.tv && d.token.isBlank()) d.copy(token = saved().firstOrNull { it.address == d.address }?.token.orEmpty()) else d
        val i = devices.indexOfFirst { it.address == d.address }
        if (i >= 0) devices[i] = known else devices.add(known)
        devices.sortWith(compareBy({ !it.tv }, { !it.chrome }, { it.name.lowercase() }))
    }

    // ---------------------------------------------------------------- looking
    private var search: Job? = null
    fun look() {
        if (search?.isActive == true) return
        looking = true
        devices.removeAll { it.address != active?.address }
        search = scope.launch {
            try {
                coroutineScope {
                    launch { findTvs { show(it) } }
                    launch { findChromecasts { show(it) } }
                    launch { sweep { show(it) } }
                    launch { findSpeakers().forEach { show(it) } }
                    // Paired TVs that answer show up straight away.
                    saved().forEach { t -> launch { if (hello(t.address) != null) show(t) } }
                }
            } finally { looking = false }
        }
    }

    fun localIp(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.sortedBy { !it.name.startsWith("wlan") }
            .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>().firstOrNull { it.isSiteLocalAddress }?.hostAddress
    }.getOrNull()

    /** The TV's name if there's a Matazonic TV at this address. */
    private suspend fun hello(address: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            quick.newCall(Request.Builder().url("$address/api/v1/hello").build()).execute().use { r ->
                val o = JSONObject(r.body?.string() ?: "{}")
                if (o.optString("app") == "matazonic") o.optString("name").ifBlank { "Matazonic TV" } else null
            }
        }.getOrNull()
    }

    /** Android can only look into one thing at a time. */
    private val oneAtATime = kotlinx.coroutines.sync.Mutex()
    private suspend fun details(m: NsdManager, s: NsdServiceInfo): NsdServiceInfo? = oneAtATime.withLock {
        repeat(3) {
            val r = kotlinx.coroutines.withTimeoutOrNull(2500) {
                kotlinx.coroutines.suspendCancellableCoroutine<NsdServiceInfo?> { c ->
                    val l = object : NsdManager.ResolveListener {
                        override fun onResolveFailed(s: NsdServiceInfo, e: Int) { if (c.isActive) c.resumeWith(Result.success(null)) }
                        override fun onServiceResolved(s: NsdServiceInfo) { if (c.isActive) c.resumeWith(Result.success(s)) }
                    }
                    @Suppress("DEPRECATION")
                    if (runCatching { m.resolveService(s, l) }.isFailure && c.isActive) c.resumeWith(Result.success(null))
                }
            }
            if (r != null) return@withLock r
            delay(200)
        }
        null
    }

    /** Listens for things announcing themselves on the Wi-Fi. */
    private suspend fun announced(kind: String, each: suspend (NsdServiceInfo, String) -> Unit) = coroutineScope {
        val m = Session.app.getSystemService(Context.NSD_SERVICE) as NsdManager
        val heard = kotlinx.coroutines.channels.Channel<NsdServiceInfo>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) {}
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onServiceLost(s: NsdServiceInfo) {}
            override fun onServiceFound(s: NsdServiceInfo) { heard.trySend(s) }
        }
        val on = runCatching { m.discoverServices(kind, NsdManager.PROTOCOL_DNS_SD, listener) }.isSuccess
        launch { delay(5000); if (on) runCatching { m.stopServiceDiscovery(listener) }; heard.close() }
        for (s in heard) { val d = details(m, s) ?: continue; @Suppress("DEPRECATION") val host = (d.host as? Inet4Address)?.hostAddress ?: continue; each(d, host) }
    }

    private suspend fun findTvs(found: (CastDevice) -> Unit) = announced("_matazonic._tcp.") { s, host -> val a = "http://$host:${s.port}"; hello(a)?.let { found(CastDevice(it, true, a)) } }

    private suspend fun findChromecasts(found: (CastDevice) -> Unit) = announced("_googlecast._tcp.") { s, host ->
        fun note(k: String) = s.attributes[k]?.let { String(it) }?.ifBlank { null }
        found(CastDevice(note("fn") ?: chromecastName(host) ?: note("md") ?: s.serviceName, false, "${ChromeLink.PRE}$host:${s.port}"))
    }

    /** What a Chromecast calls itself, if there's one at this address. */
    private suspend fun chromecastName(ip: String): String? = withContext(Dispatchers.IO) {
        runCatching { quick.newCall(Request.Builder().url("http://$ip:8008/setup/eureka_info?params=name").build()).execute().use { r -> if (r.isSuccessful) JSONObject(r.body?.string() ?: "{}").optString("name").ifBlank { null } else null } }.getOrNull()
    }

    /** Some routers block the usual way of finding things, so also try each address on the Wi-Fi. */
    private suspend fun sweep(found: (CastDevice) -> Unit) {
        val me = localIp() ?: return
        val gate = Semaphore(40)
        coroutineScope {
            (1..254).map { "${me.substringBeforeLast('.')}.$it" }.filter { it != me }.map { ip ->
                async { gate.withPermit {
                    val a = "http://$ip:$PORT"; hello(a)?.let { found(CastDevice(it, true, a)) }
                    chromecastName(ip)?.let { found(CastDevice(it, false, "${ChromeLink.PRE}$ip:8009")) }
                } }
            }.awaitAll()
        }
    }

    private suspend fun findSpeakers(): List<CastDevice> = withContext(Dispatchers.IO) {
        val lock = runCatching { (Session.app.getSystemService(Context.WIFI_SERVICE) as WifiManager).createMulticastLock("matazonic-cast").apply { setReferenceCounted(false); acquire() } }.getOrNull()
        val at = linkedSetOf<String>()
        try {
            runCatching {
                DatagramSocket().use { s ->
                    s.soTimeout = 700
                    val ask = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n").toByteArray()
                    val group = InetAddress.getByName("239.255.255.250")
                    repeat(3) { s.send(DatagramPacket(ask, ask.size, group, 1900)) }
                    val end = System.currentTimeMillis() + 4000; val buf = ByteArray(4096)
                    while (System.currentTimeMillis() < end) try {
                        val p = DatagramPacket(buf, buf.size); s.receive(p)
                        Regex("(?im)^location:\\s*(\\S+)").find(String(p.data, 0, p.length))?.let { at += it.groupValues[1] }
                    } catch (_: SocketTimeoutException) { }
                }
            }
        } finally { runCatching { lock?.release() } }
        at.mapNotNull { url -> runCatching { http.newCall(Request.Builder().url(url).build()).execute().use { r -> speaker(r.body?.string().orEmpty(), url) } }.getOrNull() }.distinctBy { it.address }
    }

    /** Reads a speaker's description of itself. Null if it can't be told what to play. */
    fun speaker(xml: String, at: String): CastDevice? {
        fun all(tag: String, s: String) = Regex("<$tag>(.*?)</$tag>", RegexOption.DOT_MATCHES_ALL).findAll(s).map { it.groupValues[1].trim() }
        val base = all("URLBase", xml).firstOrNull()?.ifBlank { null } ?: at
        fun control(kind: String) = all("service", xml).firstOrNull { ":$kind:" in it }?.let { all("controlURL", it).firstOrNull() }?.let { java.net.URL(java.net.URL(base), it).toString() }
        return CastDevice(plain(all("friendlyName", xml).firstOrNull() ?: "Speaker"), false, control("AVTransport") ?: return null, control("RenderingControl").orEmpty())
    }

    // ---------------------------------------------------------------- pairing
    fun ask(d: CastDevice) {
        pairError = null
        scope.launch {
            try {
                val phone = runCatching { android.provider.Settings.Global.getString(Session.app.contentResolver, "device_name") }.getOrNull()?.ifBlank { null } ?: android.os.Build.MODEL
                val id = TvLink(d).get("pair/start", "device" to phone).optString("id")
                if (id.isBlank()) throw CastException("${d.name} didn't answer. Try again.")
                pairing = d to id
            } catch (e: Exception) { Player.toast = (e as? CastException)?.message ?: "Couldn't reach ${d.name}. Is Matazonic open on it?" }
        }
    }

    fun answer(code: String) {
        val (d, id) = pairing ?: return
        scope.launch {
            try {
                val r = TvLink(d).get("pair/finish", "id" to id, "code" to code)
                if (!r.optBoolean("ok")) { pairError = r.optString("error", "Wrong code"); return@launch }
                val known = d.copy(token = r.getString("token"))
                pairing = null; pairError = null
                remember(known)
                known
            } catch (e: Exception) { pairError = "Couldn't reach ${d.name}"; null }?.let(::start)
        }
    }

    // ---------------------------------------------------------------- moving there and back
    fun pick(d: CastDevice) { if (d.address == active?.address) return; if (d.tv && d.token.isBlank()) ask(d) else start(d) }

    private fun start(d: CastDevice) {
        val s = PlaybackService.live
        if (s == null || !Player.hasMedia) { Player.toast = "Play something first, then choose where"; return }
        volume = -1
        s.castTo(d)
        Player.toast = "Playing on ${d.name}"
    }

    /** Back to this phone, carrying on from the same place. */
    fun stop() { PlaybackService.live?.castBack(true, tellThem = true) }

    /** The other end has gone, or can't play this. */
    fun lost(why: String) { PlaybackService.live?.castBack(false, tellThem = false); Player.toast = why }

    fun plain(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
    fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}

/** How things stand at the other end. */
data class Heard(val playing: Boolean, val stopped: Boolean, val media: String?, val posMs: Long, val durMs: Long, val volume: Int = -1, val maxVolume: Int = 100,
    /** It played right to the end, or gave up on it. */
    val ended: Boolean = false, val broken: Boolean = false)

/** One way of playing somewhere else. Called from the main thread; anything slow happens off it. */
interface CastLink {
    /** True if the other end keeps the whole queue and moves through it by itself. */
    val keepsQueue: Boolean
    suspend fun load(items: List<MediaItem>, index: Int, posMs: Long, play: Boolean)
    /** Moves within a queue the other end already has. False if it can't. */
    suspend fun jump(index: Int): Boolean = false
    suspend fun play()
    suspend fun pause()
    suspend fun seek(ms: Long)
    suspend fun setVolume(v: Int)
    fun repeat(mode: Int) {}
    suspend fun poll(): Heard
    suspend fun stop()
    fun close() {}
    /** Tries a simpler kind of sound. False if there isn't one. */
    fun simpler(): Boolean = false
}

/** A TV running Matazonic. It plays from the server itself; the phone just tells it what. */
class TvLink(private val tv: CastDevice) : CastLink {
    override val keepsQueue = true
    /** Which of our songs the TV's first one is. */
    private var from = 0
    private var wantRepeat = 0
    private var last: Heard? = null
    private var pauseSoon = false

    suspend fun get(route: String, vararg p: Pair<String, Any?>): JSONObject = withContext(Dispatchers.IO) {
        val u = "${tv.address}/api/v1/$route".toHttpUrl().newBuilder().apply { p.forEach { (k, v) -> if (v != null) addQueryParameter(k, "$v") } }.build()
        reply(Request.Builder().url(u))
    }
    private fun reply(b: Request.Builder): JSONObject = Cast.http.newCall(b.apply { if (tv.token.isNotBlank()) header("X-Matazonic-Token", tv.token) }.build()).execute().use { r ->
        if (!r.isSuccessful) throw CastException("${tv.name} replied ${r.code}")
        JSONObject(r.body?.string()?.ifBlank { null } ?: "{}")
    }
    private suspend fun cmd(c: String, i: Any? = null) { get("cmd", "c" to c, "i" to i) }

    override suspend fun load(items: List<MediaItem>, index: Int, posMs: Long, play: Boolean) {
        val now = items[index]
        val r = if (now.mediaId.startsWith("abs:")) {
            from = 0
            val b = Books.now ?: throw CastException("That book isn't open any more")
            pauseSoon = !play
            val start = now.mediaMetadata.extras?.getDouble("start") ?: 0.0
            get("book/play", "id" to b.id, "ep" to b.episodeId, "title" to b.title, "t" to start + posMs / 1000.0)
        } else {
            // A very long queue goes over in part: what's around now and the next few hundred.
            from = (index - 50).coerceAtLeast(0)
            val part = items.subList(from, (from + 500).coerceAtMost(items.size)).map { Player.song(it.mediaId) ?: Song(it.mediaId, it.mediaMetadata.title?.toString().orEmpty(), it.mediaMetadata.artist?.toString().orEmpty(), it.mediaMetadata.albumTitle?.toString().orEmpty(), null, 0, 0) }
            val body = JSONObject().put("songs", JSONArray(part.map { it.toJson() })).put("index", index - from).put("pos", posMs).put("play", play)
            withContext(Dispatchers.IO) { reply(Request.Builder().url("${tv.address}/api/v1/room/play").post(body.toString().toRequestBody("application/json".toMediaType()))) }
        }
        if (r.optBoolean("ok")) return
        when (val e = r.optString("error")) {
            "not_paired" -> { Cast.unpaired(tv); throw CastException("${tv.name} needs pairing again. Choose it once more.") }
            "unknown" -> throw CastException("Update Matazonic on ${tv.name} to play audiobooks there")
            else -> throw CastException(e.ifBlank { "${tv.name} couldn't play this" })
        }
    }
    override suspend fun jump(index: Int): Boolean { if (index < from || index >= from + 500) return false; cmd("jump", index - from); return true }
    // The TV only has one play/pause button, so look before pressing it.
    override suspend fun play() { if (!get("state").optBoolean("playing")) cmd("toggle") }
    override suspend fun pause() { if (get("state").optBoolean("playing")) cmd("toggle") }
    override suspend fun seek(ms: Long) = cmd("seek", ms)
    override suspend fun setVolume(v: Int) {
        val now = last?.volume ?: return
        repeat(kotlin.math.abs(v - now).coerceAtMost(30)) { cmd(if (v > now) "volup" else "voldown") }
        last = last?.copy(volume = v)
    }
    override fun repeat(mode: Int) { wantRepeat = mode }
    override suspend fun poll(): Heard {
        val o = get("state")
        if (o.has("paired") && !o.optBoolean("paired")) { Cast.unpaired(tv); throw CastException("${tv.name} has forgotten this phone") }
        // The queue arrives in the order it should play, so the TV's own shuffle stays off.
        if (o.optBoolean("shuffle")) cmd("shuffle")
        if (o.optInt("repeat") != wantRepeat) cmd("repeat")
        val playing = o.optBoolean("playing")
        if (pauseSoon && playing) { pauseSoon = false; cmd("toggle") }
        return Heard(playing, false, o.optString("media").ifBlank { o.optString("id") }.ifBlank { null }, o.optLong("pos"), o.optLong("dur"), o.optInt("volume", -1), o.optInt("volumeMax", 15).coerceAtLeast(1)).also { last = it }
    }
    override suspend fun stop() = pause()
}

/** A Wi-Fi speaker. It's handed one song at a time, through this phone. */
class SpeakerLink(private val dev: CastDevice, private val relay: Relay) : CastLink {
    override val keepsQueue = false
    private var mp3 = false

    private suspend fun soap(action: String, args: String = "", volume: Boolean = false): String = withContext(Dispatchers.IO) {
        val kind = "urn:schemas-upnp-org:service:${if (volume) "RenderingControl" else "AVTransport"}:1"
        val body = """<?xml version="1.0" encoding="utf-8"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:$action xmlns:u="$kind"><InstanceID>0</InstanceID>$args</u:$action></s:Body></s:Envelope>"""
        val req = Request.Builder().url(if (volume) dev.volume else dev.address).header("SOAPACTION", "\"$kind#$action\"").post(body.toByteArray().toRequestBody("text/xml; charset=\"utf-8\"".toMediaType())).build()
        Cast.http.newCall(req).execute().use { r -> if (!r.isSuccessful) throw CastException("${dev.name} said no to $action (${r.code})"); r.body?.string().orEmpty() }
    }
    private fun tag(xml: String, name: String) = Regex("<$name[^>]*>(.*?)</$name>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1)?.trim().orEmpty()

    override suspend fun load(items: List<MediaItem>, index: Int, posMs: Long, play: Boolean) {
        val item = items[index]; val m = item.mediaMetadata
        val h = relay.hand(item, mp3, false, dev.name); val url = h.url; val mime = h.mime; val art = h.art
        val about = """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/"><item id="1" parentID="0" restricted="1"><dc:title>${Cast.esc(m.title?.toString().orEmpty())}</dc:title><dc:creator>${Cast.esc(m.artist?.toString().orEmpty())}</dc:creator><upnp:artist>${Cast.esc(m.artist?.toString().orEmpty())}</upnp:artist><upnp:album>${Cast.esc(m.albumTitle?.toString().orEmpty())}</upnp:album>${art?.let { "<upnp:albumArtURI>${Cast.esc(it)}</upnp:albumArtURI>" }.orEmpty()}<upnp:class>object.item.audioItem.musicTrack</upnp:class><res protocolInfo="http-get:*:$mime:${Relay.DLNA}">${Cast.esc(url)}</res></item></DIDL-Lite>"""
        runCatching { soap("Stop") }
        soap("SetAVTransportURI", "<CurrentURI>${Cast.esc(url)}</CurrentURI><CurrentURIMetaData>${Cast.esc(about)}</CurrentURIMetaData>")
        soap("Play", "<Speed>1</Speed>")
        // Most speakers only accept a jump once the sound has started.
        if (posMs > 3000) for (i in 1..8) { delay(700); if (tag(soap("GetTransportInfo"), "CurrentTransportState") == "PLAYING" && runCatching { seek(posMs) }.isSuccess) break }
    }
    override suspend fun play() { soap("Play", "<Speed>1</Speed>") }
    override suspend fun pause() { soap("Pause") }
    override suspend fun stop() { soap("Stop") }
    override suspend fun seek(ms: Long) { val s = ms / 1000; soap("Seek", "<Unit>REL_TIME</Unit><Target>${"%d:%02d:%02d".format(java.util.Locale.ROOT, s / 3600, s / 60 % 60, s % 60)}</Target>") }
    override suspend fun setVolume(v: Int) { if (dev.volume.isNotBlank()) soap("SetVolume", "<Channel>Master</Channel><DesiredVolume>$v</DesiredVolume>", true) }
    override suspend fun poll(): Heard {
        val state = tag(soap("GetTransportInfo"), "CurrentTransportState")
        val p = soap("GetPositionInfo")
        val vol = if (dev.volume.isBlank()) -1 else runCatching { tag(soap("GetVolume", "<Channel>Master</Channel>", true), "CurrentVolume").toInt() }.getOrDefault(-1)
        return Heard(state == "PLAYING", state == "STOPPED" || state == "NO_MEDIA_PRESENT", null, millis(tag(p, "RelTime")), millis(tag(p, "TrackDuration")), vol)
    }
    override fun simpler(): Boolean { if (mp3) return false; mp3 = true; return true }
    override fun close() = relay.close()

    companion object {
        /** "0:03:25.000" -> 205000 */
        fun millis(t: String): Long { val p = t.split(':').map { it.substringBefore('.').toLongOrNull() ?: return 0 }; return if (p.size == 3) (p[0] * 3600 + p[1] * 60 + p[2]) * 1000 else 0 }
    }
}

/** What C.TIME_UNSET means to the screens: not known yet. */
internal fun known(ms: Long) = ms.takeIf { it != C.TIME_UNSET && it > 0 }
