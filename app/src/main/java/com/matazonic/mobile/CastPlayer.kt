package com.matazonic.mobile

import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.Player as M3
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Stands in for the phone's own player while something else makes the sound. Because the rest of the app talks to it in just
 * the same way, the screens, lock screen, headphone buttons, volume keys, sleep timer and book places all carry on working.
 */
@OptIn(UnstableApi::class)
class CastPlayer(private val link: CastLink, private val name: String, start: List<MediaItem>, index: Int, posMs: Long, play: Boolean, repeat: Int, private val lost: (String) -> Unit) : SimpleBasePlayer(Looper.getMainLooper()) {
    private class Entry(val item: MediaItem) { val uid = Any() }

    private val list = start.map(::Entry).toMutableList()
    private var at = index
    private var pos = posMs
    private var posAt = SystemClock.elapsedRealtime()
    private var length = C.TIME_UNSET
    private var want = play
    private var state = M3.STATE_READY
    /** Whether sound is really coming out at the other end. */
    private var moving = false
    /** Nothing is loaded there, so Play has to send it again. */
    private var empty = true
    private var repeat = repeat
    private var shuffled = false
    private var volume = 0
    private var top = 100
    /** The queue changed here since the TV was given it. */
    private var stale = false

    private val scope = MainScope()
    private val line = Mutex()
    /** Goes up with each new load, so answers about the last one are ignored. */
    private var turn = 0
    private var loadedAt = 0L
    private var begun = false
    private var quietUntil = 0L
    private var misses = 0
    private var heardPos = -1L

    private fun clock() = SystemClock.elapsedRealtime()
    private fun place(): Long { val p = if (moving && state == M3.STATE_READY) pos + clock() - posAt else pos; return known(length)?.let { p.coerceIn(0, it) } ?: p.coerceAtLeast(0) }
    private fun put(ms: Long) { pos = ms.coerceAtLeast(0); posAt = clock() }

    // ---------------------------------------------------------------- telling the other end
    private fun load(i: Int, ms: Long) {
        if (i !in list.indices) return
        at = i; put(ms); length = C.TIME_UNSET; state = M3.STATE_BUFFERING; moving = false; empty = false; begun = false; stale = false; heardPos = -1
        val mine = ++turn; loadedAt = clock()
        invalidateState()
        scope.launch {
            line.withLock {
                if (mine != turn) return@launch
                try { link.load(list.map { it.item }, at, ms, want); loadedAt = clock(); quietUntil = clock() + if (link.keepsQueue) 1500 else 0 }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { android.util.Log.w("Matazonic", "Cast load failed", e); if (mine == turn) failed((e as? CastException)?.message ?: "Couldn't reach $name") }
            }
        }
    }

    private fun failed(why: String) {
        // Some speakers can't manage every kind of file, but nearly all play MP3.
        if (link.simpler()) load(at, pos) else lost(why)
    }

    private fun tell(quiet: Long = 1500, what: suspend () -> Unit) {
        quietUntil = clock() + quiet
        scope.launch { line.withLock { try { what() } catch (e: CancellationException) { throw e } catch (e: Exception) { android.util.Log.w("Matazonic", "Cast command failed", e) }; quietUntil = maxOf(quietUntil, clock() + 400) } }
    }

    // ---------------------------------------------------------------- listening to it
    private suspend fun listen() {
        if (empty || line.isLocked) return
        val mine = turn
        val h = try { line.withLock { link.poll() } }
        catch (e: CancellationException) { throw e }
        catch (e: CastException) { if (mine == turn && ++misses >= 3) lost(e.message ?: "Lost touch with $name"); return }
        catch (e: Exception) { if (++misses >= 8) lost("Lost touch with $name"); return }
        misses = 0
        if (h.volume >= 0) { volume = h.volume.coerceAtMost(h.maxVolume); top = h.maxVolume; Cast.volume = volume; Cast.maxVolume = top }
        if (mine != turn || clock() < quietUntil) { invalidateState(); return }
        if (link.keepsQueue) hearTv(h) else hearSpeaker(h)
        invalidateState()
    }

    private fun hearTv(h: Heard) {
        val since = clock() - loadedAt
        if (h.media != null && h.media != list[at].item.mediaId) {
            val next = (at + 1 until list.size).firstOrNull { list[it].item.mediaId == h.media } ?: (at - 1 downTo 0).firstOrNull { list[it].item.mediaId == h.media }
            when {
                next == null && since < 20_000 -> return
                next == null -> { want = false; moving = false; lost("$name is playing something else now"); return }
                // It moved on by itself. If the queue has changed since, send the new one.
                stale && since > 3000 -> { load((at + 1).coerceAtMost(list.lastIndex), 0); return }
                else -> { at = next; length = C.TIME_UNSET; heardPos = -1 }
            }
        }
        if (h.durMs > 0) length = h.durMs
        if (!h.playing && want && since < 6000) return
        state = M3.STATE_READY
        // At the end of what the TV was given, with more added here since.
        if (!h.playing && want && h.durMs > 0 && h.posMs >= h.durMs - 1500 && stale && at < list.lastIndex) { load(at + 1, 0); return }
        // Older versions of the TV app only update the position now and then, so keep counting here.
        val stuck = h.playing && moving && h.posMs == heardPos
        heardPos = h.posMs
        if (!stuck) put(h.posMs)
        moving = h.playing; want = h.playing
    }

