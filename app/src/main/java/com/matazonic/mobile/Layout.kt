package com.matazonic.mobile

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject

/** What a row or shortcut can point at. "needs" is what you pick next, if anything. */
enum class Kind(val label: String, val needs: Need = Need.None, val row: Boolean = true, val tile: Boolean = true, val books: Boolean = false) {
    Shortcuts("Shortcuts", tile = false),
    Mixes("Your mixes", tile = false),
    ForYou("Picked for you", tile = false),
    Favourites("Favourite songs"),
    Released("Latest releases"),
    Newest("Recently added"),
    Recent("Recently played"),
    Frequent("Most played"),
    Random("Something different"),
    FavAlbums("Favourite albums"),
    Playlists("Playlists"),
    Artist("Artist", Need.Artist),
    Genre("Genre", Need.Genre),
    Decade("Decade", Need.Decade),
    Library("Library", Need.Library),
    Playlist("One playlist", Need.Playlist),
    ArtistMix("Artist mix", Need.Artist, row = false),
    GenreMix("Genre mix", Need.Genre, row = false),
    Shuffle("Shuffle everything", row = false),
    Downloads("Downloads"),
    TopSongs("Top 5 songs", tile = false),
    TopAlbums("Top 5 albums", tile = false),
    Forgotten("Forgotten music"),
    MusicYear("Your year in music", tile = false),
    Discover("Discover", tile = false),
    Journey("Sonic journey", row = false),
    MadeForYou("Made for you", row = false),

    BookContinue("Carry on listening", tile = false, books = true),
    BookShortcuts("Shortcuts", tile = false, books = true),
    BookStats("Stats & yearly review", tile = false, books = true),
    BookGoing("Also on the go", tile = false, books = true),
    BookNewest("Recently added", tile = false, books = true),
    BookPopular("Popular books right now", tile = false, books = true),
    BookEpisodes("New podcast episodes", tile = false, books = true),
    BookRandom("Something different", tile = false, books = true),
    BookAuthor("Author", Need.Author, tile = false, books = true),
    BookGenre("Book genre", Need.BookGenre, tile = false, books = true),
    BookSeries("Series", Need.Series, tile = false, books = true),
}

enum class Need(val ask: String) { None(""), Artist("Which artist?"), Genre("Which genre?"), Decade("Which decade?"), Library("Which library?"), Playlist("Which playlist?"), Author("Which author?"), BookGenre("Which genre?"), Series("Which series?") }

data class Source(val kind: Kind, val arg: String = "", val argName: String = "") {
    /** The name to show when the person hasn't typed their own. */
    val title: String
        get() = when (kind) {
            Kind.Artist, Kind.Library, Kind.Playlist, Kind.BookAuthor, Kind.BookSeries, Kind.Genre, Kind.BookGenre, Kind.Decade -> argName.ifBlank { kind.label }
            Kind.ArtistMix, Kind.GenreMix -> "$argName mix"
            else -> kind.label
        }

    fun toJson(): JSONObject = JSONObject().put("kind", kind.name).put("arg", arg).put("argName", argName)

    companion object {
        /** Null if it's something a newer version added. */
        fun of(o: JSONObject): Source? = Kind.entries.firstOrNull { it.name == o.optString("kind") }?.let { Source(it, o.optString("arg"), o.optString("argName")) }
    }
}

data class RowSpec(val id: String, val source: Source, val on: Boolean = true, val name: String = "") {
    val title get() = name.ifBlank { source.title }
}

/** The home screens' rows and shortcuts, and where they're saved. */
object Layout {
    var music by mutableStateOf(musicDefault())
        private set
    var books by mutableStateOf(booksDefault())
        private set
    /** Chosen shortcuts, or null to fill them in from the server's libraries. */
    var tiles by mutableStateOf<List<Source>?>(null)
        private set
    var recentTiles by mutableStateOf(true)
    var chips by mutableStateOf(true)
    var tileCount by mutableStateOf(6)
    var cover by mutableStateOf("medium")
    var columns by mutableStateOf(2)
    var bookColumns by mutableStateOf(3)
    var tabNames by mutableStateOf(true)
    var badges by mutableStateOf(true)
    var neonCovers by mutableStateOf(false)

