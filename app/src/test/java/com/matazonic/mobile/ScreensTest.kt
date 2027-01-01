package com.matazonic.mobile

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Collections

/** Runs the real screens against a pretend Navidrome and Audiobookshelf, and saves pictures of them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
class ScreensTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val server = MockWebServer()
    private val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val art = File("src/main/res/drawable-nodpi").listFiles()!!.filter { it.name.startsWith("mix_") }.sorted()

    private fun album(i: Int) = """{"id":"al$i","name":"Test Album $i","artist":"Test Artist $i","coverArt":"al-$i","year":${1980 + i},"artistId":"ar$i","songCount":3}"""
    private fun song(i: Int) = """{"id":"s$i","title":"Test Song $i","artist":"Test Artist","album":"Test Album 1","coverArt":"al-1","duration":${180 + i},"track":$i,"suffix":"flac","bitRate":900,"albumId":"al1","artistId":"ar1"}"""
    private fun list(n: Int, f: (Int) -> String) = (1..n).joinToString(",", "[", "]") { f(it) }
    private fun book(i: Int, title: String) = """{"id":"b$i","mediaType":"book","media":{"duration":40000,"metadata":{"title":"$title","authorName":"Test Author $i"}}}"""
    private var finishedSome = false
    /** The day it is on the pretend audiobook server. */
    private var today = java.time.LocalDate.now()
    private var emptyYear = false
    private var mixedQuality = false
    private var manyBooks = false
    private var shelfSeries = false
    private var everyGenre = false
    private var plays = false
    private var crowded = false
    private var twoNames = false
    private var lostIndex = false
    private var fullArtist = false
    private var oldPlays = false
    private var yearOfMusic = false
    private var smartLists = false
    private var muse = false
    private var museEmpty = false
    private var bigLibrary = false
    private var dated = false
    private var listening = false
    private val sent = Collections.synchronizedList(mutableListOf<String>())
    private val chart get() = (listOf("Dracula" to "Bram Stoker", "Frankenstein" to "Test Author 3", "A Test Book With Quite a Long Name (Unabridged)" to "Someone New") + (4..25).map { "Chart Book $it" to if (it == 14) "Test Author 2" else "Chart Author $it" })
        .mapIndexed { i, (t, a) -> """{"id":"c$i","name":"$t","artistName":"$a","releaseDate":"2026-11-05","artworkUrl100":"${url()}/items/${i + 10}/cover/100x100bb.png","url":"https://books.apple.com/x","genres":[{"name":"Horror"},{"name":"Audiobooks"}]}""" }.joinToString(",", """{"feed":{"results":[""", "]}}")
    private val books = listOf("Dracula", "The War of the Worlds", "Treasure Island", "Frankenstein")

    private fun reply(path: String): String? {
        fun sub(x: String) = """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"navidrome","serverVersion":"0.54.3 (abc)"$x}}"""
        return when {
            path == "/api/version" && muse -> """{"app_version":"v3.9.0"}"""
            path == "/api/clap/stats" && muse -> """{"loaded":true,"song_count":128869}"""
            path == "/api/clap/search" && muse -> """{"query":"x","count":4,"results":[${(1..4).joinToString(",") { """{"item_id":"m$it","title":"x","author":"y","similarity":0.3}""" }}]}"""
            path.startsWith("/api/similar_tracks?") && muse -> (1..9).joinToString(",", "[", "]") { """{"item_id":"m$it","title":"x","author":"y","album":"z","distance":0.1}""" }
            path.startsWith("/api/find_path?") && muse -> """{"path":[${(listOf("s1") + (1..6).map { "m$it" }).joinToString(",") { """{"item_id":"$it"}""" }}],"total_distance":1.0}"""
            path == "/api/alchemy" && muse -> """{"results":[${(1..12).joinToString(",") { """{"item_id":"m$it"}""" }}],"filtered_out":[]}"""
            "/rest/getSong?" in path -> { val id = path.substringAfter("&id=").substringBefore("&"); val n = id.drop(1).toInt(); if (id == "m3") """{"subsonic-response":{"status":"failed","error":{"code":70,"message":"data not found"}}}""" else sub(""","song":{"id":"$id","title":"${listOf("Rain on Glass", "Slow River", "Gone", "Paper Lanterns", "The Long Way Home", "Night Bus", "Harbour Lights")[(n - 1) % 7]}${if (n > 7) " $n" else ""}","artist":"${listOf("Ana Reyes", "Quartet", "The Test Band")[n % 3]}","album":"Album $n","coverArt":"al-$n","duration":${190 + n * 7}}""") }
            path == "/status" -> """{"serverVersion":"2.17.5"}"""
            twoNames && "/rest/getArtists" in path -> sub(""","artists":{"index":[]}""")
            twoNames && "/rest/search3" in path -> {
                val q = java.net.URLDecoder.decode(path.substringAfter("query=").substringBefore("&"), "UTF-8").replace("\"", ""); fun s(t: String, a: String, d: Int) = """{"id":"$t$a","title":"$t","artist":"$a","duration":$d}"""
                sub(""","searchResult3":{"song":[${when (q) { "alpha" -> s("Alpha", "Flowdan", 101); "bravo" -> s("Bravo", "Flowdan", 102); "system flowdan" -> s("System", "Flowdan feat. Guest", 103); "psycho flowdan" -> s("Psycho", "Flowdan", 104); "psycho" -> s("Psycho", "Akala", 105); else -> "" }}]}""")
            }
            crowded && "/rest/getArtists" in path -> sub(""","artists":{"index":[{"name":"D","artist":[{"id":"ar77","name":"Dave","albumCount":1}]}]}""")
            crowded && "/rest/getArtist?" in path -> sub(""","artist":{"id":"ar77","name":"Dave","album":[{"id":"al77","name":"Alone","artist":"Dave"}]}""")
            crowded && "/rest/getAlbum?" in path -> sub(""","album":{"id":"al77","name":"Alone","artist":"Dave","song":[{"id":"dave","title":"In the Fire","artist":"Dave","album":"Alone","duration":423,"albumId":"al77"}]}""")
            fullArtist && "/rest/getArtist?" in path -> sub(""","artist":{"id":"ar1","name":"Test Artist","musicBrainzId":"mb1","album":[${listOf("First Record" to "Album", "Second Record" to "Album", "Little EP" to "EP", "One Song" to "Single", "At the Arena" to "Live").withIndex().joinToString(",") { (i, x) -> album(i + 1).replace("Test Album ${i + 1}", x.first).replace("Test Artist ${i + 1}", "Test Artist").replace("\"ar${i + 1}\"", "\"ar1\"").dropLast(1) + ""","releaseTypes":["Album","${x.second}"]}""".let { j -> if (x.second in listOf("EP", "Single")) j.replace("\"Album\",", "") else j } }},{"id":"al9","name":"Big Hits","artist":"Various Artists","artistId":"va","year":1999,"coverArt":"al-9"}]}""")
            fullArtist && "/rest/getArtistInfo2" in path -> sub(""","artistInfo2":{"biography":"Test Artist are a made-up band. They exist so that this page has something to show, with enough words to run past the four lines that are there to begin with, because a short biography would never need a Read more button and then nobody could tell whether it worked or not. That is really all there is to know about them, apart from this last line.","similarArtist":[{"id":"ar2","name":"Another Band","albumCount":3},{"id":"ar3","name":"The Others","albumCount":1}]}""")
            smartLists && path.startsWith("/api/playlist?") -> """[{"id":"p1","ownerName":"test","rules":{"all":[{"any":[{"is":{"genre":"Rock"}},{"is":{"genre":"Metal"}}]},{"is":{"loved":true}},{"notInTheLast":{"lastplayed":180}}],"sort":"random","limit":100}},{"id":"p2","ownerName":"other","rules":{"all":[]}},{"id":"p3","ownerName":"test","rules":null}]"""
            smartLists && path == "/api/playlist" -> """{"id":"new1"}"""
            smartLists && path == "/api/playlist/new1" -> """{"id":"new1","rules":{"all":[]}}"""
            smartLists && path == "/api/playlist/p1" -> """{"id":"p1","comment":"keep me","public":true,"rules":{"all":[]}}"""
            yearOfMusic && path.startsWith("/api/song?") -> { val names = listOf("The Test Band", "Another Group", "Somebody", "Quartet", "Solo Act", "Extra"); (0 until 60).joinToString(",", "[", "]") { """{"id":"y$it","title":"${listOf("Midnight Something", "A Song With Quite a Long Name That Goes On", "Third Time", "Four", "High Five").getOrElse(it) { i -> "Song $i" }}","artist":"${names[it % 6]}","artistId":"ar${it % 6}","album":"Album ${it % 7}","albumId":"al${it % 7}","duration":240,"playCount":${120 - it},"year":${1990 + it % 5},"genre":"${if (it % 3 == 0) "Metal" else "Rock"}","playDate":"${java.time.LocalDate.now().year}-0${it % 9 + 1}-10T10:00:00Z"}""" } }
            fullArtist && "/rest/getTopSongs" in path -> sub(""","topSongs":{"song":${list(6, ::song)}}""")
            plays && "/rest/getRandomSongs" in path -> sub(""","randomSongs":{"song":${list(4) { song(it + 40) }}}""")
            "/rest/getSimilarSongs?" in path -> sub(""","similarSongs":{"song":${list(8) { song(it + 20) }}}""")
            oldPlays && path.startsWith("/api/song?") -> (1..12).joinToString(",", "[", "]") { """{"id":"o$it","title":"Old Song $it","artist":"Test Artist","album":"Test Album 1","albumId":"al$it","duration":200,"playCount":${90 - it},"playDate":"${java.time.OffsetDateTime.now().minusDays(if (it == 1) 2L else 200L + it * 30)}"}""" }
            oldPlays && "/rest/getRandomSongs" in path -> sub(""","randomSongs":{"song":${list(4) { song(it + 40) }}}""")
            bigLibrary && "/rest/getArtists" in path -> sub(""","artists":{"index":[{"name":"A","artist":[${(0 until 260).joinToString(",") { """{"id":"ar$it","name":"${'A' + it / 10} Band $it","albumCount":1}""" }}]}]}""")
            "/rest/getArtists" in path -> sub(""","artists":{"index":[{"name":"T","artist":[{"id":"ar1","name":"Test Artist","albumCount":3}]}]}""")
            "/rest/getArtist?" in path -> sub(""","artist":{"id":"ar1","name":"Test Artist","album":${list(5, ::album)}}""")
            "/rest/ping" in path -> if ("u=bad" in path) """{"subsonic-response":{"status":"failed","error":{"code":40,"message":"Wrong username or password"}}}""" else sub("")
            "/rest/getMusicFolders" in path -> sub(""","musicFolders":{"musicFolder":[{"id":"1","name":"Celtic"},{"id":"2","name":"Dance Collection"},{"id":"3","name":"Hi Res"},{"id":"4","name":"Soundtracks"},{"id":"5","name":"Xmas"}]}""")
            bigLibrary && "type=alphabeticalByName" in path -> {
                val from = path.substringAfter("&offset=").substringBefore("&").toInt(); val size = path.substringAfter("&size=").substringBefore("&").toInt()
                sub(""","albumList2":{"album":[${(from until minOf(1300, from + size)).joinToString(",") { """{"id":"al$it","name":"${'A' + it * 25 / 1300} Record $it","artist":"Test Artist","coverArt":"al-$it","artistId":"ar1"}""" }}]}""")
            }
            dated && "type=byYear" in path -> {
                val y = java.time.LocalDate.now().year
                fun a(id: String, name: String, date: String, more: String = "") = """{"id":"$id","name":"$name","artist":"Test Artist","coverArt":"al-1","year":$y,"releaseDate":{$date}$more}"""
                if ("offset=0&" !in "$path&") sub(""","albumList2":{"album":[]}""") else if ("fromYear=${y + 1}" in path) sub(""","albumList2":{"album":[${listOf(
                    a("d1", "Spring Single", """"year":${y - 1},"month":3,"day":1""", ""","releaseTypes":["Single"]"""), a("d2", "Autumn Album", """"year":${y - 1},"month":10,"day":9"""),
                    a("d3", "Bad Tags", """"year":${y + 1},"month":12,"day":31"""), a("d4", "Old Album Again", """"year":${y - 1},"month":11,"day":1""", ""","originalReleaseDate":{"year":1980}""")).joinToString(",")}]}""")
                else sub(""","albumList2":{"album":${list(3, ::album)}}""")
            }
            listening && "_sort=playDate" in path -> (0 until 30).joinToString(",", "[", "]") { val a = it % 3 + 1; """{"id":"p$it","title":"Played $it","artist":"Lately $a","artistId":"ar5$a","album":"X","albumId":"al1","duration":200,"playCount":${6 - a},"playDate":"${java.time.Instant.now().minusSeconds(86_400L * (it + 1))}"}""" }
            listening && "/rest/getArtistInfo2" in path && "id=ar51" in path -> sub(""","artistInfo2":{"similarArtist":[{"id":"ar52","name":"Lately 2"},{"id":"ar61","name":"New Friend"},{"id":"ar62","name":"Another Friend"}]}""")
            plays && "type=frequent" in path -> sub(""","albumList2":{"album":[${(1..8).joinToString(",") { album(it).dropLast(1) + ""","playCount":${if (it > 4) 0 else 300 - it * 31}}""" }}]}""")
            "/rest/getAlbumList2" in path -> sub(""","albumList2":{"album":${if ("offset=0" in path) list(12, ::album) else "[]"}}""")
            "/rest/getGenres" in path && everyGenre -> listOf("Hi Res", "Rock", "Pop", "Metal", "Hip Hop", "Now 90", "Country", "Christmas", "Dance", "Punk", "Folk", "Blues", "R&B", "Grunge", "Gospel").withIndex().joinToString(",", """{"subsonic-response":{"status":"ok","genres":{"genre":[""", "]}}}") { (i, g) -> """{"value":"$g","albumCount":${90 - i}}""" }
            "/rest/getGenres" in path -> sub(""","genres":{"genre":[{"value":"Rock","albumCount":90},{"value":"Metal","albumCount":50},{"value":"Electronic","albumCount":30}]}""")
            "/rest/getAlbum?" in path && mixedQuality -> {
                val n = path.substringAfter("&id=al").substringBefore("&").toInt()
                val (bits, rate) = listOf(24 to 96000, 24 to 48000, 16 to 44100)[(n - 1) % 3]
                sub(""","album":${album(n).dropLast(1)},"song":${list(3) { song(it).dropLast(1) + ""","bitDepth":$bits,"samplingRate":$rate}""" }}}""")
            }
            "/rest/getAlbum?" in path -> sub(""","album":${album(1).dropLast(1)},"song":${list(9, ::song)}}""")
            plays && path.startsWith("/api/song?") -> (1..5).joinToString(",", "[", "]") { """{"id":"s$it","title":"${if ("library_id=" in path) "Picked" else "Loved"} Song $it","artist":"Test Artist $it","album":"Test Album 1","albumId":"al$it","duration":200,"playCount":${if (it == 5) 1 else 60 - it * 7}}""" }
            path == "/auth/login" -> """{"token":"nd"}"""
            path == "/api/playlist/p9/image" -> """{"status":"ok"}"""
            "/rest/updatePlaylist" in path || "/rest/star" in path -> sub("")
            "/rest/getPlaylist?" in path -> sub(""","playlist":{"id":"p1","name":"Test Playlist","songCount":1,"entry":[${song(2)}]}""")
            "/rest/createPlaylist" in path -> sub(""","playlist":{"id":"p9","name":"Road Trip","songCount":2}""")
            "/rest/getPlaylists" in path -> sub(""","playlists":{"playlist":[{"id":"p1","name":"Test Playlist","songCount":4,"coverArt":"al-2"}]}""")
            crowded && "/rest/search3" in path -> { val q = java.net.URLDecoder.decode(path.substringAfter("query=").substringBefore("&"), "UTF-8")
                val dave = """{"id":"dave","title":"In the Fire","artist":"Dave","album":"Alone","duration":423,"albumId":"al77"}"""
                val booth = (1..100).joinToString(",") { """{"id":"f$it","title":"Fire in the Booth $it","artist":"Akala","album":"Fire In The Booth","duration":400,"albumId":"al9"}""" }
                sub(""","searchResult3":{"song":[${if (lostIndex) "" else if (q.startsWith("\"")) dave else booth}]}""") }
            "/rest/search3" in path -> sub(""","searchResult3":{"artist":[{"id":"ar1","name":"Test Artist"}],"album":${list(4, ::album)},"song":${list(5, ::song)}}""")
            path.startsWith("/api/libraries/") && path.endsWith("/authors") -> (0 until 78).joinToString(",", """{"authors":[""", "]}") { i -> """{"id":"au$i","name":"${'A' + i % 26}nn ${'Z' - i % 26}ed$i","numBooks":${i % 4 + 1},"imagePath":${if (i % 3 == 0) "\"/x.jpg\"" else "null"}}""" }
            shelfSeries && "/series?" in path -> """{"results":[{"id":"sA","name":"A Big Saga","books":[${(100..111).joinToString(",") { book(it, "x") }}]},{"id":"sB","name":"A Blue Trilogy","books":[${(115..117).joinToString(",") { book(it, "x") }}]},{"id":"sC","name":"Alone","books":[${book(120, "x")}]}]}"""
            shelfSeries && "sort=sequence" in path -> """{"results":[${(1..3).joinToString(",") { book(it, "Volume $it") }}]}"""
            "/api/libraries/" in path && "/series?" in path -> {
                val page = path.substringAfter("&page=").substringBefore("&").toInt()
                val all = (0 until 330).map { i -> val l = 'A' + i * 25 / 330; "$l Test Series ${i + 1}" }
                all.withIndex().drop(page * 300).take(300).joinToString(",", """{"results":[""", "]}") { (i, n) -> """{"id":"se$i","name":"$n","books":[${(0..3).joinToString(",") { book(it, "Book ${it + 1}") }}]}""" }
            }
            path.startsWith("/api/libraries?") || path == "/api/libraries" -> """{"libraries":[{"id":"l1","name":"Books","mediaType":"book"},{"id":"l2","name":"Podcasts","mediaType":"podcast"}]}"""
            "/api/me/items-in-progress" in path -> """{"libraryItems":[${books.mapIndexed { i, t -> book(i, t) }.joinToString(",")}]}"""
            path == "/api/me/listening-stats" -> {
                val t = today
                val days = listOf(0, 1, 2, 4, 5, 40, 41, 42, 43, 80, 120, 150, 200, 260, 300).joinToString(",") { "\"${t.minusDays(it.toLong())}\":${3000 + it * 97 % 9000}" }
                """{"totalTime":1250000,"days":{$days},"items":{"b0":{"id":"b0","timeListening":90000,"mediaMetadata":{"title":"Dracula","authors":[{"name":"Bram Stoker"}]}},"b2":{"id":"b2","timeListening":30000,"mediaMetadata":{"title":"Treasure Island","authors":[{"name":"R. L. Stevenson"}]}}}}"""
            }
            "/api/me/stats/year/" in path -> if (emptyYear) """{"totalListeningTime":0}""" else """{"totalListeningTime":642000,"numBooksListened":7,"topAuthors":[{"name":"Bram Stoker","time":90000},{"name":"H. G. Wells","time":61000},{"name":"Mary Shelley","time":30000}],"topGenres":[{"genre":"Horror","time":120000},{"genre":"Adventure","time":60000}],"mostListenedNarrator":{"name":"Test Reader","time":88000},"mostListenedMonth":{"month":10,"time":90000},"numBooksFinished":3,"finishedBooksWithCovers":["b0"],"booksWithCovers":["b1","b3"]}"""
            path == "/api/items/batch/get" -> """{"libraryItems":[${books.mapIndexed { i, t -> book(i, t) }.joinToString(",")}]}"""
            path == "/api/me" && finishedSome -> { val now = today.atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(); """{"mediaProgress":[{"libraryItemId":"b0","isFinished":true,"finishedAt":$now,"duration":56000,"episodeId":null},{"libraryItemId":"b1","isFinished":true,"finishedAt":${now - 86400000L},"duration":24000,"episodeId":null},{"libraryItemId":"b2","isFinished":true,"finishedAt":${now - 172800000L},"duration":25000,"episodeId":null},{"libraryItemId":"pod","isFinished":true,"finishedAt":$now,"episodeId":"e1"}]}""" }
            path == "/api/me" -> """{"mediaProgress":[{"libraryItemId":"b0","progress":0.44,"duration":56000,"currentTime":24800},{"libraryItemId":"b1","progress":0.66,"duration":24000,"currentTime":15900},{"libraryItemId":"b2","progress":0.28,"duration":25000,"currentTime":7000}],"bookmarks":[]}"""
            "/recent-episodes" in path -> """{"episodes":[{"id":"e1","libraryItemId":"pod","title":"Test Episode","duration":2880,"podcast":{"metadata":{"title":"Test Podcast"}}}]}"""
            manyBooks && "/api/libraries/l1/items" in path && "sort=media.metadata.title" in path -> {
                val page = path.substringAfter("&page=").substringBefore("&").toInt()
                (page * 1000 until minOf(1040, (page + 1) * 1000)).joinToString(",", """{"results":[""", "]}") { i -> book(i + 100, "${'A' + i * 25 / 1040} Book ${i + 1}").dropLast(1) + ""","addedAt":${1_700_000_000_000 + (i * 7919L % 1040) * 1000}}""" }
            }
            "/api/libraries/" in path && "/items" in path -> """{"results":[${books.mapIndexed { i, t -> book(i, t) }.joinToString(",")}]}"""
            path.startsWith("/api/items/b0?") -> """{"id":"b0","mediaType":"book","userMediaProgress":{"progress":0.44,"currentTime":24800},"media":{"duration":56000,"metadata":{"title":"Dracula","authorName":"Bram Stoker","narratorName":"Test Reader","description":"<p>A test description that runs on for a good while, so there is something to fold away until you ask for more of it.</p><p>It has a second paragraph too, with plenty of extra words to push it well past the five lines that are shown to begin with.</p><p>And a third, just to be certain that the Read more button really has a reason to be there on this page.</p>","subtitle":"A test subtitle","authors":[{"id":"au1","name":"Bram Stoker"}],"narrators":["Test Reader","Second Reader","Third Reader","Fourth Reader"],"series":[{"id":"se1","name":"Gothic Classics","sequence":"2"}],"genres":["Horror","Classics","Gothic"],"publisher":"Test Publisher","publishedDate":"2026-11-05","language":"English","asin":"B000TEST01"},"chapters":[${(0 until 24).joinToString(",") { "{\"title\":\"Chapter ${it + 1}\",\"start\":${it * 2300},\"end\":${(it + 1) * 2300}}" }}]}}"""
            path.startsWith("/api/search/books") -> if ("B000TEST01" in path) """[{"title":"Something else","asin":"B0OTHER","rating":"1.0"},{"title":"Dracula","asin":"B000TEST01","rating":"4.3"}]""" else "[]"
            path == "/chart" -> chart
            path == "/login" -> """{"user":{"token":"tok"}}"""
            else -> null
        }
    }

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(r: RecordedRequest): MockResponse {
                val p = r.path!!; asked += p; if (r.method != "GET") sent += "${r.method} $p ${r.getHeader("Content-Type")} ${r.body.readUtf8()}"
                if ("getCoverArt" in p || "/cover" in p || "/api/authors/" in p) return MockResponse().setHeader("Content-Type", "image/jpeg").setBody(Buffer().write(art[Math.floorMod(p.substringAfter("&id=").substringBefore("&").hashCode() + p.substringAfter("/items/").take(2).hashCode(), art.size)].readBytes()))
                if (muse && listOf("/api/version", "/api/clap", "/api/similar", "/api/find_path", "/api/alchemy").any(p::startsWith)) {
                    if (r.getHeader("Authorization") != "Bearer good") return MockResponse().setResponseCode(401).setBody("""{"error":"Unauthorized","error_code":1005}""")
                    if (museEmpty && "/version" !in p) return MockResponse().setResponseCode(503).setBody("""{"error_code":3002,"error_message":"The search index is empty."}""")
                }
                return reply(p)?.let { MockResponse().setBody(it) } ?: MockResponse().setResponseCode(404)
            }
        }
        server.start(); Popular.address = url() + "/chart"
        pageCache.clear()
        val app = ApplicationProvider.getApplicationContext<Application>()
        // These tests are about the screens; the player service has its own test.
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        Session.init(app)
        Look.load(); Layout.load(); Recents.clear(); Qualities.clear()
    }

    @After fun stop() { server.shutdown(); albumMenu = null; Player.hasMedia = false; Player.isBook = false; Player.current = null }

    private fun signIn() {
        Session.prefs.apply { this.server = url(); user = "test"; password = "pw"; absServer = url(); absUser = "test"; absToken = "tok" }
        Session.refresh()
    }
    private fun url() = "http://127.0.0.1:${server.port}"
    private fun show(nav: Nav = Nav()) { ui.setContent { MatazonicTheme { App(nav) } } }
    private fun wait(t: String) = try {
        ui.waitUntil(30_000) { ui.onAllNodes(hasText(t)).fetchSemanticsNodes().isNotEmpty() }
    } catch (e: Throwable) {
        File("build/screens/threads.txt").writeText(Thread.getAllStackTraces().entries.joinToString("\n\n") { (t, st) -> t.name + " " + t.state + "\n" + st.take(28).joinToString("\n") })
        ui.onRoot().captureRoboImage("build/screens/failed.png"); throw AssertionError("Never saw \"$t\". Asked the server: ${asked.map { it.substringBefore('?') }.groupingBy { it }.eachCount()} Loaded: ${pageCache.keys} Problems: ${org.robolectric.shadows.ShadowLog.getLogsForTag("Matazonic").map { it.msg + " " + it.throwable?.stackTraceToString()?.take(900) }}", e) }
    private fun shot(n: String) { repeat(8) { Thread.sleep(150); ui.waitForIdle() }; Player.toast = null; ui.waitForIdle(); ui.onRoot().captureRoboImage("build/screens/$n.png") }

    @Test fun signInWorks() {
        show(); wait("Sign in"); shot("signin")
        // With both switched on it wants both addresses.
        ui.onNodeWithText("Navidrome address").performTextInput(url()); ui.onNodeWithText("Sign in").performScrollTo().performClick(); wait("Enter your Audiobookshelf address, or switch Audiobooks off")
        ui.onNodeWithText("Navidrome address").performTextClearance(); ui.onNodeWithText("Audiobooks").performScrollTo().performClick(); shot("signin-music")
        assertTrue(ui.onAllNodesWithText("Audiobookshelf address").fetchSemanticsNodes().isEmpty())
        ui.onNodeWithText("Navidrome address").performTextInput(url())
        ui.onNodeWithText("Username").performTextInput("test"); ui.onNodeWithText("Password").performTextInput("pw")
        ui.onNodeWithText("Sign in").performClick()
        wait("Your mixes")
        assertEquals("test", Session.prefs.user); assertEquals("music", Session.prefs.sides)
        // Nothing about audiobooks is left on show.
        assertTrue(ui.onAllNodesWithText("Audiobooks").fetchSemanticsNodes().isEmpty())
    }
    @Test fun audiobooksOnly() {
        signIn(); Session.use(false, true); val n = Nav(); assertTrue(n.books); assertEquals(null, Session.api); assertTrue(Session.inside)
        show(n); wait("Also on the go"); shot("books-only"); assertTrue(ui.onAllNodesWithText("Music").fetchSemanticsNodes().isEmpty()); asked.clear()
        for (p in listOf(Page.Settings to "Downloads & storage", Page.Rows to "Add a row", Page.Playing to "Rewind after a break", Page.Storage to "Offline mode", Page.KeepSettings to "Books I'm listening to", Page.About to "Switched off", Page.Audio to "Bass")) { n.go(p.first); wait(p.second); n.back() }
        for (t in listOf(Tab.Search, Tab.Library, Tab.Downloads, Tab.Home)) { n.tab(t); ui.waitForIdle() }
        assertTrue("Asked the music server: ${asked.filter { "/rest/" in it }}", asked.none { "/rest/" in it })
        // The last one can't be switched off, and music comes straight back with its login kept.
        n.go(Page.Accounts); wait("Use Matazonic for"); shot("accounts-books"); ui.onAllNodesWithText("Audiobooks")[0].performClick(); ui.waitForIdle(); assertEquals("books", Session.prefs.sides); assertEquals("Keep at least one switched on", Player.toast)
        ui.onAllNodesWithText("Music")[0].performClick(); until("both") { Session.sides == "both" && Session.api != null }; n.tab(Tab.Home); n.switch(false); wait("Your mixes")
        // Signed out of it all, then in again with only audiobooks.
        Session.prefs.signOut(); pageCache.clear(); n.reset(); Session.refresh(); wait("Sign in")
        ui.onNodeWithText("Music").performScrollTo().performClick(); ui.waitForIdle(); assertTrue(ui.onAllNodesWithText("Navidrome address").fetchSemanticsNodes().isEmpty()); shot("signin-books")
    }
    @Test fun discoverMovesDown() {
        val p = Session.prefs; val k = listOf(Kind.Shortcuts, Kind.Discover, Kind.Mixes, Kind.Forgotten, Kind.Newest); p.musicRows = Layout.encode(k.map { RowSpec(it.name, Source(it)) }); p.layoutVersion = 6; Layout.load()
        assertEquals(listOf(Kind.Shortcuts, Kind.Mixes, Kind.ForYou, Kind.Forgotten, Kind.Discover, Kind.Released), Layout.music.map { it.source.kind })
        // Only the once: after that it stays where it's put.
        p.musicRows = Layout.encode(k.map { RowSpec(it.name, Source(it)) }); Layout.load(); assertEquals(k, Layout.music.map { it.source.kind })
        val d = Layout.musicDefault().filter { it.on }.map { it.source.kind }; assertEquals(d.indexOf(Kind.Forgotten) + 1, d.indexOf(Kind.Discover))
    }
    @Test fun wrongPassword() {
        show(); ui.onNodeWithText("Audiobooks").performScrollTo().performClick()
        ui.onNodeWithText("Navidrome address").performTextInput(url())
        ui.onNodeWithText("Username").performTextInput("bad"); ui.onNodeWithText("Password").performTextInput("pw")
        ui.onNodeWithText("Sign in").performClick()
        wait("Wrong username or password")
    }
    @Test fun musicHome() { signIn(); fakeSong(); show(); wait("Your mixes"); shot("home"); assertTrue(asked.any { "getAlbumList2" in it }) }
    @Test fun booksHome() { signIn(); fakeSong(); val n = Nav().apply { switch(true) }; show(n); wait("Also on the go"); shot("books") }
    @Test fun popularChart() {
        val b = Popular.parse("""{"feed":{"results":[{"id":"1","name":"The Satsuma Complex (Unabridged)","artistName":"Bob Mortimer","releaseDate":"2022-10-27","artworkUrl100":"https://a.b/image/thumb/Music/12x12ab/100x100bb.png","genres":[{"name":"Fiction"},{"name":"Audiobooks"}]},{"id":"2","name":""}]}}""").single()
        assertEquals("The Satsuma Complex", b.title); assertEquals("https://a.b/image/thumb/Music/12x12ab/400x400bb.jpg", b.art); assertEquals(listOf("Fiction"), b.genres)
    }
    @Test fun popularBooks() {
        signIn(); show(Nav().apply { switch(true) }); wait("Chart Book 15"); assertTrue(ui.onAllNodes(hasText("Chart Book 16")).fetchSemanticsNodes().isEmpty()); assertTrue(ui.onAllNodes(hasText("New podcast episodes")).fetchSemanticsNodes().isEmpty())
        ui.onNodeWithText("Popular books right now").performScrollTo(); ui.onNodeWithText("Chart Book 10").performScrollTo(); shot("popular"); ui.onNodeWithText("Chart Book 15").performScrollTo(); shot("popular2")
        ui.onNodeWithText("Chart Book 15").performClick(); wait("This one isn't in your library"); wait("Reviews on Goodreads"); repeat(8) { Thread.sleep(150); ui.waitForIdle() }; ui.onAllNodes(androidx.compose.ui.test.isRoot())[1].captureRoboImage("build/screens/popular3.png")
    }
    @Test fun popularBookOffersTheSameAuthor() {
        signIn(); show(Nav().apply { switch(true) }); wait("Chart Book 15"); ui.onNodeWithText("Chart Book 14").performScrollTo().performClick(); wait("In your library")
        repeat(8) { Thread.sleep(150); ui.waitForIdle() }; ui.onAllNodes(androidx.compose.ui.test.isRoot())[1].captureRoboImage("build/screens/popular4.png")
        ui.onAllNodes(hasText("Treasure Island")).let { it[it.fetchSemanticsNodes().lastIndex] }.performClick(); ui.waitUntil(10_000) { asked.any { it.startsWith("/api/items/b2?") } }
    }
    @Test fun popularBookYouOwnOpensIt() {
        val nav = Nav().apply { switch(true) }; signIn(); show(nav); wait("Chart Book 15")
        ui.onAllNodes(androidx.compose.ui.test.hasContentDescription("In your library")).fetchSemanticsNodes().let { assertEquals(1, it.size) }
        ui.onNode(androidx.compose.ui.test.hasContentDescription("In your library"), useUnmergedTree = true).performScrollTo().performClick(); ui.waitUntil(10_000) { asked.any { it.startsWith("/api/items/b3?") } }
    }
    @Test fun popularChartDown() { signIn(); Popular.address = url() + "/nothing"; show(Nav().apply { switch(true) }); wait("Couldn't load the chart"); wait("Also on the go") }
    @Test fun popularTakesThePodcastRowsPlaceOnce() {
        val p = Session.prefs; val old = Layout.booksDefault().map { if (it.source.kind == Kind.BookPopular) RowSpec("BookEpisodes", Source(Kind.BookEpisodes)) else it }.reversed()
        p.bookRows = Layout.encode(old); p.layoutVersion = 1; Layout.load()
        assertEquals(old.map { it.source.kind }.map { if (it == Kind.BookEpisodes) Kind.BookPopular else it }, Layout.books.map { it.source.kind })
        Layout.save(true, Layout.books.filter { it.source.kind != Kind.BookPopular }); Layout.load(); assertTrue(Layout.books.none { it.source.kind == Kind.BookPopular })
    }
    @Test fun statsPage() {
        signIn(); finishedSome = true; show(Nav().apply { go(Page.BookStats) }); wait("Books finished"); shot("stats")
        ui.onNodeWithText("Most listened to, all time").performScrollTo(); shot("stats2")
        assertTrue(ui.onAllNodes(hasText("Bram Stoker", substring = true)).fetchSemanticsNodes().isNotEmpty())
    }
    @Test fun yearlyReview() {
        signIn(); finishedSome = true; val y = java.time.LocalDate.now().year - 1; today = java.time.LocalDate.of(y, 12, 15) // A whole year to look back on, whatever day the tests run.
        show(Nav().apply { switch(true); review = y }); wait("Next"); shot("review1")
        var n = 1
        while (ui.onAllNodes(hasText("Next")).fetchSemanticsNodes().isNotEmpty()) { ui.onNodeWithText("Next").performClick(); ui.waitForIdle(); n++; shot("review$n") }
        assertEquals(9, n); wait("Share"); wait("My $y in books"); wait("3 books")
    }
    @Test fun emptyYearSaysSo() { signIn(); emptyYear = true; show(Nav().apply { switch(true); review = 2001 }); wait("Nothing yet for 2001") }
    @Test fun olderSavedLayoutGainsStatsOnce() {
        val p = Session.prefs
        p.bookRows = Layout.encode(Layout.booksDefault().filter { it.source.kind != Kind.BookStats }); p.layoutVersion = 0; Layout.load()
        assertEquals(Kind.BookStats, Layout.books[2].source.kind)
        Layout.save(true, Layout.books.filter { it.source.kind != Kind.BookStats }); Layout.load()
        assertTrue(Layout.books.none { it.source.kind == Kind.BookStats })
    }
    @Test fun albumAndMenu() { signIn(); show(Nav().apply { go(Page.AlbumPage("al1", "Test Album 1")) }); wait("1.  Test Song 1"); shot("album") }
    private fun badges(says: Quality) = ui.onAllNodes(androidx.compose.ui.test.hasContentDescription(says.says), useUnmergedTree = true).fetchSemanticsNodes().size
    @Test fun badgesOnCovers() {
        signIn(); mixedQuality = true; show(Nav().apply { tab(Tab.Library); libraryTab.intValue = 1 }); wait("Test Album 1")
        ui.waitUntil(20_000) { badges(Quality.Gold) > 0 && badges(Quality.Silver) > 0 }; shot("badges-library"); assertEquals(0, badges(Quality.Neon))
        val before = asked.count { "/rest/getAlbum?" in it }; assertEquals(before, asked.filter { "/rest/getAlbum?" in it }.map { it.substringAfter("&id=") }.distinct().size)
        Layout.neonCovers = true; ui.waitUntil(5_000) { badges(Quality.Neon) > 0 }
        Layout.badges = false; ui.waitForIdle(); assertEquals(0, badges(Quality.Gold) + badges(Quality.Silver) + badges(Quality.Neon))
    }
    @Test fun badgesOnTheHomeScreen() { signIn(); mixedQuality = true; show(); wait("Your mixes"); wait("Latest releases"); ui.onNodeWithText("Latest releases").performScrollTo(); ui.waitUntil(20_000) { badges(Quality.Gold) > 0 }; shot("badges-home") }
    @Test fun badgesOnAnAlbum() { signIn(); mixedQuality = true; show(Nav().apply { go(Page.AlbumPage("al2", "Test Album 2")) }); wait("1.  Test Song 1"); assertEquals(4, badges(Quality.Silver)); shot("badges-album") }
    @Test fun badgeInThePlayer() {
        signIn(); fakeSong(); show(Nav().apply { playerOpen = true }); wait("Playing from"); assertEquals(0, badges(Quality.Gold))
        for (q in Quality.entries) {
            Player.current = Song("q", "Test Song", "Test Artist", "Test Album", "al-1", 200, 1, suffix = "flac", bitDepth = if (q == Quality.Neon) 16 else 24, samplingRate = if (q == Quality.Gold) 96_000 else 44_100)
            ui.waitUntil(5_000) { badges(q) == 1 }; shot("badges-player-${q.name.lowercase()}")
        }
    }
    @Test fun downloadsByAlbum() {
        signIn(); File(Session.app.filesDir, "music").mkdirs()
        fun s(al: Int, disc: Int, t: Int) = Song("d$al$disc$t", "Track $disc-$t", "Test Artist $al", "Saved Album $al", "al-$al", 200, t, albumId = "sv$al", suffix = "flac", disc = disc)
        (listOf(s(1, 2, 1), s(1, 1, 2), s(1, 1, 1), s(1, 2, 2)) + (2..4).flatMap { a -> (1..3).map { s(a, 1, it) } }).forEach { Downloads.finished(it) }
        try {
            show(Nav().apply { tab(Tab.Downloads) }); wait("Saved Album 1"); shot("downloads")
            ui.onNodeWithText("Saved Album 1").performClick(); wait("Disc 2"); shot("downloads-album")
            assertEquals(listOf("Track 1-1", "Track 1-2", "Track 2-1", "Track 2-2"), Downloads.album("sv1")!!.songs.map { it.title })
        } finally { Downloads.done.clear() }
    }
    private fun savedBooks() {
        val files = listOf(BookFile("/api/items/b0/file/1", "0.m4b", 0.0, 412_000_000))
        SavedBooks.all["b0"] = SavedBook("b0", null, "Dracula", "Bram Stoker", "", "A test description.", "Test Reader", 56000.0, listOf(Chapter("Chapter 1", 0.0, 3000.0), Chapter("Chapter 2", 3000.0, 6200.0)), files, true)
        SavedBooks.all["b2"] = SavedBook("b2", null, "Treasure Island", "R. L. Stevenson", "", "", "", 25000.0, emptyList(), files.map { it.copy(size = 1_300_000_000) }, true)
        SavedBooks.all["b1"] = SavedBook("b1", null, "The War of the Worlds", "H. G. Wells", "", "", "", 24000.0, emptyList(), files, false); SavedBooks.progress["b1"] = 0.43f
    }
    @Test fun bookDownloads() {
        signIn(); savedBooks(); Session.prefs.downloadOnWifiOnly = false
        try {
            show(Nav().apply { switch(true); tab(Tab.Downloads) }); wait("Treasure Island"); wait("Downloading 43% of 412 MB"); shot("books-downloads")
            ui.onNodeWithText("Dracula").performClick(); wait("On this phone · 412 MB"); shot("book-saved")
        } finally { SavedBooks.all.clear(); SavedBooks.progress.clear() }
    }
    @Test fun booksOffline() {
        signIn(); savedBooks(); Session.goOffline(true)
        try {
            show(Nav().apply { switch(true) }); wait("Downloaded audiobooks"); shot("books-offline")
            ui.onNodeWithText("Dracula").performClick(); wait("Chapter 2")
            assertTrue(asked.none { "/api/items/b0?" in it })
        } finally { Session.goOffline(false); SavedBooks.all.clear(); SavedBooks.progress.clear() }
    }
    @Test fun lootRunTheme() = themed("Loot Run", "home-dungeon")
    @Test fun redDawnTheme() = themed("Red Dawn", "home-redplanet")
    @Test fun thornsTheme() = themed("Thorns & Stars", "home-thorns")
    private fun themed(name: String, file: String) { signIn(); Session.prefs.theme = name; Look.load(); assertEquals(name, Look.palette.name); fakeSong(); show(); wait("Your mixes"); shot(file) }
    @Test fun castMenu() {
        signIn(); fakeSong(); val tv = CastDevice("Living Room", true, "http://127.0.0.1:1", token = "t")
        try {
            Cast.active = tv; Cast.volume = 7; Cast.maxVolume = 15
            show(Nav().apply { playerOpen = true }); wait("On Living Room"); shot("player-casting")
            ui.onNode(androidx.compose.ui.test.hasContentDescription("Playing on Living Room")).performClick(); wait("This phone")
            Cast.devices.clear(); Cast.devices.addAll(listOf(tv, CastDevice("Bedroom Fire Stick", true, "http://127.0.0.1:2"), CastDevice("Kitchen speaker", false, "http://127.0.0.1:3"), CastDevice("Front Room TV", false, "cast://127.0.0.1:4")))
            wait("Volume 46%"); sheet("cast")
        } finally { Cast.active = null; Cast.volume = -1; Cast.devices.clear() }
    }
    /** Sheets are drawn in a window of their own. */
    private fun sheet(n: String) { repeat(8) { Thread.sleep(150); ui.waitForIdle() }; ui.onAllNodes(androidx.compose.ui.test.isRoot()).let { r -> r[r.fetchSemanticsNodes().size - 1].captureRoboImage("build/screens/$n.png") } }
    @Test fun heartsAgreeEverywhere() {
        signIn(); show(Nav().apply { go(Page.AlbumPage("al1", "Test Album 1")) }); wait("1.  Test Song 1")
        Stars.changed["s1"] = true
        menuFor = Song("s1", "Test Song 1", "Test Artist", "Test Album 1", null, 1, 1)
        try { wait("Remove from favourites") } finally { menuFor = null }
    }
    @Test fun bookPage() { signIn(); show(Nav().apply { go(Page.BookPage("b0", "Dracula")) }); wait("Carry on"); wait("BY"); ui.waitUntil(20_000) { ui.onAllNodes(androidx.compose.ui.test.hasContentDescription("Rated 4.3 out of 5 on Audible")).fetchSemanticsNodes().isNotEmpty() }; shot("book")
        val list = ui.onAllNodes(androidx.compose.ui.test.hasScrollToIndexAction())[0]
        list.performScrollToNode(hasText("Read more")); ui.onNodeWithText("Read more").performClick(); wait("Read less"); ui.onNodeWithText("Read less").performClick()
        list.performScrollToNode(hasText("Publisher")); wait("5 November 2026"); shot("book2")
        list.performScrollToNode(hasText("Show all 24 chapters")); wait("Chapter 11"); shot("book3")
        list.performScrollToNode(hasText("More in Gothic Classics")); shot("book4")
        list.performScrollToNode(hasText("Explore reviews")); wait("Goodreads"); wait("Fable"); shot("book5")
        assertTrue(asked.any { "filter=series." in it }); assertTrue(asked.any { "filter=genres." in it })
    }
    @Test fun seriesListenSwitch() {
        signIn(); show(Nav().apply { go(Page.BookPage("b0", "Dracula")) }); wait("Series listen"); wait("Carry on to The War of the Worlds when this one ends"); shot("series-listen")
        ui.onNodeWithText("Series listen").performClick(); wait("Next: The War of the Worlds"); assertTrue(Books.seriesOn("se1")); assertTrue("seriesListen" !in Session.prefs.export().toString())
        ui.onNodeWithText("Series listen").performClick(); assertTrue(!Books.seriesOn("se1"))
    }
    @Test fun artistPage() {
        val old = Encyclopedia.fetch; val looked = Collections.synchronizedList(mutableListOf<String>())
        fun g(i: Int, t: String, k: String, y: Int) = """{"id":"rg$i","title":"$t","primary-type":"$k","secondary-types":[],"first-release-date":"$y-05-01"}"""
        Encyclopedia.fetch = { looked += it; """{"release-group-count":5,"release-groups":[${g(1, "First Record", "Album", 1981)},${g(2, "Second Record", "Album", 1984)},${g(3, "The Lost One", "Album", 1990)},${g(4, "Little EP", "EP", 1982)},${g(5, "Rare Single", "Single", 1983)}]}""" }
        try {
            val nav = Nav().apply { go(Page.ArtistPage("ar1", "Test Artist")) }; signIn(); fullArtist = true; show(nav); wait("Biography"); wait("Artist radio"); wait("2 albums  ·  1 EP  ·  1 single  ·  1981–1985"); shot("artist")
            ui.onNodeWithText("Read more").performClick(); wait("Read less"); ui.onNodeWithText("Read less").performClick()
            val list = ui.onAllNodes(androidx.compose.ui.test.hasScrollToIndexAction())[0]
            list.performScrollToNode(hasText("Little EP")); shot("artist2"); list.performScrollToNode(hasText("Appears on")); list.performScrollToNode(hasText("Another Band")); wait("Big Hits"); shot("artist3")
            assertTrue(looked.isEmpty())
            ui.onNodeWithText("See everything they've released").performScrollTo().performClick(); wait("You have 2 of 3"); wait("The Lost One"); shot("discography")
            assertTrue(looked.all { "artist=mb1" in it }); assertEquals(3, looked.size); ui.onNodeWithText("Singles 1").performClick(); wait("You have 0 of 1")
        } finally { Encyclopedia.fetch = old }
    }
    @Test fun biographyFromWikipedia() {
        val old = Encyclopedia.fetch
        Encyclopedia.fetch = { u -> when {
            "release-group?query" in u && "Album%201%22" in u -> """{"release-groups":[{"title":"Test Album 1","artist-credit":[{"artist":{"id":"wrong","name":"Test Artist Band"}}]}]}"""
            "release-group?query" in u -> """{"release-groups":[{"title":"Another Album","artist-credit":[{"artist":{"id":"wrong","name":"Test Artist"}}]},{"title":"Test Album 2","artist-credit":[{"artist":{"id":"right","name":"Test Artist"}}]}]}"""
            "artist/right" in u -> """{"relations":[{"type":"wikidata","url":{"resource":"https://www.wikidata.org/wiki/Q5"}}]}"""
            "wikidata" in u -> """{"entities":{"Q5":{"sitelinks":{"enwiki":{"title":"Test Artist (band)"}}}}}"""
            else -> """{"query":{"pages":[{"extract":"Found on Wikipedia."}]}}""" } }
        try { signIn(); show(Nav().apply { go(Page.ArtistPage("ar1", "Test Artist")) }); wait("Find a biography"); ui.onNodeWithText("Find a biography").performClick(); wait("Found on Wikipedia."); wait("From Wikipedia (CC BY-SA)") } finally { Encyclopedia.fetch = old }
    }
    @Test fun forgottenMusic() {
        signIn(); oldPlays = true; val m = Music(Session.api!!) { emptySet() }
        val got = kotlinx.coroutines.runBlocking { m.forgotten(20) }; assertEquals(11, got.size); assertTrue(got.none { it.first.id == "o1" }); assertTrue(got.all { it.second.startsWith("Last played ") })
        val radio = kotlinx.coroutines.runBlocking { Session.api!!.albumRadio(Album("al1", "A", "B", null, 0, "", "", 0, 2), listOf(Song("s1", "", "", "", null, 1, 1), Song("s2", "", "", "", null, 1, 2))) }
        assertTrue(radio.first().id in listOf("s1", "s2")); assertEquals(radio.size, radio.map { it.id }.distinct().size); assertTrue(radio.size > 8)
        show(); wait("Forgotten music"); ui.onNodeWithText("Forgotten music").performScrollTo(); shot("forgotten"); ui.onNodeWithText("Forgotten music").performClick(); wait("Old favourites, and songs still waiting for a turn"); shot("forgotten2")
    }
    @Test fun neverPlayedFillsInForForgotten() { signIn(); plays = true; val got = kotlinx.coroutines.runBlocking { oldPlays = false; Music(Session.api!!) { emptySet() }.forgotten(20) }; assertTrue(got.all { it.second == "Not played yet" }) }
    @Test fun playerWithAWaveform() {
        signIn(); Waves.save("s1", Waves.shape(FloatArray(Waves.PARTS) { (0.25f + 0.2f * kotlin.math.sin(it / 9f) + 0.12f * kotlin.math.sin(it * 1.7f)) })!!)
        for (style in listOf("gentle", "lively", "off")) assertTrue(style, runCatching { Session.prefs.artMotion = style }.isSuccess)
        Session.prefs.artMotion = "lively"; fakeSong(); show(Nav().apply { playerOpen = true }); wait("Playing from"); shot("player-wave")
        assertEquals(Waves.PARTS, Waves.saved("s1")!!.size); assertEquals(null, Waves.saved("s2"))
    }
    @Test fun homeScreenWidget() {
        signIn(); val c = ApplicationProvider.getApplicationContext<Application>(); val d = c.resources.displayMetrics.density
        fakeSong(); Session.prefs.savedBook = """{"id":"b0","episode":"","title":"Dracula","author":"Bram Stoker"}"""
        val st = Widget.state(); assertEquals("Test Song 1", st.title); assertTrue(st.playing); assertEquals("Dracula", st.carryOn?.third)
        val art = android.graphics.BitmapFactory.decodeFile(File(this.art[0].parentFile, "mix_disco.jpg").path)
        fun save(b: android.graphics.Bitmap, n: String) = File("build/screens/$n.png").apply { parentFile!!.mkdirs() }.outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        val wave = FloatArray(Waves.PARTS) { i -> (0.35 + 0.3 * Math.sin(i * 0.9) * Math.cos(i * 0.23) + 0.3 * Math.abs(Math.sin(i * 0.11))).toFloat().coerceIn(0.05f, 1f) }
        fun song(t: String = "Midnight Something", a: String = "The Test Band", book: Boolean = false, carry: String? = "Dracula", part: Float = 0.38f, w: FloatArray? = wave) = WidgetSong(t, a, true, book, carry, if (book) null else false, part, if (book) "5h 12m left" else "3:41", w, if (book) null else 84_000)
        val shapes = WidgetSize.entries.map { it.dp }
        /** Every style at every size on one sheet, so they can be looked over together. */
        fun sheet(name: String, s: WidgetSong, pic: android.graphics.Bitmap?, sizes: List<SizeFdp> = shapes, least: Int = 36, look: (WidgetStyle) -> WidgetLook = { WidgetLook(it) }) {
            val g = 14f; val out = android.graphics.Bitmap.createBitmap(((sizes.sumOf { it.w.toDouble() }.toFloat() + g * (sizes.size + 1)) * 1.5f).toInt(), ((sizes.maxOf { it.h } + g) * WidgetStyle.entries.size * 1.5f + 20).toInt(), android.graphics.Bitmap.Config.ARGB_8888); val cv = android.graphics.Canvas(out); cv.drawColor(0xFF5A5470.toInt()); cv.scale(1.5f, 1.5f)
            WidgetStyle.entries.forEachIndexed { row, style -> var x = g; sizes.forEach { z ->
                val f = WidgetArt.draw(c, look(style), s, pic, z.w, z.h, 1_000_000); val y = g + row * (sizes.maxOf { it.h } + g)
                cv.drawBitmap(f.picture, null, android.graphics.RectF(x, y, x + z.w, y + z.h), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)); x += z.w + g
                // Every button is inside the widget, big enough to hit, and none sits on another.
                val play = f.taps.single { it.what == "play" }; assertEquals("Pause", play.says)
                f.taps.forEach { t -> assertTrue("$style $z ${t.what} ${t.at}", t.at.left >= 0 && t.at.top >= 0 && t.at.right <= z.w + 0.5f && t.at.bottom <= z.h + 0.5f && t.at.width() >= least && t.at.height() >= least) }
                for (i in f.taps.indices) for (j in 0 until i) { val r = android.graphics.RectF(f.taps[i].at); assertTrue("$style $z ${f.taps[i].what} over ${f.taps[j].what}", !(r.intersect(f.taps[j].at) && r.width() > 9 && r.height() > 9)) }
            } }
            save(out, name)
        }
        sheet("w-own", song(), art); sheet("w-long", song("A Song With Quite a Long Name That Just Keeps Going (Remastered 2011)", "Somebody Featuring Everybody Else & Friends", carry = "The Hitchhiker's Guide to the Galaxy"), android.graphics.BitmapFactory.decodeFile(File(this.art[0].parentFile, "mix_folk.jpg").path))
        sheet("w-cover", song(book = true, carry = null, part = 0.8f), art) { WidgetLook(it, "cover") }; sheet("w-black", song("Hey", "Bo", w = null, part = 0f), null) { WidgetLook(it, "black", 40, 10, bar = false) }
        sheet("w-odd", song(), art, listOf(SizeFdp(364f, 84f), SizeFdp(150f, 110f), SizeFdp(272f, 188f), SizeFdp(272f, 292f)), least = 25)
        sheet("w-odd2", song(), art, listOf(SizeFdp(640f, 116f), SizeFdp(165f, 230f), SizeFdp(172f, 300f), SizeFdp(318f, 129f), SizeFdp(364f, 262f)), least = 25)
        // Previews for Android's list of widgets.
        listOf("small" to (WidgetSize.Small to WidgetStyle.Record), "wide" to (WidgetSize.Wide to WidgetStyle.Sunset), "large" to (WidgetSize.Large to WidgetStyle.Cover), "full" to (WidgetSize.Full to WidgetStyle.Tile)).forEach { (n, x) -> save(WidgetArt.draw(c, WidgetLook(x.second), song(carry = null), android.graphics.BitmapFactory.decodeFile(File(this.art[0].parentFile, if (n == "full") "mix_electronic.jpg" else if (n == "small") "mix_folk.jpg" else "mix_disco.jpg").path), x.first.dp.w, x.first.dp.h, 400_000).picture, "wp_$n") }

        // The real thing, as Android builds it: the clear buttons end up exactly over the drawn ones.
        for (look in listOf(WidgetLook(WidgetStyle.Mixtape), WidgetLook(WidgetStyle.Wave))) for (z in shapes) {
            val s = song(); val v = Widget.views(c, look, s, art, listOf(z)).apply(c, android.widget.FrameLayout(c)); val face = WidgetArt.draw(c, look, s, art, z.w, z.h, 100_000)
            v.measure(android.view.View.MeasureSpec.makeMeasureSpec((z.w * d).toInt(), android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec((z.h * d).toInt(), android.view.View.MeasureSpec.EXACTLY)); v.layout(0, 0, v.measuredWidth, v.measuredHeight)
            mapOf("prev" to R.id.w_prev, "play" to R.id.w_play, "next" to R.id.w_next, "heart" to R.id.w_heart, "book" to R.id.w_book).forEach { (what, id) ->
                val t = face.taps.firstOrNull { it.what == what }; val b = v.findViewById<android.view.View>(id); val at = b.parent as android.view.View
                if (t == null) assertEquals("$look $what", android.view.View.GONE, at.visibility) else { assertEquals(android.view.View.VISIBLE, at.visibility); assertEquals(t.says, b.contentDescription); assertEquals(t.at.left * d, b.left.toFloat(), 2f); assertEquals(t.at.top * d, b.top.toFloat(), 2f); assertEquals(t.at.right * d, b.right.toFloat(), 3f); assertEquals(t.at.bottom * d, b.bottom.toFloat(), 3f); assertTrue(b.hasOnClickListeners()) }
            }
        }
        // The cassette counts by itself while a song plays, and stands still when it's paused or it's a book.
        for (z in shapes + SizeFdp(318f, 129f)) {
            fun clock(s: WidgetSong) = Widget.views(c, WidgetLook(WidgetStyle.Mixtape), s, art, listOf(z)).apply(c, android.widget.FrameLayout(c)).also { it.measure(android.view.View.MeasureSpec.makeMeasureSpec((z.w * d).toInt(), android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec((z.h * d).toInt(), android.view.View.MeasureSpec.EXACTLY)); it.layout(0, 0, it.measuredWidth, it.measuredHeight) }
            val on = clock(song()); val k = on.findViewById<android.widget.Chronometer>(R.id.w_clock); k.base = k.base
            on.measure(android.view.View.MeasureSpec.makeMeasureSpec(on.width, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(on.height, android.view.View.MeasureSpec.EXACTLY)); on.layout(0, 0, on.width, on.height)
            if (z == WidgetSize.Wide.dp) assertEquals("01:24 / 3:41", k.text.toString())
            assertTrue("$z ${k.text}", k.text.startsWith("01:24")); assertEquals(android.view.View.VISIBLE, (k.parent as android.view.View).visibility); assertTrue("$z fits", k.paint.measureText(k.text.toString()) <= k.width && k.lineCount == 1)
            val out = android.graphics.Bitmap.createBitmap(on.width, on.height, android.graphics.Bitmap.Config.ARGB_8888); on.draw(android.graphics.Canvas(out)); save(out, "w-tape-${z.w.toInt()}x${z.h.toInt()}")
            assertEquals(android.view.View.GONE, (clock(song(book = true)).findViewById<android.view.View>(R.id.w_clock).parent as android.view.View).visibility)
            assertEquals(android.view.View.GONE, (clock(WidgetSong("a", "b", false, false, null, false, 0.3f, "3:41", null, 60_000)).findViewById<android.view.View>(R.id.w_clock).parent as android.view.View).visibility)
        }
        // Two shapes at once, for a phone that turns.
        Widget.views(c, WidgetLook(), song(), art, listOf(shapes[1], SizeFdp(600f, 120f))).apply(c, android.widget.FrameLayout(c))
        // Nothing running: it shows what was on last. Nothing ever played: it just opens the app.
        Player.hasMedia = false; Session.prefs.lastWasBook = true; assertEquals("Dracula", Widget.state().title); assertTrue(Widget.state().book); Session.prefs.lastWasBook = false; Session.prefs.savedBook = ""
        val none = Widget.words(); WidgetStyle.entries.forEach { st -> shapes.forEach { z -> assertTrue("$st", WidgetArt.draw(c, WidgetLook(st), none, null, z.w, z.h, 100_000).taps.isEmpty()) } }
        // Each widget keeps its own look, and none of them goes in a backup.
        val p = Session.prefs; p.widgetLook = WidgetLook(WidgetStyle.Tile); assertEquals(WidgetStyle.Tile, p.widget(7).style); p.setWidget(7, WidgetLook(WidgetStyle.Ticket, "cover", 30, 12, false, false)); p.widgetLook = WidgetLook(WidgetStyle.Wave)
        assertEquals(WidgetLook(WidgetStyle.Ticket, "cover", 30, 12, false, false), p.widget(7)); assertTrue("widget:7" !in backupText()); p.dropWidget(7); assertEquals(WidgetStyle.Wave, p.widget(7).style); p.dropWidget(7); assertEquals(WidgetLook(), WidgetLook.of("rubbish"))
    }
    /** A real widget from being added to being taken away, and the page Android opens to change it. */
    @Test fun widgetAddedChangedAndRemoved() {
        signIn(); fakeSong(); val c = ApplicationProvider.getApplicationContext<Application>(); val m = shadowOf(android.appwidget.AppWidgetManager.getInstance(c))
        Session.prefs.widgetLook = WidgetLook(WidgetStyle.Sunset)
        val id = m.createWidget(WidgetFull::class.java, R.layout.widget); assertEquals(listOf(id), Widget.ids(c)); assertEquals(WidgetStyle.Sunset, Session.prefs.widget(id).style)
        var drawn = false; Widget.redraw(c) { drawn = true }; until("widget drawn") { drawn }
        assertTrue((m.getViewFor(id).findViewById<android.widget.ImageView>(R.id.w_face).drawable as android.graphics.drawable.BitmapDrawable).bitmap.width > 100)
        val i = android.content.Intent(c, WidgetSetup::class.java).putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        val open = org.robolectric.Robolectric.buildActivity(WidgetSetup::class.java, i).setup(); assertTrue(!open.get().isFinishing); open.pause().stop().destroy()
        // Asked about a widget that isn't one of ours, it closes.
        assertTrue(org.robolectric.Robolectric.buildActivity(WidgetSetup::class.java, android.content.Intent(i).putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID, 999)).create().get().isFinishing)
        Session.prefs.widgetLook = WidgetLook(WidgetStyle.Wave); WidgetFull().onDeleted(c, intArrayOf(id)); assertEquals(WidgetStyle.Wave, Session.prefs.widget(id).style)
    }
    private fun withMuse() { muse = true; Session.prefs.apply { museServer = url(); museToken = "good" }; Muse.forget(); Muse.version++ }
    @org.junit.After fun forgetMuse() { Session.prefs.apply { museServer = ""; museAway = ""; museToken = "" }; Muse.forget(); Muse.version++; Trip.from = null; Trip.to = null; Trip.mood = null; Trip.plan = null; Trip.error = null }

    @Test fun connectsToAudioMuse() {
        signIn(); muse = true; show(Nav().apply { go(Page.Discovery) }); wait("Connect"); shot("muse-settings")
        ui.onNodeWithText("AudioMuse address").performScrollTo().performTextInput(url()); ui.onNodeWithText("API token").performScrollTo().performTextInput("bad"); ui.onNodeWithText("Connect").performScrollTo().performClick()
        wait("AudioMuse didn't accept the API token"); assertEquals("", Session.prefs.museServer)
        ui.onNodeWithText("API token").performScrollTo().performTextReplacement("good"); ui.onNodeWithText("Connect").performScrollTo().performClick(); wait("Disconnect"); wait("Connected · AudioMuse 3.9.0 · 128,869 songs ready"); shot("muse-connected")
        assertEquals("good", Session.prefs.museToken); assertTrue("museToken" !in backupText() && url() !in backupText())
    }
    @Test fun findsMusicFromADescription() {
        signIn(); val n = Nav().apply { describe = true; tab(Tab.Search) }; show(n); wait("Connect AudioMuse"); shot("describe-needs")
        withMuse(); wait("Rainy day piano"); shot("describe-ideas"); ui.onNodeWithText("Rainy day piano").performClick(); wait("Paper Lanterns"); shot("describe")
        // One of the four has gone from the library since, so three are shown, with their covers and lengths from Navidrome.
        assertTrue(ui.onAllNodes(hasText("Gone")).fetchSemanticsNodes().isEmpty()); assertTrue(sent.any { "/api/clap/search application/json {" in it && "Rainy day piano" in it })
        ui.onNodeWithText("Save").performClick(); until("saved") { asked.any { "/rest/createPlaylist" in it && "songId=m4" in it } }
    }
    @Test fun descriptionBeforeItsReady() { signIn(); withMuse(); museEmpty = true; show(Nav().apply { describe = true; tab(Tab.Search) }); wait("Rainy day piano"); ui.onNodeWithText("Rainy day piano").performClick(); wait("AudioMuse hasn't listened to enough of your music yet. Try again when its analysis has got further.") }
    @Test fun plansAJourney() {
        signIn(); withMuse(); fakeSong(); show(Nav().apply { go(Page.Journey) }); wait("Plan the journey"); wait("Test Song 1"); shot("journey")
        ui.onNodeWithText("Mellow").performClick(); ui.onNodeWithText("Plan the journey").performClick(); wait("Rain on Glass"); shot("journey-plan")
        assertTrue(asked.any { "/api/find_path?start_song_id=s1&end_mood=relaxed&max_steps=20&path_fix_size=true" in it }); assertEquals("Test Song 1", Trip.plan!!.first().title); assertEquals("Test Song 1 to mellow", Trip.name)
        // To a song instead of a mood.
        ui.onNodeWithText("Mellow music").performClick(); wait("End with"); ui.onNodeWithText("Search songs").performTextInput("test"); wait("Test Song 5"); ui.onAllNodes(hasText("Test Song 5"))[0].performClick(); until("picked") { Trip.to?.id == "s5" }; assertEquals(null, Trip.mood); assertEquals(null, Trip.plan)
        ui.onNodeWithText("Plan the journey").performClick(); until("planned") { Trip.plan != null }; assertEquals("s5", Trip.plan!!.last().id)
    }
    @Test fun soundAlikesComeFromAudioMuse() {
        signIn(); withMuse(); val s = Song("s1", "Test Song 1", "Test Artist", "", null, 200, 1)
        val l = kotlinx.coroutines.runBlocking { Session.api!!.songRadio(s, 20) }; assertEquals(listOf("s1", "m1", "m2", "m4"), l.take(4).map { it.id }); assertTrue(asked.none { "getSimilarSongs" in it })
        // Not ready yet: back to the way it was done before.
        museEmpty = true; val b = kotlinx.coroutines.runBlocking { Session.api!!.songRadio(s, 20) }; assertTrue(asked.any { "getSimilarSongs" in it }); assertTrue(b.size > 5)
    }
    @Test @Config(qualifiers = "w915dp-h412dp-land-xhdpi") fun onItsSide() { signIn(); fakeSong(); val n = Nav(); show(n); wait("Your mixes"); shot("land-home"); n.playerOpen = true; ui.waitForIdle(); shot("land-player"); ui.onNode(androidx.compose.ui.test.hasContentDescription("Queue")).assertExists() }
    @Test @Config(qualifiers = "w1280dp-h800dp-land-hdpi") fun onATablet() { signIn(); fakeSong(); val n = Nav(); show(n); wait("Your mixes"); shot("tablet-home"); n.playerOpen = true; ui.waitForIdle(); shot("tablet-player") }
    @Test fun holdingAnAlbumOpensItsMenu() {
        signIn(); albumMenu = null; val n = Nav().apply { go(Page.Albums("Recently added", "newest")) }; show(n); wait("Test Album 3")
        fun hold() { ui.onNodeWithText("Test Album 3").performTouchInput { down(center); advanceEventTime(900); up() }; wait("Add to queue") }
        hold(); until("songs known") { pageCache["album:al3"] != null }; repeat(8) { Thread.sleep(120); ui.waitForIdle() }; ui.onAllNodes(androidx.compose.ui.test.isRoot())[1].captureRoboImage("build/screens/album-menu.png")
        for (t in listOf("Play", "Shuffle", "Play next", "Add to playlist", "Add to favourite albums", "Download", "Start album radio", "Go to artist")) assertTrue(t, ui.onAllNodes(hasText(t)).fetchSemanticsNodes().isNotEmpty())
        // All nine songs go in the playlist, not just one.
        ui.onNodeWithText("Add to playlist").performClick(); wait("New playlist"); wait("Test Playlist"); ui.onNodeWithText("Test Playlist").performClick(); until("added") { asked.any { "/rest/updatePlaylist" in it && "playlistId=p1" in it && (1..9).all { i -> "songIdToAdd=s$i" in it } } }; assertEquals(null, albumMenu)
        hold(); ui.onNodeWithText("Add to favourite albums").performScrollTo().performClick(); until("favourite") { asked.any { "/rest/star" in it && "albumId=al3" in it } }
        hold(); ui.onNodeWithText("Go to artist").performScrollTo().performClick(); until("artist") { n.pages.lastOrNull() == Page.ArtistPage("ar3", "Test Artist 3") }
    }
    @Test fun widgetsPage() {
        signIn(); fakeSong(); show(Nav().apply { go(Page.Widgets) }); wait("Add a new one"); wait("Mixtape"); shot("widgets")
        ui.onNodeWithText("Mixtape").performClick(); until("style kept") { Session.prefs.widgetLook.style == WidgetStyle.Mixtape }; ui.onNodeWithText("4 × 4").performClick(); shot("widgets2"); ui.onNodeWithText("Add to home screen").performScrollTo(); shot("widgets3")
    }
    @Test fun ratingsCanBeSwitchedOff() { signIn(); Session.prefs.bookRatings = false; show(Nav().apply { go(Page.BookPage("b0", "Dracula")) }); wait("Carry on"); wait("BY"); assertTrue(asked.none { "/api/search/books" in it }) }
    @Test fun tappingAnAuthor() { signIn(); show(Nav().apply { go(Page.BookPage("b0", "Dracula")) }); wait("BY"); ui.onNodeWithText("Bram Stoker").performScrollTo().performClick(); wait("Treasure Island"); assertTrue(asked.any { "filter=authors." in it }) }
    @Test fun importAPlaylist() {
        val old = PlaylistReader.fetch; val oldPicture = PlaylistReader.fetchPicture; PlaylistReader.fetchPicture = { byteArrayOf(1, 2, 3) to "image/jpeg" }
        val rows = listOf("Test Song 1" to 181, "Test Song 2 (Live)" to 182, "Not Here At All" to 200).joinToString(",") { (t, d) -> """{"title":"$t","subtitle":"Test Artist","duration":${d * 1000},"entityType":"track"}""" }
        PlaylistReader.fetch = { it to """<script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"state":{"data":{"entity":{"name":"Road Trip","coverArt":{"sources":[{"url":"https://img.example/cover"}]},"trackList":[$rows]}}}}}}</script>""" }
        try {
            val nav = Nav().apply { tab(Tab.Library) }; signIn(); show(nav); wait("Import"); shot("import-button"); ui.onNodeWithText("Import").performClick()
            wait("Choose a file"); shot("import"); ui.onNodeWithText("Playlist link").performTextInput("https://open.spotify.com/playlist/abc"); ui.onNodeWithText("Find my songs").performClick()
            wait("1 found · 1 to check · 1 you don't have"); wait("Not Here At All"); shot("import-review"); assertEquals(listOf("s1"), Importer.songs.map { it.id })
            ui.onNode(androidx.compose.ui.test.hasContentDescription("Use Test Song 2")).performScrollTo().performClick(); wait("Save as a playlist (2 songs)"); assertEquals("Road Trip", Importer.name)
            ui.onNodeWithText("Save as a playlist (2 songs)").performScrollTo().performClick()
            wait("Playlist saved"); assertTrue(asked.any { "/rest/createPlaylist" in it && "name=Road" in it && "songId=s1&songId=s2" in it }); assertTrue("/api/playlist/p9/image" in asked)
            assertEquals(null, Importer.picks); assertEquals(null, Importer.working); assertEquals(listOf(Page.PlaylistPage("p9", "Road Trip")), nav.pages.toList()); assertEquals(Tab.Library, nav.tab)
        } finally { PlaylistReader.fetch = old; PlaylistReader.fetchPicture = oldPicture; Importer.reset() }
    }
    @Test fun importWithoutThePictureAndIntoAPlaylist() {
        val old = PlaylistReader.fetchPicture; PlaylistReader.fetchPicture = { null }
        try {
            signIn(); show(Nav().apply { go(Page.Import) }); wait("Choose a file")
            fun list() = Importer.start("Reading…") { SongList("Mix", (1..3).map { Wanted("Test Song $it", "Test Artist", 180 + it) }, picture = "https://img.example/x") }
            ui.runOnUiThread { list() }; wait("Save as a playlist (3 songs)"); shot("import-picture"); ui.onNodeWithText("Save as a playlist (3 songs)").performScrollTo().performClick()
            wait("Playlist saved, but without the picture. That needs Navidrome 0.61 or newer."); assertTrue("/api/playlist/p9/image" !in asked)
            // Songs already in the playlist aren't added twice.
            ui.runOnUiThread { list(); Importer.let { } }; ui.waitUntil(30_000) { ui.onRoot().fetchSemanticsNode(); Importer.picks != null }
            ui.runOnUiThread { Importer.addTo(Playlist("p1", "Test Playlist", 1, 100, null, ""), Nav()) }; wait("Added to Test Playlist")
            asked.single { "/rest/updatePlaylist" in it }.let { assertTrue(it, "songIdToAdd=s1&songIdToAdd=s3" in it && "=s2" !in it) }
        } finally { PlaylistReader.fetchPicture = old; Importer.reset() }
    }
    @Test fun importSaysWhatWentWrong() { signIn(); show(Nav().apply { go(Page.Import) }); wait("Choose a file"); ui.onNodeWithText("Playlist link").performTextInput("https://example.com/x"); ui.onNodeWithText("Find my songs").performClick(); wait("Links from example.com can't be read yet. Save the playlist as a CSV or M3U file and choose that instead."); Importer.reset() }
    @Test fun lettersInAllBooks() {
        signIn(); manyBooks = true; show(Nav().apply { switch(true); tab(Tab.Library) }); wait("A Book 1"); shot("all-books")
        fun letter(c: String) = ui.onNode(androidx.compose.ui.test.hasContentDescription("Jump to $c"))
        letter("M").performTouchInput { down(center); up() }; ui.waitForIdle(); wait("M Book 501"); shot("all-books-m")
        // Past the first thousand.
        letter("Y").performTouchInput { down(center); up() }; ui.waitForIdle(); wait("Y Book 1000"); letter("Z").performTouchInput { down(center); up() }; ui.waitForIdle(); wait("Y Book 1040")
    }
    @Config(qualifiers = "w360dp-h1100dp-xxhdpi") @Test fun genreCovers() { MixArt.init(androidx.test.core.app.ApplicationProvider.getApplicationContext()); signIn(); everyGenre = true; show(Nav().apply { tab(Tab.Library); libraryTab.intValue = 3 }); wait("Gospel"); repeat(6) { Thread.sleep(150); ui.waitForIdle() }; shot("genres") }
    @Config(qualifiers = "w360dp-h1400dp-xxhdpi") @Test fun homeMixCovers() { MixArt.init(androidx.test.core.app.ApplicationProvider.getApplicationContext()); signIn(); everyGenre = true; show(); wait("Rock mix"); repeat(6) { Thread.sleep(150); ui.waitForIdle() }; shot("home-mixes") }
    @Config(qualifiers = "w360dp-h792dp-xxhdpi") @Test fun topFive() {
        signIn(); plays = true; show(); wait("Loved Song 1"); wait("269 plays"); ui.onNodeWithText("269 plays").performScrollTo(); ui.onNodeWithText("Loved Song 3").performScrollTo(); shot("top-songs")
        ui.onNodeWithText("53 plays").assertExists(); ui.onNodeWithText("1 play").assertExists()
        ui.onNodeWithText("176 plays").performScrollTo(); shot("top-albums"); assertTrue(ui.onAllNodesWithText("0 plays").fetchSemanticsNodes().isEmpty())
        assertTrue(asked.any { it.startsWith("/api/song?") && "_sort=playCount&_order=DESC" in it && "library_id" !in it })
        ui.onNodeWithText("269 plays").performScrollTo().performClick(); wait("1.  Test Song 1")
    }
    @Test fun topFiveOfOneLibrary() {
        signIn(); plays = true; show(); wait("Celtic"); ui.onNodeWithText("Celtic").performClick(); wait("Picked Song 1"); assertTrue(asked.any { it.startsWith("/api/song?") && it.endsWith("&library_id=1") }); Session.prefs.libraries = emptySet()
    }
    @Test fun searchFindsTheExactSong() {
        signIn(); crowded = true; show(Nav().apply { tab(Tab.Search) }); wait("Search"); ui.onNodeWithText("Songs, albums and artists").performTextInput("in the fire"); wait("In the Fire"); shot("search-exact")
        assertTrue(ui.onNodeWithText("In the Fire").fetchSemanticsNode().boundsInRoot.top < ui.onNodeWithText("Fire in the Booth 1").fetchSemanticsNode().boundsInRoot.top)
    }
    @Test fun importFindsWhatSearchCannot() {
        signIn(); crowded = true; lostIndex = true; val api = Session.api!!; val shelf = ArtistShelf(api)
        fun find(t: String, a: String) = kotlinx.coroutines.runBlocking { SongMatch.find(api, Wanted(t, a, 424), shelf) }
        assertEquals("dave" to Sure.Yes, find("In The Fire (feat. Fredo)", "Dave, Fredo").single().let { it.first.id to it.second }); assertTrue(find("Hangman", "Dave").isEmpty())
        assertEquals(1, asked.count { "/rest/getArtists" in it }); assertEquals(1, asked.count { "/rest/getAlbum?" in it })
    }
    @Test fun importLearnsAnotherName() {
        signIn(); twoNames = true; show(Nav().apply { go(Page.Import) }); wait("Find my songs")
        // The first two are found under a similar name; the third only turns up when asked for under that name.
        Importer.start("Reading") { SongList("Live", listOf(Wanted("Alpha", "Flowdan Smith", 101), Wanted("Bravo", "Flowdan Smith", 102), Wanted("System", "Flowdan Smith", 103), Wanted("Psycho", "Flowdan Smith", 104))) }
        wait("4 found"); assertEquals(listOf("Flowdan", "Flowdan", "Flowdan feat. Guest", "Flowdan"), Importer.songs.map { it.artist }); Importer.reset()
    }
    @Test fun topFiveJoinsAnOldLayout() {
        val p = Session.prefs; val old = listOf(RowSpec("a", Source(Kind.Newest), name = "Just in"), RowSpec("b", Source(Kind.Random), on = false))
        p.musicRows = Layout.encode(old); p.layoutVersion = 2; Layout.load()
        assertEquals(listOf(Kind.ForYou, Kind.MusicYear).map { RowSpec(it.name, Source(it)) } + old + listOf(Kind.TopSongs, Kind.TopAlbums, Kind.Forgotten, Kind.Discover).map { RowSpec(it.name, Source(it)) }, Layout.music)
        Layout.save(false, old); Layout.load(); assertEquals(old, Layout.music)
    }
    @Test fun ownMixCovers() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>(); val dir = java.io.File(app.filesDir, "covers").apply { mkdirs() }
        listOf("rock", "punk", "rnb", "folk", "grunge", "hires").forEach { java.io.File(dir, "$it.jpg").writeText("x") }
        try {
            MixArt.init(app); fun own(g: String) = (MixArt.forGenre(g) as? java.io.File)?.name
            assertEquals("rock.jpg", own("Hard Rock")); assertEquals("punk.jpg", own("Punk Rock")); assertEquals("rnb.jpg", own("R&B")); assertEquals("folk.jpg", own("Indie Folk"))
            listOf("Hi Res", "Hi-Res", "HiRes", "Hi-Res Audio").forEach { assertEquals(it, "hires.jpg", own(it)) }
            assertEquals("grunge.jpg", own("Grunge")); assertEquals("grunge.jpg", own("Grunge Rock")); assertEquals(R.drawable.mix_punk, MixArt.forGenre("Emo")); assertEquals(R.drawable.mix_soul, MixArt.forGenre("Motown")); assertEquals(R.drawable.mix_folk, MixArt.forGenre("Acoustic")); assertEquals(R.drawable.mix_jazz, MixArt.forGenre("Jazz"))
        } finally { dir.deleteRecursively(); MixArt.init(app) }
    }
    /** The width of a OnePlus 12. */
    @Config(qualifiers = "w360dp-h792dp-xxhdpi") @Test fun bookLibraryViews() {
        signIn(); manyBooks = true; show(Nav().apply { switch(true); tab(Tab.Library) }); wait("A Book 1"); shot("books-start")
        fun left(t: String) = ui.onNodeWithText(t).fetchSemanticsNode().boundsInRoot
        assertEquals(left("A Book 1").top, left("A Book 3").top); assertTrue(left("A Book 4").top > left("A Book 3").top)
        ui.onNodeWithText("3 across ▾").performClick(); wait("Covers across"); ui.onNodeWithText("5").performClick(); wait("5 across ▾"); shot("books-5")
        assertEquals(left("A Book 1").top, left("A Book 5").top); assertTrue(left("A Book 6").top > left("A Book 5").top)
        ui.onNodeWithText("Title, A to Z ▾").performClick(); wait("Latest added"); repeat(6) { Thread.sleep(150); ui.waitForIdle() }; ui.onAllNodes(androidx.compose.ui.test.isRoot())[1].captureRoboImage("build/screens/books-order.png")
        ui.onNodeWithText("Latest added").performClick(); wait("Latest added ▾"); wait("R Book 722"); assertEquals("Added", Session.prefs.bookOrder); shot("books-latest")
        assertTrue(ui.onAllNodes(androidx.compose.ui.test.hasContentDescription("Jump to M")).fetchSemanticsNodes().isEmpty())
        ui.onNodeWithText("5 across ▾").performClick(); wait("Covers across"); ui.onNodeWithText("3").performClick(); wait("3 across ▾"); shot("books-3")
        ui.onNodeWithText("Latest added ▾").performClick(); wait("Author, A to Z"); ui.onNodeWithText("Author, A to Z").performClick(); wait("Author, A to Z ▾")
    }
    @Config(qualifiers = "w360dp-h792dp-xxhdpi") @Test fun collapseSeries() {
        signIn(); manyBooks = true; shelfSeries = true; show(Nav().apply { switch(true); tab(Tab.Library) }); wait("A Book 1")
        ui.onNodeWithText("Collapse series").performClick(); wait("A Big Saga"); shot("books-collapsed"); assertTrue(Session.prefs.collapseSeries)
        ui.onNodeWithContentDescription("12 books", useUnmergedTree = true).assertExists(); ui.onNodeWithContentDescription("3 books", useUnmergedTree = true).assertExists()
        assertTrue(ui.onAllNodesWithText("A Book 1").fetchSemanticsNodes().isEmpty()); wait("A Book 13")
        Layout.bookColumns = 5; ui.waitForIdle(); shot("books-collapsed-5")
        ui.onNodeWithText("A Blue Trilogy").performClick(); wait("Volume 2"); shot("series-open")
    }
    @Config(qualifiers = "w360dp-h792dp-xxhdpi") @Test fun narrowPhoneGrids() { signIn(); show(Nav().apply { tab(Tab.Library); libraryTab.intValue = 1 }); wait("Test Album 1"); fun top(t: String) = ui.onNodeWithText(t).fetchSemanticsNode().boundsInRoot.top
        assertEquals(top("Test Album 1"), top("Test Album 2")); assertTrue(top("Test Album 3") > top("Test Album 2")); Layout.columns = 3; ui.waitForIdle(); assertEquals(top("Test Album 1"), top("Test Album 3")) }
    @Test fun authorsPage() {
        signIn(); show(Nav().apply { switch(true) }); wait("Bookmarks"); assertTrue(ui.onAllNodes(hasText("Podcasts")).fetchSemanticsNodes().isEmpty())
        ui.onNodeWithText("Authors").performScrollTo().performClick(); wait("Ann Zed0"); shot("authors")
        fun letter(c: String) = ui.onNode(androidx.compose.ui.test.hasContentDescription("Jump to $c"))
        letter("T").performTouchInput { down(center); up() }; ui.waitForIdle(); wait("Tnn Ged19")
        ui.onNodeWithText("Surname").performClick(); wait("Znn Aed25"); assertTrue(Session.prefs.authorsBySurname); shot("authors-surname")
        ui.onNodeWithText("Znn Aed25").performClick(); ui.waitUntil(10_000) { asked.any { "filter=authors." in it } }
    }
    @Test fun lettersInSeries() {
        signIn(); show(Nav().apply { switch(true); go(Page.SeriesList(BookLibrary("l1", "Books", false))) }); wait("A Test Series 1"); shot("series-top")
        fun letter(c: String) = ui.onNode(androidx.compose.ui.test.hasContentDescription("Jump to $c"))
        letter("M").performTouchInput { down(center); up() }; ui.waitForIdle(); wait("M Test Series 160")
        // Nothing starts with Z, so it goes to the end, past the first 300.
        letter("Z").performTouchInput { down(center); up() }; ui.waitForIdle(); wait("Y Test Series 330")
        letter("P").performTouchInput { down(center); moveBy(androidx.compose.ui.geometry.Offset(0f, 2f)) }; ui.waitForIdle(); ui.onRoot().captureRoboImage("build/screens/series-letter.png")
        letter("P").performTouchInput { up() }; shot("series-p"); assertTrue(asked.any { "/series?" in it && "page=1" in it })
    }
    @Test fun library() { signIn(); show(Nav().apply { tab(Tab.Library); libraryTab.intValue = 1 }); wait("Test Album 1"); shot("library") }
    @Test fun themes() { signIn(); show(Nav().apply { go(Page.Themes) }); wait("Neon glow"); shot("themes") }
    @Test fun lightTheme() { signIn(); Session.prefs.theme = "Light"; Look.load(); show(); wait("Your mixes"); shot("home-light") }
    @Test fun bhoysTheme() { signIn(); Session.prefs.theme = "Bhoys"; Look.load(); fakeSong(); show(); wait("Your mixes"); shot("home-bhoys") }
    @Test fun settings() { signIn(); show(Nav().apply { go(Page.Settings) }); wait("Downloads & storage"); shot("settings") }
    @Test fun updates() { signIn(); show(Nav().apply { go(Page.Updates) }); wait("Update automatically"); shot("updates") }
    @Test fun player() { signIn(); fakeSong(); show(Nav().apply { playerOpen = true }); wait("Playing from"); shot("player") }
    @Test fun offline() { signIn(); server.shutdown(); show(); wait("Try again"); shot("offline") }

    @Test fun layoutPage() { signIn(); show(Nav().apply { go(Page.Rows) }); wait("Add a row"); shot("layout") }
    @Test fun ownRows() {
        signIn()
        Layout.save(false, listOf(RowSpec("a", Source(Kind.Artist, "ar1", "Test Artist"), name = "My artist"), RowSpec("g", Source(Kind.Genre, "Rock", "Rock")), RowSpec("off", Source(Kind.Newest), on = false), RowSpec("s", Source(Kind.Shortcuts))))
        Session.prefs.shortcutsShow = "own"
        Layout.saveTiles(listOf(Source(Kind.GenreMix, "Metal", "Metal"), Source(Kind.Decade, "1980", "1980s")))
        Layout.load()
        show(); wait("My artist"); wait("Metal mix"); shot("home-own")
        assertTrue(asked.any { "getArtist?" in it && "id=ar1" in it }); assertTrue(asked.any { "type=byGenre" in it && "genre=Rock" in it })
        assertTrue(ui.onAllNodes(hasText("Latest releases")).fetchSemanticsNodes().isEmpty())
    }
    @Test fun lastPlayedTiles() {
        signIn()
        fun s(i: Int, t: String, al: String) = Song("x$i", t, "Test Artist $i", "Album of $t", "al-$i", 200, 1, albumId = al)
        Recents.add(s(4, "Whole Record", "q4"), true); Recents.add(s(2, "One-off Song", "q2"), false)
        show(); wait("One-off Song"); wait("Album of Whole Record"); wait("Test Album 1"); shot("home-recent")
        assertTrue(ui.onAllNodes(hasText("Favourite songs")).fetchSemanticsNodes().isEmpty())
        ui.onNodeWithText("Album of Whole Record").performClick(); ui.waitForIdle()
        assertTrue(ui.onAllNodes(hasText("One-off Song")).fetchSemanticsNodes().isEmpty())
    }
    @Test fun addRowForAnArtist() {
        signIn(); val before = Layout.music.size
        show(Nav().apply { go(Page.Rows) }); wait("Add a row")
        ui.onNodeWithText("Add a row").performScrollTo().performClick(); wait("Choose…")
        ui.onNodeWithText("Artist").performClick(); wait("Which artist?"); wait("Test Artist")
        ui.onNodeWithText("Test Artist").performClick(); ui.waitForIdle()
        assertEquals(before + 1, Layout.music.size); assertEquals("ar1", Layout.music.last().source.arg)
        Layout.load(); assertEquals("Test Artist", Layout.music.last().title)
    }
    @Test fun audioPage() { signIn(); show(Nav().apply { go(Page.Audio) }); wait("Bass"); shot("audio") }
    @Test fun equaliserPage() { signIn(); show(Nav().apply { go(Page.Equaliser) }); wait("Rock"); ui.onNodeWithText("Rock").performScrollTo().performClick(); ui.waitForIdle(); assertEquals("Rock", Session.prefs.eqPreset); assertTrue(Session.prefs.eqOn); shot("equaliser") }
    @Test fun playbackPage() { signIn(); show(Nav().apply { go(Page.Playing) }); wait("Tapping a song"); shot("playback") }
    @Test fun accountsPage() { signIn(); show(Nav().apply { go(Page.Accounts) }); wait("Connected · Navidrome 0.54.3"); shot("accounts") }
    @Test fun wrongNewAccountIsNotSaved() {
        signIn(); show(Nav().apply { go(Page.MusicAccount) }); wait("Save")
        ui.onNodeWithText("Username").performTextReplacement("bad"); ui.onNodeWithText("Save").performScrollTo().performClick()
        wait("Wrong username or password"); assertEquals("test", Session.prefs.user)
    }
    @Test fun storagePage() { signIn(); show(Nav().apply { go(Page.Storage) }); wait("Offline mode"); shot("storage") }
    @Test fun aboutPage() { signIn(); show(Nav().apply { go(Page.About) }); wait("Copy technical info"); shot("about") }
    @Test fun backupLeavesOutLoginsAndRestores() {
        signIn(); Session.prefs.theme = "Bhoys"; Session.prefs.bass = 4; Layout.save(false, listOf(RowSpec("x", Source(Kind.Decade, "1990", "1990s"))))
        val t = backupText()
        assertTrue(listOf("127.0.0.1", "\"pw\"", "s:pw", "s:tok", "s:test").none { it in t })
        Session.prefs.theme = "Dark"; Session.prefs.bass = 0; Layout.save(false, Layout.musicDefault())
        assertTrue(restoreText(t) > 0); Layout.load()
        assertEquals("Bhoys", Session.prefs.theme); assertEquals(4, Session.prefs.bass); assertEquals("1990", Layout.music.single().source.arg); assertEquals("test", Session.prefs.user)
    }

    private fun fakeSong() {
        val a = Session.api!!
        Player.hasMedia = true; Player.title = "Test Song 1"; Player.artist = "Test Artist"; Player.artUri = a.coverUrl("al-1", 800)
        Player.isPlaying = true; Player.duration = 348_000; Player.position = 147_000
        Player.current = Song("s1", "Test Song 1", "Test Artist", "Test Album 1", "al-1", 348, 1, suffix = "flac", bitRate = 900)
    }

    /** Waits while letting the screen and its background jobs carry on, and says what was going on if it never happens. */
    private fun until(what: String, ok: () -> Boolean) {
        repeat(300) { ui.waitForIdle(); if (ok()) return; Thread.sleep(100) }
        ui.onRoot().captureRoboImage("build/screens/failed.png")
        throw AssertionError("Never happened: $what. Message: ${Player.toast}. Sent: $sent. Asked: ${asked.takeLast(8)}. Problems: ${org.robolectric.shadows.ShadowLog.getLogsForTag("Matazonic").map { it.msg + " " + it.throwable }}")
    }
    @Test fun smartPlaylistNew() {
        signIn(); smartLists = true; show(Nav().apply { tab(Tab.Library) }); wait("Smart · fills itself"); shot("smart-library")
        ui.onNodeWithText("Smart").performClick(); wait("Start from an idea"); shot("smart-new")
        ui.onNodeWithText("Forgotten favourites").performClick(); wait("Favourites · Not played for 6 months"); ui.onNodeWithText("Added in the last").performScrollTo(); shot("smart-new2")
        ui.onNodeWithText("Create").performClick(); until("playlist made") { sent.any { it.startsWith("POST /api/playlist ") } && asked.any { "/rest/getPlaylist?" in it && "id=new1" in it } }
        // With anything after "application/json" the server would make an empty playlist instead.
        val s = sent.first { it.startsWith("POST /api/playlist ") }; assertTrue(s, s.startsWith("POST /api/playlist application/json {")); val o = org.json.JSONObject(s.substringAfter("json "))
        assertEquals("Forgotten favourites", o.getString("name")); assertEquals(SmartRules(loved = true, rested = 180), SmartRules.of(o.getJSONObject("rules")))
    }
    @Test fun smartPlaylistEdit() {
        signIn(); smartLists = true; show(Nav().apply { tab(Tab.Library); go(Page.PlaylistPage("p1", "Test Playlist")) }); wait("Test Song 2"); until("rules known") { pageCache["smart"] != null }
        ui.onNode(androidx.compose.ui.test.hasContentDescription("Playlist options")).performClick(); wait("Edit the rules"); ui.onNodeWithText("Edit the rules").performClick(); wait("Rock or Metal · Favourites · Not played for 6 months"); shot("smart-edit")
        ui.onNodeWithText("Save").performClick(); until("rules saved") { sent.any { it.startsWith("PUT /api/playlist/p1") } }
        val o = org.json.JSONObject(sent.first { it.startsWith("PUT") }.substringAfter("json ")); assertEquals("keep me", o.getString("comment")); assertTrue(o.getBoolean("public"))
    }
    @Test fun smartDownloadsPage() { signIn(); show(Nav().apply { go(Page.KeepSettings) }); wait("Favourite songs"); shot("keep"); assertEquals(false, Keep.on) }
    @Test fun yearInMusic() {
        signIn(); yearOfMusic = true; val y = java.time.LocalDate.now().year; val nav = Nav().apply { musicReview = y }
        show(nav); wait("Next"); shot("music1"); var n = 1
        while (ui.onAllNodes(hasText("Next")).fetchSemanticsNodes().isNotEmpty()) { ui.onNodeWithText("Next").performClick(); ui.waitForIdle(); n++; shot("music$n") }
        assertEquals(8, n); wait("Share"); wait("Play top 50"); ui.onNodeWithText("Save as list").performClick(); until("list saved") { asked.any { "/rest/createPlaylist" in it && "songId=y0" in it } }
        // It's been written down, so January can't spoil it.
        assertEquals(120, Years.counts(y)!!["y0"]); Years.forget()
    }
    @Test fun carryOnCard() {
        signIn(); Handoff.found = SharedQueue(listOf(Song("a", "Test Song", "Test Artist", "", "al-1", 200, 1)), 0, 83_000, "Matazonic", "x")
        try { show(); wait("Carry on from your TV"); wait("Your mixes"); shot("home-carry-on"); ui.onNode(androidx.compose.ui.test.hasContentDescription("No thanks")).performClick(); ui.waitForIdle(); assertEquals("x", Session.prefs.handoffNo); assertEquals(null, Handoff.found) } finally { Handoff.found = null }
    }
    @Test fun olderMusicLayoutGainsTheYearOnce() {
        val p = Session.prefs; p.musicRows = Layout.encode(Layout.musicDefault().filter { it.source.kind != Kind.MusicYear }); p.layoutVersion = 4; Layout.load(); assertTrue(Layout.music.indexOfFirst { it.source.kind == Kind.MusicYear } in 1..2)
        Layout.save(false, Layout.music.filter { it.source.kind != Kind.MusicYear }); Layout.load(); assertTrue(Layout.music.none { it.source.kind == Kind.MusicYear })
    }
    @Test fun smartRulesGoThereAndBack() {
        val all = SmartRules(listOf("Rock", "R&B"), "Queen", 1990, 1999, true, 4, 3, 180, 365, 30, true, listOf("1", "5"), "-playcount", 50)
        assertEquals(all, SmartRules.of(org.json.JSONObject(all.toJson().toString())))
        assertEquals(SmartRules(), SmartRules.of(SmartRules().toJson())); Smart.ideas.forEach { (n, r) -> assertEquals(n, r, SmartRules.of(org.json.JSONObject(r.toJson().toString()))) }
        assertEquals(SmartRules(from = 1980), SmartRules.of(SmartRules(from = 1980).toJson())); assertEquals(SmartRules(to = 1980), SmartRules.of(SmartRules(to = 1980).toJson()))
        assertEquals("""{"all":[{"is":{"playcount":0}}],"sort":"random","limit":100}""", SmartRules(plays = -1).toJson().toString())
        assertEquals("Rock or R&B · Queen · 1990 to 1999 · Favourites · 4 stars and up · Played 3 times or more · Not played for 6 months · Played in the last year · Added in the last month · Hi-res · Celtic", all.words(listOf(Library("1", "Celtic"), Library("2", "Xmas"))))
        // Made somewhere else with things this app can't show: left alone.
        for (o in listOf("""{"any":[{"is":{"loved":true}}],"sort":"title","limit":5}""", """{"all":[{"is":{"comment":"x"}}],"sort":"title","limit":5}""", """{"all":[{"is":{"loved":true}}],"sort":"bpm","limit":5}""", """{"all":[{"is":{"playcount":4}}],"sort":"title","limit":5}""", """{"all":[{"is":{"loved":true}}],"sort":"title","limit":5,"order":"desc"}"""))
            assertEquals(o, null, SmartRules.of(org.json.JSONObject(o)))
    }

    private fun letter(c: String) { ui.onNode(androidx.compose.ui.test.hasContentDescription("Jump to $c")).performTouchInput { down(center); up() }; ui.waitForIdle() }
    @Test fun lettersInAlbums() {
        signIn(); bigLibrary = true; show(Nav().apply { tab(Tab.Library); libraryTab.intValue = 1 }); wait("A Record 0"); until("every album") { (pageCache["every:null"] as? List<*>)?.size == 1300 }; ui.waitForIdle(); shot("albums-letters")
        letter("M"); wait("M Record 624"); shot("albums-m"); letter("Y"); wait("Y Record 1248"); letter("Z"); wait("Y Record 1299"); letter("numbers"); wait("A Record 0")
    }
    @Test fun lettersInArtists() {
        signIn(); bigLibrary = true; show(Nav().apply { tab(Tab.Library); libraryTab.intValue = 2 }); wait("A Band 0"); shot("artists-letters"); letter("Q"); wait("Q Band 160"); letter("Z"); wait("Z Band 259")
    }
    @Test fun shortListsHaveNoLetters() { signIn(); show(Nav().apply { tab(Tab.Library); libraryTab.intValue = 1 }); wait("Test Album 1"); until("loaded") { pageCache["every:null"] != null }; ui.waitForIdle(); ui.onNode(androidx.compose.ui.test.hasContentDescription("Jump to M")).assertDoesNotExist() }
    @Test fun latestReleasesGoByDate() {
        signIn(); dated = true; show(); wait("Latest releases"); wait("Autumn Album"); ui.onNodeWithText("Autumn Album").performScrollTo(); shot("home-latest")
        val l = kotlinx.coroutines.runBlocking { Music(Session.api!!) { emptySet() }.latest(20) }.map { it.name }
        // The single is in there, an old album bought again isn't new, and a date that can't be right is left out.
        assertEquals(listOf("Autumn Album", "Spring Single"), l.take(2)); assertTrue("Bad Tags" !in l); assertTrue(l.indexOf("Old Album Again") > 1)
        // With libraries picked, each is asked.
        asked.clear(); kotlinx.coroutines.runBlocking { Music(Session.api!!) { setOf("1", "3") }.latest(20) }; for (f in listOf("1", "3")) assertTrue(asked.any { "type=byYear" in it && "musicFolderId=$f" in it })
        ui.onNodeWithText("Latest releases").performClick(); wait("Spring Single"); wait("Latest releases"); shot("latest-page")
    }
    @Test fun pickedForYou() {
        signIn(); show(); wait("Your mixes"); assertTrue("Nothing played, nothing to go on", ui.onAllNodes(hasText("Picked for you")).fetchSemanticsNodes().isEmpty())
        listening = true; pageCache.clear(); val got = kotlinx.coroutines.runBlocking { Music(Session.api!!) { emptySet() }.pickedForYou() }
        assertEquals("On repeat", 1, got.count { it is Suggestion.OnRepeat }); assertEquals(listOf("Lately 1", "Lately 2", "Lately 3"), got.filterIsInstance<Suggestion.Mix>().map { it.artist.name })
        // Someone you already play isn't news.
        assertEquals(listOf("New Friend", "Another Friend"), got.filterIsInstance<Suggestion.Meet>().map { it.artist.name }); assertEquals("Goes with Lately 1", got.first { it is Suggestion.Meet }.why)
    }
    @Test fun pickedForYouOnTheHomeScreen() { signIn(); listening = true; show(); wait("Picked for you"); wait("Lately 1 mix"); ui.onNodeWithText("Lately 1 mix").performScrollTo(); wait("On repeat"); shot("home-picked") }
    @Test fun whatsNewShowsOnce() {
        assertTrue("A fresh install has nothing to compare", News.since(0, false).isEmpty()); assertEquals(listOf(36), News.since(0, true, 36).map { it.code }); assertEquals(listOf(36), News.since(35, true, 36).map { it.code }); assertTrue(News.since(36, true, 36).isEmpty())
        assertEquals("Every version needs its list of changes", BuildConfig.VERSION_CODE to BuildConfig.VERSION_NAME, News.all.first().let { it.code to it.name })
        signIn(); Session.prefs.seenVersion = 35; show(); wait("What's new"); wait("Got it"); repeat(6) { Thread.sleep(150); ui.waitForIdle() }; ui.onAllNodes(androidx.compose.ui.test.isRoot())[1].captureRoboImage("build/screens/whats-new.png")
        ui.onNodeWithText("Got it").performClick(); until("closed") { Session.prefs.seenVersion == BuildConfig.VERSION_CODE }; ui.waitForIdle(); assertTrue(ui.onAllNodes(hasText("Got it")).fetchSemanticsNodes().isEmpty())
    }
    @Test fun lettersWorkedOutInOneGo() { val n = byLetter(listOf("Zed", "'Salem's Lot", "Émile", "10cc", "Abba", "The Wall")) { it }; val p = placesOf(n); alphabet.forEach { assertEquals("$it", placeOf(it, n), p[it]) } }
}
