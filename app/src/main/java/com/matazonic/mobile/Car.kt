package com.matazonic.mobile

import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaConstants
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.Request
import java.io.File
import java.io.FileNotFoundException

/**
 * What Android Auto shows. Every entry has a short code for an id: "al:12" opens an album, "s:al:12~34" plays song 34 out of it,
 * "sh:" shuffles whatever follows, "b:" is a book. Lists are kept short and flat, because someone's driving.
 */
@androidx.annotation.OptIn(UnstableApi::class)
object Car {
    const val ROOT = "root"
    class Start(val items: List<MediaItem>, val index: Int, val ms: Long)

    private val prefs get() = Session.prefs
    private val pkg get() = Session.app.packageName
    private fun res(id: Int): Uri = Uri.parse("android.resource://$pkg/$id")
    /** Pictures are handed over by the app itself, so the car never sees the server or your login. */
    private fun art(kind: String, id: String?): Uri? = id?.takeIf { it.isNotBlank() }?.let { Uri.Builder().scheme("content").authority("$pkg.art").appendPath(kind).appendPath(it).build() }
    private fun mix(genre: String): Uri = when (val a = MixArt.forGenre(genre)) { is Int -> res(a); else -> art("mix", genre)!! }

    private fun item(id: String, title: String, sub: String?, art: Uri?, opens: Boolean, group: String? = null, grid: Boolean? = null, done: Double? = null) = MediaItem.Builder().setMediaId(id).setMediaMetadata(
        MediaMetadata.Builder().setTitle(title).setSubtitle(sub).setArtist(sub).setArtworkUri(art).setIsBrowsable(opens).setIsPlayable(!opens)
            .setMediaType(if (opens) MediaMetadata.MEDIA_TYPE_FOLDER_MIXED else MediaMetadata.MEDIA_TYPE_MUSIC)
            .setExtras(Bundle().apply {
                group?.let { putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, it) }
                grid?.let { g -> val style = if (g) MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM else MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
                    putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, style); putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, style) }
                done?.let { putInt(MediaConstants.EXTRAS_KEY_COMPLETION_STATUS, if (it >= 0.98) MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_FULLY_PLAYED else if (it <= 0.0) MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_NOT_PLAYED else MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_PARTIALLY_PLAYED)
                    putDouble(MediaConstants.EXTRAS_KEY_COMPLETION_PERCENTAGE, it.coerceIn(0.0, 1.0)) }
            }).build()).build()

    fun root(): MediaItem = item(ROOT, "Matazonic", null, null, true)
    private fun album(a: Album, group: String? = null, play: Boolean = false) = item(if (play) "alp:${a.id}" else "al:${a.id}", a.name, a.artist, art("music", a.coverArt), !play, group)
    private fun book(b: Book, group: String) = item("b:${placeKey(b.id, b.episodeId)}", b.episodeTitle ?: b.title, if (b.left > 0 && b.progress > 0) "${span(b.left)} left" else b.author, art("book", b.id), false, group, done = b.progress.takeIf { it > 0 })
    private fun saved(b: SavedBook, group: String) = item("b:${b.key}", b.title, b.author, art("book", b.id), false, group)

    /** The songs behind a code, kept for a few minutes so tapping one in a long list doesn't fetch the list again. */
    private val lists = object : LinkedHashMap<String, Pair<Long, List<Song>>>() { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Pair<Long, List<Song>>>) = size > 8 }
    private suspend fun songs(code: String): List<Song> {
        synchronized(lists) { lists[code] }?.takeIf { System.currentTimeMillis() - it.first < 10 * 60_000 }?.let { return it.second }
        val arg = code.substringAfter(':', "")
        if (code == "dl") return Downloads.done.values.sortedWith(compareBy({ it.artist.lowercase() }, { it.album.lowercase() }, { it.disc }, { it.track }))
        if (Session.offline) return Downloads.album(arg)?.songs ?: throw SubsonicException("You're offline")
        val api = api(); val music = Music(api) { prefs.libraries }
        val l = when (code.substringBefore(':')) {
            "al", "alp" -> api.album(arg).second
            "pl" -> api.playlist(arg).second
            "fav" -> api.starredSongs()
            "top" -> music.topSongs(50).map { it.song }
            "forgot" -> music.forgotten(50).map { it.first }
            "g" -> api.randomSongs(100, null, arg)
            "all" -> music.randomSongs(200)
            "ar" -> api.artistRadio(Artist(arg, "", null, 0))
            else -> emptyList()
        }
        // A mix is a new one every time.
        if (l.isNotEmpty() && code.substringBefore(':') !in setOf("g", "all", "ar")) synchronized(lists) { lists[code] = System.currentTimeMillis() to l }
        return l
    }
    private fun api() = Session.api ?: throw SubsonicException("Open Matazonic on your phone and sign in first")

    /** A list of songs with a shuffle button at the top. */
    private suspend fun page(code: String): List<MediaItem> {
        val l = songs(code)
        return (if (l.size > 1) listOf(item("sh:$code", "Shuffle", if (l.size == 1) "1 song" else "${l.size} songs", res(R.drawable.car_shuffle), false)) else emptyList()) +
            l.take(500).map { item("s:$code~${it.id}", it.title, it.artist, art("music", it.coverArt), false, grid = false) }
    }

    suspend fun children(id: String): List<MediaItem> {
        val arg = id.substringAfter(':', "")
        if (Session.offline) return when (id) {
            ROOT -> listOfNotNull(if (prefs.musicSide) item("saved", "Music", null, res(R.drawable.car_library), true, grid = false) else null, if (prefs.booksSide) item("books", "Audiobooks", null, res(R.drawable.car_book), true, grid = false) else null)
            "saved" -> Downloads.albums().let { a -> if (a.isEmpty()) emptyList() else listOf(item("sh:dl", "Shuffle all downloads", null, res(R.drawable.car_shuffle), false)) + a.map { item("al:${it.key}", it.name, it.artist, art("music", it.songs[0].coverArt), true) } }
            "books" -> SavedBooks.finished.map { saved(it, "On this phone") }
            else -> page(id)
        }
        if (!Session.inside) return emptyList()
        // Only audiobooks in use.
        if (Session.api == null && id == ROOT) return listOf(item("books", "Audiobooks", null, res(R.drawable.car_book), true, grid = true))
        val api by lazy { api() }; val music by lazy { Music(api) { prefs.libraries } }
        return when (id.substringBefore(':')) {
            ROOT -> listOfNotNull(
                item("home", "Home", null, res(R.drawable.car_home), true, grid = true), item("library", "Library", null, res(R.drawable.car_library), true, grid = false),
                item("lists", "Playlists", null, res(R.drawable.car_list), true, grid = false), if (prefs.booksOn) item("books", "Audiobooks", null, res(R.drawable.car_book), true, grid = true) else null,
            )
            "home" -> coroutineScope {
                val server = async { runCatching { music.albums("recent", 12) }.getOrDefault(emptyList()) }
                val genres = async { runCatching { api.genres() }.getOrDefault(emptyList()).sortedByDescending { it.albumCount }.take(8) }
                val new = async { runCatching { music.albums("newest", 8) }.getOrDefault(emptyList()) }
                listOf(item("sh:all", "Shuffle everything", "Your library", res(R.drawable.mix_disco), false, "Quick start"), item("sh:fav", "Favourites", "Shuffled", res(R.drawable.mix_rock), false, "Quick start"), item("sh:forgot", "Forgotten music", "Shuffled", res(R.drawable.mix_jazz), false, "Quick start")) +
                    Recents.merged(Recents.list, server.await(), 8).map { p -> val s = p.song; if (p.album) item("alp:${s.albumId}", s.album, s.artist, art("music", s.coverArt), false, "Played lately") else item("one:${s.id}", s.title, s.artist, art("music", s.coverArt), false, "Played lately").also { singles[s.id] = s } } +
                    genres.await().map { item("g:${it.name}", "${it.name} mix", null, mix(it.name), false, "Your mixes") } + new.await().map { album(it, "Recently added", play = true) }
            }
            "library" -> listOf(
                item("fav", "Favourite songs", null, res(R.drawable.mix_rock), true), item("top", "Most played songs", null, res(R.drawable.mix_nownum), true), item("forgot", "Forgotten music", null, res(R.drawable.mix_jazz), true),
                item("as:newest", "Recently added albums", null, res(R.drawable.mix_pop), true, grid = true), item("as:frequent", "Most played albums", null, res(R.drawable.mix_soul), true, grid = true), item("as:starred", "Favourite albums", null, res(R.drawable.mix_indie), true, grid = true),
                item("artists", "Artists", null, res(R.drawable.mix_folk), true, grid = false), item("saved", "On this phone", null, res(R.drawable.mix_electronic), true, grid = false),
            )
            "as" -> music.albums(arg, 60).map { album(it) }
            // A letter at a time: nobody should be scrolling a thousand names at the wheel.
            "artists" -> api.artists().groupBy { letter(it.name) }.toSortedMap(compareBy({ it == "#" }, { it })).map { (l, a) -> item("letter:$l", l, if (a.size == 1) "1 artist" else "${a.size} artists", null, true, grid = false) }
            "letter" -> api.artists().filter { letter(it.name) == arg }.map { item("artist:${it.id}", it.name, if (it.albumCount == 1) "1 album" else "${it.albumCount} albums", art("music", it.coverArt), true, grid = true) }
            "artist" -> listOf(item("ar:$arg", "Artist radio", "Them and others like them", res(R.drawable.car_shuffle), false)) + api.artist(arg).second.sortedByDescending { it.year }.map { album(it) }
            "saved" -> Downloads.albums().let { a -> if (a.isEmpty()) emptyList() else listOf(item("sh:dl", "Shuffle all downloads", null, res(R.drawable.car_shuffle), false)) + a.map { item("al:${it.key}", it.name, it.artist, art("music", it.songs[0].coverArt), true) } }
            "lists" -> api.playlists().map { item("pl:${it.id}", it.name, if (it.songCount == 1) "1 song" else if (it.songCount == 0) null else "${it.songCount} songs", art("music", it.coverArt), true, grid = false) }
            "books" -> coroutineScope {
                val going = async { runCatching { Books.inProgress() } }
                val new = async { runCatching { Books.libraries().filter { !it.podcasts }.flatMap { Books.items(it, newest = true, limit = 12) } }.getOrDefault(emptyList()) }
                val g = going.await().getOrNull()
                // The audiobook server can't be reached: whatever is on the phone still plays.
                if (g == null) SavedBooks.finished.map { saved(it, "On this phone") }
                else { val have = g.map { it.id }.toSet(); g.take(12).map { book(it, "Carry on listening") } + SavedBooks.finished.filter { it.id !in have }.map { saved(it, "On this phone") } + new.await().filter { it.id !in have && SavedBooks.get(it.id) == null }.map { book(it, "Recently added") } }
            }
            else -> page(id)
        }
    }
    private val singles = HashMap<String, Song>()
    private fun letter(name: String) = java.text.Normalizer.normalize(name.trim().removePrefix("The ").ifBlank { name }, java.text.Normalizer.Form.NFD).firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.takeIf { it in 'A'..'Z' }?.toString() ?: "#"

    /** Turns something tapped in the car into music, or null when it isn't one of these codes. */
    suspend fun start(id: String): Start? {
        val arg = id.substringAfter(':', "")
        return when (id.substringBefore(':')) {
            "s" -> { val l = songs(arg.substringBeforeLast('~')); music(l, l.indexOfFirst { it.id == arg.substringAfterLast('~') }.coerceAtLeast(0)) }
            "sh" -> music(songs(arg).shuffled())
            "alp" -> music(songs("al:$arg"))
            "one" -> singles[arg]?.let { music(listOf(it)) }
            "g", "ar" -> music(songs(id))
            "b" -> book(arg)
            else -> null
        }
    }
    private fun music(l: List<Song>, at: Int = 0): Start {
        if (l.isEmpty()) throw SubsonicException("There's nothing to play here")
        // The whole of a huge list would be slow to hand over, and nobody drives that far.
        val from = (at - 50).coerceAtLeast(0)
        return Start(Player.ready(l.drop(from).take(400)), at - from, 0)
    }
    private suspend fun book(key: String): Start {
        val r = Books.open(key.substringBefore('/'), "this book", key.substringAfter('/', "").ifBlank { null }, null)
        Player.readyForBook()
        return Start(r.items, r.index, r.ms)
    }

    /** What was on last, for a car or headset that just says "play". */
    suspend fun again(): Start? {
        if (prefs.lastWasBook) runCatching { org.json.JSONObject(prefs.savedBook).optString("key") }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return book(it) }
        val o = runCatching { org.json.JSONObject(prefs.savedQueue) }.getOrNull() ?: return null
        val l = o.optJSONArray("songs")?.objects()?.map(Song::fromJson).orEmpty()
        return if (l.isEmpty()) null else Start(Player.ready(l), o.optInt("index").coerceIn(0, l.lastIndex), 0)
    }

    private fun plain(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).lowercase().replace("&", "and").filter(Char::isLetterOrDigit).removePrefix("the")

    /** "Play Fix You by Coldplay on Matazonic". The closest thing of that exact name wins: a playlist, artist, album, song, then a book. */
    suspend fun ask(said: String): Start {
        val q = said.trim()
        if (q.isBlank()) { again()?.let { return it }; if (Session.api != null || Session.offline) return music(songs("all").shuffled()) }
        if (Session.offline) {
            SavedBooks.finished.firstOrNull { plain(it.title) == plain(q) }?.let { return book(it.key) }
            val l = songs("dl"); val hit = l.filter { plain(it.artist) == plain(q) || plain(it.album) == plain(q) }.ifEmpty { l.filter { plain(it.title).contains(plain(q)) } }
            return music(hit)
        }
        if (Session.api == null && prefs.booksOn) {
            // Only audiobooks in use: the one asked for, or whatever's on the go.
            val going = Books.inProgress(); val want = plain(q.removePrefix("the book ").removePrefix("my book "))
            val all = going + Books.libraries().filter { !it.podcasts }.flatMap { Books.items(it) }
            val hit = if (q.isBlank() || want in setOf("mybook", "myaudiobook", "audiobook", "matazonic")) going.firstOrNull() else all.firstOrNull { plain(it.title) == want } ?: all.firstOrNull { plain(it.title).contains(want) || plain(it.author) == want }
            return book(placeKey((hit ?: throw SubsonicException("Couldn't find $q")).id, hit.episodeId))
        }
        val api = api(); val w = plain(q)
        if (w in setOf("music", "mymusic", "something", "somemusic", "matazonic")) return music(songs("all"))
        if (w in setOf("myfavourites", "favourites", "myfavorites", "favorites", "likedsongs")) return music(songs("fav").shuffled())
        runCatching { api.playlists() }.getOrDefault(emptyList()).firstOrNull { plain(it.name) == w || plain(it.name) + "playlist" == w }?.let { return music(songs("pl:${it.id}")) }
        val by = Regex("^(.+?) by (.+)$", RegexOption.IGNORE_CASE).find(q)
        if (by != null) {
            val (what, who) = by.destructured; val r = api.search("$what $who")
            fun his(a: String) = plain(a).contains(plain(who))
            r.songs.firstOrNull { plain(it.title) == plain(what) && his(it.artist) }?.let { return music(api.songRadio(it, 40)) }
            r.albums.firstOrNull { plain(it.name) == plain(what) && his(it.artist) }?.let { return music(songs("al:${it.id}")) }
            r.songs.firstOrNull { his(it.artist) }?.let { return music(api.songRadio(it, 40)) }
        }
        val r = api.search(q)
        r.artists.firstOrNull { plain(it.name) == w }?.let { a -> val own = api.artist(a.id).second.take(12).flatMap { songs("al:${it.id}") }; if (own.isNotEmpty()) return music(own.shuffled()) }
        val book = if (prefs.booksOn) runCatching { Books.inProgress() + Books.libraries().filter { !it.podcasts }.flatMap { Books.items(it) } }.getOrDefault(emptyList()) else emptyList()
        r.albums.firstOrNull { plain(it.name) == w }?.let { return music(songs("al:${it.id}")) }
        r.songs.firstOrNull { plain(it.title) == w }?.let { return music(api.songRadio(it, 40)) }
        book.firstOrNull { plain(it.title) == w || plain(it.title) == plain(q.removePrefix("the book ").removePrefix("my book ")) }?.let { return book(placeKey(it.id, it.episodeId)) }
        runCatching { api.genres() }.getOrDefault(emptyList()).firstOrNull { plain(it.name) == w || plain(it.name) + "music" == w }?.let { return music(songs("g:${it.name}")) }
        r.songs.firstOrNull()?.let { return music(api.songRadio(it, 40)) }
        r.albums.firstOrNull()?.let { return music(songs("al:${it.id}")) }
        book.firstOrNull { plain(it.title).contains(w) }?.let { return book(placeKey(it.id, it.episodeId)) }
        throw SubsonicException("Couldn't find $q")
    }

    /** Typed or spoken into the car's own search box. */
    suspend fun find(q: String): List<MediaItem> {
        if (q.isBlank() || Session.offline) return emptyList()
        val r = Session.api?.search(q) ?: SearchResult(emptyList(), emptyList(), emptyList())
        r.songs.forEach { singles[it.id] = it }
        val books = if (prefs.booksOn) runCatching { Books.libraries().filter { !it.podcasts }.flatMap { Books.items(it) } }.getOrDefault(emptyList()).filter { it.title.contains(q, true) || it.author.contains(q, true) }.take(10) else emptyList()
        return r.artists.take(4).map { item("artist:${it.id}", it.name, "Artist", art("music", it.coverArt), true, "Artists") } + r.albums.take(8).map { album(it, "Albums") } +
            r.songs.take(20).map { item("one:${it.id}", it.title, it.artist, art("music", it.coverArt), false, "Songs") } + books.map { book(it, "Audiobooks") }
    }
}