    /** Width of the covers in the sideways rows. */
    val coverDp: Int get() = when (cover) { "small" -> 104; "large" -> 172; else -> 132 }

    fun musicDefault() = listOf(Kind.Shortcuts, Kind.MusicYear, Kind.Mixes, Kind.ForYou, Kind.Released, Kind.Recent, Kind.Frequent, Kind.Random, Kind.TopSongs, Kind.TopAlbums, Kind.Forgotten, Kind.Discover).map { RowSpec(it.name, Source(it)) } +
        listOf(Kind.FavAlbums, Kind.Playlists).map { RowSpec(it.name, Source(it), on = false) }

    fun booksDefault() = listOf(Kind.BookContinue, Kind.BookShortcuts, Kind.BookStats, Kind.BookGoing, Kind.BookNewest, Kind.BookPopular).map { RowSpec(it.name, Source(it)) } +
        RowSpec(Kind.BookRandom.name, Source(Kind.BookRandom), on = false)

    fun encode(rows: List<RowSpec>) = JSONArray(rows.map { JSONObject().put("id", it.id).put("on", it.on).put("name", it.name).put("source", it.source.toJson()) }).toString()

    fun decode(s: String): List<RowSpec>? = runCatching {
        JSONArray(s).objects().mapNotNull { o -> Source.of(o.getJSONObject("source"))?.let { RowSpec(o.optString("id"), it, o.optBoolean("on", true), o.optString("name")) } }
    }.getOrNull()?.distinctBy { it.id }?.takeIf { it.isNotEmpty() }

    fun load() {
        val p = Session.prefs
        music = decode(p.musicRows)?.let { mine ->
            // A home screen arranged before these existed gets them once, at the bottom. Removing them afterwards sticks.
            if (p.layoutVersion >= 5) return@let mine
            val year = if (mine.any { it.source.kind == Kind.MusicYear }) mine else mine.toMutableList().apply { add(indexOfFirst { it.source.kind == Kind.Shortcuts } + 1, RowSpec(Kind.MusicYear.name, Source(Kind.MusicYear))) }
            if (p.layoutVersion >= 4) year.also { p.musicRows = encode(it) }
            else (year + (if (p.layoutVersion >= 3) listOf(Kind.Forgotten) else listOf(Kind.TopSongs, Kind.TopAlbums, Kind.Forgotten)).filter { k -> mine.none { it.source.kind == k } }.map { RowSpec(it.name, Source(it)) }).also { p.musicRows = encode(it) }
        }?.let { mine -> if (p.layoutVersion >= 6 || mine.any { it.source.kind == Kind.Discover }) mine else mine.toMutableList().apply { add(indexOfFirst { it.source.kind == Kind.Shortcuts } + 1, RowSpec(Kind.Discover.name, Source(Kind.Discover))) }.also { p.musicRows = encode(it) } }?.let { mine -> if (p.layoutVersion >= 7) mine else discoverLower(mine).also { p.musicRows = encode(it) } }?.let { mine -> if (p.layoutVersion >= 8) mine else latestAndPicked(mine).also { p.musicRows = encode(it) } } ?: musicDefault()
        books = decode(p.bookRows)?.let { mine ->
            // A layout saved before this row existed gets it once, under the shortcuts. Removing it afterwards sticks.
            if (p.layoutVersion >= 1 || mine.any { it.source.kind == Kind.BookStats }) mine
            else mine.toMutableList().apply { add(indexOfFirst { it.source.kind == Kind.BookShortcuts } + 1, RowSpec(Kind.BookStats.name, Source(Kind.BookStats))) }.also { p.bookRows = encode(it) }
        }?.let { mine -> if (p.layoutVersion >= 2) mine else withPopular(mine).also { p.bookRows = encode(it) } } ?: booksDefault()
        p.layoutVersion = 8
        tiles = runCatching { JSONArray(p.shortcuts).objects().mapNotNull(Source::of) }.getOrNull()?.takeIf { it.isNotEmpty() }
        recentTiles = p.shortcutsShow == "recent"
        chips = p.libraryChips; tileCount = p.shortcutCount; cover = p.coverSize; columns = p.gridColumns; bookColumns = p.bookColumns; tabNames = p.tabNames
        badges = p.qualityBadges; neonCovers = p.neonCovers
    }

