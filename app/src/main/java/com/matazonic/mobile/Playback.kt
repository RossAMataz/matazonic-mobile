package com.matazonic.mobile

import android.content.ComponentName
import android.net.Uri
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player.Events
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.min
import androidx.media3.common.Player as M3

data class QueueItem(val index: Int, val title: String, val artist: String, val art: String?)

/** What the screens see of the player: what's on, the queue and the sleep timer. */
object Player {
    var controller by mutableStateOf<MediaController?>(null)
        private set
    var title by mutableStateOf("")
    var artist by mutableStateOf("")
    var artUri by mutableStateOf<String?>(null)
    var isPlaying by mutableStateOf(false)
    var buffering by mutableStateOf(false)
    var hasMedia by mutableStateOf(false)
    var isBook by mutableStateOf(false)
    var position by mutableLongStateOf(0L)
    var duration by mutableLongStateOf(0L)
    var shuffle by mutableStateOf(false)
    var repeat by mutableIntStateOf(M3.REPEAT_MODE_OFF)
    var current by mutableStateOf<Song?>(null)
    var upNext by mutableStateOf<List<QueueItem>>(emptyList())
    var sleepAt by mutableStateOf<Long?>(null)
    var sleepAtEnd by mutableStateOf(false)
    var toast by mutableStateOf<String?>(null)
    /** Where a restarted converted stream began, in ms. */
    private var offsetMs = 0L

    private val songs = HashMap<String, Song>()
    private var pending: (() -> Unit)? = null
    private var streamQuality = 0
    private var submitted: String? = null
    private var pausedAt = 0L
    /** The song that was on before the player moved, and when you last chose where to go yourself. */
    private var was: Song? = null
    private var steppedAt = 0L
    private var extended: String? = null
    private var connecting = false
    private val scope = MainScope()

    private fun converted(s: Song?) = s != null && streamQuality > 0 && !Downloads.has(s.id) &&
        (!s.suffix.equals("mp3", true) || s.bitRate == 0 || s.bitRate > streamQuality)

    /** "FLAC 24/96"-style badge for what's really being played. */
    val badge: String
        get() {
            val s = current ?: return ""
            return if (Cast.active == null && converted(s)) "MP3 $streamQuality" else quality(s)
        }

    /** The quality badge for what you're really hearing: none for a converted stream, or while another device is playing. */
    val tier: Quality?
        get() { val s = current ?: return null; return if (Cast.active != null || converted(s)) null else (Downloads.done[s.id] ?: s).tier }

    /** "FLAC 24/96", or just "FLAC" when the server doesn't say. */
    fun quality(s: Song): String {
        val khz = if (s.samplingRate > 0) (s.samplingRate / 1000.0).toString().removeSuffix(".0") else ""
        return s.suffix.uppercase() + if (s.bitDepth > 0 && khz.isNotEmpty()) " ${s.bitDepth}/$khz" else ""
    }

