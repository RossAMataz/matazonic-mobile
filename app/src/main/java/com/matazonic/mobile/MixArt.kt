package com.matazonic.mobile

/** Picks a picture for a genre mix from the genre's name (the artwork is bundled with the app). */
object MixArt {
    private val rules: List<Pair<List<String>, Int>> = listOf(
        listOf("hi res", "hi-res", "hires", "high res", "high-res", "highres") to R.drawable.mix_hires,
        listOf("nownum", "now that", "now 1", "now 2", "now 3", "now 4", "now 5", "now 6", "now 7", "now 8", "now 9", "chart", "hits") to R.drawable.mix_nownum,
        listOf("christmas", "xmas", "holiday", "festive") to R.drawable.mix_christmas,
        listOf("kid", "children", "nursery", "disney") to R.drawable.mix_kids,
        listOf("soundtrack", "score", "film", "movie", " ost ", "musical", "stage", "tv theme", "game") to R.drawable.mix_soundtrack,
        listOf("metal", "hardcore", "grindcore", "thrash", "doom") to R.drawable.mix_metal,
        listOf("punk", " emo ", "grunge") to R.drawable.mix_punk,
        listOf("hip hop", "hip-hop", "hiphop", "rap", "grime", "trap", "drill") to R.drawable.mix_hiphop,
        listOf("disco", "funk", "boogie") to R.drawable.mix_disco,
        listOf("electro", "edm", "techno", "house", "trance", "dance", "drum", "dnb", "dubstep", "synth", "garage", "rave", "club") to R.drawable.mix_electronic,
        listOf("reggae", "ska", "dub", "dancehall", "calypso") to R.drawable.mix_reggae,
        listOf("soul", "r&b", "rnb", "r and b", "motown", "gospel") to R.drawable.mix_soul,
        listOf("jazz", "swing", "bossa", "big band", "bebop") to R.drawable.mix_jazz,
        listOf("blues") to R.drawable.mix_blues,
        listOf("classical", "orchestr", "opera", "baroque", "symphon", "piano", "choral", "chamber") to R.drawable.mix_classical,
        listOf("country", "americana", "bluegrass", "western") to R.drawable.mix_country,
        listOf("celtic", "scottish", "irish", "trad", "gaelic", "bagpipe") to R.drawable.mix_celtic,
        listOf("folk", "acoustic", "singer", "songwriter") to R.drawable.mix_folk,
        listOf("ambient", "chill", "lounge", "new age", "relax", "lofi", "lo-fi", "sleep", "easy") to R.drawable.mix_ambient,
        listOf("latin", "salsa", "reggaeton", "samba", "tango", "flamenco", "mariachi", "cumbia") to R.drawable.mix_latin,
        listOf("indie", "alternative", "alt ", "shoegaze", "britpop") to R.drawable.mix_indie,
        listOf("rock", "classic rock", "hard rock", "prog") to R.drawable.mix_rock,
        listOf("pop", "k-pop", "kpop", "teen", "boy band", "girl group") to R.drawable.mix_pop,
    )

    /** Your own covers, kept on the phone so app updates leave them alone: rock.jpg is used for rock, and so on. */
    @Volatile private var own: Map<String, java.io.File> = emptyMap()

    /** Copies in any covers built into a personal version of the app, then finds the ones on this phone. */
    fun init(context: android.content.Context) {
        val dir = java.io.File(context.filesDir, "covers")
        try {
            val names = context.assets.list("covers").orEmpty()
            val mark = java.io.File(dir, "from")
            if (names.isNotEmpty() && (!mark.exists() || mark.readText() != "${BuildConfig.VERSION_CODE}")) {
                dir.mkdirs()
                names.forEach { n -> context.assets.open("covers/$n").use { i -> java.io.File(dir, n).outputStream().use { i.copyTo(it) } } }
                mark.writeText("${BuildConfig.VERSION_CODE}")
            }
        } catch (e: java.io.IOException) { /* The usual pictures are used instead. */ }
        own = dir.listFiles().orEmpty().filter { it.extension == "jpg" }.associateBy { it.nameWithoutExtension }
    }

    private val ownNames = mapOf(
        R.drawable.mix_nownum to "hits", R.drawable.mix_christmas to "christmas", R.drawable.mix_metal to "metal", R.drawable.mix_punk to "punk", R.drawable.mix_hiphop to "hiphop", R.drawable.mix_electronic to "electronic",
        R.drawable.mix_soul to "rnb", R.drawable.mix_blues to "blues", R.drawable.mix_country to "country", R.drawable.mix_folk to "folk", R.drawable.mix_rock to "rock", R.drawable.mix_pop to "pop",
    )

    /** Your own covers have words on them, so these only go where the words are right: no "Punk Rock" on grunge. */
    private val onlyFor = mapOf("punk" to listOf("punk"), "folk" to listOf("folk"), "rnb" to listOf("r&b", "rnb", "r and b"))

    /** Your own cover for this genre if you have one, or the app's picture. */
    fun forGenre(name: String): Any {
        val usual = bundled(name)
        // One made for exactly this kind of music comes first: gospel.jpg for gospel, hires.jpg for "Hi Res", "Hi-Res" or "HiRes".
        val plain = name.lowercase().filter(Char::isLetterOrDigit)
        own.keys.filter { it !in ownNames.values && plain.contains(it) }.maxByOrNull { it.length }?.let { return own.getValue(it) }
        val key = ownNames[usual] ?: return usual
        val fits = onlyFor[key]?.any { name.lowercase().contains(it) } ?: true
        return own[key]?.takeIf { fits } ?: usual
    }

    /** The app's picture for this genre; a record-style picture when nothing matches. */
    fun bundled(name: String): Int {
        val n = " " + name.lowercase().replace('_', ' ') + " "
        return rules.firstOrNull { (keys, _) -> keys.any { n.contains(it) } }?.second ?: R.drawable.mix_generic
    }
}
