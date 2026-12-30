package com.matazonic.mobile

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer

/** The moment one song hands over to the next, on a phone whose speaker takes a moment to start. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [SteadyTrack::class])
class GapTest {
    private fun x(i: Int) = Song("x$i", "Mix $i", "Artist $i", "Album $i", null, 40, i, suffix = "flac", bitRate = 900)
    /** A song that's one steady level all the way through, so any dip or bump is the app's doing. */
    private fun wav(seconds: Int, level: Int): ByteArray { val n = 44100 * 2 * seconds
        return ByteBuffer.allocate(44 + n * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN).put("RIFF".toByteArray()).putInt(36 + n * 2).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(2).putInt(44100).putInt(44100 * 4).putShort(4).putShort(16).put("data".toByteArray()).putInt(n * 2).apply { repeat(n) { putShort(level.toShort()) } }.array() }
    private fun settle(until: () -> Boolean) { repeat(2500) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(10)); if (until()) return; Thread.sleep(8) } }

    @Test fun nothingDropsOut() {
        val app = ApplicationProvider.getApplicationContext<Application>(); Session.init(app)
        Session.prefs.apply { server = "http://127.0.0.1:1"; user = "u"; password = "p" }; Session.refresh()
        val service = Robolectric.buildService(PlaybackService::class.java).create().get(); val name = ComponentName(app, PlaybackService::class.java)
        shadowOf(app).setComponentNameAndServiceForBindService(name, service.onBind(Intent(MediaSessionService.SERVICE_INTERFACE).setComponent(name)))
        File(app.filesDir, "music").mkdirs(); for (i in 1..3) { File(app.filesDir, "music/x$i.flac").writeBytes(wav(40, if (i == 1) 16384 else 0)); Downloads.finished(x(i)) }
        Session.prefs.apply { fade = 4; blend = "cross" }; SteadyTrack.late = 80
        for (from in listOf(24_000L, 32_500L)) {
            Player.play(listOf(x(1), x(2), x(3))); settle { Player.isPlaying && Player.title == "Mix 1" }; val c = Player.controller!!
            c.seekTo(from); settle { c.currentPosition > from + 500 && SteadyTrack.heard().min() > 0.45 }
            var low = 1.0; var high = 0.0; var stopped = 0; var after = 0; val log = StringBuilder()
            settle {
                val h = SteadyTrack.heard(); if (!Player.isPlaying) stopped++; if (Player.title != "Mix 1") after++
                // The first song plays on at its own level for a good while either side.
                if (after < 15) { low = minOf(low, h.min()); high = maxOf(high, h.max()) }
                if (c.currentPosition > (if (from < 30_000) 35_800 else 36_900) || after in 1..15) log.append("%.2f-%.2f ".format(h.min(), h.max()))
                after > 80
            }
            assertEquals("Mix 2", Player.title); assertTrue(service.overlapping)
            assertTrue("From $from, ${service.apart} ms apart: $low to $high. $log", low > 0.35 && high < 0.6)
            assertTrue("From $from: ${service.apart} ms apart", service.apart in -40..40); assertEquals("The button shows it still playing", 0, stopped)
        }
        // Pausing once the old song has been told where to stop, then carrying on.
        Player.play(listOf(x(1), x(2), x(3))); settle { Player.isPlaying && Player.title == "Mix 1" }; val c = Player.controller!!
        c.seekTo(26_000); settle { c.currentPosition > 35_000 }; Player.pause(); settle { !Player.isPlaying }; repeat(30) { settle { true } }
        Player.toggle(); settle { Player.title == "Mix 2" }; assertTrue(service.overlapping)
        // Going back at the last moment has the rest of the song play as normal.
        Player.play(listOf(x(1), x(2), x(3))); settle { Player.isPlaying && Player.title == "Mix 1" }
        c.seekTo(26_000); settle { c.currentPosition > 35_300 }; Session.prefs.blend = "off"; settle { c.currentPosition > 36_600 }; assertEquals("Mix 1", Player.title)
        var low = 1.0; settle { low = minOf(low, SteadyTrack.heard().min()); c.currentPosition > 38_500 }; assertTrue("Silent after changing your mind: $low", low > 0.45)
    }

    /** Phones differ in how slow they are to start and to carry on after a pause, so try a spread of them. */
    @Test fun linesUpOnAnyPhone() {
        for (start in listOf(0L, 40, 90, 180, 320)) for (again in listOf(0L, 20, 45, 80)) {
            val l = LineUp()
            repeat(4) { song ->
                var room = 8_000L; var early = l.early(room); var gap = early - start; room -= 1_500; l.started(early, gap)
                fun hold() { while (true) { val h = l.hold(gap, room); if (h == 0L) break; gap -= h + again; room -= h + 1_500 } }
                if (gap >= -15) hold()
                if ((gap < -15 || gap > 35) && room > 2_600) { early = l.early(room, true); gap = early - start; room -= 2_200; l.started(early, gap); hold() }
                assertTrue("Song $song, $start and $again: $gap ms", gap in -10..35)
            }
        }
    }
}
