package com.matazonic.mobile

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.SettableFuture
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.launch
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import androidx.media3.common.Player as M3

/** ReplayGain as a volume from 0 to 1, never loud enough to clip. */
fun gainVolume(db: Double?, peak: Double?): Float {
    var v = 10.0.pow((db ?: 0.0) / 20.0)
    if (peak != null && peak > 0) v = min(v, 1.0 / peak)
    return v.toFloat().coerceIn(0.05f, 1f)
}

/** What's really happening to the sound right now, for the Audio and About pages. */
object Sound {
    var input by mutableStateOf("")
    var decoder by mutableStateOf("")
    var output by mutableStateOf("")
    var usb by mutableStateOf("")
    /** Why the last thing wouldn't play, in plain words. */
    @Volatile var problem = ""
    /** True while a book that failed is being given another go. */
    @Volatile var recovering = false
    /** True while one song is running over the next, so the button doesn't blink as the player moves on. */
    @Volatile var mixing = false

    /** Plain words for the person, and exact ones for the About page. */
    fun explain(e: Throwable): Pair<String, String> {
        val all = generateSequence(e) { it.cause }.take(8).toList()
        val code = all.filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
        val name = (e as? androidx.media3.common.PlaybackException)?.errorCodeName.orEmpty()
        val words = when {
            all.any { it is OutOfMemoryError } -> "The phone ran out of memory opening it."
            code == 404 -> "The file isn't on the server any more."
            code != null -> "The server replied $code."
            all.any { it is java.io.FileNotFoundException } -> "The file is missing."
            all.any { it is java.net.SocketTimeoutException } -> "The server took too long to answer."
            all.any { it is androidx.media3.common.ParserException } || "DECOD" in name -> "The phone can't read this file."
            else -> "Check your connection."
        }
        return words to (listOf(name) + all.map { it.javaClass.simpleName } + listOfNotNull(code?.toString())).filter { it.isNotBlank() }.joinToString(" › ")
    }

    /** Where the sound is coming out: the phone's speaker, headphones, a USB DAC… */
    fun device(ctx: Context): String {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val all = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val d = if (Build.VERSION.SDK_INT >= 33) runCatching {
            am.getAudioDevicesForAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).build()).firstOrNull()
        }.getOrNull() else null
        val pick = d ?: listOf(AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
            .firstNotNullOfOrNull { t -> all.firstOrNull { it.type == t } }
        return when (pick?.type) {
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> "USB: ${pick.productName}"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> "Bluetooth: ${pick.productName}"
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headphones"
            else -> "Phone speaker"
        }
    }

    fun usbDac(ctx: Context): AudioDeviceInfo? = (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager).getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
}

/** A quick fade at an exact spot in a song: up from silence, or down to it. */
class Gate(val atMs: Long, val rising: Boolean) {
    /** How loud it should be [ms] into the song. */
    fun level(ms: Double): Double { val x = ((ms - atMs) / LONG).coerceIn(0.0, 1.0); return if (rising) x else 1 - x }
    companion object { const val LONG = 80L }
}

/** Runs the sound engine inside the player. */
@androidx.annotation.OptIn(UnstableApi::class)
class EffectsProcessor : BaseAudioProcessor() {
    @Volatile var settings = DspSettings()
    private var using: DspSettings? = null
    private var dsp: Dsp? = null
    /** Changing hands between two players is done here, to the sample, as a phone's own volume control can be a moment late. */
    @Volatile var gate: Gate? = null
    /** False for sound that goes past the engine untouched, such as hi-res output. */
    @Volatile var working = false; private set
    /** Where in the song the next piece of sound belongs. */
    var stamp = C.TIME_UNSET
    private var seen = C.TIME_UNSET
    private var ms = 0.0

    override fun onConfigure(input: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        if (input.encoding == C.ENCODING_PCM_16BIT && input.channelCount in 1..2) { working = true; input } else { working = false; AudioProcessor.AudioFormat.NOT_SET }

    override fun onFlush() { using = null; seen = C.TIME_UNSET }
    override fun onReset() { using = null; dsp = null; working = false; seen = C.TIME_UNSET }

    override fun queueInput(input: ByteBuffer) {
        val size = input.remaining()
        if (size == 0) return
        val out = replaceOutputBuffer(size)
        val s = settings
        if (s.idle) out.put(input) else {
            if (s !== using) { using = s; dsp = Dsp(inputAudioFormat.sampleRate, s) }
            val d = dsp!!
            input.order(ByteOrder.nativeOrder())
            fun pcm(v: Double) = (v * 32768).roundToInt().coerceIn(-32768, 32767).toShort()
            if (inputAudioFormat.channelCount == 2) while (input.remaining() >= 4) {
                d.l = input.short / 32768.0; d.r = input.short / 32768.0; d.run()
                out.putShort(pcm(d.l)); out.putShort(pcm(d.r))
            } else while (input.remaining() >= 2) {
                d.l = input.short / 32768.0; d.r = d.l; d.run()
                out.putShort(pcm((d.l + d.r) / 2))
            }
            input.position(input.limit())
        }
        out.flip()
        if (stamp != C.TIME_UNSET && stamp != seen) { seen = stamp; ms = stamp / 1000.0 }
        val each = 1000.0 / inputAudioFormat.sampleRate; val frame = 2 * inputAudioFormat.channelCount
        val g = gate; val n = out.remaining() / frame
        // Nothing to do while it's all at full volume.
        if (g != null && (g.level(ms) < 1 || g.level(ms + n * each) < 1)) for (i in 0 until n) {
            val v = g.level(ms + i * each)
            for (k in 0 until inputAudioFormat.channelCount) { val at = out.position() + i * frame + k * 2; out.putShort(at, (out.getShort(at) * v).roundToInt().toShort()) }
        }
        ms += n * each
    }
}

/** Tells the engine which part of the song each piece of sound is. */
@androidx.annotation.OptIn(UnstableApi::class)
private class TimedSink(sink: AudioSink, private val fx: EffectsProcessor) : androidx.media3.exoplayer.audio.ForwardingAudioSink(sink) {
    private var offset = 0L
    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) { offset = outputStreamOffsetUs; super.setOutputStreamOffsetUs(outputStreamOffsetUs) }
    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean { fx.stamp = presentationTimeUs - offset; return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount) }
}

