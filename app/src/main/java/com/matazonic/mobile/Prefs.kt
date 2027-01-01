package com.matazonic.mobile

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.util.UUID
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

/** Everything the app remembers on this phone. */
class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("matazonic", Context.MODE_PRIVATE)
    private fun str(k: String, d: String = "") = sp.getString(k, d) ?: d
    private fun put(k: String, v: String) = sp.edit().putString(k, v).apply()
    private fun put(k: String, v: Boolean) = sp.edit().putBoolean(k, v).apply()
    private fun put(k: String, v: Int) = sp.edit().putInt(k, v).apply()

    /** The friends version always uses its built-in address, so a new build can move the server. */
    var server: String
        get() = BuildConfig.MUSIC_URL.ifBlank { str("server") }
        set(v) = put("server", v)
    var user: String get() = str("user"); set(v) = put("user", v)
    var password: String get() = str("password"); set(v) = put("password", v)
    /** Optional second address, used when the first can't be reached. */
    var awayServer: String get() = str("away"); set(v) = put("away", v)

    var absServer: String
        get() = BuildConfig.BOOKS_URL.ifBlank { str("absServer") }
        set(v) = put("absServer", v)
    var absUser: String get() = str("absUser"); set(v) = put("absUser", v)
    /** Audiobookshelf session token (its password is never stored). */
    var absToken: String get() = str("absToken"); set(v) = put("absToken", v)
    /** Renews the token above, which newer servers only make valid for an hour. */
    val absRefresh: String get() = str("absRefresh")
    /** Saved together and straight away: losing a renewed key would mean signing in again. */
    @android.annotation.SuppressLint("ApplySharedPref")
    fun saveBookPass(token: String, refresh: String) { sp.edit().putString("absToken", token).putString("absRefresh", refresh).commit() }

    /** Empty = all libraries. */
    var libraries: Set<String>
        get() = sp.getStringSet("libraries", emptySet())?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet("libraries", v).apply()

    var booksMode: Boolean get() = sp.getBoolean("booksMode", false); set(v) = put("booksMode", v)
    var theme: String get() = str("theme", "Retro"); set(v) = put("theme", v)
    /** Own main colour (ARGB), 0 = the theme's. */
    var accent: Int get() = sp.getInt("accent", 0); set(v) = put("accent", v)
    var glow: Boolean get() = sp.getBoolean("glow", true); set(v) = put("glow", v)
    var artColours: Boolean get() = sp.getBoolean("artColours", false); set(v) = put("artColours", v)
    var pureBlack: Boolean get() = sp.getBoolean("pureBlack", false); set(v) = put("pureBlack", v)
    /** Own background picture (a file in app storage), "" = the theme's. */
    var picture: String get() = str("picture"); set(v) = put("picture", v)

    /** Max streaming bitrate in kbps, 0 = original file. */
    var qualityWifi: Int get() = sp.getInt("qWifi", 0); set(v) = put("qWifi", v)
    var qualityMobile: Int get() = sp.getInt("qMobile", 0); set(v) = put("qMobile", v)
    var downloadOnWifiOnly: Boolean get() = sp.getBoolean("dlWifi", true); set(v) = put("dlWifi", v)
    var downloadQuality: Int get() = sp.getInt("qDownload", 0); set(v) = put("qDownload", v)
    /** Download a song when you add it to your favourites. */
    var downloadFavourites: Boolean get() = sp.getBoolean("dlFav", false); set(v) = put("dlFav", v)
    // Smart downloads: what to keep on the phone without being asked.
    var keepFavourites: Boolean get() = sp.getBoolean("keepFav", false); set(v) = put("keepFav", v)
    var keepTop: Int get() = sp.getInt("keepTop", 0); set(v) = put("keepTop", v)
    /** Newest albums. */
    var keepNew: Int get() = sp.getInt("keepNew", 0); set(v) = put("keepNew", v)
    /** Playlists, by id, with their names. */
    var keepLists: Map<String, String>
        get() = runCatching { JSONObject(str("keepLists", "{}")).let { o -> o.keys().asSequence().associateWith(o::getString) } }.getOrDefault(emptyMap())
        set(v) = put("keepLists", JSONObject(v).toString())
    var keepBooks: Boolean get() = sp.getBoolean("keepBooks", false); set(v) = put("keepBooks", v)
    /** The most music it may keep, in MB. 0 = as much as fits. */
    var keepMb: Int get() = sp.getInt("keepMb", 5000); set(v) = put("keepMb", v)
    var keepAt: Long get() = sp.getLong("keepAt", 0); set(v) = sp.edit().putLong("keepAt", v).apply()
    /** Streamed songs kept for next time, in MB. 0 = off. */
    var streamCacheMb: Int get() = sp.getInt("streamCache", 1000); set(v) = put("streamCache", v)
    var artCacheMb: Int get() = sp.getInt("artCache", 250); set(v) = put("artCache", v)
    var offline: Boolean get() = sp.getBoolean("offline", false); set(v) = put("offline", v)

    // ------------------------------------------------------------ sound
    var eqOn: Boolean get() = sp.getBoolean("eqOn", false); set(v) = put("eqOn", v)
    var eqPreset: String get() = str("eqPreset", "Flat"); set(v) = put("eqPreset", v)
    var eqGains: List<Float>
        get() = str("eqGains").split(",").mapNotNull { it.toFloatOrNull() }.takeIf { it.size == Eq.bands.size } ?: List(Eq.bands.size) { 0f }
        set(v) = put("eqGains", v.joinToString(","))
    var eqPreamp: Int get() = sp.getInt("eqPreamp", 0); set(v) = put("eqPreamp", v)
    var eqAutoRoom: Boolean get() = sp.getBoolean("eqRoom", true); set(v) = put("eqRoom", v)
    /** Own presets as JSON: name -> "g,g,g…". */
    var eqSaved: String get() = str("eqSaved", "{}"); set(v) = put("eqSaved", v)
    var headphoneOn: Boolean get() = sp.getBoolean("hpOn", false); set(v) = put("hpOn", v)
    var headphoneEq: String get() = str("hpEq"); set(v) = put("hpEq", v)
    var headphoneName: String get() = str("hpName"); set(v) = put("hpName", v)
    var bass: Int get() = sp.getInt("bass", 0); set(v) = put("bass", v)
    var treble: Int get() = sp.getInt("treble", 0); set(v) = put("treble", v)
    var boost: Int get() = sp.getInt("boost", 0); set(v) = put("boost", v)
    var width: Int get() = sp.getInt("width", 100); set(v) = put("width", v)
    var crossfeed: Int get() = sp.getInt("crossfeed", 0); set(v) = put("crossfeed", v)
    var balance: Int get() = sp.getInt("balance", 0); set(v) = put("balance", v)
    var mono: Boolean get() = sp.getBoolean("mono", false); set(v) = put("mono", v)
    var nightMode: Boolean get() = sp.getBoolean("night", false); set(v) = put("night", v)
    var limiter: Boolean get() = sp.getBoolean("limiter", true); set(v) = put("limiter", v)
    /** "off", "track", "album" or "auto" (album when playing one in order). */
    var replayGain: String get() = str("replayGain", "off"); set(v) = put("replayGain", v)
    var rgPreamp: Int get() = sp.getInt("rgPreamp", 0); set(v) = put("rgPreamp", v)
    var rgFallback: Int get() = sp.getInt("rgFallback", 0); set(v) = put("rgFallback", v)
    /** Between songs: "off", "fade" (one after the other), "cross" (over each other) or "auto" (over each other, by ear). */
    var blend: String get() = str("blend", if (fade > 0) "fade" else "off"); set(v) = put("blend", v)
    /** Seconds to fade out and in between songs. */
    var fade: Int get() = sp.getInt("fade", 0); set(v) = put("fade", v)
    /** How quick this phone is to start a second song, measured by the player. */
    var lineUp: String get() = str("lineUp", ""); set(v) = put("lineUp", v)
    var fadePause: Boolean get() = sp.getBoolean("fadePause", false); set(v) = put("fadePause", v)
    var skipSilence: String get() = str("skipSilence", "off"); set(v) = put("skipSilence", v)
    /** Percent, for music only. */
    var musicSpeed: Int get() = sp.getInt("musicSpeed", 100); set(v) = put("musicSpeed", v)
    /** Semitones, for music only. */
    var musicPitch: Int get() = sp.getInt("musicPitch", 0); set(v) = put("musicPitch", v)
    var hiRes: Boolean get() = sp.getBoolean("hiRes", false); set(v) = put("hiRes", v)
    var bitPerfect: Boolean get() = sp.getBoolean("bitPerfect", false); set(v) = put("bitPerfect", v)
    /** Seconds of music to load ahead. */
    var buffer: Int get() = sp.getInt("buffer", 50); set(v) = put("buffer", v)
    var pauseUnplugged: Boolean get() = sp.getBoolean("unplug", true); set(v) = put("unplug", v)
    var mixWithOthers: Boolean get() = sp.getBoolean("mixOthers", false); set(v) = put("mixOthers", v)

    // ------------------------------------------------------------ playing
    /** "list", "one", "next" or "queue". */
    var tapAction: String get() = str("tap", "list"); set(v) = put("tap", v)
    var autoplay: Boolean get() = sp.getBoolean("autoplay", true); set(v) = put("autoplay", v)
    var restoreQueue: Boolean get() = sp.getBoolean("restore", true); set(v) = put("restore", v)
    /** Share the queue with your other devices through the server. */
    var handoff: Boolean get() = sp.getBoolean("handoff", true); set(v) = put("handoff", v)
    /** The last queue from elsewhere you said no to. */
    var handoffNo: String get() = str("handoffNo"); set(v) = put("handoffNo", v)
    var scrobble: Boolean get() = sp.getBoolean("scrobble", true); set(v) = put("scrobble", v)
    var swipeArt: Boolean get() = sp.getBoolean("swipeArt", true); set(v) = put("swipeArt", v)
    var keepScreenOn: Boolean get() = sp.getBoolean("screenOn", false); set(v) = put("screenOn", v)
    var sleepFade: Boolean get() = sp.getBoolean("sleepFade", true); set(v) = put("sleepFade", v)
    var bookSpeed: Float get() = sp.getFloat("bookSpeed", 1f); set(v) = sp.edit().putFloat("bookSpeed", v).apply()
    var skipBack: Int get() = sp.getInt("skipBack", 30); set(v) = put("skipBack", v)
    var skipForward: Int get() = sp.getInt("skipFwd", 30); set(v) = put("skipFwd", v)
    /** Seconds to go back when you return to a book after a break. */
    var bookRewind: Int get() = sp.getInt("rewind", 10); set(v) = put("rewind", v)
    /** Look up star ratings on Audible, through the audiobook server. */
    var bookRatings: Boolean get() = sp.getBoolean("ratings", true); set(v) = put("ratings", v)
    /** The series that carry on into their next book by themselves. */
    var seriesListen: Set<String> get() = str("seriesListen").split('\n').filter { it.isNotBlank() }.toSet(); set(v) = put("seriesListen", v.joinToString("\n"))
    /** Waveforms in the player: "off", "wifi" or "always". Downloaded songs never need a connection for theirs. */
    var waveform: String get() = str("waveform", "wifi"); set(v) = put("waveform", v)
    /** Moving artwork in the player: "off", "gentle" or "lively". */
    var artMotion: String get() = str("artMotion", "gentle"); set(v) = put("artMotion", v)
    var wholeBookBar: Boolean get() = sp.getBoolean("wholeBook", false); set(v) = put("wholeBook", v)

    var authorsBySurname: Boolean get() = sp.getBoolean("authorsSurname", false); set(v) = put("authorsSurname", v)

    // ------------------------------------------------------------ layout
    var musicRows: String get() = str("musicRows"); set(v) = put("musicRows", v)
    var layoutVersion: Int get() = sp.getInt("layoutVersion", 0); set(v) = put("layoutVersion", v)
    var bookRows: String get() = str("bookRows"); set(v) = put("bookRows", v)
    var shortcuts: String get() = str("shortcuts"); set(v) = put("shortcuts", v)
    /** "recent" (last played) or "own". Anyone who already chose their own keeps them. */
    var shortcutsShow: String get() = str("tilesShow", if (shortcuts.isBlank()) "recent" else "own"); set(v) = put("tilesShow", v)
    var recents: String get() = str("recents"); set(v) = put("recents", v)
    var shortcutCount: Int get() = sp.getInt("tiles", 6); set(v) = put("tiles", v)
    var libraryChips: Boolean get() = sp.getBoolean("chips", true); set(v) = put("chips", v)
    var coverSize: String get() = str("coverSize", "medium"); set(v) = put("coverSize", v)
    var gridColumns: Int get() = sp.getInt("columns", 2); set(v) = put("columns", v)
    /** The audiobook library has its own size and order. */
    var bookColumns: Int get() = sp.getInt("bookColumns", 3).coerceIn(2, 5); set(v) = put("bookColumns", v)
    var collapseSeries: Boolean get() = sp.getBoolean("collapseSeries", false); set(v) = put("collapseSeries", v)
    var bookOrder: String get() = str("bookOrder", "Title"); set(v) = put("bookOrder", v)
    var tabNames: Boolean get() = sp.getBoolean("tabNames", true); set(v) = put("tabNames", v)
    /** The gold, silver and neon quality badges. */
    var qualityBadges: Boolean get() = sp.getBoolean("badges", true); set(v) = put("badges", v)
    /** Show the 16-bit one on covers and in lists too, not just in the player. */
    var neonCovers: Boolean get() = sp.getBoolean("neonCovers", false); set(v) = put("neonCovers", v)
    /** "last", "music" or "books". */
    var startOn: String get() = str("startOn", "last"); set(v) = put("startOn", v)

    var autoUpdate: Boolean get() = sp.getBoolean("autoUpdate", true); set(v) = put("autoUpdate", v)
    var updateWifi: Boolean get() = sp.getBoolean("updateWifi", true); set(v) = put("updateWifi", v)
    var updateNotify: Boolean get() = sp.getBoolean("updateNotify", true); set(v) = put("updateNotify", v)

    /** The version whose list of changes has been seen, or 0. */
    var seenVersion: Int get() = sp.getInt("seenVersion", 0); set(v) = put("seenVersion", v)
    var askedNotify: Boolean get() = sp.getBoolean("askedNotify", false); set(v) = put("askedNotify", v)

    /** The last book, ready to carry on with, and whether it was the last thing playing. */
    var savedBook: String get() = str("book"); set(v) = put("book", v)
    var lastWasBook: Boolean get() = sp.getBoolean("lastBook", false); set(v) = put("lastBook", v)
    /** Your place in recent books, kept here until the server has it. */
    var bookPlaces: String get() = str("bookPlaces", "{}"); set(v) = put("bookPlaces", v)
    /** Matazonic TVs this phone has been paired with. */
    var castTvs: String get() = str("castTvs", "[]"); set(v) = put("castTvs", v)
    /** What went wrong the last time something wouldn't play, for the About page. */
    var lastProblem: String get() = str("problem"); set(v) = put("problem", v)
    var savedQueue: String get() = str("queue"); set(v) = put("queue", v)

    // ------------------------------------------------------------ discovery
    /** AudioMuse's address, a second one for outside, and the token that lets the app in. */
    var museServer: String get() = str("museServer"); set(v) = put("museServer", v)
    var museAway: String get() = str("museAway"); set(v) = put("museAway", v)
    var museToken: String get() = str("museToken"); set(v) = put("museToken", v)
    /** Radios and mixes change with what you skip and heart. */
    var smartQueue: Boolean get() = sp.getBoolean("smartQueue", true); set(v) = put("smartQueue", v)

    /** How a widget looks: its own look, or the last one chosen for one that's never been set up. */
    var widgetLook: WidgetLook get() = WidgetLook.of(str("widgetLook")); set(v) = put("widgetLook", v.toJson())
    fun widget(id: Int): WidgetLook = str("widget:$id").let { if (it.isBlank()) widgetLook.also { l -> setWidget(id, l) } else WidgetLook.of(it) }
    fun setWidget(id: Int, l: WidgetLook) = put("widget:$id", l.toJson())
    fun dropWidget(id: Int) = sp.edit().remove("widget:$id").apply()

    /** Fixed per install, so artwork links stay the same and the picture cache works. */
    val salt: String
        get() = str("salt").ifBlank { UUID.randomUUID().toString().replace("-", "").take(12).also { put("salt", it) } }

    /** What the app is used for: "both", "music" or "books". There's always at least one. */
    var sides: String get() = str("sides", "both").takeIf { it == "music" || it == "books" } ?: "both"; set(v) = put("sides", v)
    val musicSide get() = sides != "books"
    val booksSide get() = sides != "music"
    val signedIn get() = server.isNotBlank() && user.isNotBlank() && password.isNotEmpty()
    val booksOn get() = booksSide && absServer.isNotBlank() && absToken.isNotBlank()

    /** Settings and layout for a backup file: never addresses, logins or the queue. */
    fun export(): JSONObject = JSONObject().apply {
        sp.all.forEach { (k, v) -> if (k !in personal && !k.startsWith("widget:")) when (v) { is Boolean -> put(k, "b:$v"); is Int -> put(k, "i:$v"); is Float -> put(k, "f:$v"); is String -> put(k, "s:$v") } }
    }

    fun import(o: JSONObject): Int {
        val e = sp.edit(); var n = 0
        o.keys().forEach { k ->
            val v = o.optString(k); val x = v.drop(2)
            if (k !in personal && !k.startsWith("widget:")) when (v.take(2)) {
                "b:" -> { e.putBoolean(k, x == "true"); n++ }
                "i:" -> x.toIntOrNull()?.let { e.putInt(k, it); n++ }
                "f:" -> x.toFloatOrNull()?.let { e.putFloat(k, it); n++ }
                "s:" -> { e.putString(k, x); n++ }
            }
        }
        e.apply()
        return n
    }

    fun listen(l: SharedPreferences.OnSharedPreferenceChangeListener) = sp.registerOnSharedPreferenceChangeListener(l)
    fun unlisten(l: SharedPreferences.OnSharedPreferenceChangeListener) = sp.unregisterOnSharedPreferenceChangeListener(l)

    fun signOut() = sp.edit().remove("museServer").remove("museAway").remove("museToken").remove("password").remove("user").remove("absToken").remove("absRefresh").remove("absUser").remove("libraries").remove("queue").remove("book").remove("bookPlaces").remove("lastBook").remove("recents").remove("away").remove("handoffNo").remove("keepAt").apply()

    private companion object {
        val personal = setOf("museServer", "museAway", "museToken", "server", "away", "user", "password", "absServer", "absUser", "absToken", "absRefresh", "salt", "queue", "book", "bookPlaces", "lastBook", "problem", "castTvs", "recents", "libraries", "picture", "askedNotify", "seenVersion", "offline", "seriesListen", "keepLists", "keepAt", "handoffNo", "sides", "lineUp")
    }
}

