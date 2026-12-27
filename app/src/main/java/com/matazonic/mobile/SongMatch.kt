package com.matazonic.mobile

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

    private fun names(artist: String): Set<String> =
        (artist.split(Regex("\\s*(?:,|;|/|&|•|\\s(?:and|x|with|vs\\.?|feat\\.?|ft\\.?|featuring)\\s)\\s*", RegexOption.IGNORE_CASE)) + artist).map { norm(it).removePrefix("the ") }.filter { it.isNotBlank() }.toSet()

    fun check(w: Wanted, s: Song): Sure {
        val (a, av) = parts(w.title); val (b, bv) = parts(s.title)
        val same = a == b || norm(w.title) == norm(s.title)
        val by = w.artist.isBlank() || names(w.artist).any { it in names(s.artist) }
        val gap = if (w.seconds > 0 && s.duration > 0) kotlin.math.abs(w.seconds - s.duration) else 0
        if (same && by) return if (av == bv && gap <= 20 && w.artist.isNotBlank()) Sure.Yes else Sure.Maybe
        val x = a.split(' ').toSet(); val y = b.split(' ').toSet(); val alike = x.intersect(y).size.toDouble() / x.union(y).size
        return if ((by && w.artist.isNotBlank() && alike >= 0.6 && gap <= 20) || (same && w.seconds > 0 && gap <= 3)) Sure.Maybe else Sure.No
    }

    /** Your songs that could be it, best first. */
    fun rank(w: Wanted, songs: List<Song>): List<Pair<Song, Sure>> = songs.distinctBy { it.id }.map { it to check(w, it) }.filter { it.second != Sure.No }.sortedWith(
        compareBy<Pair<Song, Sure>> { it.second }.thenBy { parts(w.title).second != parts(it.first.title).second }
            .thenBy { w.album.isBlank() || parts(w.album).first != parts(it.first.album).first }
            .thenBy { if (w.seconds > 0) kotlin.math.abs(w.seconds - it.first.duration) / 5 else 0 }.thenBy { it.first.tier?.ordinal ?: 9 })

    /** Video titles often have the artist in them: "Artist - Title (Official Video)". */
    fun swapped(w: Wanted): Wanted? = w.title.split(Regex("\\s[-–—]\\s"), 2).takeIf { it.size == 2 && norm(it[1]).split(' ').none { x -> x == "remaster" || x == "remastered" } }?.let { w.copy(title = it[1], artist = it[0]) }

    /** What to ask the server for, most exact first. */
    fun searches(w: Wanted): List<String> {
        val t = parts(w.title).first; val by = w.artist.split(Regex("[,;/&•]|\\s(?:feat|ft)", RegexOption.IGNORE_CASE)).first().trim()
        val asWritten = w.title.replace(Regex("[(\\[][^)\\]]*[)\\]]"), " ").replace(Regex("\\s+"), " ").trim()
        return listOf("$t ${norm(by)}".trim(), t, asWritten).distinctBy { it.lowercase() }.filter { it.length > 1 }
    }

    suspend fun find(api: Subsonic, w: Wanted): List<Pair<Song, Sure>> {
        var best = emptyList<Pair<Song, Sure>>()
        for (x in listOfNotNull(w, swapped(w))) for (q in searches(x)) {
            val r = rank(x, api.search(q).songs)
            if (r.firstOrNull()?.second == Sure.Yes) return r
            if (best.isEmpty()) best = r
        }
        return best
    }
}