/** Streamed songs kept on the phone, so playing them again uses no data. */
@androidx.annotation.OptIn(UnstableApi::class)
object StreamCache {
    private val dir get() = File(Session.app.cacheDir, "stream")
    private var cache: SimpleCache? = null

    @Synchronized fun open(): SimpleCache? {
        val mb = Session.prefs.streamCacheMb
        if (mb <= 0) return null
        return cache ?: SimpleCache(dir, LeastRecentlyUsedCacheEvictor(mb * 1024L * 1024L), StandaloneDatabaseProvider(Session.app)).also { cache = it }
    }

    @Synchronized fun close() { runCatching { cache?.release() }; cache = null }
    fun size(): Long = dir.walk().filter { it.isFile }.sumOf { it.length() }
    @Synchronized fun wipe() { val c = cache; if (c != null) c.keys.toList().forEach { runCatching { c.removeResource(it) } } else SimpleCache.delete(dir, StandaloneDatabaseProvider(Session.app)) }

    fun isMusic(u: Uri) = u.path?.contains("/rest/stream") == true
    fun key(u: Uri) = "song:${Session.prefs.user}:${u.getQueryParameter("id")}:${u.getQueryParameter("maxBitRate") ?: 0}:${u.getQueryParameter("timeOffset") ?: 0}"
}

/** Sends songs through the cache and everything else (audiobooks, files) straight through. */
@androidx.annotation.OptIn(UnstableApi::class)
private class PickSource(private val cached: DataSource?, private val plain: DataSource) : DataSource {
    private var now: DataSource = plain
    override fun open(spec: DataSpec): Long { now = if (cached != null && StreamCache.isMusic(spec.uri)) cached else plain; return now.open(spec) }
    override fun read(b: ByteArray, off: Int, len: Int) = now.read(b, off, len)
    override fun getUri() = now.uri
    override fun getResponseHeaders(): Map<String, List<String>> = now.responseHeaders
    override fun close() = now.close()
    override fun addTransferListener(l: TransferListener) { cached?.addTransferListener(l); plain.addTransferListener(l) }
}

