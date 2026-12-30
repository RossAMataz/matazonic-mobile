package com.matazonic.mobile

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** The real playback service and queue, without needing sound to come out. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlayerTest {
    private fun song(i: Int) = Song("s$i", "Song $i", "Artist", "Album", null, 200, i, albumId = if (i == 9) "single" else "alb", suffix = "flac", bitRate = 900)
    /** A quiet stretch of ordinary uncompressed sound. */
    private fun wav(seconds: Int): ByteArray {
        val n = 44100 * 4 * seconds
        return java.nio.ByteBuffer.allocate(44 + n).order(java.nio.ByteOrder.LITTLE_ENDIAN).put("RIFF".toByteArray()).putInt(36 + n).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(2).putInt(44100).putInt(44100 * 4).putShort(4).putShort(16).put("data".toByteArray()).putInt(n).array()
    }
    /** The pretend phone's clock only moves when it's told to, and the player needs it to. */
    private fun settle(until: () -> Boolean) { repeat(1000) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)); if (until()) return; Thread.sleep(20) } }

    @Test fun queueSurvivesAndDownloadsPlayFromThePhone() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Session.init(app)
        Session.prefs.apply { server = "http://127.0.0.1:1"; user = "u"; password = "p" }
        Session.refresh()
        val service = Robolectric.buildService(PlaybackService::class.java).create().get()
        val name = ComponentName(app, PlaybackService::class.java)
        shadowOf(app).setComponentNameAndServiceForBindService(name, service.onBind(Intent(MediaSessionService.SERVICE_INTERFACE).setComponent(name)))

        // Song 2 is already downloaded, so it should come from the phone, not the server.
        File(app.filesDir, "music").mkdirs(); File(app.filesDir, "music/s2.flac").writeBytes(wav(60))
        Downloads.finished(song(2))

        Player.play((1..4).map(::song), 1)
        settle { Player.hasMedia && Player.title == "Song 2" }
        assertEquals("Song 2", Player.title)
        assertEquals(listOf("Song 3", "Song 4"), Player.upNext.map { it.title })
        val c = Player.controller!!
        settle { Player.isPlaying }
        assertTrue("Really playing", Player.isPlaying)
        settle { Recents.list.isNotEmpty() }
        assertEquals(listOf("al:alb"), Recents.list.map { it.id })
        assertTrue(c.currentMediaItem!!.requestMetadata.mediaUri.toString().startsWith("file:"))
        assertTrue(c.getMediaItemAt(0).requestMetadata.mediaUri.toString().contains("/rest/stream"))

        Player.playNext(listOf(song(9)))
        settle { Player.upNext.firstOrNull()?.title == "Song 9" }
        assertEquals("Song 9", Player.upNext.first().title)

        Player.next()
        settle { Player.title == "Song 9" }
        assertEquals("Song 9", Player.title)
        assertTrue(Session.prefs.savedQueue.contains("Song 9"))
        assertEquals(listOf("s:s9", "al:alb"), Recents.list.map { it.id })

        // Changing an output setting swaps the player underneath; the queue must not notice.
        val index = c.currentMediaItemIndex
        Session.prefs.buffer = 120; Session.prefs.hiRes = true
        repeat(30) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
        assertEquals(5, c.mediaItemCount); assertEquals(index, c.currentMediaItemIndex); assertEquals("Song 9", Player.title)
        Session.prefs.fade = 3; Session.prefs.musicSpeed = 125
        settle { c.playbackParameters.speed == 1.25f }
        assertEquals(1.25f, c.playbackParameters.speed, 0.001f)

        Downloads.remove(listOf("s2"))
        assertFalse(Downloads.has("s2")); assertNull(Downloads.file("s2"))

        // ---- An audiobook in one file, from a pretend server that then goes away and comes back.
        val sound = wav(300)
        val failures = java.util.concurrent.atomic.AtomicInteger(); val ranges = java.util.Collections.synchronizedList(mutableListOf<String>())
        var up = true; var serverTime = 100.0; var serverAt = 0L; val patched = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
        val abs = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(r: RecordedRequest): MockResponse {
                    val p = r.path!!
                    if ("/file/" in p) {
                        r.getHeader("Range")?.let { ranges += it }
                        if (failures.getAndDecrement() > 0) return MockResponse().setResponseCode(500)
                        val from = r.getHeader("Range")?.substringAfter("bytes=")?.substringBefore("-")?.toIntOrNull() ?: 0
                        return MockResponse().setResponseCode(if (from > 0) 206 else 200).setHeader("Content-Type", "audio/wav").apply { if (from > 0) setHeader("Content-Range", "bytes $from-${sound.size - 1}/${sound.size}") }.setBody(Buffer().write(sound, from, sound.size - from))
                    }
                    if (!up) return MockResponse().setResponseCode(503)
                    return when {
                        p.startsWith("/api/items/b1/play") -> MockResponse().setBody("""{"id":"ses","displayTitle":"Test Book","displayAuthor":"Someone","duration":300,"currentTime":$serverTime,"audioTracks":[{"startOffset":0,"contentUrl":"/api/items/b1/file/1"}],"chapters":[{"title":"One","start":0,"end":300}]}""")
                        p == "/api/me/progress/b1" && r.method == "PATCH" -> { patched += JSONObject(r.body.readUtf8()); MockResponse() }
                        p == "/api/me/progress/b1" -> MockResponse().setBody("""{"currentTime":$serverTime,"lastUpdate":$serverAt}""")
                        p == "/api/me" -> MockResponse().setBody("""{"permissions":{"download":true},"mediaProgress":[]}""")
                        p.startsWith("/api/items/b1?") -> MockResponse().setBody("""{"id":"b1","mediaType":"book","media":{"metadata":{"title":"Test Book","authorName":"Someone","description":"<p>Words</p>"},"chapters":[{"title":"One","start":0,"end":300}],"tracks":[{"startOffset":0,"duration":300,"contentUrl":"/api/items/b1/file/1","metadata":{"ext":".wav","size":${sound.size}}}]}}""")
                        "/api/session/" in p -> MockResponse().setBody("OK")
                        else -> MockResponse().setBody("{}")
                    }
                }
            }
            start()
        }
        fun place() = JSONObject(Session.prefs.bookPlaces).getJSONObject("b1")
        Session.prefs.apply { hiRes = false; fade = 0; musicSpeed = 100; bookRewind = 0; absServer = "http://127.0.0.1:${abs.port}"; absUser = "u"; absToken = "tok" }
        Books.play("b1", "Test Book")
        settle { Player.isBook && Player.isPlaying }
        assertTrue("Book is playing: state ${c.playbackState}, error ${c.playerError?.cause}, message ${Player.toast}", Player.isBook && Player.isPlaying); assertTrue(Books.time()!! >= 100.0)
        // "Previous" on the lock screen skips back 30 seconds. It used to go to the very start.
        c.pause(); settle { !Player.isPlaying }
        c.seekTo(200_000); settle { c.currentPosition == 200_000L }
        c.seekToPrevious(); settle { c.currentPosition in 169_000L..171_000L }
        assertEquals(170.0, Books.time()!!, 1.0)

        // The server stops answering: your place stays on the phone and is sent once it's back.
        up = false
        Books.saveNow(); repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
        assertFalse(place().getBoolean("sent")); assertEquals(170.0, place().getDouble("t"), 1.0)
        // Music takes over. The book is let go, but not forgotten.
        Player.play(listOf(song(1))); settle { !Player.isBook }
        assertNull(Books.now); assertFalse(Session.prefs.lastWasBook)
        up = true
        runBlocking { Books.inProgress() }
        assertEquals(1, patched.size); assertEquals(170.0, patched[0].getDouble("currentTime"), 1.0); assertTrue(place().getBoolean("sent"))

        // Opening the app again: the book is back, paused where it was.
        c.clearMediaItems(); settle { !Player.hasMedia }
        assertTrue(Books.restore()); settle { Player.isBook }
        assertFalse(Player.isPlaying); assertEquals("Test Book", Player.title); assertEquals(170.0, Books.time()!!, 1.0)
        // And if you'd listened further somewhere else, it moves on to there.
        repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
        serverTime = 250.0; serverAt = System.currentTimeMillis() + 60_000
        c.clearMediaItems(); settle { !Player.hasMedia }
        assertTrue(Books.restore()); settle { (Books.time() ?: 0.0) > 240 }
        assertEquals(250.0, Books.time()!!, 1.0)

        // The first tries at opening a book fail, then the server wakes up: it should get there by itself.
        c.clearMediaItems(); settle { !Player.hasMedia }
        failures.set(6)
        Books.play("b1", "Test Book"); settle { Player.isPlaying }
        assertTrue("Recovers by itself: ${Session.prefs.lastProblem}", Player.isPlaying && Player.isBook); assertTrue(failures.get() <= 0)
        assertTrue(Session.prefs.lastProblem, "500" in Session.prefs.lastProblem); assertNull(Player.toast)
        c.pause(); settle { !Player.isPlaying }
        c.seekTo(120_000); settle { c.currentPosition == 120_000L }; Books.saveNow()

        // Downloading: half the file is already here, so only the rest is asked for.
        serverAt = 0
        val saved = runBlocking { Books.forDownload("b1", null) }
        assertEquals("Words", saved.description); assertEquals(sound.size.toLong(), saved.size)
        SavedBooks.all["b1"] = saved
        val part = File(app.filesDir, "books/b1/0.wav.part").apply { parentFile!!.mkdirs(); writeBytes(sound.copyOf(sound.size / 2)) }
        ranges.clear(); var told = 0f
        SavedBooks.fetch(saved, { false }) { told = it }
        assertEquals(listOf("bytes=${sound.size / 2}-"), ranges.toList()); assertEquals(1f, told, 0.001f); assertFalse(part.exists())
        assertTrue(File(app.filesDir, "books/b1/0.wav").readBytes().contentEquals(sound))
        assertNull(SavedBooks.get("b1")); SavedBooks.finish(saved); assertEquals("b1", SavedBooks.get("b1")!!.key)
        SavedBooks.load(); assertEquals(saved.chapters, SavedBooks.get("b1")!!.chapters)

        // No server at all: it opens from the phone, at the right place, and the place is still kept.
        c.clearMediaItems(); settle { !Player.hasMedia }
        up = false; Session.goOffline(true)
        assertEquals("Test Book", runBlocking { Books.detail("b1") }.book.title)
        Books.play("b1", "Test Book"); settle { Player.isPlaying }
        assertTrue("Plays offline: ${Session.prefs.lastProblem} ${Player.toast}", Player.isPlaying); assertEquals(120.0, Books.time()!!, 5.0)
        assertTrue(c.currentMediaItem!!.requestMetadata.mediaUri.toString().startsWith("file:"))
        c.pause(); settle { !Player.isPlaying }
        c.seekTo(222_000); settle { c.currentPosition == 222_000L }; Books.saveNow()
        assertFalse(place().getBoolean("sent"))
        // Back online: the server hears about it.
        up = true; Session.goOffline(false); patched.clear()
        Player.play(listOf(song(1))); settle { !Player.isBook }
        runBlocking { Books.inProgress() }
        assertEquals(222.0, patched.last().getDouble("currentTime"), 1.0)

        SavedBooks.remove("b1"); assertFalse(File(app.filesDir, "books/b1").exists())
        castsToATv(c, abs); castsToASpeaker(c); castsToAChromecast(c)
        seriesCarriesOn(c)
        serverTime = 100.0; serverAt = 0; up = true; inTheCar(c, abs)
        Books.forget(); assertFalse(Books.restore())
        abs.shutdown()
    }

    /** The end of one book runs on into the next in the series, unless you say not to. */
    private fun seriesCarriesOn(c: androidx.media3.session.MediaController) {
        val sound = wav(300); val patched = java.util.Collections.synchronizedList(mutableListOf<Pair<String, JSONObject>>()); val finished = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        fun md(i: Int) = """{"title":"Book $i","authorName":"Someone","series":[{"id":"se1","name":"Saga","sequence":"$i"}]}"""
        val abs = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(r: RecordedRequest): MockResponse {
                    val p = r.path!!; val id = Regex("/api/items/(b\\d)").find(p)?.groupValues?.get(1)
                    if ("/file/" in p) { val from = r.getHeader("Range")?.substringAfter("bytes=")?.substringBefore("-")?.toIntOrNull() ?: 0
                        return MockResponse().setResponseCode(if (from > 0) 206 else 200).setHeader("Content-Type", "audio/wav").apply { if (from > 0) setHeader("Content-Range", "bytes $from-${sound.size - 1}/${sound.size}") }.setBody(Buffer().write(sound, from, sound.size - from)) }
                    return when {
                        id != null && "/play" in p -> MockResponse().setBody("""{"id":"ses-$id","displayTitle":"Book ${id.drop(1)}","displayAuthor":"Someone","duration":300,"currentTime":0,"audioTracks":[{"startOffset":0,"contentUrl":"/api/items/$id/file/1"}],"chapters":[]}""")
                        id != null -> MockResponse().setBody("""{"id":"$id","mediaType":"book","media":{"duration":300,"metadata":${md(id.drop(1).toInt())},"chapters":[{"title":"One","start":0,"end":300}],"tracks":[{"startOffset":0,"duration":300,"contentUrl":"/api/items/$id/file/1","metadata":{"ext":".wav","size":${sound.size}}}]}}""")
                        p == "/api/libraries" -> MockResponse().setBody("""{"libraries":[{"id":"l1","name":"Books","mediaType":"book"}]}""")
                        "filter=series." in p -> MockResponse().setBody("""{"results":[${(1..4).joinToString(",") { """{"id":"b$it","mediaType":"book","media":{"duration":300,"metadata":{"title":"Book $it","authorName":"Someone","series":{"id":"se1","name":"Saga","sequence":"$it"}}}}""" }}]}""")
                        p == "/api/me" -> MockResponse().setBody("""{"mediaProgress":[${finished.joinToString(",") { """{"libraryItemId":"$it","isFinished":true}""" }}]}""")
                        p.startsWith("/api/me/progress/") && r.method == "PATCH" -> { patched += p.substringAfterLast('/') to JSONObject(r.body.readUtf8()); MockResponse() }
                        p.startsWith("/api/me/progress/") -> MockResponse().setResponseCode(404)
                        "/api/session/" in p -> MockResponse().setBody("OK")
                        else -> MockResponse().setBody("{}")
                    }
                }
            }
            start()
        }
        Books.forget(); Session.prefs.absServer = "http://127.0.0.1:${abs.port}"
        finished += "b2"
        /** Book 1, paused at a certain point, with series listen on. */
        fun waiting(at: Long) {
            Books.setSeries("se1", false); Player.stopAll(); settle { !Player.hasMedia }
            Books.play("b1", "Book 1", at = 10.0); settle { Books.now?.id == "b1" && Player.title == "Book 1" && (Player.isPlaying || c.playbackState == 4) }
            c.pause(); settle { !c.playWhenReady && !Player.isPlaying }; c.seekTo(at); settle { c.currentPosition == at }; Books.setSeries("se1", true)
        }
        // Switched off: the book ends and that's that. (The pretend phone can race through sound, so nothing here relies on its speed.)
        Books.play("b1", "Book 1", at = 290.0); settle { c.playbackState == 4 && Player.title == "Book 1" }; assertNull(Books.next); assertEquals("b1", Books.now?.id)
        // Switched on: book 2 is already finished, so book 3 is next.
        waiting(100_000); Books.findNext(); settle { Books.next != null }
        assertEquals("b3", Books.next?.book?.id); settle { c.mediaItemCount == 2 }; assertEquals("Book 1", Player.title)
        // Skipping stays inside this book, even with the next one waiting.
        c.seekToNext(); settle { c.currentPosition == 130_000L && Player.title == "Book 1" }
        assertEquals(130_000L, c.currentPosition); assertEquals(0, c.currentMediaItemIndex); assertEquals("b1", Books.now?.id); assertEquals(2, c.mediaItemCount)
        Player.next(); settle { c.currentPosition == 160_000L }; assertEquals("b1", Books.now?.id); assertEquals(160.0, Books.time()!!, 1.0)
        // Changing your mind takes it away again, and it doesn't creep back.
        Books.stopAfterThis(); settle { c.mediaItemCount == 1 }; assertEquals(1, c.mediaItemCount); assertNull(Books.next); assertFalse(Books.findNext())
        // Letting it run over the end: straight on to book 3, then 4, never back to 2, and then it stops.
        Books.setSeries("se1", true); Books.findNext(); settle { Books.next != null }
        // On a slow computer a whole book can fly by between two looks, so what matters is what got finished, not what was seen.
        val heard = linkedSetOf<String>(); c.seekTo(297_000); Player.toggle()
        repeat(10) { settle { heard += Player.title; Books.now?.id == "b4" && c.playbackState == 4 } }
        assertFalse("$heard", "Book 2" in heard); assertTrue("$heard", "Book 4" in heard); assertEquals("b4", Books.now?.id); assertEquals(1, c.mediaItemCount)
        for (id in listOf("b1", "b3")) { settle { patched.any { it.first == id && it.second.optBoolean("isFinished") } }; assertTrue("$id is marked as finished", patched.any { it.first == id && it.second.optBoolean("isFinished") }) }
        assertEquals("b4", JSONObject(Session.prefs.savedBook).getString("id"))
        // Jumping to the very end before anything was queued still carries on.
        waiting(299_500); Player.toggle(); settle { Books.now?.id == "b3" }; assertEquals("b3", Books.now?.id)
        Books.setSeries("se1", false); Player.stopAll(); settle { !Player.hasMedia }
        abs.shutdown()
    }

    /** A pretend Matazonic TV: keeps its own queue, like the real one. */
    private fun castsToATv(c: androidx.media3.session.MediaController, abs: MockWebServer) {
        class Tv { var ids = listOf<String>(); var at = 0; var pos = 0L; var playing = false; var volume = 5; var sent = 0; var book: String? = null; var bookAt = ""; var alive = true; var repeat = 0 }
        val tv = Tv()
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(r: RecordedRequest): MockResponse = synchronized(tv) {
                    if (!tv.alive) return MockResponse().setResponseCode(500)
                    val u = r.requestUrl!!; val route = u.encodedPath.substringAfter("/api/v1/")
                    fun ok(x: String = "") = MockResponse().setBody("{\"ok\":true$x}")
                    if (route == "pair/start") return ok(",\"id\":\"p1\"")
                    if (route == "pair/finish") return if (u.queryParameter("code") == "1234") ok(",\"token\":\"T\"") else MockResponse().setBody("{\"ok\":false,\"error\":\"Wrong code\"}")
                    if (r.getHeader("X-Matazonic-Token") != "T") return MockResponse().setBody("{\"ok\":false,\"error\":\"not_paired\"}")
                    when (route) {
                        "room/play" -> { val o = JSONObject(r.body.readUtf8()); tv.ids = o.getJSONArray("songs").objects().map { it.getString("id") }; tv.at = o.getInt("index"); tv.pos = o.getLong("pos"); tv.playing = o.getBoolean("play"); tv.sent++; ok() }
                        "book/play" -> { tv.book = u.queryParameter("id"); tv.bookAt = u.queryParameter("t")!!; tv.ids = listOf("abs:b1:0"); tv.at = 0; tv.pos = (tv.bookAt.toDouble() * 1000).toLong(); tv.playing = true; ok() }
                        "cmd" -> { when (u.queryParameter("c")) { "toggle" -> tv.playing = !tv.playing; "jump" -> { tv.at = u.queryParameter("i")!!.toInt(); tv.pos = 0 }; "seek" -> tv.pos = u.queryParameter("i")!!.toLong(); "volup" -> tv.volume++; "voldown" -> tv.volume--; "repeat" -> tv.repeat = (tv.repeat + 1) % 3 }; ok() }
                        else -> MockResponse().setBody(JSONObject().put("paired", true).put("media", tv.ids.getOrElse(tv.at) { "" }).put("playing", tv.playing).put("pos", tv.pos).put("dur", if (tv.ids.firstOrNull() == "abs:b1:0") 300_000 else 200_000).put("volume", tv.volume).put("volumeMax", 15).put("repeat", tv.repeat).toString())
                    }
                }
            }
            start()
        }
        val address = "http://127.0.0.1:${server.port}"
        Player.play((1..4).map(::song), 1); settle { Player.current?.id == "s2" }
        // Pairing: a wrong code says so, the right one starts it playing there.
        Cast.pick(CastDevice("Living Room", true, address)); settle { Cast.pairing != null }
        Cast.answer("0000"); settle { Cast.pairError != null }; assertEquals("Wrong code", Cast.pairError)
        Cast.answer("1234"); settle { tv.playing && Player.isPlaying }
        assertEquals("Living Room", Cast.active?.name); assertEquals(listOf("s1", "s2", "s3", "s4"), tv.ids); assertEquals(1, tv.at)
        assertTrue("Phone shows it playing", Player.isPlaying); assertEquals("Song 2", Player.title); assertEquals(listOf("Song 3", "Song 4"), Player.upNext.map { it.title })
        assertFalse("The pairing never goes in a backup", "castTvs" in backupText())
        // The phone's buttons work the TV.
        Player.toggle(); settle { !tv.playing }; assertFalse(tv.playing); settle { !Player.isPlaying }
        Player.toggle(); settle { tv.playing }; assertTrue(tv.playing)
        Player.next(); settle { tv.at == 2 }; assertEquals(2, tv.at); settle { Player.title == "Song 3" }; assertEquals("Song 3", Player.title)
        Player.seekTo(90_000); settle { tv.pos == 90_000L }; assertEquals(90_000L, tv.pos)
        c.increaseDeviceVolume(0); settle { tv.volume == 6 }; assertEquals(6, tv.volume)
        Player.cycleRepeat(); settle { tv.repeat == 2 }; assertEquals(2, tv.repeat); Player.cycleRepeat(); Player.cycleRepeat(); settle { tv.repeat == 0 }
        // The TV moves on by itself, and the phone follows.
        synchronized(tv) { tv.at = 3; tv.pos = 0 }; settle { Player.title == "Song 4" }; assertEquals("Song 4", Player.title)
        // Something added here gets there too, when it's needed.
        val before = tv.sent
        Player.addToQueue(listOf(song(9))); settle { Player.upNext.any { it.title == "Song 9" } }
        synchronized(tv) { tv.playing = false; tv.pos = 200_000 }; settle { tv.sent > before && Player.title == "Song 9" }
        assertEquals("Song 9", Player.title); assertEquals("s9", tv.ids[tv.at])
        // Back to the phone, from the same place, and the TV goes quiet.
        synchronized(tv) { tv.pos = 60_000 }; settle { Player.position > 59_000 }
        Cast.stop(); settle { Cast.active == null && !tv.playing }
        assertNull(Cast.active); assertFalse(tv.playing); settle { Player.title == "Song 9" }; assertTrue(Player.position >= 59_000)

        // An audiobook goes over at the right place.
        Books.play("b1", "Test Book", at = 150.0); settle { Player.isPlaying && Player.isBook }
        c.pause(); settle { !Player.isPlaying }; c.seekTo(150_000); settle { c.currentPosition == 150_000L }
        Cast.pick(Cast.devices.first { it.address == address }); settle { tv.book == "b1" && !tv.playing }
        // It was paused here, so it waits there too.
        assertFalse(tv.playing); settle { c.currentPosition >= 149_000 }
        Player.toggle(); settle { tv.playing && Player.isPlaying }; assertTrue(tv.playing)
        assertEquals(150.0, tv.bookAt.toDouble(), 5.0); assertTrue(Player.isBook)
        synchronized(tv) { tv.pos = 240_000 }; settle { (Books.time() ?: 0.0) > 239 }; assertEquals(240.0, Books.time()!!, 3.0)
        // The TV is switched off: the phone notices, keeps the place, and doesn't start blaring.
        synchronized(tv) { tv.alive = false }; settle { Cast.active == null }
        assertNull(Cast.active); settle { !Player.isPlaying }; assertFalse(Player.isPlaying); assertTrue(Books.time()!! >= 239)
        server.shutdown()
    }

    /** A pretend Wi-Fi speaker: one song at a time, fetched through the phone. */
    private fun castsToASpeaker(c: androidx.media3.session.MediaController) {
        class Speaker { var uri = ""; var state = "STOPPED"; var pos = 0; var volume = 20; val asked = java.util.Collections.synchronizedList(mutableListOf<String>()) }
        val sp = Speaker()
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(r: RecordedRequest): MockResponse = synchronized(sp) {
                    val a = r.getHeader("SOAPACTION")!!.substringAfter('#').trim('"'); val b = r.body.readUtf8()
                    fun arg(n: String) = Cast.plain(b.substringAfter("<$n>").substringBefore("</$n>"))
                    when (a) {
                        "SetAVTransportURI" -> { sp.uri = arg("CurrentURI"); sp.asked += arg("CurrentURIMetaData"); sp.pos = 0; sp.state = "STOPPED" }
                        "Play" -> sp.state = "PLAYING"; "Pause" -> sp.state = "PAUSED_PLAYBACK"; "Stop" -> sp.state = "STOPPED"
                        "Seek" -> sp.pos = (SpeakerLink.millis(arg("Target")) / 1000).toInt(); "SetVolume" -> sp.volume = arg("DesiredVolume").toInt()
                    }
                    MockResponse().setBody("<x><CurrentTransportState>${sp.state}</CurrentTransportState><RelTime>0:%02d:%02d</RelTime><TrackDuration>0:03:20</TrackDuration><CurrentVolume>${sp.volume}</CurrentVolume></x>".format(sp.pos / 60, sp.pos % 60))
                }
            }
            start()
        }
        val base = "http://127.0.0.1:${server.port}"
        val d = Cast.speaker("<root><friendlyName>Kitchen &amp; Diner</friendlyName><service><serviceType>urn:x:service:AVTransport:1</serviceType><controlURL>/av</controlURL></service><service><serviceType>urn:x:service:RenderingControl:1</serviceType><controlURL>/rc</controlURL></service></root>", "$base/desc.xml")!!
        assertEquals("Kitchen & Diner", d.name); assertEquals("$base/av", d.address); assertEquals("$base/rc", d.volume)
        val sound = wav(20); File(Session.app.filesDir, "music").mkdirs()
        (1..2).forEach { i -> File(Session.app.filesDir, "music/s$i.flac").writeBytes(sound); Downloads.finished(song(i)) }
        Player.play((1..2).map(::song)); settle { Player.isPlaying }
        Cast.pick(d); settle { sp.state == "PLAYING" && Player.isPlaying }
        assertEquals("PLAYING", sp.state); assertTrue("Song 1" in sp.asked.last()); assertTrue("audio/flac" in sp.asked.last())
        // What the speaker is handed really is the song, whole or in part.
        fun fetch(range: String?) = Cast.http.newCall(okhttp3.Request.Builder().url(sp.uri).apply { range?.let { header("Range", it) } }.build()).execute().use { Triple(it.code, it.header("Content-Range"), it.body!!.bytes()) }
        assertTrue(fetch(null).third.contentEquals(sound))
        val some = fetch("bytes=100-199"); assertEquals(206, some.first); assertEquals("bytes 100-199/${sound.size}", some.second); assertTrue(some.third.contentEquals(sound.copyOfRange(100, 200)))
        assertEquals(404, Cast.http.newCall(okhttp3.Request.Builder().url(sp.uri.substringBeforeLast('/').substringBeforeLast('/') + "/guess/x.mp3").build()).execute().use { it.code })
        Player.seekTo(100_000); settle { sp.pos == 100 }; assertEquals(100, sp.pos)
        c.decreaseDeviceVolume(0); settle { sp.volume < 20 }; assertEquals(17, sp.volume)
        Player.toggle(); settle { sp.state == "PAUSED_PLAYBACK" }; assertEquals("PAUSED_PLAYBACK", sp.state)
        Player.toggle(); settle { sp.state == "PLAYING" && Player.isPlaying }
        // Reaching the end moves on to the next song.
        synchronized(sp) { sp.pos = 199 }; settle { Player.position > 198_000 }; synchronized(sp) { sp.state = "STOPPED" }
        settle { "Song 2" in sp.asked.last() && Player.title == "Song 2" }; assertEquals("Song 2", Player.title); assertTrue("Song 2" in sp.asked.last())
        // Stopping it in the middle at the speaker itself doesn't skip.
        settle { Player.isPlaying }; synchronized(sp) { sp.pos = 50 }; settle { Player.position in 49_000..60_000 }; synchronized(sp) { sp.state = "STOPPED" }
        settle { !Player.isPlaying }; assertEquals("Song 2", Player.title); assertFalse(Player.isPlaying)
        Cast.stop(); settle { Cast.active == null }; assertNull(Cast.active)
        server.shutdown(); Downloads.remove(listOf("s1", "s2"))
    }

    /** A pretend Chromecast, spoken to the way real ones are: a locked line, small packed messages, and one simple player. */
    private class Chromecast {
        val server: javax.net.ssl.SSLServerSocket
        @Volatile var app = ""; @Volatile var url = ""; @Volatile var mime = ""; @Volatile var title = ""; @Volatile var state = "IDLE"; @Volatile var why = ""; @Volatile var pos = 0.0; @Volatile var level = 0.4; @Volatile var id = 0; @Volatile var refuse = ""; @Volatile var beats = 0; @Volatile var lines = 0; @Volatile var fault = ""
        private val open = java.util.concurrent.CopyOnWriteArrayList<java.net.Socket>()
        init {
            val cert = okhttp3.tls.HeldCertificate.Builder().commonName("cast").build()
            server = okhttp3.tls.HandshakeCertificates.Builder().heldCertificate(cert).build().sslContext().serverSocketFactory.createServerSocket(0) as javax.net.ssl.SSLServerSocket
            kotlin.concurrent.thread(isDaemon = true) { while (!server.isClosed) { val s = runCatching { server.accept() }.getOrNull() ?: break; open += s; lines++; kotlin.concurrent.thread(isDaemon = true) { runCatching { talk(s) }.onFailure { fault = "$it" } } } }
        }
        fun drop() { open.forEach { runCatching { it.close() } }; open.clear() }
        fun close() { server.close(); drop() }
        private fun apps() = if (app.isEmpty()) "[]" else """[{"appId":"${if (app == "other") "ABC" else "CC1AD845"}","sessionId":"$app","transportId":"t-$app"}]"""
        private fun talk(s: java.net.Socket) {
            val i = java.io.DataInputStream(s.getInputStream()); val o = java.io.DataOutputStream(s.getOutputStream())
            fun say(n: CastNote, text: String) { val b = CastNote(n.to, n.from, n.about, text).pack(); o.writeInt(b.size); o.write(b); o.flush() }
            while (true) {
                val b = ByteArray(i.readInt()); i.readFully(b); val n = CastNote.unpack(b); val m = org.json.JSONObject(n.text); val r = m.optInt("requestId")
                fun house() = say(n, """{"type":"RECEIVER_STATUS","requestId":$r,"status":{"applications":${apps()},"volume":{"level":$level,"controlType":"attenuation"}}}""")
                fun media() = say(n, """{"type":"MEDIA_STATUS","requestId":$r,"status":[{"mediaSessionId":$id,"playerState":"$state","currentTime":$pos,"idleReason":"$why","media":{"duration":200}}]}""")
                when (n.about.substringAfterLast('.') + "/" + m.optString("type")) {
                    "heartbeat/PING" -> { beats++; say(n, """{"type":"PONG"}""") }
                    "receiver/GET_STATUS" -> house()
                    "receiver/LAUNCH" -> { say(n, """{"type":"LAUNCH_STATUS","requestId":$r,"status":"USER_ALLOWED"}"""); app = "s${++id}"; house() }
                    "receiver/SET_VOLUME" -> { level = m.getJSONObject("volume").getDouble("level"); house() }
                    "receiver/STOP" -> { if (m.optString("sessionId") == app) { app = ""; state = "IDLE" }; house() }
                    "media/GET_STATUS" -> media()
                    "media/LOAD" -> m.getJSONObject("media").let {
                        url = it.getString("contentId"); mime = it.getString("contentType"); title = it.getJSONObject("metadata").getString("title")
                        if (refuse.isNotEmpty() && refuse in mime) say(n, """{"type":"LOAD_FAILED","requestId":$r}""") else { id++; pos = m.getDouble("currentTime"); state = "PLAYING"; why = ""; media() }
                    }
                    "media/PAUSE" -> { state = "PAUSED"; media() }; "media/PLAY" -> { state = "PLAYING"; media() }
                    "media/STOP" -> { state = "IDLE"; why = "CANCELLED"; media() }; "media/SEEK" -> { pos = m.getDouble("currentTime"); media() }
                }
            }
        }
    }

    private fun castsToAChromecast(c: androidx.media3.session.MediaController) {
        val tv = Chromecast(); val d = CastDevice("Front Room TV", false, "cast://127.0.0.1:${tv.server.localPort}"); assertTrue(d.chrome)
        val sound = wav(20); (1..3).forEach { i -> File(Session.app.filesDir, "music/s$i.flac").writeBytes(sound); Downloads.finished(song(i)) }
        try {
            Player.play((1..3).map(::song)); settle { Player.isPlaying }; Player.seekTo(5_000); settle { Player.position >= 5_000 }
            // It carries on from the same place, with the right name and kind of sound.
            Cast.pick(d); settle { tv.state == "PLAYING" && Player.isPlaying && Cast.volume == 40 }
            assertEquals("Said: ${Player.toast}. Lines: ${tv.lines}. App: ${tv.app}. Fault: ${tv.fault}. ${org.robolectric.shadows.ShadowLog.getLogsForTag("Matazonic").takeLast(3).map { it.msg + " " + it.throwable?.stackTraceToString()?.take(1500) }}", "Song 1", tv.title); assertEquals("audio/flac", tv.mime); assertTrue("${tv.pos}", tv.pos >= 5); assertEquals(40, Cast.volume); assertFalse(Cast.onTv)
            assertTrue(Cast.http.newCall(okhttp3.Request.Builder().url(tv.url).build()).execute().use { it.body!!.bytes() }.contentEquals(sound))
            Player.seekTo(100_000); settle { tv.pos == 100.0 }; assertEquals(100.0, tv.pos, 0.0)
            c.decreaseDeviceVolume(0); settle { tv.level < 0.39 }; assertEquals(0.37, tv.level, 0.001)
            Player.toggle(); settle { tv.state == "PAUSED" }; assertEquals("PAUSED", tv.state); assertFalse(Player.isPlaying); Player.toggle(); settle { tv.state == "PLAYING" && Player.isPlaying }
            // The end of a song brings the next one.
            tv.why = "FINISHED"; tv.state = "IDLE"; settle { tv.title == "Song 2" && Player.title == "Song 2" && Player.isPlaying }; assertEquals("Song 2", tv.title); assertEquals("Song 2", Player.title)
            // A blip in the Wi-Fi: it gets back in touch without starting anything again.
            val before = tv.id; val lines = tv.lines; tv.pos = 60.0; tv.drop(); settle { tv.lines > lines && Player.position in 60_000..70_000 }
            assertTrue(tv.lines > lines); assertEquals(before, tv.id); assertEquals("Front Room TV", Cast.active?.name)
            // Something it can't open is asked for again as MP3.
            tv.refuse = "flac"; Player.next(); settle { tv.state == "PLAYING" && tv.title == "Song 3" && tv.mime == "audio/mpeg" }; assertEquals("audio/mpeg", tv.mime); assertEquals("Song 3", Player.title)
            // Back to the phone leaves the TV tidy.
            Cast.stop(); settle { Cast.active == null && tv.app == "" }; assertNull(Cast.active); assertEquals("", tv.app); settle { Player.title == "Song 3" }
            // Somebody else starting something there doesn't get talked over.
            tv.refuse = ""; Cast.pick(d); settle { tv.state == "PLAYING" && Cast.active != null && Player.isPlaying }; tv.app = "other"; tv.drop(); settle { Cast.active == null }
            assertNull(Cast.active); settle { !Player.isPlaying }; assertFalse(Player.isPlaying); Thread.sleep(300); assertEquals("other", tv.app)
        } finally { tv.close(); Downloads.remove(listOf("s1", "s2", "s3")) }
    }

    /** A pretend car: looks through the library, picks things and asks for them out loud, without the app ever being on screen. */
    private fun inTheCar(c: androidx.media3.session.MediaController, abs: MockWebServer) {
        val app = Session.app; val sound = wav(200); val asked = java.util.Collections.synchronizedList(mutableListOf<String>()); val queues = java.util.Collections.synchronizedList(mutableListOf<String>())
        var shared = ""; var favourites = 1..3; val picture = byteArrayOf(1, 2, 3, 4)
        fun song(i: Int, artist: String = "Artist") = """{"id":"c$i","title":"Car Song $i","artist":"$artist","album":"Car Album","albumId":"9","coverArt":"al-9","duration":200,"track":$i,"suffix":"wav","bitRate":1411}"""
        fun songs(r: Iterable<Int>) = r.joinToString(",", "[", "]") { song(it) }
        val album = """"id":"9","name":"Car Album","artist":"Artist","coverArt":"al-9","songCount":4"""
        val nd = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(r: RecordedRequest): MockResponse {
                    val p = r.path!!; val m = p.substringAfter("/rest/").substringBefore("?"); asked += p
                    fun ok(x: String = "") = MockResponse().setBody("""{"subsonic-response":{"status":"ok"$x}}""")
                    return when (m) {
                        "stream", "download" -> { val from = r.getHeader("Range")?.substringAfter("bytes=")?.substringBefore("-")?.toIntOrNull() ?: 0
                            MockResponse().setResponseCode(if (from > 0) 206 else 200).setHeader("Content-Type", "audio/wav").apply { if (from > 0) setHeader("Content-Range", "bytes $from-${sound.size - 1}/${sound.size}") }.setBody(Buffer().write(sound, from, sound.size - from)) }
                        "getCoverArt" -> MockResponse().setHeader("Content-Type", "image/jpeg").setBody(Buffer().write(picture))
                        "getAlbum" -> ok(""","album":{$album,"song":${songs(1..4)}}""")
                        "getAlbumList2" -> ok(""","albumList2":{"album":[{$album}]}""")
                        "getStarred2" -> ok(""","starred2":{"song":${songs(favourites)}}""")
                        "getGenres" -> ok(""","genres":{"genre":[{"value":"Rock","albumCount":9}]}""")
                        "getPlaylists" -> ok(""","playlists":{"playlist":[{"id":"p1","name":"Road Trip","songCount":2}]}""")
                        "getPlaylist" -> ok(""","playlist":{"id":"p1","name":"Road Trip","entry":${songs(3..4)}}""")
                        "getArtists" -> ok(""","artists":{"index":[{"name":"A","artist":[{"id":"a1","name":"The Artist","albumCount":1},{"id":"a2","name":"Émile","albumCount":2},{"id":"a3","name":"50 Cent","albumCount":2}]}]}""")
                        "getArtist" -> ok(""","artist":{"id":"a1","name":"The Artist","album":[{$album}]}""")
                        "search3" -> ok(""","searchResult3":{"artist":[{"id":"a1","name":"The Artist"}],"album":[{$album}],"song":[${song(7, "Somebody Else")},${song(2)}]}""")
                        "getSimilarSongs" -> ok(""","similarSongs":{"song":${songs(5..10)}}""")
                        "savePlayQueue" -> { queues += r.body.readUtf8(); ok() }
                        "getPlayQueue" -> ok(if (shared.isBlank()) "" else ""","playQueue":$shared""")
                        else -> ok()
                    }
                }
            }
            start()
        }
        Player.stopAll(); settle { !Player.hasMedia }
        Session.prefs.apply { server = "http://127.0.0.1:${nd.port}"; absServer = "http://127.0.0.1:${abs.port}"; streamCacheMb = 0; autoplay = false }; Session.refresh()
        val made = androidx.media3.session.MediaBrowser.Builder(app, androidx.media3.session.SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync(); settle { made.isDone }
        val car = made.get()
        fun look(id: String): List<androidx.media3.common.MediaItem> { val f = car.getChildren(id, 0, 100, null); settle { f.isDone }; return f.get().value ?: throw AssertionError("$id: ${f.get().resultCode}") }
        fun titles(id: String) = look(id).map { it.mediaMetadata.title.toString() }
        fun play(i: androidx.media3.common.MediaItem) { car.setMediaItem(i); car.prepare(); car.play() }

        val root = car.getLibraryRoot(null); settle { root.isDone }; assertEquals("root", root.get().value!!.mediaId)
        assertEquals(listOf("Home", "Library", "Playlists", "Audiobooks"), titles("root"))
        val home = look("home"); assertEquals("Shuffle everything", home[0].mediaMetadata.title); assertTrue(home.map { it.mediaMetadata.title }.containsAll(listOf("Rock mix", "Car Album"))); assertTrue(home.all { it.mediaMetadata.isPlayable == true })
        assertEquals(listOf("A", "E", "#"), titles("artists")); assertEquals(listOf("The Artist"), titles("letter:A")); assertEquals(listOf("Artist radio", "Car Album"), titles("artist:a1"))
        assertEquals(listOf("Road Trip"), titles("lists")); assertEquals(listOf("Shuffle", "Car Song 3", "Car Song 4"), titles("pl:p1"))
        // Nothing the car is given says where the server is or how to sign in to it.
        val every = listOf("root", "home", "library", "al:9", "pl:p1", "lists", "books").flatMap(::look); assertTrue(every.none { i -> listOf("127.0.0.1", "t=", "u=").any { it in "${i.mediaMetadata.artworkUri} ${i.requestMetadata.mediaUri} ${i.mediaId}" } })

        // Tapping a song plays the album from there, and the app knows all about it.
        play(look("al:9").first { it.mediaMetadata.title == "Car Song 2" }); settle { Player.title == "Car Song 2" && Player.isPlaying }; c.pause(); settle { !Player.isPlaying }
        assertEquals("Car Song 2", Player.title); assertEquals(4, c.mediaItemCount); assertEquals(1, c.currentMediaItemIndex); assertEquals("c2", Player.current?.id)
        settle { queues.any { "current=c2" in it } }; assertTrue(queues.last(), "id=c1&id=c2&id=c3&id=c4&current=c2" in queues.last()); assertTrue(Session.prefs.savedQueue.contains("Car Song 2"))
        // The heart in the car.
        settle { car.customLayout.size == 2 }; assertEquals(listOf("Add to favourites", "Shuffle"), car.customLayout.map { it.displayName.toString() })
        car.sendCustomCommand(car.customLayout[0].sessionCommand!!, android.os.Bundle.EMPTY); settle { asked.any { "/rest/star?" in it && "id=c2" in it } && car.customLayout[0].displayName == "Remove from favourites" }
        assertEquals("Remove from favourites", car.customLayout[0].displayName)

        // Asking out loud.
        fun say(q: String) = play(androidx.media3.common.MediaItem.Builder().setRequestMetadata(androidx.media3.common.MediaItem.RequestMetadata.Builder().setSearchQuery(q).build()).build())
        say("car song 2 by artist"); settle { c.mediaItemCount == 7 }; assertEquals("Car Song 2", Player.title); settle { Player.isPlaying }
        say("road trip"); settle { c.mediaItemCount == 2 }; assertEquals("Car Song 3", c.getMediaItemAt(0).mediaMetadata.title.toString())
        say("the artist"); settle { c.mediaItemCount == 4 }; assertEquals(4, c.mediaItemCount)
        val f = car.search("car", null); settle { f.isDone }; val r = car.getSearchResult("car", 0, 50, null); settle { r.isDone }
        assertTrue(r.get().value!!.map { it.mediaMetadata.title.toString() }.containsAll(listOf("The Artist", "Car Album", "Car Song 7")))

        // A book from the car, at the right place, with your place kept.
        play(androidx.media3.common.MediaItem.Builder().setMediaId("b:b1").build()); settle { Player.isBook && Player.isPlaying }
        assertEquals("Test Book", Player.title); assertEquals("b1", Books.now?.id); assertTrue("${Books.time()}", Books.time()!! >= 99); assertTrue(Session.prefs.lastWasBook); settle { car.customLayout.isEmpty() }; assertTrue(car.customLayout.isEmpty())
        c.pause(); settle { !Player.isPlaying }

        // Cover pictures come through the app.
        val art = Robolectric.setupContentProvider(ArtProvider::class.java, "com.matazonic.mobile.art")
        assertTrue(java.io.FileInputStream(art.openFile(look("lists").let { look("al:9")[1].mediaMetadata.artworkUri!! }, "r").fileDescriptor).readBytes().contentEquals(picture))
        for (bad in listOf("content://x/music/..%2F..%2Fdownloads.json", "content://x/other/1", "content://x/music", "content://x/music/a%20b")) assertTrue(bad, runCatching { art.openFile(android.net.Uri.parse(bad), "r") }.isFailure)

        // Something left off on the TV is offered here, and starts from the same place.
        Player.stopAll(); settle { !Player.hasMedia }
        shared = """{"current":"c3","position":65000,"changedBy":"Matazonic","changed":"${java.time.Instant.now()}","entry":${songs(1..4)}}"""
        Handoff.look(); settle { Handoff.found != null }; assertEquals("Car Song 3", Handoff.found!!.let { it.songs[it.index].title }); assertEquals("your TV", Handoff.place(Handoff.found!!))
        Handoff.take(); settle { Player.title == "Car Song 3" && Player.position >= 65_000 }; assertEquals("Car Song 3", Player.title); assertTrue(Player.position >= 65_000); assertNull(Handoff.found)
        c.pause(); settle { !Player.isPlaying }

        // Smart downloads: favourites arrive, and ones that stop being favourites go. One you saved yourself stays.
        // Nothing really downloads here: the list of what's wanted is what matters.
        runCatching { androidx.work.WorkManager.initialize(app, androidx.work.Configuration.Builder().setExecutor { }.setTaskExecutor { }.build()) }
        fun sync() { var done = false; kotlinx.coroutines.MainScope().launch { Keep.sync(); done = true }; settle { done } }
        File(app.filesDir, "music").mkdirs(); Downloads.finished(Song("c1", "Car Song 1", "Artist", "Car Album", null, 200, 1, suffix = "wav")); File(app.filesDir, "music/c1.wav").writeBytes(picture)
        Session.prefs.keepFavourites = true; sync(); assertNull("${org.robolectric.shadows.ShadowLog.getLogsForTag("Matazonic").lastOrNull()?.throwable?.stackTraceToString()?.take(1500)}", Keep.problem); assertEquals(setOf("c2", "c3"), Keep.songs); assertEquals(setOf("c2", "c3"), Downloads.waiting.map { it.id }.toSet())
        // One that's playing isn't pulled out from under you.
        favourites = 1..2; sync(); assertEquals(setOf("c2", "c3"), Keep.songs); Player.stopAll(); settle { Player.current == null }
        sync(); assertEquals(setOf("c2"), Keep.songs); assertEquals(listOf("c2"), Downloads.waiting.map { it.id }); assertTrue(Downloads.has("c1"))
        // Taking one off by hand means it isn't fetched again; asking for it by hand makes it yours.
        Downloads.remove(listOf("c2")); sync(); assertTrue(Keep.songs.isEmpty()); assertTrue(Downloads.waiting.isEmpty())
        Downloads.add(listOf(Song("c2", "Car Song 2", "Artist", "Car Album", null, 200, 1, suffix = "wav"))); Session.prefs.keepFavourites = false; sync(); assertEquals(listOf("c2"), Downloads.waiting.map { it.id })
        // The server going away never costs you anything.
        Session.prefs.keepFavourites = true; favourites = 1..4; sync(); assertEquals(setOf("c3", "c4"), Keep.songs); nd.shutdown(); sync(); assertEquals(setOf("c3", "c4"), Keep.songs); assertTrue(Keep.problem != null)
        Keep.forget(); Downloads.clear(); car.release(); Player.stopAll(); settle { !Player.hasMedia }
    }
}