    private fun hearSpeaker(h: Heard) {
        val since = clock() - loadedAt
        if (h.durMs > 0) length = h.durMs
        when {
            h.broken -> failed("$name couldn't play this")
            h.playing -> { state = M3.STATE_READY; put(if (h.posMs > 0) h.posMs else place()); moving = true; want = true; begun = true }
            h.stopped && begun -> {
                val end = known(length)
                if (h.ended || end == null || place() > end - 7000) finished()
                else { put(place()); want = false; moving = false; empty = true; state = M3.STATE_READY }
            }
            h.stopped -> if (since > 15_000) failed("$name couldn't play this")
            // Paused there, or still getting ready.
            begun -> { if (h.posMs > 0) put(h.posMs) else put(place()); if (since > 3000) want = false; moving = false; state = M3.STATE_READY }
        }
    }

    private fun finished() = when {
        repeat == M3.REPEAT_MODE_ONE -> load(at, 0)
        at < list.lastIndex -> load(at + 1, 0)
        repeat == M3.REPEAT_MODE_ALL -> load(0, 0)
        else -> { known(length)?.let(::put); moving = false; want = false; empty = true; state = M3.STATE_ENDED }
    }

    // ---------------------------------------------------------------- being a player
    private val commands = M3.Commands.Builder().addAll(
        M3.COMMAND_PLAY_PAUSE, M3.COMMAND_PREPARE, M3.COMMAND_STOP, M3.COMMAND_SEEK_TO_DEFAULT_POSITION, M3.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, M3.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
        M3.COMMAND_SEEK_TO_PREVIOUS, M3.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, M3.COMMAND_SEEK_TO_NEXT, M3.COMMAND_SEEK_TO_MEDIA_ITEM, M3.COMMAND_SEEK_BACK, M3.COMMAND_SEEK_FORWARD, M3.COMMAND_SET_SHUFFLE_MODE,
        M3.COMMAND_SET_REPEAT_MODE, M3.COMMAND_GET_CURRENT_MEDIA_ITEM, M3.COMMAND_GET_TIMELINE, M3.COMMAND_GET_METADATA, M3.COMMAND_SET_MEDIA_ITEM, M3.COMMAND_CHANGE_MEDIA_ITEMS, M3.COMMAND_GET_DEVICE_VOLUME,
        M3.COMMAND_SET_DEVICE_VOLUME, M3.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS, M3.COMMAND_ADJUST_DEVICE_VOLUME, M3.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS, M3.COMMAND_RELEASE,
    ).build()

    override fun getState(): State {
        val b = State.Builder().setAvailableCommands(commands).setRepeatMode(repeat).setShuffleModeEnabled(shuffled)
            .setDeviceInfo(DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMaxVolume(top).build()).setDeviceVolume(volume)
            .setPlayWhenReady(want, M3.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        if (list.isEmpty()) return b.setPlaybackState(M3.STATE_IDLE).build()
        val now = place()
        return b.setPlaybackState(state).setCurrentMediaItemIndex(at.coerceIn(list.indices))
            .setContentPositionMs(if (moving && want && state == M3.STATE_READY) PositionSupplier.getExtrapolating(now, 1f) else PositionSupplier.getConstant(now))
            .setPlaylist(list.mapIndexed { i, e ->
                val ms = if (i == at) known(length) else null
                MediaItemData.Builder(e.uid).setMediaItem(e.item).setIsSeekable(true).setDurationUs((ms ?: Player.song(e.item.mediaId)?.duration?.times(1000L)?.takeIf { it > 0 })?.times(1000) ?: C.TIME_UNSET).build()
            }).build()
    }

    private fun done(): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleSetPlayWhenReady(on: Boolean): ListenableFuture<*> {
        if (on != want || empty) {
            put(place())
            if (on) {
                want = true
                if (state == M3.STATE_ENDED) load(at, 0) else if (empty) load(at, pos) else { moving = true; tell { link.play() } }
            } else { want = false; moving = false; if (!empty) tell { link.pause() } }
        }
        return done()
    }
    override fun handlePrepare() = done()
    override fun handleStop(): ListenableFuture<*> { put(place()); want = false; moving = false; if (!empty) tell { link.pause() }; return done() }
    override fun handleRelease(): ListenableFuture<*> { scope.cancel(); link.close(); return done() }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        if (mediaItemIndex !in list.indices) return done()
        val ms = if (positionMs == C.TIME_UNSET) 0L else positionMs
        if (mediaItemIndex == at && !empty && state != M3.STATE_ENDED) {
            put(ms); heardPos = -1
            if (state == M3.STATE_BUFFERING && !begun && !link.keepsQueue) load(at, ms) else tell(2000) { link.seek(ms) }
        } else if (!want && !link.keepsQueue) {
            // A speaker can't be loaded without playing, so just remember where to start.
            if (!empty) tell { link.stop() }
            at = mediaItemIndex; put(ms); length = C.TIME_UNSET; empty = true; state = M3.STATE_READY; turn++
        } else if (link.keepsQueue && !stale && !empty && !list[mediaItemIndex].item.mediaId.startsWith("abs:")) {
            at = mediaItemIndex; put(ms); length = C.TIME_UNSET; heardPos = -1; loadedAt = clock()
            val mine = turn
            tell(2500) { if (!link.jump(mediaItemIndex)) { if (mine == turn) scope.launch { load(mediaItemIndex, ms) } } else if (ms > 0) link.seek(ms) }
        } else load(mediaItemIndex, ms)
        return done()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> { repeat = repeatMode; link.repeat(repeatMode); return done() }
    /** Mixes up what's still to come, and leaves what's playing alone. */
    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
        if (shuffleModeEnabled && !shuffled && at < list.lastIndex) { val rest = list.subList(at + 1, list.size); val mixed = rest.shuffled(); rest.clear(); list.addAll(mixed); stale = true }
        shuffled = shuffleModeEnabled
        return done()
    }