    /** Discover started out near the top. It now sits under the forgotten music, and can still be dragged anywhere. */
    fun discoverLower(rows: List<RowSpec>): List<RowSpec> {
        val d = rows.firstOrNull { it.source.kind == Kind.Discover } ?: return rows
        val rest = rows - d; val i = rest.indexOfFirst { it.source.kind == Kind.Forgotten }
        return if (i < 0) rest + d else rest.take(i + 1) + d + rest.drop(i + 1)
    }

    /** Latest releases takes over from Recently added, unless you'd given that row a name of your own, and Picked for you goes under the mixes. */
    fun latestAndPicked(rows: List<RowSpec>): List<RowSpec> {
        val latest = if (rows.any { it.source.kind == Kind.Released }) rows else rows.map { if (it.source.kind == Kind.Newest && it.name.isBlank()) RowSpec(Kind.Released.name, Source(Kind.Released), it.on) else it }.distinctBy { it.id }
        if (latest.any { it.source.kind == Kind.ForYou }) return latest
        val under = latest.indexOfFirst { it.source.kind == Kind.Mixes }.takeIf { it >= 0 } ?: latest.indexOfFirst { it.source.kind == Kind.Shortcuts }
        return latest.toMutableList().apply { add(under + 1, RowSpec(Kind.ForYou.name, Source(Kind.ForYou))) }
    }

    /** The popular books take the place of the new podcast episodes, wherever you'd put them. That row can still be added back. */
    fun withPopular(rows: List<RowSpec>): List<RowSpec> {
        if (rows.any { it.source.kind == Kind.BookPopular }) return rows
        val popular = RowSpec(Kind.BookPopular.name, Source(Kind.BookPopular))
        return if (rows.none { it.source.kind == Kind.BookEpisodes }) rows + popular else rows.map { if (it.source.kind == Kind.BookEpisodes) popular else it }.distinctBy { it.id }
    }

    fun rows(book: Boolean) = if (book) books else music
    fun save(book: Boolean, rows: List<RowSpec>) { if (book) { books = rows; Session.prefs.bookRows = encode(rows) } else { music = rows; Session.prefs.musicRows = encode(rows) } }
    fun saveTiles(t: List<Source>?) { tiles = t; Session.prefs.shortcuts = t?.let { JSONArray(it.map(Source::toJson)).toString() }.orEmpty() }

    /** Shortcuts to show until you choose your own. */
    fun autoTiles(libs: List<com.matazonic.mobile.Library>): List<Source> = buildList {
        add(Source(Kind.Favourites))
        if (libs.size > 1) libs.take(5).forEach { add(Source(Kind.Library, it.id, it.name)) }
        listOf(Kind.Shuffle, Kind.Frequent, Kind.Playlists, Kind.Recent, Kind.FavAlbums, Kind.Released, Kind.Downloads).forEach { add(Source(it)) }
    }

    fun <T> moved(list: List<T>, from: Int, to: Int): List<T> = if (from !in list.indices || to !in list.indices) list else list.toMutableList().apply { add(to, removeAt(from)) }
}

