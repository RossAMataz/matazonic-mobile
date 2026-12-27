package com.matazonic.mobile

import kotlinx.coroutines.async

/** The closest names to what was typed first: the very name, then names starting with it, then names with it inside. Otherwise the server's order stays. */
fun <T> closest(query: String, list: List<T>, name: (T) -> Pair<String, String>): List<T> {
    val q = SongMatch.norm(query); val words = q.split(' ')
    return list.sortedBy { x ->
        val (n, by) = name(x); val t = SongMatch.norm(n)
        when {
            t == q || SongMatch.parts(n).first == q -> 0
            by.isNotBlank() && SongMatch.norm("$n $by") == q -> 0
            t.startsWith("$q ") -> 1
            " $t ".contains(" $q ") -> 2
            words.all { w -> " $t ${SongMatch.norm(by)}".contains(" $w") } -> 3
            else -> 4
        }
    }
}

/** Every song by an artist, read from their albums. The server's search can miss songs that are plainly there; this doesn't use it. */
class ArtistShelf(private val api: Subsonic) {
    private val lock = kotlinx.coroutines.sync.Mutex()
    private var artists: List<Artist>? = null
    private val songs = HashMap<String, List<Song>>()

    suspend fun songsBy(artist: String): List<Song> {
        val want = SongMatch.aka(SongMatch.names(artist)); if (want.isEmpty()) return emptyList()
        return try {
            lock.lock()
            try {
                val all = artists ?: api.artists().also { artists = it }
                val named = all.map { it to SongMatch.norm(it.name).removePrefix("the ") }.filter { it.second != "various artists" }
                (named.filter { it.second in want } + named.filter { (_, n) -> n !in want && want.any { SongMatch.kin(it, n) } }).map { it.first }.take(4).flatMap { a -> songs[a.id] ?: load(a).also { songs[a.id] = it } }
            } finally { lock.unlock() }
        } catch (e: java.io.IOException) { emptyList() } catch (e: SubsonicException) { emptyList() }
    }

    private suspend fun load(a: Artist): List<Song> = api.artist(a.id).second.take(100).chunked(5).flatMap { few ->
        kotlinx.coroutines.coroutineScope { few.map { x -> async { api.album(x.id).second } }.map { it.await() } }
    }.flatten()
}

/** How sure we are that one of your songs is the one on the list. */
enum class Sure { Yes, Maybe, No }

/** Finds the songs on a list among your own. */
object SongMatch {
    private val versions = setOf("live", "remix", "acoustic", "instrumental", "demo", "karaoke", "sped", "slowed", "extended", "reprise", "orchestral", "unplugged", "cover", "medley")
    private val extras = versions + setOf("remaster", "remastered", "edit", "version", "mix", "mono", "stereo", "feat", "ft", "featuring", "from", "bonus", "single", "original", "official", "deluxe", "edition")