/** Keeps the music going in the background and runs the notification, lock screen and headphone buttons. */
@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {
    companion object {
        /** How long before an overlap the second player is loaded, how long before it's set off, and how long the change of hands takes. */
        private const val READY = 12_000L
        private const val LEAD = 8_000L
        private const val SWAP = Gate.LONG
        /** The running player, for moving the sound to another device and back. */
        var live: PlaybackService? = null
            private set
    }
    private var session: MediaLibrarySession? = null
    private val scope = kotlinx.coroutines.MainScope()
    /** Stands in for the phone's own player while casting. */
    private var cast: CastPlayer? = null
    private var link: CastLink? = null
    private val deck: M3 get() = cast ?: exo
    private var awake: android.os.PowerManager.WakeLock? = null
    private var wifi: android.net.wifi.WifiManager.WifiLock? = null
    private lateinit var prefs: Prefs
    private lateinit var exo: ExoPlayer
    private val effects = EffectsProcessor()
    private val handler = Handler(Looper.getMainLooper())
    private var gain = 1f
    /** Fade for pausing and resuming: moves towards rampTo. */
    private var ramp = 1f
    private var rampTo = 1f

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, k ->
        handler.post {
            when (k) {
                "hiRes", "bitPerfect", "buffer", "streamCache" -> rebuild()
                "mixOthers" -> exo.setAudioAttributes(attributes, !prefs.mixWithOthers)
                "unplug" -> exo.setHandleAudioBecomingNoisy(prefs.pauseUnplugged)
                "bookSpeed", "musicSpeed", "musicPitch", "skipSilence", "replayGain", "rgPreamp", "rgFallback" -> applyItem()
                in soundKeys -> applySound()
                "blend", "fade" -> { if (!tailOn) dropTail(); mixFor = null; listenAhead(); handler.removeCallbacks(tick); handler.post(tick) }
            }
        }
    }
    private val soundKeys = setOf("eqOn", "eqGains", "eqPreamp", "eqRoom", "hpOn", "hpEq", "bass", "treble", "boost", "width", "crossfeed", "balance", "mono", "night", "limiter")
    private val attributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()

    override fun onCreate() {
        super.onCreate()
        Session.ready(this)
        prefs = Session.prefs
        exo = build()
        live = this
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).putExtra("player", true), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaLibrarySession.Builder(this, FadingPlayer(exo), callback).setSessionActivity(open)
            // Notification artwork goes through the same signed-in connection as everything else.
            .setBitmapLoader(androidx.media3.session.CacheBitmapLoader(androidx.media3.datasource.DataSourceBitmapLoader(com.google.common.util.concurrent.MoreExecutors.listeningDecorator(java.util.concurrent.Executors.newSingleThreadExecutor()), DefaultDataSource.Factory(this, OkHttpDataSource.Factory(Subsonic.http)))))
            .setCustomLayout(buttons()).build()
        prefs.listen(prefListener)
    }

    // ---------------------------------------------------------------- cars, headphones and the app itself
    private val heart = SessionCommand("heart", android.os.Bundle.EMPTY)
    private val mixUp = SessionCommand("shuffle", android.os.Bundle.EMPTY)

    /** The extra buttons in the car and the notification: a heart and shuffle for music, nothing for books. */
    private fun buttons(): ImmutableList<CommandButton> {
        val s = Player.song(deck.currentMediaItem?.mediaId.orEmpty()) ?: return ImmutableList.of()
        val on = s.loved; val sh = deck.shuffleModeEnabled
        return ImmutableList.of(
            CommandButton.Builder(if (on) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED).setSessionCommand(heart).setDisplayName(if (on) "Remove from favourites" else "Add to favourites").build(),
            CommandButton.Builder(if (sh) CommandButton.ICON_SHUFFLE_ON else CommandButton.ICON_SHUFFLE_OFF).setSessionCommand(mixUp).setDisplayName(if (sh) "Shuffle is on" else "Shuffle").build(),
        )
    }
    fun refreshButtons() { session?.setCustomLayout(buttons()) }

    /** Runs something that may need the server, and passes on the answer when it comes. */
    private fun <T> later(job: suspend () -> T): ListenableFuture<T> {
        val f = SettableFuture.create<T>()
        scope.launch { try { f.set(job()) } catch (e: Exception) { android.util.Log.w("Matazonic", "Car", e); f.setException(e) } }
        return f
    }
    /** Only Android itself, Google's car and assistant apps, and this app may look through your library. */
    private fun mayLook(c: MediaSession.ControllerInfo) = c.isTrusted || c.packageName == packageName || c.packageName.startsWith("com.google.android.") || c.packageName.startsWith("com.android.")
    private fun Car.Start.ready() = MediaSession.MediaItemsWithStartPosition(items, index, ms).also { deck.shuffleModeEnabled = false; if (bookOf(items[0].mediaId) != null) deck.repeatMode = M3.REPEAT_MODE_OFF }
    /** The app may not have been opened yet, but plays still need counting and your place still needs keeping. */
    private fun wake() = Player.connect()

    private val callback = object : MediaLibrarySession.Callback {
        override fun onConnect(s: MediaSession, c: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
            MediaSession.ConnectionResult.AcceptedResultBuilder(s).setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon().add(heart).add(mixUp).build()).setCustomLayout(buttons()).build()

        override fun onCustomCommand(s: MediaSession, c: MediaSession.ControllerInfo, command: SessionCommand, args: android.os.Bundle): ListenableFuture<SessionResult> {
            when (command.customAction) {
                heart.customAction -> Player.song(deck.currentMediaItem?.mediaId.orEmpty())?.let(Player::toggleStar)
                mixUp.customAction -> { deck.shuffleModeEnabled = !deck.shuffleModeEnabled; refreshButtons() }
                else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        // Headphone and car buttons: in a book they skip a little, even when it's all one file.
        override fun onMediaButtonEvent(s: MediaSession, c: MediaSession.ControllerInfo, intent: Intent): Boolean {
            val k = androidx.core.content.IntentCompat.getParcelableExtra(intent, Intent.EXTRA_KEY_EVENT, android.view.KeyEvent::class.java) ?: return false
            val by = when (k.keyCode) { android.view.KeyEvent.KEYCODE_MEDIA_NEXT -> prefs.skipForward; android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS -> -prefs.skipBack; else -> return false }
            if (!inBook()) return false
            if (k.action == android.view.KeyEvent.ACTION_DOWN && k.repeatCount == 0) skipInBook(by)
            return true
        }

        override fun onAddMediaItems(s: MediaSession, c: MediaSession.ControllerInfo, items: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> {
            if (items.none { theirs(it) }) return Futures.immediateFuture(items.map { it.buildUpon().setUri(it.requestMetadata.mediaUri).build() }.toMutableList())
            wake(); return later { find(items[0]).items.toMutableList() }
        }
        /** Something picked in the car, or asked for out loud, rather than sent by the app's own screens. */
        override fun onSetMediaItems(s: MediaSession, c: MediaSession.ControllerInfo, items: MutableList<MediaItem>, index: Int, ms: Long): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            if (items.isEmpty() || !theirs(items[0])) return super.onSetMediaItems(s, c, items, index, ms)
            wake(); return later { find(items[0]).ready() }
        }
        private fun theirs(i: MediaItem) = i.requestMetadata.mediaUri == null
        private suspend fun find(i: MediaItem): Car.Start = i.requestMetadata.searchQuery?.let { Car.ask(it) } ?: Car.start(i.mediaId) ?: Car.again() ?: throw SubsonicException("There's nothing to play")

        override fun onPlaybackResumption(s: MediaSession, c: MediaSession.ControllerInfo): ListenableFuture<MediaSession.MediaItemsWithStartPosition> { wake(); return later { (Car.again() ?: throw SubsonicException("Nothing has been played yet")).ready() } }

        override fun onGetLibraryRoot(s: MediaLibrarySession, c: MediaSession.ControllerInfo, p: LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(if (mayLook(c)) LibraryResult.ofItem(Car.root(), p) else LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))

        override fun onGetItem(s: MediaLibrarySession, c: MediaSession.ControllerInfo, id: String): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(if (id == Car.ROOT && mayLook(c)) LibraryResult.ofItem(Car.root(), null) else LibraryResult.ofError(SessionError.ERROR_NOT_SUPPORTED))

        override fun onGetChildren(s: MediaLibrarySession, c: MediaSession.ControllerInfo, id: String, page: Int, size: Int, p: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            if (!mayLook(c)) return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
            if (c.packageName != packageName) wake()
            return later { try { LibraryResult.ofItemList(cut(Car.children(id), page, size), p) } catch (e: Exception) { android.util.Log.w("Matazonic", "Car: $id", e); LibraryResult.ofError(SessionError.ERROR_IO) } }
        }
        private fun cut(l: List<MediaItem>, page: Int, size: Int) = ImmutableList.copyOf(l.drop((page.toLong() * size).coerceAtMost(l.size.toLong()).toInt()).take(size))

        override fun onSearch(s: MediaLibrarySession, c: MediaSession.ControllerInfo, q: String, p: LibraryParams?): ListenableFuture<LibraryResult<Void>> {
            if (!mayLook(c)) return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
            scope.launch { val l = runCatching { Car.find(q) }.getOrDefault(emptyList()); hits = q to l; s.notifySearchResultChanged(c, q, l.size, p) }
            return Futures.immediateFuture(LibraryResult.ofVoid())
        }
        private var hits = "" to emptyList<MediaItem>()
        override fun onGetSearchResult(s: MediaLibrarySession, c: MediaSession.ControllerInfo, q: String, page: Int, size: Int, p: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            if (!mayLook(c)) return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
            return later { LibraryResult.ofItemList(cut(if (hits.first == q) hits.second else runCatching { Car.find(q) }.getOrDefault(emptyList()), page, size), p) }
        }
    }

    private fun sources() = OkHttpDataSource.Factory(Subsonic.http).let { http -> DataSource.Factory {
        val cached = runCatching { StreamCache.open() }.getOrNull()?.let { c ->
            CacheDataSource.Factory().setCache(c).setUpstreamDataSourceFactory(http).setCacheKeyFactory { StreamCache.key(it.uri) }.setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR).createDataSource()
        }
        PickSource(cached, DefaultDataSource(this, http.createDataSource()))
    } }
    private fun renderers(fx: EffectsProcessor): DefaultRenderersFactory {
        val hiRes = prefs.hiRes && !prefs.bitPerfect
        return object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
                TimedSink(DefaultAudioSink.Builder(context).setEnableFloatOutput(hiRes).setEnableAudioTrackPlaybackParams(hiRes).setAudioProcessors(arrayOf(fx)).build(), fx)
        }
    }

    private fun build(): ExoPlayer {
        val ms = prefs.buffer.coerceIn(15, 300) * 1000
        val p = ExoPlayer.Builder(this, renderers(effects))
            .setMediaSourceFactory(DefaultMediaSourceFactory(sources()))
            // Capped at 64 MB, so a long buffer of hi-res music can't run the phone out of memory.
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(ms, ms, 1500, 3000).setTargetBufferBytes(64 * 1024 * 1024).build())
            .setAudioAttributes(attributes, !prefs.mixWithOthers)
            .setHandleAudioBecomingNoisy(prefs.pauseUnplugged)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(prefs.skipBack * 1000L).setSeekForwardIncrementMs(prefs.skipForward * 1000L)
            .build()
        p.addListener(object : M3.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { if (!crossing) dropTail(); applyItem(); refreshButtons(); listenAhead() }
            override fun onPlayWhenReadyChanged(on: Boolean, reason: Int) { if (tailOn || gated) tail?.playWhenReady = on else if (!on && tail != null) { dropTail(); mixFor = null } }
            override fun onShuffleModeEnabledChanged(on: Boolean) = refreshButtons()
            override fun onPlayerError(e: androidx.media3.common.PlaybackException) { dropTail(); recover(p, e) }
            override fun onPlaybackStateChanged(state: Int) { if (state == M3.STATE_READY) Sound.recovering = false }
            override fun onIsPlayingChanged(isPlaying: Boolean) { applyVolume(); if (isPlaying) { handler.removeCallbacks(tick); handler.post(tick) } }
        })
        p.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioInputFormatChanged(t: AnalyticsListener.EventTime, f: Format, d: DecoderReuseEvaluation?) {
                val kind = f.sampleMimeType?.substringAfter('/')?.removePrefix("x-")?.uppercase().orEmpty().replace("MP4A-LATM", "AAC").replace("MPEG", "MP3")
                Sound.input = listOfNotNull(kind, "${f.sampleRate / 1000.0} kHz".replace(".0 ", " "), if (f.channelCount == 1) "mono" else null).joinToString(" · ")
                directUsb(f.sampleRate)
            }
            override fun onAudioDecoderInitialized(t: AnalyticsListener.EventTime, name: String, at: Long, took: Long) { Sound.decoder = name }
            override fun onAudioTrackInitialized(t: AnalyticsListener.EventTime, c: AudioSink.AudioTrackConfig) {
                Sound.output = (if (c.encoding == C.ENCODING_PCM_FLOAT) "32-bit float" else "16-bit") + " · ${c.sampleRate / 1000.0} kHz".replace(".0 ", " ")
            }
        })
        exo = p
        applySound()
        return p
    }

    /** Some settings only take hold in a new player, so swap it without losing your place. */
    private fun rebuild() {
        dropTail(); mixFor = null
        val old = exo
        val items = (0 until old.mediaItemCount).map(old::getMediaItemAt)
        val i = old.currentMediaItemIndex; val at = old.currentPosition; val play = old.playWhenReady
        val shuffle = old.shuffleModeEnabled; val repeat = old.repeatMode
        old.release()
        StreamCache.close()
        val p = build()
        p.shuffleModeEnabled = shuffle; p.repeatMode = repeat
        if (items.isNotEmpty()) { p.setMediaItems(items, i.coerceIn(0, items.lastIndex), at); p.prepare(); p.playWhenReady = play }
        if (cast == null) session?.player = FadingPlayer(p)
    }

    // ---------------------------------------------------------------- casting
    /** Hands the queue to a TV or speaker and stops the sound here. */
    fun castTo(d: CastDevice) {
        dropTail()
        val from = deck
        // In the order it's really playing, so a shuffled queue carries on the same.
        val tl = from.currentTimeline
        val order = if (from === exo && from.shuffleModeEnabled) generateSequence(tl.getFirstWindowIndex(true).takeIf { it != C.INDEX_UNSET }) { i -> tl.getNextWindowIndex(i, M3.REPEAT_MODE_OFF, true).takeIf { it != C.INDEX_UNSET } }.toList() else (0 until from.mediaItemCount).toList()
        val book = bookOf(from.currentMediaItem?.mediaId)
        val items = cast?.items() ?: order.map(from::getMediaItemAt).filter { bookOf(it.mediaId) == book }
        if (items.isEmpty()) return
        Books.dropNext()
        val index = cast?.where()?.first ?: order.indexOf(from.currentMediaItemIndex).coerceIn(0, items.lastIndex)
        val pos = cast?.where()?.second ?: if (inBook()) from.currentPosition else Player.position
        val play = from.playWhenReady; val repeat = from.repeatMode
        val to: CastLink = if (d.tv) TvLink(d) else {
            val ip = Cast.localIp() ?: run { Player.toast = "Connect to your Wi-Fi first"; return }
            val relay = runCatching { Relay(ip) }.getOrElse { Player.toast = "Couldn't get ready to cast"; return }
            if (d.chrome) ChromeLink(d, relay) else SpeakerLink(d, relay)
        }
        letGo(tellThem = true)
        Cast.active = d
        Player.moved()
        val p = CastPlayer(to, d.name, items, index, pos, play, repeat) { why -> handler.post { if (link === to) Cast.lost(why) } }
        link = to; cast = p
        session?.player = Deck(p)
        exo.stop(); exo.clearMediaItems()
        stayAwake(true)
    }

    /** Brings the queue back to the phone. */
    fun castBack(play: Boolean, tellThem: Boolean) {
        val c = cast ?: return
        val items = c.items(); val (index, pos) = c.where()
        val on = play && c.playWhenReady; val repeat = c.repeatMode
        exo.shuffleModeEnabled = false; exo.repeatMode = repeat
        if (items.isNotEmpty()) { exo.setMediaItems(items, index, pos); exo.prepare(); exo.playWhenReady = on }
        session?.player = FadingPlayer(exo)
        letGo(tellThem)
        applyItem()
        handler.postDelayed({ if (cast == null) Player.returned(pos, on) }, 250)
    }

    private fun letGo(tellThem: Boolean) {
        val c = cast ?: return; val l = link
        cast = null; link = null; Cast.active = null
        // The relay has to outlive the "stop", or a speaker can sit there trying to reach it.
        kotlinx.coroutines.MainScope().launch { if (tellThem) runCatching { kotlinx.coroutines.withTimeout(4000) { l?.stop() } }; c.release() }
        stayAwake(false)
    }

    /** A speaker gets its sound through this phone, so neither the phone nor its Wi-Fi may doze off. */
    private fun stayAwake(on: Boolean) = runCatching {
        if (on) {
            if (awake == null) awake = (getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "matazonic:cast").apply { setReferenceCounted(false) }
            @Suppress("DEPRECATION")
            if (wifi == null) wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager).createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "matazonic:cast").apply { setReferenceCounted(false) }
            awake?.acquire(12 * 60 * 60 * 1000L); wifi?.acquire()
        } else { awake?.takeIf { it.isHeld }?.release(); wifi?.takeIf { it.isHeld }?.release() }
    }

    private fun applySound() {
        effects.settings = if (prefs.bitPerfect) DspSettings() else Eq.settings(prefs); tailFx?.settings = effects.settings
        applyVolume()
    }

    /** Speed, pitch, silence and levelling, which depend on what's playing. */
    private fun applyItem() {
        val item = exo.currentMediaItem
        val book = item?.mediaId?.startsWith("abs:") == true
        exo.playbackParameters = if (book) PlaybackParameters(prefs.bookSpeed) else PlaybackParameters(prefs.musicSpeed.coerceIn(25, 300) / 100f, 2f.pow(prefs.musicPitch / 12f))
        exo.skipSilenceEnabled = prefs.skipSilence == "all" || (book && prefs.skipSilence == "books")
        val x = item?.mediaMetadata?.extras
        fun d(k: String) = x?.getDouble(k, Double.NaN)?.takeIf { !it.isNaN() }
        val album = item?.mediaMetadata?.albumTitle?.toString()
        fun sameAlbum(i: Int) = i in 0 until exo.mediaItemCount && exo.getMediaItemAt(i).mediaMetadata.albumTitle?.toString() == album
        val byAlbum = prefs.replayGain == "album" || (prefs.replayGain == "auto" && !exo.shuffleModeEnabled && album != null && (sameAlbum(exo.currentMediaItemIndex - 1) || sameAlbum(exo.currentMediaItemIndex + 1)))
        val db = if (byAlbum) d("ag") ?: d("tg") else d("tg") ?: d("ag")
        val peak = if (byAlbum) d("ap") ?: d("tp") else d("tp") ?: d("ap")
        gain = if (book || prefs.replayGain == "off") 1f else gainVolume(if (db != null) db + prefs.rgPreamp else prefs.rgFallback.toDouble(), peak)
        applyVolume()
    }

    private fun applyVolume() {
        if (prefs.bitPerfect) { exo.volume = 1f; return }
        var v = gain * ramp
        val book = exo.currentMediaItem?.mediaId?.startsWith("abs:") == true
        val fade = prefs.fade * 1000f
        if (prefs.blend == "fade" && fade > 0 && !book && exo.isPlaying) {
            v *= (exo.currentPosition / fade).coerceIn(0f, 1f)
            val left = exo.duration - exo.currentPosition
            if (exo.duration > 0 && exo.hasNextMediaItem()) v *= (left / fade).coerceIn(0f, 1f)
        }
        val sleep = Player.sleepAt
        val doze = if (sleep != null && prefs.sleepFade) ((sleep - System.currentTimeMillis()) / 30_000f).coerceIn(0f, 1f) else 1f
        v *= doze
        if (tailOn) { val (going, coming) = Mixing.levels(mixPart()); v *= coming; tail?.volume = (tailGain * ramp * doze * going).coerceIn(0f, 1f) }
        else tail?.let {
            // Never quite silent, as phones can be slow to wake something that is.
            it.volume = (if (tailFx?.working == true) v else v * swap.coerceAtLeast(0.0005f)).coerceIn(0f, 1f); v *= 1 - swap
        }
        exo.volume = v.coerceIn(0f, 1f)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (ramp != rampTo) ramp = if (rampTo > ramp) min(rampTo, ramp + 0.12f) else (ramp - 0.12f).coerceAtLeast(rampTo)
            if (rampTo == 0f && (ramp == 0f || !exo.isPlaying)) { exo.pause(); rampTo = 1f; ramp = 1f }
            val soon = if (cast == null) mixTick() else 500L
            applyVolume()
            if (exo.isPlaying || tailOn) handler.postDelayed(this, min(soon, if (ramp != rampTo) 30L else if (prefs.blend == "fade" || Player.sleepAt != null) 60L else 500L))
        }
    }

    // ---------------------------------------------------------------- one song over the next
    // The player can only do one song at a time, so the end of the old one is handed to a second player while the main one moves on.
    private var tail: ExoPlayer? = null
    private var tailFx: EffectsProcessor? = null
    private var tailGain = 1f
    /** True while both can be heard. */
    private var tailOn = false
    internal val overlapping get() = tailOn
    /** True for the moment the main player is being moved on by us, rather than by you. */
    private var crossing = false
    private var mix: MixPlan? = null
    private var mixFor: String? = null
    private var ahead: kotlinx.coroutines.Job? = null
    private val lineUp by lazy { LineUp().apply { learnt = prefs.lineUp } }
    private var jumped = false
    /** Where the second player starts from, how far ahead it sets off, and since when it's been running (0 when it isn't). */
    private var tailFrom = 0L
    private var tailEarly = 0L
    private var tailSince = 0L
    private var tailLooked = false
    private var tailAgain = false
    private var tailTries = 0
    private var holdUntil = 0L
    private val gaps = ArrayDeque<Long>()
    /** How far apart the two were when the sound changed hands. */
    internal var apart = 0L; private set
    /** How much of the old song is coming from the second player, 0 to 1, and when that began. */
    private var swap = 0f
    private var swapSince = 0L
    /** True once the old song has been told, inside the engine, where to stop. */
    private var gated = false
    private var gateLate = 0L

    private fun dropTail() {
        val t = tail; val was = t != null; val undo = gated; tail = null; tailFx = null; tailOn = false; swap = 0f; swapSince = 0L; gated = false; Sound.mixing = false
        effects.gate = null
        if (was && this::exo.isInitialized) {
            // Changed our minds with the silence already on its way to the speaker, so fetch that bit again.
            val m = mix; if (undo && m != null && exo.currentPosition > m.at - 1_200 && exo.playerError == null) exo.seekTo(exo.currentPosition)
            applyVolume()
        }
        t?.release()
    }
    private fun mixPart(): Float { val t = tail ?: return 1f; val m = mix ?: return 1f; return (t.currentPosition - m.at) / m.length.toFloat() }

    /** Automix needs to know how these songs begin and end. */
    private fun listenAhead() {
        ahead?.cancel()
        if (prefs.blend != "auto" || inBook()) return
        val now = exo.currentMediaItem?.mediaId; val next = exo.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET }?.let { exo.getMediaItemAt(it).mediaId }
        ahead = scope.launch { listOfNotNull(now, next).mapNotNull(Player::song).forEach { runCatching { Waves.of(it) } } }
    }

    private fun planMix(): MixPlan? {
        val item = exo.currentMediaItem ?: return null; val n = exo.nextMediaItemIndex
        if (prefs.bitPerfect || inBook() || n == C.INDEX_UNSET || exo.repeatMode == M3.REPEAT_MODE_ONE || Player.sleepAtEnd) return null
        val next = exo.getMediaItemAt(n)
        if (bookOf(next.mediaId) != null) return null
        // An album in order is meant to run straight on.
        val album = item.mediaMetadata.albumTitle?.toString()
        if (!exo.shuffleModeEnabled && n == exo.currentMediaItemIndex + 1 && !album.isNullOrBlank() && album == next.mediaMetadata.albumTitle?.toString()) return null
        return Mixing.plan(prefs.blend, prefs.fade.takeIf { it > 0 } ?: 6, exo.duration, Waves.saved(item.mediaId), Waves.saved(next.mediaId))
    }

    /** Looks after the overlap, and says how soon it needs looking at again. */
    private fun mixTick(): Long {
        if (tailOn) { val t = tail; if (t == null || mixPart() >= 1f || t.playbackState == M3.STATE_ENDED || t.playerError != null) dropTail(); return if (tailOn) 30 else 500 }
        if (prefs.blend != "cross" && prefs.blend != "auto") return 500
        val long = exo.duration; val at = exo.currentPosition
        if (long <= 0 || !exo.isPlaying) return 500
        // Decided close to the end, by when the shape of the song is known and the queue has settled.
        if (long - at > 45_000) return 500
        val key = "${exo.currentMediaItemIndex}:${exo.currentMediaItem?.mediaId}>${exo.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET }?.let { exo.getMediaItemAt(it).mediaId }}:$long:${Player.sleepAtEnd}:${exo.repeatMode}"
        if (key != mixFor) { dropTail(); mixFor = key; mix = planMix(); tailTries = 0; tailLooked = false; jumped = false }
        val m = mix ?: return 500
        val wait = ((m.at - at) / exo.playbackParameters.speed).toLong()
        if (wait > READY) { if (tail != null) dropTail(); return min(500L, wait - READY) }
        // Too late, usually because you moved past it. The songs just follow on this time.
        if (wait < -150 && swapSince == 0L) { dropTail(); mix = null; return 500 }
        // Some streams can't be joined part-way through, so don't keep asking.
        if (tail == null) {
            // Joined late, usually because you jumped near the end. Lining up takes a few seconds, so overlap a bit later, or not at all.
            val need = (4_500 * exo.playbackParameters.speed).toLong()
            if ((tailTries == 0 || jumped) && m.at - at < need) { jumped = false; tailTries++; val later = at + need; mix = if (long - later < 1_500) null else MixPlan(later, min(m.length, long - later)); return 5 }
            if (++tailTries > 4) { mix = null; return 500 }
        }
        val t = tail ?: startTail(m, at).also { tail = it }
        val now = android.os.SystemClock.uptimeMillis()
        if (t.playerError != null) { dropTail(); return 10 }
        val inside = tailFx?.working == true
        if (swapSince > 0) {
            // Both are saying the same thing, so one goes down as the other comes up. The last few milliseconds let the quiet reach the speaker.
            swap = if (gated) 0f else ((now - swapSince) / SWAP.toFloat()).coerceAtMost(1f)
            if (now - swapSince < SWAP + 40) return 10
            tailOn = true; crossing = true; swap = 0f; swapSince = 0L; gated = false; effects.gate = null; Sound.mixing = true
            try { exo.seekToNextMediaItem() } finally { crossing = false }
            return 10
        }
        if (tailSince == 0L) {
            if (at > tailFrom + 300) { dropTail(); return 10 }   // it took too long to load
            if (t.playbackState != M3.STATE_READY || at < tailFrom - tailEarly) return (tailFrom - tailEarly - at).coerceIn(5, 200)
            t.playbackParameters = exo.playbackParameters; t.skipSilenceEnabled = exo.skipSilenceEnabled
            t.play(); tailSince = now; return 20
        }
        if (holdUntil > 0) { if (now < holdUntil) return (holdUntil - now).coerceIn(1, 20); holdUntil = 0L; t.play(); tailSince = now; gaps.clear(); return 20 }
        val gap = ((t.currentPosition - at) / exo.playbackParameters.speed).toLong()
        // You moved about in the song, or it stopped to load, so begin again.
        if (now - tailSince > 600 && kotlin.math.abs(gap) > 600) { dropTail(); jumped = true; return 10 }
        gaps.addLast(gap); if (gaps.size > 10) gaps.removeFirst()
        // Sound is handed to the phone a little way ahead, so the old song has to be told in good time.
        if (!gated && inside && effects.working && t.isPlaying && wait in 900..1_500 && gaps.size >= 5) {
            // If they're a hair apart, the old song goes down exactly as the other is heard coming up.
            gateLate = -(gaps.average() * exo.playbackParameters.speed).toLong().coerceIn(-100, 100); gated = true; effects.gate = Gate(m.at + gateLate, rising = false)
        }
        if (wait <= (if (gated) -gateLate.coerceAtLeast(0) else if (inside) 0L else SWAP)) {
            if (!t.isPlaying) return 10
            apart = gaps.average().toLong(); tailGain = gain; swapSince = now; if (prefs.lineUp != lineUp.learnt) prefs.lineUp = lineUp.learnt; return 10
        }
        // Phones take a second or so to be sure exactly where they are.
        if (now - tailSince > 1_500 && gaps.size == 10) {
            val g = gaps.average().toLong()
            if (!tailLooked) { tailLooked = true; lineUp.started(tailEarly, g); if (g < -15 && wait > 2_600) { dropTail(); return 10 } }
            val h = lineUp.hold(g, wait)
            if (h > 0) { t.pause(); holdUntil = now + h; return h.coerceIn(1, 20) }
            // Still out, and now it's known how slow this phone is to start, so try once more from fresh.
            if (g > 35 && !tailAgain && wait > 2_600) { dropTail(); return 10 }
            tailSince = now // near enough; look again in a while
        }
        return min(wait - if (inside) 0L else SWAP, 20L).coerceAtLeast(5)
    }

    /** Gets the same song ready in a second player, silent, a few seconds before it's needed. */
    private fun startTail(m: MixPlan, at: Long): ExoPlayer {
        val fx = EffectsProcessor().also { it.settings = effects.settings; it.gate = Gate(m.at, rising = true); tailFx = it }
        tailFrom = maxOf(m.at - LEAD, at + 700); tailAgain = tailLooked; tailEarly = lineUp.early(m.at - tailFrom, tailAgain); tailSince = 0L; tailLooked = false; holdUntil = 0L; gaps.clear()
        // The next cover too, so it's there the moment the song changes.
        exo.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET }?.let { exo.getMediaItemAt(it).mediaMetadata.artworkUri }?.let { coil.Coil.imageLoader(this).enqueue(coil.request.ImageRequest.Builder(this).data(it.toString()).size(coil.size.Size.ORIGINAL).build()) }
        return ExoPlayer.Builder(this, renderers(fx)).setMediaSourceFactory(DefaultMediaSourceFactory(sources())).setAudioAttributes(attributes, false).setWakeMode(C.WAKE_MODE_NETWORK).build().apply {
            volume = 0f; exo.currentMediaItem?.let { setMediaItem(it, tailFrom) }; prepare()
        }
    }

    private var tries = 0
    private var lastTry = 0L
    /** A book that fails gets two more goes from the same place, like closing and reopening the app would. */
    private fun recover(p: ExoPlayer, e: androidx.media3.common.PlaybackException) {
        val (words, exact) = Sound.explain(e)
        Sound.problem = words
        prefs.lastProblem = "${java.time.LocalDateTime.now().withNano(0)} · ${if (inBook()) "book" else "song"} · $exact"
        val t = android.os.SystemClock.elapsedRealtime()
        if (t - lastTry > 60_000) tries = 0
        if (!inBook() || tries >= 2) { Sound.recovering = false; return }
        tries++; lastTry = t; Sound.recovering = true
        // A very long book needs a lot of memory to open, so hand back what the pictures were using.
        if (generateSequence<Throwable>(e) { it.cause }.take(8).any { it is OutOfMemoryError }) coil.Coil.imageLoader(this).memoryCache?.clear()
        handler.postDelayed({ if (exo === p && p.playerError != null) p.prepare() }, 1000L * tries)
    }
    private fun inBook() = deck.currentMediaItem?.mediaId?.startsWith("abs:") == true
    private fun thisBook(p: M3): List<Int> { val id = bookOf(p.currentMediaItem?.mediaId); return (0 until p.mediaItemCount).filter { bookOf(p.getMediaItemAt(it).mediaId) == id } }
    private fun skipInBook(seconds: Int) {
        // The next book in a series may be queued behind this one, so only this book's files count.
        val mine = thisBook(deck); val first = mine.first()
        val starts = mine.map { deck.getMediaItemAt(it).mediaMetadata.extras?.getDouble("start") ?: 0.0 }
        val (at, ms) = bookTarget(starts, deck.currentMediaItemIndex - first, deck.currentPosition, seconds)
        val i = first + at
        // Never past the end of the file that's open, so one press can't finish the book.
        val end = deck.duration
        deck.seekTo(i, if (i == deck.currentMediaItemIndex && end > 0) ms.coerceAtMost((end - 1000).coerceAtLeast(0)) else ms)
    }
    private open inner class Deck(p: M3) : ForwardingPlayer(p) {
        // Lock screen, notification and watch: in a book these skip a little instead of jumping to the start of the file.
        override fun seekToPrevious() { if (inBook()) skipInBook(-prefs.skipBack) else super.seekToPrevious() }
        override fun seekToPreviousMediaItem() { if (inBook()) skipInBook(-prefs.skipBack) else super.seekToPreviousMediaItem() }
        override fun seekToNext() { if (inBook()) skipInBook(prefs.skipForward) else super.seekToNext() }
        override fun seekToNextMediaItem() { if (inBook()) skipInBook(prefs.skipForward) else super.seekToNextMediaItem() }
    }
    /** Softens pausing and resuming, when that's switched on. */
    private inner class FadingPlayer(p: ExoPlayer) : Deck(p) {
        private fun soft() = prefs.fadePause && !prefs.bitPerfect
        private fun kick() { handler.removeCallbacks(tick); handler.post(tick) }
        override fun pause() { if (soft() && exo.isPlaying) { rampTo = 0f; kick() } else super.pause() }
        override fun play() { if (soft()) { if (!exo.isPlaying) ramp = 0f; rampTo = 1f; kick() }; super.play() }
        override fun setPlayWhenReady(on: Boolean) = if (on) play() else pause()
    }

    /** Android 14's bit-perfect mode: hands the DAC exactly what's in the file, when the DAC accepts that rate. */
    private fun directUsb(rate: Int) {
        if (Build.VERSION.SDK_INT < 34) { Sound.usb = ""; return }
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val attr = android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build()
        val dac = Sound.usbDac(this)
        if (dac == null) { Sound.usb = ""; return }
        runCatching {
            if (!prefs.bitPerfect) { am.clearPreferredMixerAttributes(attr, dac); Sound.usb = ""; return }
            val match = am.getSupportedMixerAttributes(dac).firstOrNull {
                it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT && it.format.sampleRate == rate && it.format.encoding == AudioFormat.ENCODING_PCM_16BIT
            }
            Sound.usb = when {
                match == null -> "This DAC or phone doesn't offer bit-perfect at ${rate / 1000.0} kHz"
                am.setPreferredMixerAttributes(attr, dac, match) -> "Bit-perfect · 16-bit · ${rate / 1000.0} kHz"
                else -> "Android turned bit-perfect mode down"
            }
        }.onFailure { Sound.usb = "Bit-perfect mode isn't available here" }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        prefs.unlisten(prefListener)
        letGo(tellThem = false); live = null; scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        handler.removeCallbacksAndMessages(null)
        dropTail(); session?.release(); exo.release()
        session = null
        StreamCache.close()
        super.onDestroy()
    }
}