/** The signed-in servers, shared by the screens, the player and downloads. */
object Session {
    lateinit var app: Context
        private set
    lateinit var prefs: Prefs
        private set
    var api by mutableStateOf<Subsonic?>(null)
        private set
    var booksVersion by mutableStateOf(0)
    /** Music, audiobooks or both, as chosen when signing in. */
    var sides by mutableStateOf("both")
        private set
    /** Signed in to whatever the app is being used for. */
    val inside: Boolean get() = if (sides == "books") booksVersion >= 0 && prefs.booksOn else api != null
    /** Switches a side on or off. Logins and downloads are kept for when it's wanted again. */
    fun use(music: Boolean, books: Boolean) {
        if (!music && !books) return
        if (if (Player.isBook) !books else !music) Player.stopAll()
        prefs.sides = if (music && books) "both" else if (music) "music" else "books"
        pageCache.clear(); refresh()
    }
    /** Only use what's on the phone. */
    var offline by mutableStateOf(false)
        private set

    fun goOffline(on: Boolean) { prefs.offline = on; offline = on }

    /** For a service or worker that Android starts by itself. */
    fun ready(context: Context) { if (!::prefs.isInitialized) init(context) }

    fun init(context: Context) {
        app = context.applicationContext
        prefs = Prefs(app)
        offline = prefs.offline
        refresh()
    }

