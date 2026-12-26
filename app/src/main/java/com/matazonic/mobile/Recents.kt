package com.matazonic.mobile

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.time.OffsetDateTime

/** Something you played: a whole album, or one song on its own. */
data class Played(val song: Song, val album: Boolean, val at: Long) {
    val id get() = if (album) "al:${song.albumId}" else "s:${song.id}"
}

/** What was played last on this phone, topped up with what the server saw played elsewhere (TV, PC…). */
object Recents {
    var list by mutableStateOf<List<Played>>(emptyList())
        private set

    fun load() {
        list = runCatching { JSONArray(Session.prefs.recents).objects().map { Played(Song.fromJson(it.getJSONObject("song")), it.optBoolean("album"), it.optLong("at")) } }.getOrDefault(emptyList())
    }

    /** Newest first, with no repeats. Playing an album replaces its single songs, so it doesn't show twice. */
    fun with(list: List<Played>, p: Played): List<Played> =
        (listOf(p) + list.filter { it.id != p.id && !(p.album && it.song.albumId == p.song.albumId) }).take(20)

    fun add(s: Song, album: Boolean) {
        list = with(list, Played(s, album && s.albumId.isNotBlank(), System.currentTimeMillis()))
        Session.prefs.recents = JSONArray(list.map { JSONObject().put("song", it.song.toJson()).put("album", it.album).put("at", it.at) }).toString()
    }

    fun clear() { list = emptyList(); Session.prefs.recents = "" }

    private fun time(s: String) = runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrDefault(0L)

    /** This phone's plays and the server's recently played albums, in time order. */
    fun merged(mine: List<Played>, server: List<Album>, count: Int): List<Played> {
        val have = mine.map { it.song.albumId }.toSet()
        val more = server.filter { it.id !in have }.map { a -> Played(Song(a.id, a.name, a.artist, a.name, a.coverArt, 0, 0, albumId = a.id, artistId = a.artistId), true, time(a.played)) }
        return (mine + more).sortedByDescending { it.at }.take(count)
    }
}
