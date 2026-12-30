package com.matazonic.mobile

import org.junit.Assert.assertNull
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {
    @Test fun nextBookInASeries() {
        fun b(i: Int, t: String, n: String) = Book("$i", t, "A", false, number = n)
        val all = listOf(b(1, "Red Rising", "1"), b(2, "Golden Son", "2"), b(3, "Golden Son (Dramatised)", "2"), b(4, "Morning Star", "3"), b(5, "Iron Gold", "4"))
        assertEquals("2", nextAfter(all, "1", emptySet())?.id); assertEquals("5", nextAfter(all, "2", setOf("4"))?.id); assertEquals("4", nextAfter(all, "2", emptySet())?.id)
        assertEquals(null, nextAfter(all, "5", emptySet())); assertEquals(null, nextAfter(all, "9", emptySet()))
        assertEquals("li-1", bookOf("abs:li-1:0")); assertEquals(null, bookOf("s1")); assertEquals(null, bookOf(null))
    }
    @Test fun recordsOnTheRightShelf() {
        assertEquals(Shelf.Albums, shelfOf(listOf("Album"))); assertEquals(Shelf.Live, shelfOf(listOf("Album", "Live"))); assertEquals(Shelf.EPs, shelfOf(listOf("EP"))); assertEquals(Shelf.Compilations, shelfOf(emptyList(), true)); assertEquals(Shelf.Albums, shelfOf(emptyList()))
        val me = Artist("a1", "Dave", null, 0); fun al(id: String, by: String) = Album("x", "X", by, null, 0, "", "", 0, 0, id)
        assertEquals(Shelf.Appears, shelfOf(al("va", "Various Artists"), me)); assertEquals(Shelf.Albums, shelfOf(al("a9", "Dave & Fredo"), me)); assertEquals(Shelf.Appears, shelfOf(al("a9", "Davey"), me))
        assertEquals(Encyclopedia.plainTitle("The Black Album (Deluxe Edition)"), Encyclopedia.plainTitle("Black Album"))
    }
    @Test fun waveShapes() {
        val w = Waves.shape(FloatArray(Waves.PARTS) { if (it < 80) 0.05f else 0.2f })!!
        assertEquals(1f, w[100], 0.001f); assertTrue(w[10] in 0.05f..0.3f); assertEquals(null, Waves.shape(FloatArray(Waves.PARTS)))
        assertEquals(40, Waves.fit(w, 40).size); assertEquals(1f, Waves.fit(w, 40)[39], 0.001f); assertEquals(Waves.PARTS, Waves.fit(w, 500).size)
    }
    @Test fun songsOverlapWhereTheyShould() {
        assertEquals(null, Mixing.plan("off", 6, 200_000, null, null)); assertEquals(null, Mixing.plan("cross", 6, 20_000, null, null)); assertEquals(MixPlan(194_000, 6_000), Mixing.plan("cross", 6, 200_000, null, null))
        val loud = FloatArray(160) { 0.8f }; val fades = FloatArray(160) { if (it < 152) 0.8f else 0.1f }; val slow = FloatArray(160) { if (it < 6) 0.05f else 0.8f }
        // Ends at full tilt: a short overlap. Dies away over ten seconds: the whole of that. A quiet opening gets longer.
        assertEquals(MixPlan(198_000, 2_000), Mixing.plan("auto", 6, 200_000, loud, loud)); assertEquals(MixPlan(190_000, 10_000), Mixing.plan("auto", 6, 200_000, fades, loud))
        val q = Mixing.plan("auto", 6, 200_000, loud, slow)!!; assertTrue("$q", q.length in 4_500..5_000 && q.at + q.length == 200_000L)
        // Half a minute of silence at the end isn't sat through.
        val gap = Mixing.plan("auto", 6, 200_000, FloatArray(160) { if (it < 136) 0.8f else 0.05f }, loud)!!; assertEquals(MixPlan(175_000, 12_000), gap)
        assertEquals(1f to 0f, Mixing.levels(0f)); val (a, b) = Mixing.levels(0.5f); assertEquals(1f, a * a + b * b, 0.001f); assertEquals(0f, Mixing.levels(2f).first, 0.001f)
    }
    @Test fun skipsShapeWhatComesNext() {
        fun s(id: String, artist: String, genre: String) = Song(id, "T$id", artist, "", null, 200, 1, genre = genre)
        val list = listOf(s("1", "Abba", "Pop"), s("2", "Slayer", "Metal"), s("3", "Queen", "Rock"), s("4", "Tool", "Metal"))
        assertEquals(list, Flow.weed(list, emptyList(), emptyList())); assertEquals(list, Flow.weed(list, listOf(s("9", "Abba", "Pop")), emptyList()))
        assertEquals(listOf("2", "3", "4"), Flow.weed(list, listOf(s("8", "ABBA", "Pop"), s("9", "Abba", "Pop")), emptyList()).map { it.id })
        val metal = listOf(s("7", "X", "Metal"), s("8", "Y", "Metal"), s("9", "Z", "Metal"))
        assertEquals(listOf("1", "3"), Flow.weed(list, metal, emptyList()).map { it.id }); assertEquals(4, Flow.weed(list, metal, listOf(s("6", "W", "Metal"))).size)
        assertEquals(listOf("2", "3", "4"), Flow.weed(list, listOf(list[0]), emptyList()).map { it.id })
    }
    @Test fun museAddresses() {
        assertEquals("http://192.168.1.10:8000", museAddress("192.168.1.10")); assertEquals("http://192.168.1.10:9000", museAddress("192.168.1.10:9000/")); assertEquals("https://muse.example.com", museAddress("https://muse.example.com")); assertEquals("", museAddress(" "))
        fun s(t: String, a: String = "A") = Song(t, t, a, "", null, 1, 1)
        assertEquals(listOf("Song", "Other", "Song - B side"), oneOfEach(listOf(s("Song"), s("Song (Remastered 2011)"), s("Song - 2011 Remaster"), s("Other"), s("Song - B side"))).map { it.title }); assertEquals(2, oneOfEach(listOf(s("(I)"), s("(J)"))).size)
    }
    @Test fun howLongAgo() {
        val now = java.time.Instant.parse("2026-12-29T12:00:00Z")
        assertEquals(28, daysSince("2026-12-01T10:00:00.123+00:00", now)); assertEquals(null, daysSince("", now)); assertEquals(null, daysSince("0001-01-01T00:00:00Z", now))
        assertEquals(listOf("a day ago", "4 weeks ago", "3 months ago", "a year ago", "2 years ago"), listOf(1, 28, 100, 400, 800).map(::ago))
    }
    @Test fun versions() {
        assertTrue(isNewer("v0.2.0", "0.1.9")); assertTrue(isNewer("0.10.0", "0.9.0"))
        assertFalse(isNewer("0.1.0", "0.1.0")); assertFalse(isNewer("v0.1", "0.1.0"))
    }
    @Test fun qualityBadges() {
        fun s(bits: Int, rate: Int, type: String = "flac", smaller: Boolean = false) = Song("1", "", "", "", null, 0, 0, suffix = type, bitDepth = bits, samplingRate = rate, converted = smaller)
        assertEquals(Quality.Gold, s(24, 96_000).tier); assertEquals(Quality.Gold, s(24, 192_000, "FLAC").tier)
        assertEquals(Quality.Silver, s(24, 88_200).tier); assertEquals(Quality.Silver, s(24, 48_000).tier); assertEquals(Quality.Neon, s(16, 44_100).tier)
        assertEquals(null, s(0, 44_100).tier); assertEquals(null, s(16, 44_100, "mp3").tier); assertEquals(null, s(24, 96_000, smaller = true).tier)
        // The lowest-quality song decides, and one MP3 means no badge.
        assertEquals(Quality.Silver, albumTier(listOf(s(24, 96_000), s(24, 48_000)))); assertEquals(Quality.Neon, albumTier(listOf(s(24, 96_000), s(16, 44_100))))
        assertEquals(null, albumTier(listOf(s(24, 96_000), s(0, 44_100, "mp3")))); assertEquals(null, albumTier(emptyList()))
    }
    @Test fun lettersDownTheSide() {
        assertEquals('#', letterOf("12 Miles Below")); assertEquals('E', letterOf(" élan")); assertEquals('#', letterOf("")); assertEquals('A', letterOf("A Billy Harney Thriller"))
        val names = byLetter(listOf("The Expanse", "dune", "Éa", "12 Miles Below", "A Colter Shaw Novel", "Discworld")) { it }
        assertEquals(listOf("12 Miles Below", "A Colter Shaw Novel", "Discworld", "dune", "Éa", "The Expanse"), names)
        assertEquals(listOf("2 Fast", "12 Miles Below", "Book 1", "Book 2", "Book 10: The End", "Book 11"), byLetter(listOf("Book 11", "Book 10: The End", "12 Miles Below", "Book 2", "Book 1", "2 Fast")) { it })
        assertEquals(0, placeOf('#', names)); assertEquals(2, placeOf('D', names)); assertEquals(2, placeOf('B', names)); assertEquals(5, placeOf('Z', names))
    }
    @Test fun closestNamesFirst() {
        val songs = listOf("Fire in the Booth 1" to "Akala", "Into the Fire" to "Bryan Adams", "In the Fire of Night" to "X", "Stood in the Fire" to "Y", "In the Fire (feat. Giggs)" to "Dave")
        assertEquals(listOf("In the Fire (feat. Giggs)", "In the Fire of Night", "Stood in the Fire", "Fire in the Booth 1", "Into the Fire"), closest("in the fire", songs) { it }.map { it.first })
        assertEquals("In the Fire (feat. Giggs)", closest("in the fire dave", songs) { it }.first().first); assertEquals("Were", closest("we’re", listOf("Weren't" to "", "Were" to "")) { it }.first().first)
    }
    @Test fun artistsWithTwoNames() {
        fun s(t: String, a: String, d: Int) = Song("$t/$a", t, a, "", null, d, 1)
        fun w(t: String, a: String, d: Int) = Wanted(t, a, d)
        // A known pair is certain straight away, and beats the same title by someone else.
        assertEquals(listOf("Psycho/Dave", "Psycho/Akala"), SongMatch.rank(w("Psycho", "Santan Dave", 247), listOf(s("Psycho", "Akala", 246), s("Psycho", "Dave", 248))).map { it.first.id })
        assertEquals(Sure.Yes, SongMatch.check(w("Psycho", "Santan Dave", 247), s("Psycho", "Dave", 248))); assertEquals(Sure.Yes, SongMatch.check(w("System (feat. WizKid)", "Santan Dave", 181), s("System", "Dave feat. Wizkid", 181)))
        assertTrue("system dave" in SongMatch.searches(w("System (feat. WizKid)", "Santan Dave", 181)))
        // Any other pair with one name inside the other is only a maybe, until two songs agree.
        val a = w("One", "Flowdan Smith", 100); val b = w("Two", "Flowdan Smith", 200); assertEquals(Sure.Maybe, SongMatch.check(a, s("One", "Flowdan", 101)))
        fun f(x: Wanted, y: Song) = x to SongMatch.rank(x, listOf(y))
        assertEquals(emptyMap<String, String>(), SongMatch.learn(listOf(f(a, s("One", "Flowdan", 101))))); assertEquals(mapOf("flowdan smith" to "flowdan"), SongMatch.learn(listOf(f(a, s("One", "Flowdan", 101)), f(b, s("Two", "Flowdan", 199)))))
        assertEquals(emptyMap<String, String>(), SongMatch.learn(listOf(f(a, s("One", "Karaoke Kings", 100)), f(b, s("Two", "Karaoke Kings", 200)))))
        assertFalse(SongMatch.kin("dj khaled", "dj snake")); assertFalse(SongMatch.kin("queen", "queens of the stone age")); assertFalse(SongMatch.kin("the king", "king"))
    }
    @Test fun ownAlbumBeforeCompilations() {
        fun s(id: String, album: String, by: String, d: Int, bits: Int = 16, artist: String = "Dave feat. MoStack") = Song(id, "No Words", artist, album, null, d, 1, suffix = "flac", bitDepth = bits, samplingRate = 44100, albumArtist = by)
        val now = s("now", "Now That’s What I Call Music! 99", "Various Artists", 230, 24); val hits = s("hits", "Greatest Hits", "Dave", 231); val own = s("own", "No Words", "Dave", 233)
        fun best(w: Wanted, vararg of: Song) = SongMatch.rank(w, of.toList()).map { it.first.id }
        val w = Wanted("No Words (feat. MoStack)", "Santan Dave", 230)
        // About as good on length: the artist's own first, however nice the compilation's copy is.
        assertEquals(listOf("own", "hits", "now"), best(w, now, hits, own)); assertEquals(listOf("own", "now"), best(w.copy(seconds = 0), now, own))
        // The radio edit is plainly the one on the list, or it's the only copy.
        assertEquals(listOf("now", "own"), best(w.copy(seconds = 200), now.copy(duration = 200), own.copy(duration = 219))); assertEquals(listOf("now"), best(w, now))
        // The list asks for that very album.
        assertEquals("hits", best(w.copy(album = "Greatest Hits"), now, own, hits).first())
        assertEquals(0, SongMatch.compiled(own.copy(albumArtist = ""))); assertEquals(2, SongMatch.compiled(own.copy(album = "Trap Party", albumArtist = "DJ Someone"))); assertEquals(2, SongMatch.compiled(now.copy(albumArtist = "")))
    }
    @Test fun usualMixCovers() {
        for (n in listOf("Hi Res", "Hi-Res", "HiRes", "High-Res Audio", "High Resolution", "hi_res", "Hi-Res Rock")) assertEquals(n, R.drawable.mix_hires, MixArt.bundled(n))
        assertEquals(R.drawable.mix_rock, MixArt.forGenre("Classic Rock")); assertEquals(R.drawable.mix_punk, MixArt.forGenre("Grunge")); assertEquals(R.drawable.mix_soul, MixArt.forGenre("R&B")); assertEquals(R.drawable.mix_generic, MixArt.forGenre("Polka"))
    }
    @Test fun collapsedSeries() {
        fun b(t: String, added: Long, year: Int = 0) = Book(t, t, "Ann", false, left = 10.0, added = added, year = year)
        val all = listOf(b("M1", 1, 2001), b("M2", 9, 2005), b("M3", 2), b("Solo", 5), b("Other", 4))
        fun s(id: String, vararg ids: String) = Series(id, "Series $id", ids.map { b(it, 0) })
        // C is all in A already; B shares M3 but has Other as well; D has one book here and one that is gone.
        val from = listOf(s("C", "M1", "M2"), s("B", "M3", "Other"), s("A", "M1", "M2", "M3"), s("D", "Solo", "Gone"))
        val t = collapse(all, from, BookOrder.Added); assertEquals(listOf("series:A", "series:B", "Solo"), t.map { it.key }); assertEquals(3, t[0].series!!.books.size)
        assertEquals(9L, t[0].book.added); assertEquals(1L, collapse(all, from, BookOrder.AddedOld)[0].book.added); assertEquals(2005, t[0].book.year); assertEquals(30.0, t[0].book.left, 0.0)
        assertEquals(all.map { it.id }, collapse(all, emptyList(), BookOrder.Title).map { it.key })
    }
    @Test fun bookOrders() {
        fun b(t: String, a: String, added: Long, year: Int, long: Double) = Book(t, t, a, false, left = long, added = added, year = year)
        val all = listOf(b("Zed", "Ann Young", 3, 0, 9.0), b("'Salem's Lot", "Stephen King", 1, 1975, 0.0), b("Alpha", "Zoe Adams, Bob Best", 2, 2020, 5.0))
        fun o(x: BookOrder, s: Boolean = false) = x.sort(all, s).map { it.title }
        assertEquals(listOf("Alpha", "'Salem's Lot", "Zed"), o(BookOrder.Title)); assertEquals('S', letterOf("'Salem's Lot")); assertEquals(listOf("Zed", "'Salem's Lot", "Alpha"), o(BookOrder.Author)); assertEquals(listOf("Alpha", "'Salem's Lot", "Zed"), o(BookOrder.Author, true))
        assertEquals(listOf("Zed", "Alpha", "'Salem's Lot"), o(BookOrder.Added)); assertEquals(listOf("Alpha", "'Salem's Lot", "Zed"), o(BookOrder.Published)); assertEquals(listOf("'Salem's Lot", "Alpha", "Zed"), o(BookOrder.PublishedOld))
        assertEquals(listOf("Zed", "Alpha", "'Salem's Lot"), o(BookOrder.Longest)); assertEquals(listOf("Alpha", "Zed", "'Salem's Lot"), o(BookOrder.Shortest)); assertEquals(all.toSet(), BookOrder.Random.sort(all, false, 7).toSet())
    }
    @Test fun surnames() {
        for ((a, b) in listOf("James Patterson" to "Patterson James", "Ursula K. Le Guin" to "Le Guin Ursula K.", "Martin Luther King Jr." to "King Martin Luther", "Homer" to "Homer", "J.R.R. Tolkien" to "Tolkien J.R.R.", "" to ""))
            assertEquals(b, surnameFirst(a))
    }
    @Test fun playlistLinks() {
        fun w(s: String) = PlaylistReader.which(s)?.let { "${it.first} ${it.second}" }
        assertEquals("Spotify playlist/37i9", w("https://open.spotify.com/playlist/37i9?si=abc")); assertEquals("Spotify playlist/37i9", w("https://open.spotify.com/intl-de/playlist/37i9"))
        assertEquals("YouTube PLabc", w("https://music.youtube.com/playlist?list=PLabc&si=x")); assertEquals("YouTube PLabc", w("https://youtu.be/xyz?list=PLabc")); assertEquals("Deezer 908", w("https://www.deezer.com/en/playlist/908?utm=1"))
        assertEquals("Tidal 36ea", w("https://tidal.com/browse/playlist/36ea")); assertEquals(null, w("https://open.spotify.com/track/1")); assertEquals(null, w("https://notspotify.com/playlist/1")); assertEquals(null, w("https://youtu.be/xyz"))
        assertEquals("https://open.spotify.com/playlist/37i9", PlaylistReader.linkIn("Here's my mix: https://open.spotify.com/playlist/37i9. Enjoy"))
    }
    @Test fun songVersions() {
        fun s(t: String, a: String, d: Int = 200) = Song("1", t, a, "", null, d, 1)
        fun sure(t: String, a: String, mine: Song, d: Int = 200) = SongMatch.check(Wanted(t, a, d), mine)
        assertEquals(Sure.Yes, sure("Hey Jude - Remastered 2015", "The Beatles", s("Hey Jude", "Beatles"))); assertEquals(Sure.Yes, sure("Don\u2019t Stop Me Now (Remastered)", "Queen", s("Don't Stop Me Now", "Queen")))
        assertEquals(Sure.Yes, sure("Under Pressure", "Queen, David Bowie", s("Under Pressure", "Queen & David Bowie"))); assertEquals(Sure.Yes, sure("Déjà Vu (feat. JAY-Z)", "Beyoncé", s("Deja Vu", "Beyonce feat. Jay-Z")))
        assertEquals(Sure.Yes, sure("Live Forever", "Oasis", s("Live Forever", "Oasis"))); assertEquals(Sure.Maybe, sure("Wonderwall", "Oasis", s("Wonderwall (Live)", "Oasis"))); assertEquals(Sure.Maybe, sure("Wonderwall", "Oasis", s("Wonderwall", "Oasis", 320)))
        assertEquals(Sure.No, sure("Hallelujah", "Jeff Buckley", s("Hallelujah", "Alexandra Burke", 217))); assertEquals(Sure.No, sure("Yellow", "Coldplay", s("Clocks", "Coldplay")))
        assertEquals(Wanted("Zombie (Official Video)", "The Cranberries", 300), SongMatch.swapped(Wanted("The Cranberries - Zombie (Official Video)", "TheCranberries", 300)))
    }
    @Test fun playlistFiles() {
        val csv = PlaylistReader.file("My Mix.csv", "\uFEFFTrack Name,Artist Name(s),Album Name,Track Duration (ms)\r\n\"Hello, Goodbye\",The Beatles,\"He said \"\"hi\"\"\",210000\r\nYellow,Coldplay,Parachutes,266000\r\n")
        assertEquals("My Mix", csv.name); assertEquals(listOf(Wanted("Hello, Goodbye", "The Beatles", 210, "He said \"hi\""), Wanted("Yellow", "Coldplay", 266, "Parachutes")), csv.songs)
        assertEquals(listOf(Wanted("Yellow", "Coldplay", 266), Wanted("Clocks", "Coldplay")), PlaylistReader.file("a.m3u", "#EXTM3U\n#EXTINF:266,Coldplay - Yellow\n/x/1.flac\n/x/02 Coldplay - Clocks.flac\n").songs)
        assertEquals(listOf(Wanted("Yellow", "Coldplay"), Wanted("Clocks", "Coldplay")), PlaylistReader.file("a.txt", "1. Coldplay - Yellow\nColdplay \u2013 Clocks\n\n").songs)
        assertEquals(209, PlaylistReader.seconds("3:29")); assertEquals(3723, PlaylistReader.seconds("1:02:03")); assertEquals(0, PlaylistReader.seconds("1.2M plays"))
    }
    @Test fun chapters() {
        val c = listOf(Chapter("One", 0.0, 60.0), Chapter("Two", 60.0, 200.0))
        assertEquals(0, chapterAt(c, 10.0)); assertEquals(1, chapterAt(c, 60.0)); assertEquals(1, chapterAt(c, 500.0)); assertEquals(-1, chapterAt(emptyList(), 5.0))
    }
    @Test fun files() { assertEquals(0, fileAt(listOf(0.0, 100.0), 99.0)); assertEquals(1, fileAt(listOf(0.0, 100.0), 100.0)) }
    @Test fun skippingInABook() {
        assertEquals(0 to 90_000L, bookTarget(listOf(0.0), 0, 120_000, -30)); assertEquals(0 to 0L, bookTarget(listOf(0.0), 0, 10_000, -30))
        // Back over the join between two files, and forward again.
        assertEquals(0 to 80_000L, bookTarget(listOf(0.0, 100.0), 1, 10_000, -30)); assertEquals(1 to 10_000L, bookTarget(listOf(0.0, 100.0), 0, 80_000, 30))
    }
    @Test fun ratingsOnlyFromTheSameBook() {
        assertTrue(sameBook("Dracula", listOf("Bram Stoker"), "Dracula: The Audible Edition", "Bram Stoker, Someone Else")); assertTrue(sameBook("Les Misérables", listOf("Victor Hugo"), "Les Miserables", "Victor Hugo"))
        assertFalse(sameBook("Dracula", listOf("Bram Stoker"), "Dracula's Guest", "Bram Stoker")); assertFalse(sameBook("Dracula", listOf("Bram Stoker"), "Dracula", "Another Writer")); assertFalse(sameBook("", listOf(""), "", ""))
    }
    @Test fun findsYourCopy() {
        fun find(t: String, a: String, vararg mine: Pair<String, String>) = PopularBook("1", t, a, "", emptyList(), "", "").matched(mine.mapIndexed { i, (x, y) -> Book("$i", x, y, false) })
        val hp = "Harry Potter and the Philosopher's Stone"
        for (m in listOf(hp to "J. K. Rowling", "$hp, Book 1" to "JK Rowling", "Harry Potter and the Philosopher’s Stone (Full-Cast Edition)" to "Rowling, J.K.", "Harry Potter & the Sorcerer's Stone" to "J.K. Rowling", "Harry Potter 1 - $hp" to "J.K. Rowling, Stephen Fry", "01 $hp" to "J.K. Rowling"))
            assertEquals(m.toString(), "0", find(hp, "J.K. Rowling", m).mine?.id)
        assertEquals("0", find("The Hollow", "Michael Connelly", "Renée Ballard 7: The Hollow" to "Michael Connelly").mine?.id)
        // Another book by the same author is offered, never passed off as this one.
        find("Michael", "Bob Mortimer", "The Satsuma Complex" to "Bob Mortimer", "Michael and Me" to "Bob Mortimer").let { assertEquals(null, it.mine); assertEquals(2, it.near.size) }
        assertEquals(null, find(hp, "J.K. Rowling", "Harry Potter and the Chamber of Secrets" to "J.K. Rowling", "Harry Potter" to "J.K. Rowling").mine)
        find("The Names", "Florence Knapp", "The Names" to "Don DeLillo", "Dune" to "Frank Herbert").let { assertEquals(null, it.mine); assertEquals(listOf("0"), it.near.map { b -> b.id }) }
        assertEquals(null, find("Dune", "Frank Herbert", "Dune" to "").mine)
    }
    @Test fun releaseDates() { assertEquals("5 November 2026", releaseDate("2026-11-05")); assertEquals("1897", releaseDate("1897")); assertEquals("", releaseDate("")) }
    @Test fun partsOfAFile() {
        assertEquals(0L..99L, Relay.part("bytes=0-", 100)); assertEquals(90L..99L, Relay.part("bytes=-10", 100)); assertEquals(5L..9L, Relay.part("bytes=5-9", 100)); assertEquals(null, Relay.part("bytes=100-", 100)); assertEquals(null, Relay.part(null, 100))
        assertEquals(3_725_000L, SpeakerLink.millis("1:02:05.123")); assertEquals(0L, SpeakerLink.millis("NOT_IMPLEMENTED"))
    }
    @Test fun discsStayInOrder() {
        fun s(d: Int, t: Int) = Song("$d-$t", "S", "A", "Al", null, 1, t, disc = d)
        assertEquals(listOf("1-1", "1-2", "2-1", "2-2"), listOf(s(2, 1), s(1, 2), s(2, 2), s(1, 1)).sortedWith(albumOrder).map { it.id })
    }
    @Test fun gain() {
        assertEquals(1f, gainVolume(null, null), 0.001f); assertEquals(0.501f, gainVolume(-6.0, null), 0.01f)
        assertEquals(1f, gainVolume(6.0, 0.5), 0.001f); assertEquals(0.5f, gainVolume(6.0, 2.0), 0.001f)
    }
    @Test fun times() { assertEquals("1:02:05", clock(3725.0)); assertEquals("8h 40m", span(31200.0)); assertEquals("14m", span(850.0)) }
    @Test fun addresses() {
        assertEquals("https://box.tail.ts.net/music", normalizeServer("http://box.tail.ts.net/music/"))
        assertEquals("http://192.168.1.5:4533", normalizeServer("192.168.1.5:4533"))
    }
    @Test fun streaks() {
        val t = java.time.LocalDate.of(2026, 3, 1); fun d(vararg back: Long) = back.map { t.minusDays(it) }.toSet()
        assertEquals(3, streakNow(d(0, 1, 2, 5), t)); assertEquals(2, streakNow(d(1, 2, 4), t)); assertEquals(0, streakNow(d(2, 3), t))
        assertEquals(4, streakBest(d(0, 1, 5, 6, 7, 8))); assertEquals(0, streakBest(emptySet()))
    }
    @Test fun reviewYears() { assertEquals(2026, reviewYear(java.time.LocalDate.of(2027, 1, 5))); assertEquals(2026, reviewYear(java.time.LocalDate.of(2026, 12, 24))) }
    @Test fun wordsForTime() { assertEquals("20 minutes", hours(1200.0)); assertEquals("1 hour", hours(3600.0)); assertEquals("2.5 hours", hours(9000.0)); assertEquals("1,204 hours", hours(4334400.0)) }
    @Test fun recentsOrder() {
        fun s(i: String, al: String) = Song(i, "Song $i", "A", "Album $al", null, 1, 1, albumId = al)
        var l = emptyList<Played>()
        l = Recents.with(l, Played(s("1", "a"), false, 1)); l = Recents.with(l, Played(s("2", "b"), false, 2)); l = Recents.with(l, Played(s("1", "a"), false, 3))
        assertEquals(listOf("s:1", "s:2"), l.map { it.id })
        l = Recents.with(l, Played(s("3", "a"), true, 4)); assertEquals(listOf("al:a", "s:2"), l.map { it.id })
        fun al(i: String, t: String) = Album(i, "Album $i", "A", null, 0, "", t, 1, 1)
        val m = Recents.merged(l, listOf(al("tv", "2026-12-24T12:00:00.123Z"), al("a", "2026-12-24T11:00:00Z"), al("old", "")), 6)
        assertEquals(listOf("al:tv", "al:a", "s:2", "al:old"), m.map { it.id })
    }
    @Test fun token() = assertEquals("26719a1196d2a940705a59634eb18eab", subsonicToken("sesame", "c19b2d"))

    private fun sized(id: String, seconds: Int, rate: Int = 1000, suffix: String = "flac") = Song(id, id, "", "", null, seconds, 1, suffix = suffix, bitRate = rate)
    @Test fun downloadsFitTheSpace() {
        assertEquals(25_000_000L, sizeOf(sized("a", 200), 0)); assertEquals(6_400_000L, sizeOf(sized("a", 200), 256)); assertEquals(3_200_000L, sizeOf(sized("a", 200, 128, "mp3"), 256))
        // The second is too big for what's left, but the third still fits.
        assertEquals(listOf("a", "c"), fitting(listOf(sized("a", 200), sized("b", 400), sized("c", 100)), 40_000_000, 0).map { it.id })
        assertTrue(fitting(listOf(sized("a", 200)), -5, 0).isEmpty())
    }
    @Test fun aYearOfMusic() {
        fun s(id: String, artist: String, album: String, n: Int, on: String, genre: String = "Rock", year: Int = 1995) = SongStat(Song(id, "Song $id", artist, album, "al-$album", 240, 1, year = year, albumId = album, artistId = artist, genre = genre), n, on)
        val all = listOf(s("1", "A", "x", 30, "2026-05-01T10:00:00Z"), s("2", "A", "x", 10, "2026-12-01T10:00:00Z"), s("3", "B", "y", 25, "2026-02-01T10:00:00Z", "Pop", 2005), s("4", "C", "z", 99, "2025-12-31T23:00:00Z"))
        val r = musicYear(2026, all, null)
        assertEquals(65, r.plays); assertEquals(listOf("1", "3", "2"), r.songs.map { it.song.id }); assertEquals(listOf("A" to 40, "B" to 25), r.artists.map { it.name to it.plays }); assertEquals("ar-A", r.artists[0].art)
        assertEquals("Rock" to 40, r.genres[0]); assertEquals(1990, r.decade); assertFalse(r.exact); assertFalse(r.empty); assertEquals(65 * 240.0, r.seconds, 0.1)
        // With last year's totals known, only this year's plays count.
        val e = musicYear(2026, all, mapOf("1" to 28, "3" to 25)); assertEquals(listOf("2", "1"), e.songs.map { it.song.id }); assertEquals(2, e.songs[1].playCount); assertTrue(e.exact)
        assertTrue(musicYear(2026, emptyList(), null).empty)
    }
    @Test fun carryOnOnlyWhenItsWorthIt() {
        val now = java.time.Instant.parse("2026-12-29T20:20:00Z"); fun q(by: String, on: String = "2026-12-29T20:00:00.05Z", pos: Long = 60_000) = SharedQueue(listOf(sized("a", 200), sized("b", 200)), 1, pos, by, on)
        assertTrue(Handoff.worthIt(q("Matazonic"), "a", 0, "", now)); assertFalse(Handoff.worthIt(q(Handoff.ME), "a", 0, "", now)); assertFalse(Handoff.worthIt(q("Matazonic"), "b", 55_000, "", now))
        assertTrue(Handoff.worthIt(q("Matazonic"), "b", 5_000, "", now)); assertFalse(Handoff.worthIt(q("Matazonic"), "a", 0, "2026-12-29T20:00:00.05Z", now)); assertFalse(Handoff.worthIt(q("Matazonic", "2026-11-29T20:00:00Z"), "a", 0, "", now))
    }
    @Test fun castMessagesPack() {
        val n = CastNote("sender-0", "receiver-0", "urn:x-cast:com.google.cast.receiver", """{"type":"LAUNCH","name":"Björk ${"x".repeat(300)}"}"""); assertEquals(n, CastNote.unpack(n.pack()))
        // The opening bytes every Chromecast expects: version 0, then who it's from.
        assertEquals(listOf(8, 0, 18, 8, 's'.code), n.pack().take(5).map { it.toInt() })
        for (bad in listOf(byteArrayOf(18, 100, 1), byteArrayOf(13, 1, 2, 3, 4))) assertTrue(runCatching { CastNote.unpack(bad) }.isFailure)
        val down = Gate(1_000, false); val up = Gate(1_000, true); for (t in 980..1_060) assertEquals(1.0, down.level(t.toDouble()) + up.level(t.toDouble()), 1e-9)
    }
}