    fun connect() {
        if (controller != null || connecting) return
        connecting = true
        val app = Session.app
        val f = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
        f.addListener({
            connecting = false
            val c = runCatching { f.get() }.getOrNull() ?: run { toast = "The player couldn't start"; return@addListener }
            controller = c
            c.addListener(object : M3.Listener {
                override fun onEvents(player: M3, events: Events) = sync(c)
                override fun onIsPlayingChanged(playing: Boolean) {
                    val now = System.currentTimeMillis()
                    if (!playing) { pausedAt = now; if (isBook) Books.saveNow() else { saveQueue(); Handoff.tell(500) } }
                    else {
                        // Back after a break: go back a little so you can pick up the thread.
                        val back = Session.prefs.bookRewind
                        if (isBook && back > 0 && pausedAt > 0 && now - pausedAt > 60_000) Books.skip(-back.toDouble())
                        if (isBook) Books.started()
                        else Handoff.tell()
                        pausedAt = 0
                        noteRecent()
                    }
                }
                override fun onPlaybackStateChanged(state: Int) { if (state == M3.STATE_ENDED && isBook) Books.ended() }
                override fun onPlayerError(e: PlaybackException) { if (!Sound.recovering) toast = "Couldn't play ${title.ifBlank { "this" }}. ${Sound.problem.ifBlank { "Check your connection." }}" }
                override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                    // Only a book really ending counts. Skipping can look like a move to the next one for a moment.
                    if (reason == M3.MEDIA_ITEM_TRANSITION_REASON_AUTO) Books.crossed(item?.mediaId)
                    if (reason != M3.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
                        // A song left part-way through a converted stream goes back to its start.
                        val restarted = item?.requestMetadata?.mediaUri?.getQueryParameterOrNull("timeOffset") != null
                        offsetMs = 0L
                        val s = item?.mediaId?.let { songs[it] }
                        val a = Session.api
                        if (restarted && s != null && a != null) c.replaceMediaItem(c.currentMediaItemIndex, build(a, s, 0))
                    }
                    submitted = null
                    val left = was; was = item?.mediaId?.let { songs[it] }
                    if (left != null && reason != M3.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED && reason != M3.MEDIA_ITEM_TRANSITION_REASON_REPEAT) judge(left, position, reason == M3.MEDIA_ITEM_TRANSITION_REASON_AUTO)
                    val s = item?.mediaId?.let { songs[it] } ?: return
                    if (sleepAtEnd && reason == M3.MEDIA_ITEM_TRANSITION_REASON_AUTO) { c.pause(); sleepAtEnd = false }
                    else if (c.playWhenReady && Session.prefs.scrobble && !Cast.onTv) scope.launch { runCatching { Session.api?.scrobble(s.id, false) } }
                    if (c.playWhenReady) { noteRecent(); Handoff.tell() }
                    saveQueue()
                    keepGoing(s)
                }
            })
            sync(c)
            pending?.also { pending = null; it() } ?: restoreQueue()
            Handoff.look()
        }, ContextCompat.getMainExecutor(app))
        scope.launch {
            var n = 0
            while (true) {
                delay(500)
                val c = controller ?: continue
                if (c.isPlaying) {
                    // Now and then, in case the phone dies before you press pause.
                    if (++n % 90 == 0 && !isBook) Handoff.tell(0)
                    if (n % 30 == 0) Widget.tick()
                    position = offsetMs + c.currentPosition
                    val s = current
                    // Count a play halfway through, or after four minutes.
                    if (s != null && Session.prefs.scrobble && !Cast.onTv && submitted != s.id && s.duration > 0 && position > min(s.duration * 500L, 240_000L)) {
                        submitted = s.id
                        scope.launch { runCatching { Session.api?.scrobble(s.id, true) } }
                    }
                    if (sleepAtEnd && isBook) {
                        val b = Books.now; val t = Books.time()
                        val ch = if (b != null && t != null) b.chapters.getOrNull(chapterAt(b.chapters, t)) else null
                        if (ch != null && t != null && ch.end - t < 0.8) { c.pause(); sleepAtEnd = false }
                    }
                }
                sleepAt?.let { if (System.currentTimeMillis() >= it) { c.pause(); sleepAt = null; toast = "Sleep timer finished" } }
            }
        }
    }

    private fun Uri.getQueryParameterOrNull(k: String) = runCatching { getQueryParameter(k) }.getOrNull()

    private fun sync(p: M3) {
        val m = p.mediaMetadata
        title = m.title?.toString().orEmpty()
        artist = m.artist?.toString().orEmpty()
        artUri = m.artworkUri?.toString()
        val moving = Sound.mixing && p.playWhenReady && p.playbackState == M3.STATE_BUFFERING
        isPlaying = p.isPlaying || moving
        buffering = (p.playbackState == M3.STATE_BUFFERING || (Sound.recovering && p.playbackState == M3.STATE_IDLE)) && p.playWhenReady && !moving
        hasMedia = p.mediaItemCount > 0
        val id = p.currentMediaItem?.mediaId
        isBook = id?.startsWith("abs:") == true
        current = id?.let { songs[it] }
        val known = (current?.duration ?: 0) * 1000L
        duration = if (known > 0) known else p.duration.coerceAtLeast(0L)
        position = offsetMs + p.currentPosition
        shuffle = p.shuffleModeEnabled
        repeat = p.repeatMode
        val tl = p.currentTimeline
        val list = mutableListOf<QueueItem>()
        if (!isBook && !tl.isEmpty) {
            val mode = if (p.repeatMode == M3.REPEAT_MODE_ONE) M3.REPEAT_MODE_OFF else p.repeatMode
            var i = p.currentMediaItemIndex
            while (list.size < 50) {
                i = tl.getNextWindowIndex(i, mode, p.shuffleModeEnabled)
                if (i == C.INDEX_UNSET || i == p.currentMediaItemIndex) break
                val md = p.getMediaItemAt(i).mediaMetadata
                list += QueueItem(i, md.title?.toString().orEmpty(), md.artist?.toString().orEmpty(), md.artworkUri?.toString())
            }
        }
        upNext = list
        Widget.changed()
    }

    fun song(id: String): Song? = songs[id]

    /** The sound has just moved to another device, which always gets songs from their real beginning. */
    fun moved() { offsetMs = 0L }
    /** Back on this phone. A converted stream has to be asked for again from the right point. */
    fun returned(ms: Long, play: Boolean) {
        offsetMs = 0L
        streamQuality = Session.quality
        if (ms > 3000 && converted(current)) { seekTo(ms); if (!play) pause() }
    }

    // ---------------------------------------------------------------- buttons

    fun toggle() { controller?.let { if (it.isPlaying) it.pause() else { if (it.playbackState == M3.STATE_IDLE) it.prepare(); it.play() } } }
    fun pause() { controller?.pause() }
    fun next() { if (isBook) Books.skip(Session.prefs.skipForward.toDouble()) else controller?.seekToNext() }
    fun previous() { steppedAt = android.os.SystemClock.elapsedRealtime(); if (isBook) Books.skip(-Session.prefs.skipBack.toDouble()) else controller?.seekToPrevious() }
    fun jumpTo(i: Int) { steppedAt = android.os.SystemClock.elapsedRealtime(); controller?.run { seekTo(i, 0L); play() } }
    fun remove(i: Int) { controller?.removeMediaItem(i) }
    fun toggleShuffle() { controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }
    fun cycleRepeat() {
        controller?.let {
            it.repeatMode = when (it.repeatMode) { M3.REPEAT_MODE_OFF -> M3.REPEAT_MODE_ALL; M3.REPEAT_MODE_ALL -> M3.REPEAT_MODE_ONE; else -> M3.REPEAT_MODE_OFF }
        }
    }

    fun seekTo(ms: Long) {
        val c = controller ?: return
        val s = current; val a = Session.api
        if (s != null && a != null && Cast.active == null && converted(s)) {
            // A live-converted stream can't jump, so ask the server to start it from the new point.
            val sec = (ms.coerceIn(0L, (s.duration * 1000L - 2000L).coerceAtLeast(0L)) / 1000L).toInt()
            offsetMs = sec * 1000L
            c.replaceMediaItem(c.currentMediaItemIndex, build(a, s, sec))
            c.play()
        } else c.seekTo(ms.coerceAtLeast(0L))
        position = ms
    }

    /** Hearing most of a song counts for it, and skipping early on counts against. Picking another one from the queue says nothing. */
    private fun judge(s: Song, at: Long, ended: Boolean) {
        val long = s.duration * 1000L
        if (ended || (long > 0 && at > long * 0.65)) Flow.finished(s)
        else if (at < minOf(90_000L, long / 2) && android.os.SystemClock.elapsedRealtime() - steppedAt > 1500) Flow.skipped(s)
    }

    /** The songs still to come that the app chose, or null when they're shuffled and "to come" means nothing. */
    fun coming(): List<String>? { val c = controller ?: return null; return if (isBook || c.shuffleModeEnabled) null else (c.currentMediaItemIndex + 1 until c.mediaItemCount).map { c.getMediaItemAt(it).mediaId }.filter(Flow::chosen) }
    /** Everything that's been on already. */
    fun gone(): List<String> { val c = controller ?: return emptyList(); return (0..c.currentMediaItemIndex).filter { it < c.mediaItemCount }.map { c.getMediaItemAt(it).mediaId } }
    /** Puts these in place of the ones the app had chosen. What you added yourself stays where it is, in front. */
    fun swapComing(list: List<Song>) {
        val c = controller ?: return; val a = Session.api ?: return
        list.forEach { songs[it.id] = it }
        val old = coming()?.toSet() ?: return; val new = list.map { it.id }.toSet()
        for (i in c.mediaItemCount - 1 downTo c.currentMediaItemIndex + 1) { val id = c.getMediaItemAt(i).mediaId; if (id in old || (id in new && Flow.chosen(id))) c.removeMediaItem(i) }
        c.addMediaItems(list.map { build(a, it, 0) }); saveQueue()
    }

    // ---------------------------------------------------------------- queue

    private fun build(api: Subsonic, s: Song, offsetSec: Int): MediaItem {
        // A downloaded copy always wins, so it plays without a connection.
        val uri = Downloads.file(s.id)?.let(Uri::fromFile) ?: Uri.parse(api.streamUrl(s.id, streamQuality, offsetSec))
        val x = Bundle().apply {
            s.trackGain?.let { putDouble("tg", it) }; s.albumGain?.let { putDouble("ag", it) }
            s.trackPeak?.let { putDouble("tp", it) }; s.albumPeak?.let { putDouble("ap", it) }
        }
        return MediaItem.Builder().setMediaId(s.id).setUri(uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .setMediaMetadata(
                MediaMetadata.Builder().setTitle(s.title).setArtist(s.artist).setAlbumTitle(s.album)
                    .setArtworkUri(api.coverUrl(s.coverArt, 800)?.let(Uri::parse)).setExtras(x).build()
            ).build()
    }

    /** "at" is how far into the first song to begin, in ms. */
    fun play(list: List<Song>, start: Int = 0, shuffle: Boolean = false, at: Long = 0) {
        if (Session.api == null) return
        if (list.isEmpty()) { toast = "There's nothing to play here"; return }
        Flow.fresh()
        val c = controller ?: run { pending = { play(list, start, shuffle, at) }; connect(); return }
        val items = ready(if (shuffle) list.shuffled() else list).toMutableList()
        val first = if (shuffle) 0 else start
        c.shuffleModeEnabled = false
        // A converted stream can't jump, so it's asked for from the right place.
        val conv = at > 0 && converted(list[first])
        if (conv) { offsetMs = at / 1000 * 1000; items[first] = build(Session.api!!, list[first], (at / 1000).toInt()) }
        c.setMediaItems(items, first, if (conv) 0L else at)
        c.prepare(); c.play()
    }

    /** Songs as the player wants them, with whatever was on before let go of. Also used when a car starts the music. */
    fun ready(list: List<Song>): List<MediaItem> {
        val a = Session.api ?: return emptyList()
        Books.end(); Session.prefs.lastWasBook = false
        streamQuality = Session.quality; offsetMs = 0L
        list.forEach { songs[it.id] = it }
        return list.map { build(a, it, 0) }
    }
    /** The same for a book, which brings its own items. */
    fun readyForBook() { offsetMs = 0L }

    /** The songs in the order they're really playing, with which one is on and how far in. A very long queue is trimmed around it. */
    fun queueNow(): Triple<List<Song>, Int, Long>? {
        val c = controller ?: return null
        if (isBook || c.mediaItemCount == 0) return null
        val tl = c.currentTimeline; val sh = c.shuffleModeEnabled
        val order = generateSequence(tl.getFirstWindowIndex(sh).takeIf { it != C.INDEX_UNSET }) { i -> tl.getNextWindowIndex(i, M3.REPEAT_MODE_OFF, sh).takeIf { it != C.INDEX_UNSET } }.toList()
        val from = (order.indexOf(c.currentMediaItemIndex) - 20).coerceAtLeast(0)
        val list = order.drop(from).take(250).mapNotNull { songs[c.getMediaItemAt(it).mediaId] }
        val i = list.indexOfFirst { it.id == c.currentMediaItem?.mediaId }
        return if (i < 0) null else Triple(list, i, offsetMs + c.currentPosition)
    }

    /** Audiobook files, starting part-way in. */
    fun playItems(items: List<MediaItem>, index: Int, positionMs: Long, start: Boolean = true) {
        val c = controller ?: run { pending = { playItems(items, index, positionMs, start) }; connect(); return }
        offsetMs = 0L
        c.shuffleModeEnabled = false; c.repeatMode = M3.REPEAT_MODE_OFF
        c.setMediaItems(items, index, positionMs)
        if (start) { c.prepare(); c.play() }
    }

    /** Tapping a song in a list does whatever was chosen in Settings. */
    fun tap(list: List<Song>, i: Int) = when (Session.prefs.tapAction) {
        "one" -> play(listOf(list[i]))
        "next" -> playNext(listOf(list[i]))
        "queue" -> addToQueue(listOf(list[i]))
        else -> play(list, i)
    }

    /** Remembers this for the home screen: as an album when the songs around it are from the same one. */
    private fun noteRecent() {
        val c = controller ?: return
        val s = songs[c.currentMediaItem?.mediaId] ?: return
        fun near(i: Int) = if (i in 0 until c.mediaItemCount) songs[c.getMediaItemAt(i).mediaId]?.albumId else null
        val i = c.currentMediaItemIndex
        Recents.add(s, s.albumId.isNotBlank() && (near(i - 1) == s.albumId || near(i + 1) == s.albumId))
    }

    /** On the last song: line up similar ones, so the music doesn't just stop. */
    private fun keepGoing(s: Song) {
        val c = controller ?: return
        val a = Session.api ?: return
        if (!Session.prefs.autoplay || Session.offline || sleepAtEnd || c.repeatMode != M3.REPEAT_MODE_OFF || c.hasNextMediaItem() || extended == s.id) return
        extended = s.id
        scope.launch {
            val have = (0 until c.mediaItemCount).map { c.getMediaItemAt(it).mediaId }.toSet()
            val more = runCatching { if (Session.prefs.smartQueue) Flow.more(a, s, have, 25) else a.songRadio(s, 40).filter { it.id !in have }.take(25) }.getOrDefault(emptyList())
            if (more.isEmpty() || current?.id != s.id) return@launch
            Flow.chose(more)
            more.forEach { songs[it.id] = it }
            c.addMediaItems(more.map { build(a, it, 0) })
        }
    }

    fun playNext(list: List<Song>) = add(list, true)
    fun addToQueue(list: List<Song>) = add(list, false)

    private fun add(list: List<Song>, next: Boolean) {
        val c = controller
        if (c == null || c.mediaItemCount == 0 || isBook) { play(list); return }
        val a = Session.api ?: return
        list.forEach { songs[it.id] = it }
        val items = list.map { build(a, it, 0) }
        if (next) c.addMediaItems(c.currentMediaItemIndex + 1, items) else c.addMediaItems(items)
        val what = list.singleOrNull()?.title ?: "${list.size} songs"
        toast = if (next) "$what will play next" else "$what added to the queue"
    }

    private fun saveQueue() {
        val c = controller ?: return
        if (c.mediaItemCount == 0 || isBook) return
        val from = (c.currentMediaItemIndex - 50).coerceAtLeast(0)
        val arr = JSONArray()
        for (i in from until (from + 300).coerceAtMost(c.mediaItemCount)) songs[c.getMediaItemAt(i).mediaId]?.let { arr.put(it.toJson()) }
        Session.prefs.savedQueue = JSONObject().put("index", c.currentMediaItemIndex - from).put("pos", position).put("songs", arr).toString()
    }

    /** Puts the last queue back, paused, so you can carry on where you left off. */
    private fun restoreQueue() {
        val c = controller ?: return
        if (c.mediaItemCount > 0 || !Session.prefs.restoreQueue) return
        if (Session.prefs.lastWasBook && Books.restore()) return
        val a = Session.api ?: return
        val o = runCatching { JSONObject(Session.prefs.savedQueue) }.getOrNull() ?: return
        val list = (o.optJSONArray("songs") ?: return).objects().map(Song::fromJson)
        if (list.isEmpty()) return
        streamQuality = Session.quality
        list.forEach { songs[it.id] = it }
        val i = o.optInt("index").coerceIn(0, list.lastIndex)
        val pos = o.optLong("pos")
        val conv = converted(list[i])
        offsetMs = if (conv) pos / 1000 * 1000 else 0L
        c.setMediaItems(list.mapIndexed { n, s -> build(a, s, if (n == i && conv) (pos / 1000).toInt() else 0) }, i, if (conv) 0L else pos)
        c.prepare()
    }

    fun stopAll() {
        Books.end(); Handoff.forget()
        controller?.run { stop(); clearMediaItems() }
        songs.clear()
    }

    fun toggleStar(s: Song) {
        val a = Session.api ?: return
        val on = !s.loved
        scope.launch {
            try {
                a.star(s.id, on)
                val u = s.copy(starred = on)
                songs[s.id] = u; Stars.changed[s.id] = on; Downloads.star(s.id, on)
                if (current?.id == s.id) current = u
                PlaybackService.live?.refreshButtons(); Widget.changed()
                if (on && current?.id == s.id) Flow.loved(u)
                toast = if (on) "Added to favourites" else "Removed from favourites"
                if (on && Session.prefs.downloadFavourites && !Downloads.has(s.id)) Downloads.add(listOf(u), quiet = true)
            } catch (e: Exception) { toast = friendly(e) }
        }
    }

    /** Fetches songs and plays them, with a message if it goes wrong. "chosen" means the app picked them, so it may change them as you skip. */
    fun playFrom(shuffle: Boolean = false, message: String? = null, chosen: Boolean = false, fetch: suspend (Subsonic) -> List<Song>) {
        val a = Session.api ?: return
        message?.let { toast = it }
        scope.launch {
            try { val l = fetch(a); play(l, shuffle = shuffle); if (chosen) Flow.chose(l) } catch (e: Exception) { toast = friendly(e) }
        }
    }
}
