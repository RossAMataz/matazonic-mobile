package com.matazonic.mobile

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.media.AudioTrack
import android.os.Looper
import android.os.SystemClock
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAudioTrack
import java.io.File
import java.nio.ByteBuffer

/** A pretend speaker that takes as long over a second of sound as a real one. 44.1 kHz, stereo, 16-bit. */
@Implements(AudioTrack::class)
class SteadyTrack : ShadowAudioTrack() {
    @RealObject private lateinit var track: AudioTrack
    private var written = 0L; private var base = 0L; private var since = -1L; private var volume = 1f
    /** The left side of everything written since it was last emptied. */
    private var sound = ShortArray(1 shl 16)
    private fun played() = (base + if (since < 0) 0 else (SystemClock.uptimeMillis() - since).coerceAtLeast(0) * 441 / 10).coerceAtMost(written)
    @Implementation override fun play() { super.play(); if (since < 0) since = SystemClock.uptimeMillis() + late; if (this !in all) all += this }
    @Implementation fun pause() { base = played(); since = -1; Shadow.directlyOn<Any, AudioTrack>(track, AudioTrack::class.java, "pause") }
    @Implementation override fun flush() { super.flush(); synchronized(this) { written = 0; base = 0 }; if (since >= 0) since = SystemClock.uptimeMillis() }
    @Implementation fun native_setVolume(left: Float, right: Float) { volume = left }
    @Implementation fun release() { since = -1; all -= this; Shadow.directlyOn<Any, AudioTrack>(track, AudioTrack::class.java, "release") }
    @Implementation override fun getPlaybackHeadPosition(): Int = played().toInt()
    @Implementation override fun native_write_native_bytes(audioData: ByteBuffer, positionInBytes: Int, sizeInBytes: Int, format: Int, blocking: Boolean): Int {
        val now = played(); if (since in 0..SystemClock.uptimeMillis()) { base = now; since = SystemClock.uptimeMillis() }
        val frames = minOf(sizeInBytes / 4L, 22_050 - (written - now)).coerceAtLeast(0)
        synchronized(this) {
            if (written + frames > sound.size) sound = sound.copyOf(maxOf(sound.size * 2, (written + frames).toInt()))
            val b = audioData.duplicate().order(java.nio.ByteOrder.nativeOrder()); for (i in 0 until frames.toInt()) sound[(written + i).toInt()] = b.getShort(positionInBytes + i * 4)
            written += frames
        }
        return (frames * 4).toInt()
    }
    companion object {
        private val all = java.util.concurrent.CopyOnWriteArrayList<SteadyTrack>()
        /** How long after being told to play it takes before anything comes out, as on a real phone. */
        @Volatile var late = 0L
        /** The sound coming out over the last ten milliseconds, everything together, a millisecond at a time. */
        fun heard(): List<Double> {
            val now = all.filter { it.since in 0..SystemClock.uptimeMillis() }.map { t -> synchronized(t) { val at = t.played(); DoubleArray(10) { k -> val i = at - 1 - k * 44; if (i < 0) 0.0 else t.sound[i.toInt()] * t.volume / 32768.0 } } }
            return (0 until 10).map { k -> now.sumOf { it[k] } }
        }
    }
}