    fun norm(s: String): String {
        val a = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").replace("&", " and ").replace(Regex("['’‘`´]"), "")
        return a.replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim().ifBlank { s.lowercase().trim() }
    }

    /** The plain name, and what's been added to it: "Hey Jude - Remastered 2015" is "hey jude" plus "remastered 2015". */
    fun parts(title: String): Pair<String, Set<String>> {
        val extra = StringBuilder()
        var main = Regex("[(\\[]([^)\\]]*)[)\\]]").replace(title) { extra.append(' ').append(it.groupValues[1]); " " }
        val dash = Regex("\\s[-–—]\\s").findAll(main).lastOrNull()
        if (dash != null && norm(main.substring(dash.range.last + 1)).split(' ').any { it in extras }) { extra.append(' ').append(main.substring(dash.range.last + 1)); main = main.substring(0, dash.range.first) }
        main = main.replace(Regex("\\s(feat\\.?|ft\\.?|featuring)\\s.*", RegexOption.IGNORE_CASE), "")
        return norm(main.ifBlank { title }) to norm(extra.toString()).split(' ').filter { it in versions }.toSet()
    }

    internal fun names(artist: String): Set<String> =
        (artist.split(Regex("\\s*(?:,|;|/|&|•|\\s(?:and|x|with|vs\\.?|feat\\.?|ft\\.?|featuring)\\s)\\s*", RegexOption.IGNORE_CASE)) + artist).map { norm(it).removePrefix("the ") }.filter { it.isNotBlank() }.toSet()

    /** People who go by more than one name, or whose name is spelled with signs that get dropped. */
    private val known: Map<String, Set<String>> = listOf(
        "dave|santan dave", "puff daddy|p diddy|diddy", "kanye west|ye", "jay z|jayz", "mos def|yasiin bey", "snoop dogg|snoop doggy dogg|snoop lion", "2pac|tupac|tupac shakur",
        "notorious b i g|notorious big|biggie smalls|biggie", "ol dirty bastard|odb", "bow wow|lil bow wow", "asap rocky|a ap rocky", "ty dolla sign|ty dolla ign", "joey badass|joey bada", "cat stevens|yusuf|yusuf islam|yusuf cat stevens",
        "pink|p nk", "kesha|ke ha", "machine gun kelly|mgk",
    ).map { it.split('|').toSet() }.flatMap { g -> g.map { it to g } }.toMap()

    internal fun aka(names: Set<String>): Set<String> = names.flatMapTo(LinkedHashSet()) { listOf(it) + known[it].orEmpty() }

    private val common = setOf("the", "dj", "mc", "lil", "young", "big", "king", "queen", "band", "and", "of", "feat", "x", "a", "la", "los", "el")

    /** One name inside the other, like Dave and Santan Dave. Only a hint: it needs more to go on. */
    internal fun kin(a: String, b: String): Boolean {
        val x = a.split(' ').toSet(); val y = b.split(' ').toSet(); val few = if (x.size <= y.size) x else y
        return a != b && (x.containsAll(y) || y.containsAll(x)) && few.any { it.length > 2 && it !in common }
    }

    private fun gap(w: Wanted, s: Song) = if (w.seconds > 0 && s.duration > 0) kotlin.math.abs(w.seconds - s.duration) else 0
    private fun sameTitle(w: Wanted, s: Song) = parts(w.title).first == parts(s.title).first || norm(w.title) == norm(s.title)
    /** 0 when it's the same artist, 1 when the names are alike, 2 when they aren't. */
    private fun apart(w: Wanted, s: Song): Int {
        val a = aka(names(w.artist)); val b = names(s.artist)
        return if (w.artist.isBlank() || a.any { it in b }) 0 else if (a.any { x -> b.any { kin(x, it) } }) 1 else 2
    }

    /** Names on the list that turn out to be someone in your library under a similar name: at least two of their songs are there, with the same title and length. */
    fun learn(found: List<Pair<Wanted, List<Pair<Song, Sure>>>>): Map<String, String> {
        val seen = HashMap<Pair<String, String>, MutableSet<String>>()
        found.forEach { (w, options) -> options.forEach { (s, _) ->
            if (w.seconds > 0 && s.duration > 0 && gap(w, s) <= 4 && sameTitle(w, s) && apart(w, s) == 1)
                names(w.artist).forEach { a -> names(s.artist).filter { kin(a, it) }.forEach { b -> seen.getOrPut(a to b) { mutableSetOf() } += parts(w.title).first } }
        } }
        return seen.filter { it.value.size >= 2 }.entries.groupBy { it.key.first }.mapValues { (_, l) -> l.maxByOrNull { it.value.size }!!.key.second }
    }

    fun check(w: Wanted, s: Song): Sure {
        val (a, av) = parts(w.title); val (b, bv) = parts(s.title)
        val same = sameTitle(w, s); val apart = apart(w, s); val by = apart == 0; val gap = gap(w, s)
        if (same && by) return if (av == bv && gap <= 20 && w.artist.isNotBlank()) Sure.Yes else Sure.Maybe
        val x = a.split(' ').toSet(); val y = b.split(' ').toSet(); val alike = x.intersect(y).size.toDouble() / x.union(y).size
        return if ((by && w.artist.isNotBlank() && alike >= 0.6 && gap <= 20) || (same && w.seconds > 0 && gap <= 3) || (same && apart == 1 && gap <= 20)) Sure.Maybe else Sure.No
    }

    private val collection = Regex("\\b(greatest hits|best of|the hits|hits collection|anthology|the essential|the very best|the collection|singles collection|gold)\\b", RegexOption.IGNORE_CASE)
    private val various = Regex("^\\s*(various( artists)?|va|v\\.a\\.|compilation|soundtrack)\\s*$|now that.?s what i call|ministry of sound", RegexOption.IGNORE_CASE)

    /** 0 for the artist's own album or single, 1 for their greatest hits, 2 for an album of various artists, where songs are often cut down for the radio. */
    internal fun compiled(s: Song): Int = when {
        various.containsMatchIn(s.albumArtist) || various.containsMatchIn(s.album) -> 2
        s.albumArtist.isNotBlank() && s.artist.isNotBlank() && aka(names(s.albumArtist)).none { it in names(s.artist) } -> 2
        collection.containsMatchIn(s.album) -> 1
        else -> 0
    }

    /** Your songs that could be it, best first. When the lengths are about as good, an artist's own album beats a compilation. */
    fun rank(w: Wanted, songs: List<Song>): List<Pair<Song, Sure>> = songs.distinctBy { it.id }.map { it to check(w, it) }.filter { it.second != Sure.No }.sortedWith(
        compareBy<Pair<Song, Sure>> { it.second }.thenBy { apart(w, it.first) }.thenBy { parts(w.title).second != parts(it.first.title).second }
            .thenBy { w.album.isBlank() || parts(w.album).first != parts(it.first.album).first }
            .thenBy { gap(w, it.first).let { g -> if (g <= 7) 0 else g / 5 } }.thenBy { compiled(it.first) }.thenBy { gap(w, it.first) / 3 }.thenBy { it.first.tier?.ordinal ?: 9 })

    /** Video titles often have the artist in them: "Artist - Title (Official Video)". */
    fun swapped(w: Wanted): Wanted? = w.title.split(Regex("\\s[-–—]\\s"), 2).takeIf { it.size == 2 && norm(it[1]).split(' ').none { x -> x == "remaster" || x == "remastered" } }?.let { w.copy(title = it[1], artist = it[0]) }

    /** What to ask the server for, most exact first. */
    fun searches(w: Wanted): List<String> {
        val t = parts(w.title).first; val by = w.artist.split(Regex("[,;/&•]|\\s(?:feat|ft)", RegexOption.IGNORE_CASE)).first().trim()
        val asWritten = w.title.replace(Regex("[(\\[][^)\\]]*[)\\]]"), " ").replace(Regex("\\s+"), " ").trim()
        return (listOf("$t ${norm(by)}".trim()) + (aka(setOf(norm(by))) - norm(by)).take(3).map { "$t $it" } + listOf(t, asWritten)).distinctBy { it.lowercase() }.filter { it.length > 1 }
    }

    suspend fun find(api: Subsonic, w: Wanted, shelf: ArtistShelf = ArtistShelf(api)): List<Pair<Song, Sure>> {
        var best = emptyList<Pair<Song, Sure>>()
        for (x in listOfNotNull(w, swapped(w))) for (q in searches(x)) {
            val r = rank(x, api.search(q).songs)
            if (r.firstOrNull()?.second == Sure.Yes) return r
            if (best.isEmpty()) best = r
        }
        // Nothing by them, or only the same title by someone else: look through their own albums.
        for (x in listOfNotNull(w, swapped(w))) if (best.none { apart(x, it.first) < 2 }) best = rank(x, shelf.songsBy(x.artist) + best.map { it.first })
        return best
    }
}