    /** On a new connection: if the away address is in use, see whether the home one answers again. */
    fun watchNetwork() {
        runCatching {
            (app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) = tryHome()
            })
        }
    }
    fun tryHome() { Muse.retry(); api?.takeIf { it.usingAway }?.let { a -> MainScope().launch { a.preferHome() } } }
    fun refresh() {
        Stars.changed.clear()
        sides = prefs.sides
        api = if (prefs.signedIn && prefs.musicSide) Subsonic(prefs.server, prefs.user, prefs.password, prefs.awayServer, prefs.salt) else null
        booksVersion++
    }

    /** The audiobook server's address, or null before there is one. */
    val booksServer: String? get() = if (::prefs.isInitialized) prefs.absServer.takeIf { it.isNotBlank() }?.let(::normalizeServer) else null

    fun metered(): Boolean =
        runCatching { (app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered }.getOrDefault(false)

    val quality: Int get() = if (metered()) prefs.qualityMobile else prefs.qualityWifi
}

fun friendly(e: Throwable): String = when (e) {
    is SubsonicException -> e.message ?: "Something went wrong"
    is java.net.UnknownHostException, is java.net.ConnectException, is java.net.SocketTimeoutException ->
        "Can't reach the server. Check you're online and the server is running."
    is javax.net.ssl.SSLException -> "The server's secure connection failed."
    is org.json.JSONException -> "The server sent something unexpected."
    else -> "Something went wrong. Try again."
}