/** One song coming in over the end of another, and a radio that changes with what you skip. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [SteadyTrack::class])
class CrossfadeTest {
    private fun x(i: Int, artist: String = "Artist $i", album: String = "Album $i") = Song("x$i", "Mix $i", artist, album, null, 40, i, suffix = "flac", bitRate = 900)
    private fun wav(seconds: Int): ByteArray { val n = 44100 * 4 * seconds
        return ByteBuffer.allocate(44 + n).order(java.nio.ByteOrder.LITTLE_ENDIAN).put("RIFF".toByteArray()).putInt(36 + n).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(2).putInt(44100).putInt(44100 * 4).putShort(4).putShort(16).put("data".toByteArray()).putInt(n).array() }
    private fun settle(until: () -> Boolean) { repeat(1500) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(10)); if (until()) return; Thread.sleep(8) } }

    @Test fun overlapsAndLearns() {
        val app = ApplicationProvider.getApplicationContext<Application>(); Session.init(app)
        Session.prefs.apply { server = "http://127.0.0.1:1"; user = "u"; password = "p" }; Session.refresh()
        val service = Robolectric.buildService(PlaybackService::class.java).create().get(); val name = ComponentName(app, PlaybackService::class.java)
        shadowOf(app).setComponentNameAndServiceForBindService(name, service.onBind(Intent(MediaSessionService.SERVICE_INTERFACE).setComponent(name)))
        File(app.filesDir, "music").mkdirs(); for (i in 1..5) { File(app.filesDir, "music/x$i.flac").writeBytes(wav(40)); Downloads.finished(x(i)) }
        Session.prefs.apply { fade = 4; blend = "cross" }
        /** Plays from near the end of the first song. Gives back where the first one had got to when the next began, and whether both were heard at once. */
        fun change(list: List<Song>, from: Long = 30_000): Pair<Long, Boolean> {
            Player.play(list); settle { Player.isPlaying && Player.title == list[0].title }; val c = Player.controller!!
            c.seekTo(from); var both = false; var at = 0L
            settle { if (Player.title == list[0].title) at = c.currentPosition; both = both || service.overlapping; Player.title == list[1].title }
            assertEquals(list[1].title, Player.title); settle { both = both || service.overlapping; c.currentPosition > 800 }; assertTrue("The next song plays on by itself", Player.isPlaying)
            return at to both
        }
        val (at, both) = change(listOf(x(1), x(2))); assertTrue("Overlap at $at", both && at in 35_700..36_200)
        // Pausing part-way holds both; carrying on finishes the overlap.
        Player.pause(); settle { !Player.isPlaying }; settle { false.also { } || Player.controller!!.currentPosition < 0 || !Player.controller!!.playWhenReady }; assertTrue(service.overlapping)
        Player.toggle(); settle { !service.overlapping }; assertFalse(service.overlapping); assertEquals("Mix 2", Player.title); assertTrue(Player.isPlaying)
        // Skipping during an overlap lets go of the old song at once.
        change(listOf(x(1), x(2), x(3))); assertTrue(service.overlapping); Player.next(); settle { Player.title == "Mix 3" }; assertFalse(service.overlapping)
        val (end, album) = change(listOf(x(1, album = "Same"), x(2, album = "Same")), 38_500); assertFalse("An album runs straight on", album); assertTrue("$end", end > 39_000)
        Session.prefs.blend = "off"; assertFalse("Switched off", change(listOf(x(1), x(2)), 38_500).second)
        // Automix, with a first song known to die away over its last eight seconds.
        Waves.save("x1", FloatArray(Waves.PARTS) { if (it < 128) 0.8f else 0.1f }); Waves.save("x2", FloatArray(Waves.PARTS) { 0.8f }); Session.prefs.blend = "auto"
        val (auto, mixed) = change(listOf(x(1), x(2)), 26_500); assertTrue("Automix at $auto", mixed && auto in 31_700..32_200); Session.prefs.blend = "off"

        // Skipping somebody twice takes the rest of theirs out, but only what the app chose.
        val c = Player.controller!!; val radio = listOf(x(1, "Abba"), x(2, "Abba"), x(3, "Queen"), x(4, "Abba"), x(5, "Blur")); val own = x(9, "Abba").copy(title = "My own pick")
        Player.play(radio); Flow.chose(radio); settle { Player.isPlaying && Player.title == "Mix 1" }; Player.addToQueue(listOf(own)); settle { c.mediaItemCount == 6 }
        Player.next(); settle { Player.title == "Mix 2" }; repeat(20) { settle { true } }; assertEquals(4, Player.upNext.size); Player.next(); settle { Player.title == "Mix 3" }
        settle { Player.upNext.none { it.title == "Mix 4" } }; assertEquals(setOf("Mix 5", "My own pick"), Player.upNext.map { it.title }.toSet())
    }
}
