package com.matazonic.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {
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
    @Test fun surnames() {
        for ((a, b) in listOf("James Patterson" to "Patterson James", "Ursula K. Le Guin" to "Le Guin Ursula K.", "Martin Luther King Jr." to "King Martin Luther", "Homer" to "Homer", "J.R.R. Tolkien" to "Tolkien J.R.R.", "" to ""))
            assertEquals(b, surnameFirst(a))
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
}
