package com.matazonic.mobile

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.graphics.toArgb
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.transform.RoundedCornersTransformation
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** What the home screen widget is showing. */
data class WidgetState(val title: String, val sub: String, val art: String?, val playing: Boolean, val book: Boolean, /** The book to carry on with, when something else is on: id, episode and title. */ val carryOn: Triple<String, String?, String>?)

/** The home screen widget: what's on, its buttons, and the book you're part-way through. */
object Widget {
    private const val DO = "com.matazonic.mobile.WIDGET"
    private val scope = MainScope()
    private var shown: WidgetState? = null
    private var job: Job? = null

    /** From the player when it's running, otherwise from what was on last. */
    fun state(): WidgetState {
        val p = Session.prefs
        val b = runCatching { JSONObject(p.savedBook) }.getOrNull()?.takeIf { it.optString("id").isNotBlank() }
        val book = b?.let { Triple(it.getString("id"), it.optString("episode").ifBlank { null }, it.optString("title")) }
        if (Player.hasMedia) return WidgetState(Player.title, Player.artist, Player.artUri, Player.isPlaying, Player.isBook, book.takeIf { !Player.isBook })
        if (p.lastWasBook && b != null) return WidgetState(b.optString("title"), b.optString("author"), Books.cover(b.getString("id"), 400), false, true, null)
        val s = runCatching { JSONObject(p.savedQueue).let { q -> q.getJSONArray("songs").getJSONObject(q.optInt("index")) } }.getOrNull()?.let(Song::fromJson)
        return if (s != null && p.restoreQueue) WidgetState(s.title, s.artist, Session.api?.coverUrl(s.coverArt), false, false, book) else WidgetState("", "", null, false, false, book)
    }

    private fun ids(c: Context) = AppWidgetManager.getInstance(c).getAppWidgetIds(ComponentName(c, WidgetProvider::class.java))

    /** Called whenever the player changes. Does nothing unless there's a widget and something in it is different. */
    fun changed() {
        val now = state(); if (now == shown) return
        shown = now
        val c = Session.app
        if (runCatching { ids(c).isEmpty() }.getOrDefault(true)) return
        job?.cancel(); job = scope.launch { delay(150); draw(c) }
    }

    suspend fun draw(c: Context) {
        val m = AppWidgetManager.getInstance(c); val s = state()
        val art = s.art?.let { u ->
            val r = c.imageLoader.execute(ImageRequest.Builder(c).data(u).size(220).allowHardware(false).transformations(RoundedCornersTransformation(34f)).build())
            ((r as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap
        }
        ids(c).forEach { id -> m.updateAppWidget(id, views(c, s, art, tall = m.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0) >= 110)) }
    }

    fun views(c: Context, s: WidgetState, art: Bitmap?, tall: Boolean): RemoteViews = RemoteViews(c.packageName, R.layout.widget).apply {
        val on = s.title.isNotBlank()
        setTextViewText(R.id.w_title, if (on) s.title else "Matazonic"); setTextViewText(R.id.w_sub, if (on) s.sub else "Tap to choose something to play")
        if (art != null) setImageViewBitmap(R.id.w_art, art) else setImageViewResource(R.id.w_art, R.drawable.ic_note)
        val buttons = if (on) View.VISIBLE else View.GONE
        listOf(R.id.w_prev, R.id.w_play, R.id.w_next).forEach { setViewVisibility(it, buttons) }
        setImageViewResource(R.id.w_play, if (s.playing) R.drawable.w_pause else R.drawable.w_play)
        setContentDescription(R.id.w_play, if (s.playing) "Pause" else "Play")
        setContentDescription(R.id.w_prev, if (s.book) "Skip back" else "Previous"); setContentDescription(R.id.w_next, if (s.book) "Skip forward" else "Next")
        setViewVisibility(R.id.w_book, if (tall && s.carryOn != null) View.VISIBLE else View.GONE)
        s.carryOn?.let { setTextViewText(R.id.w_book_title, "Carry on: ${it.third}") }
        val text = Look.palette.ink.toArgb(); val quiet = Look.palette.muted.toArgb()
        listOf(R.id.w_title, R.id.w_book_title).forEach { setTextColor(it, text) }; setTextColor(R.id.w_sub, quiet)
        listOf(R.id.w_prev, R.id.w_next).forEach { setInt(it, "setColorFilter", text) }
        setInt(R.id.w_play, "setColorFilter", Look.onAccent.toArgb())
        // Older phones keep the widget's own dark purple and pink.
        if (Build.VERSION.SDK_INT >= 31) {
            setColorStateList(R.id.w_root, "setBackgroundTintList", ColorStateList.valueOf(Look.solid.copy(alpha = 0.94f).toArgb()))
            setColorStateList(R.id.w_play, "setBackgroundTintList", ColorStateList.valueOf(Look.accent.toArgb()))
        } else listOf(R.id.w_title, R.id.w_book_title).forEach { setTextColor(it, -1) }.also { setTextColor(R.id.w_sub, 0xFFB9A8DA.toInt()); listOf(R.id.w_prev, R.id.w_next, R.id.w_play).forEach { setInt(it, "setColorFilter", -1) } }
        setOnClickPendingIntent(R.id.w_root, PendingIntent.getActivity(c, 40, Intent(c, MainActivity::class.java).putExtra("player", on), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        fun press(view: Int, what: String, n: Int) = setOnClickPendingIntent(view, PendingIntent.getBroadcast(c, n, Intent(c, WidgetProvider::class.java).setAction(DO).putExtra("do", what), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        press(R.id.w_prev, "prev", 41); press(R.id.w_play, "play", 42); press(R.id.w_next, "next", 43); press(R.id.w_book, "book", 44)
    }

    /** A button on the widget. The app may not be running, so wait for the player and what was on last. */
    fun pressed(c: Context, i: Intent, done: () -> Unit) {
        if (i.action != DO) { done(); return }
        Session.ready(c); Player.connect()
        scope.launch {
            try {
                val what = i.getStringExtra("do")
                withTimeoutOrNull(7_000) { while (Player.controller == null || (what != "book" && !Player.hasMedia)) delay(50) }
                when (what) {
                    "book" -> state().carryOn?.let { (id, ep, title) -> Books.play(id, title, ep) } ?: Player.controller?.play()
                    "play" -> if (Player.hasMedia) Player.toggle()
                    "prev" -> if (Player.hasMedia) Player.previous()
                    "next" -> if (Player.hasMedia) Player.next()
                }
                delay(1_200)
            } finally { done() }
        }
    }
    fun redraw(c: Context, done: () -> Unit) { Session.ready(c); scope.launch { try { withTimeoutOrNull(8_000) { draw(c) } } finally { done() } } }
}

class WidgetProvider : AppWidgetProvider() {
    override fun onReceive(c: Context, i: Intent) {
        super.onReceive(c, i)
        if (i.getStringExtra("do") != null) { val p = goAsync(); Widget.pressed(c, i) { p?.finish() } }
    }
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) { val p = goAsync(); Widget.redraw(c) { p?.finish() } }
    override fun onAppWidgetOptionsChanged(c: Context, m: AppWidgetManager, id: Int, o: Bundle?) { val p = goAsync(); Widget.redraw(c) { p?.finish() } }
}