/** Hands cover pictures to the car. It only ever gives out artwork, by its id, and never says where it came from. */
class ArtProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = "image/jpeg"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val (kind, id) = uri.pathSegments.takeIf { it.size == 2 && mode == "r" } ?: throw FileNotFoundException()
        Session.ready(context!!)
        if (kind == "mix") (MixArt.forGenre(id) as? File)?.let { return ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }
        if (kind !in setOf("music", "book") || !id.matches(Regex("[A-Za-z0-9_-]{1,120}"))) throw FileNotFoundException()
        val dir = File(context!!.cacheDir, "car").apply { mkdirs() }
        val f = File(dir, "$kind-$id")
        if (!f.exists()) {
            val url = (if (kind == "music") Session.api?.coverUrl(id, 400) else Books.cover(id)) ?: throw FileNotFoundException()
            if (url.startsWith("file:")) return ParcelFileDescriptor.open(File(Uri.parse(url).path!!), ParcelFileDescriptor.MODE_READ_ONLY)
            val part = File.createTempFile("art", null, dir)
            try {
                Subsonic.http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                    if (!r.isSuccessful || r.header("Content-Type").orEmpty().startsWith("application/")) throw FileNotFoundException()
                    part.outputStream().use { o -> r.body!!.byteStream().copyTo(o) }
                }
                part.renameTo(f)
            } catch (e: java.io.IOException) { throw FileNotFoundException() } finally { part.delete() }
            dir.listFiles()?.takeIf { it.size > 400 }?.sortedBy { it.lastModified() }?.take(100)?.forEach { it.delete() }
        }
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = null
    override fun insert(u: Uri, v: ContentValues?) = null
    override fun delete(u: Uri, s: String?, a: Array<String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
}