/** The albums behind a source, for a row or its "see all" page. */
suspend fun albumsFor(s: Source, music: Music, size: Int = 20): List<Album> = when (s.kind) {
    Kind.Released -> music.latest(size)
    Kind.Newest -> music.albums("newest", size)
    Kind.Recent -> music.albums("recent", size)
    Kind.Frequent -> music.albums("frequent", size)
    Kind.Random -> music.albums("random", size)
    Kind.FavAlbums -> music.albums("starred", size)
    Kind.Artist -> music.api.artist(s.arg).second.sortedByDescending { it.year }
    Kind.Genre -> music.api.albumList("byGenre", size, null, extra = listOf("genre" to s.arg))
    Kind.Decade -> music.albumsBetween(s.arg.toInt(), s.arg.toInt() + 9, size)
    Kind.Library -> music.api.albumList("newest", size, s.arg)
    else -> emptyList()
}

/** Opens (or plays) what a shortcut or row heading points at. */
fun Nav.open(s: Source, title: String = s.title) {
    when (s.kind) {
        Kind.Favourites -> go(Page.Favourites)
        Kind.Forgotten -> go(Page.Forgotten)
        Kind.MusicYear -> musicReview = reviewYear()
        Kind.Journey -> go(Page.Journey)
        Kind.MadeForYou -> madeForYou()
        Kind.Released -> go(Page.Albums(title, "released"))
        Kind.Newest -> go(Page.Albums(title, "newest"))
        Kind.Recent -> go(Page.Albums(title, "recent"))
        Kind.Frequent, Kind.TopAlbums -> go(Page.Albums(title, "frequent"))
        Kind.Random -> go(Page.Albums(title, "random"))
        Kind.FavAlbums -> go(Page.Albums(title, "starred"))
        Kind.Playlists -> { libraryTab.intValue = 0; tab(Tab.Library) }
        Kind.Artist -> go(Page.ArtistPage(s.arg, s.argName))
        Kind.Genre -> go(Page.Albums(title, "byGenre", genre = s.arg))
        Kind.Decade -> go(Page.Albums(title, "byYear", from = s.arg.toInt()))
        Kind.Library -> go(Page.Albums(title, "alphabeticalByName", s.arg))
        Kind.Playlist -> go(Page.PlaylistPage(s.arg, s.argName))
        Kind.ArtistMix -> Player.playFrom(message = "Mixing ${s.argName}…", chosen = true) { it.artistRadio(Artist(s.arg, s.argName, null, 0)) }
        Kind.GenreMix -> Player.playFrom(message = "Mixing ${s.argName}…", chosen = true) { it.randomSongs(100, null, s.arg) }
        Kind.Shuffle -> Player.playFrom(message = "Shuffling your library…") { a -> Music(a) { Session.prefs.libraries }.randomSongs(200) }
        Kind.Downloads -> tab(Tab.Downloads)
        else -> Unit
    }
}

fun tileArt(s: Source): Any = when (s.kind) {
    Kind.Favourites -> R.drawable.mix_rock
    Kind.Forgotten -> R.drawable.mix_jazz
    Kind.Journey -> R.drawable.mix_ambient
    Kind.MadeForYou -> R.drawable.mix_soul
    Kind.Shuffle -> R.drawable.mix_disco
    Kind.Frequent -> R.drawable.mix_nownum
    Kind.Playlists, Kind.Playlist -> R.drawable.mix_indie
    Kind.FavAlbums -> R.drawable.mix_soul
    Kind.Newest, Kind.Released -> R.drawable.mix_pop
    Kind.Random -> R.drawable.mix_ambient
    Kind.Downloads -> R.drawable.mix_electronic
    Kind.Artist, Kind.ArtistMix -> Session.api?.coverUrl("ar-" + s.arg.removePrefix("ar-"), 200) ?: R.drawable.mix_generic
    Kind.Genre, Kind.GenreMix, Kind.Library -> MixArt.forGenre(s.argName)
    else -> R.drawable.mix_generic
}