    // The queue
    override fun handleSetMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
        turn++
        list.clear(); list.addAll(mediaItems.map(::Entry))
        at = if (startIndex in list.indices) startIndex else 0
        put(if (startPositionMs == C.TIME_UNSET) 0 else startPositionMs)
        length = C.TIME_UNSET; empty = true; want = false; moving = false; shuffled = false; stale = false; state = if (list.isEmpty()) M3.STATE_IDLE else M3.STATE_READY
        if (list.isEmpty()) tell { link.stop() }
        return done()
    }
    override fun handleAddMediaItems(index: Int, mediaItems: MutableList<MediaItem>): ListenableFuture<*> {
        if (list.isEmpty()) return handleSetMediaItems(mediaItems, 0, 0)
        list.addAll(index.coerceAtMost(list.size), mediaItems.map(::Entry)); if (index <= at) at += mediaItems.size
        stale = true
        return done()
    }
    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
        val to = toIndex.coerceAtMost(list.size)
        if (fromIndex >= to) return done()
        val current = at in fromIndex until to
        repeat(to - fromIndex) { list.removeAt(fromIndex) }
        if (list.isEmpty()) return handleSetMediaItems(mutableListOf(), 0, 0)
        if (at >= to) at -= to - fromIndex
        stale = true
        if (current) { at = fromIndex.coerceAtMost(list.lastIndex); if (want) load(at, 0) else { put(0); empty = true; length = C.TIME_UNSET } }
        return done()
    }
    override fun handleMoveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int): ListenableFuture<*> {
        val now = list[at]
        val part = list.subList(fromIndex, toIndex).toList(); repeat(part.size) { list.removeAt(fromIndex) }; list.addAll(newIndex, part)
        at = list.indexOf(now); stale = true
        return done()
    }
    override fun handleReplaceMediaItems(fromIndex: Int, toIndex: Int, mediaItems: MutableList<MediaItem>): ListenableFuture<*> {
        val to = toIndex.coerceAtMost(list.size)
        if (mediaItems.size == to - fromIndex) mediaItems.forEachIndexed { i, m -> list[fromIndex + i] = Entry(m) }
        else { handleAddMediaItems(to, mediaItems); handleRemoveMediaItems(fromIndex, to) }
        return done()
    }

    // Volume, from the phone's own keys too
    private var volumeJob: kotlinx.coroutines.Job? = null
    private fun loud(v: Int): ListenableFuture<*> {
        volume = v.coerceIn(0, top); Cast.volume = volume
        volumeJob?.cancel()
        // Wait for the finger to stop, then send only the last one.
        volumeJob = scope.launch { delay(120); tell(1200) { link.setVolume(volume) } }
        return done()
    }
    private val step get() = if (top > 40) 3 else 1
    override fun handleSetDeviceVolume(deviceVolume: Int, flags: Int) = loud(deviceVolume)
    override fun handleIncreaseDeviceVolume(flags: Int) = loud(volume + step)
    override fun handleDecreaseDeviceVolume(flags: Int) = loud(volume - step)

    /** The queue and place to take back to the phone. */
    fun items() = list.map { it.item }
    fun where() = at to place()
    suspend fun quiet() = link.stop()

    // Last, so everything above is ready before the other end is told anything.
    init {
        link.repeat(repeat)
        if (list.isNotEmpty() && (play || link.keepsQueue)) load(at, pos)
        scope.launch { while (isActive) { delay(1000); listen() } }
    }
}
