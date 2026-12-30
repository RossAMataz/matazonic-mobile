package com.matazonic.mobile

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** What the home screen widget is showing. */
data class WidgetState(
    val title: String, val sub: String, val art: String?, val playing: Boolean, val book: Boolean, /** The book to carry on with, when something else is on: id, episode and title. */ val carryOn: Triple<String, String?, String>?,
    val length: String = "", val loved: Boolean? = null, val song: String? = null,
)

/** The sizes in Android's widget list. Each can still be stretched to any other. */
enum class WidgetSize(val label: String, val across: Int, val down: Int, val dp: SizeFdp, val provider: Class<out WidgetProvider>) {
    Small("2 × 2", 2, 2, SizeFdp(172f, 188f), WidgetSmall::class.java), Wide("4 × 2", 4, 2, SizeFdp(364f, 188f), WidgetProvider::class.java),
    Large("4 × 3", 4, 3, SizeFdp(364f, 292f), WidgetLarge::class.java), Full("4 × 4", 4, 4, SizeFdp(364f, 396f), WidgetFull::class.java),
}
data class SizeFdp(val w: Float, val h: Float)

/** The home screen widgets: what's on, its buttons, and the book you're part-way through. */
object Widget {
    private const val DO = "com.matazonic.mobile.WIDGET"
    private val scope = MainScope()
    private var shown: WidgetState? = null
    private var began = 0L
    private var job: Job? = null
    private var cover: Pair<String, Bitmap>? = null
    private var waveFor: String? = null

    /** From the player when it's running, otherwise from what was on last. */
    fun state(): WidgetState {
        val p = Session.prefs
        val b = runCatching { JSONObject(p.savedBook) }.getOrNull()?.takeIf { it.optString("id").isNotBlank() }
        val book = b?.let { Triple(it.getString("id"), it.optString("episode").ifBlank { null }, it.optString("title")) }
        if (Player.hasMedia) return WidgetState(Player.title, Player.artist, Player.artUri, Player.isPlaying, Player.isBook, book.takeIf { !Player.isBook }, if (Player.isBook || Player.duration <= 0) "" else clock(Player.duration / 1000.0), Player.current?.loved, Player.current?.id)
        if (p.lastWasBook && b != null) return WidgetState(b.optString("title"), b.optString("author"), Books.cover(b.getString("id"), 400), false, true, null)
        val s = runCatching { JSONObject(p.savedQueue).let { q -> q.getJSONArray("songs").getJSONObject(q.optInt("index")) } }.getOrNull()?.let(Song::fromJson)
        return if (s != null && p.restoreQueue) WidgetState(s.title, s.artist, Session.api?.coverUrl(s.coverArt), false, false, book, clock(s.duration.toDouble()), s.loved, s.id) else WidgetState("", "", null, false, false, book)
    }

    /** How far through the song or the whole book, 0 to 1. */
    private fun part(s: WidgetState): Float {
        val v = when {
            !Player.hasMedia && s.book -> runCatching { JSONObject(Session.prefs.savedBook).let { b -> JSONObject(Session.prefs.bookPlaces).getJSONObject(b.getString("key")).getDouble("t") / b.getDouble("duration") } }.getOrDefault(0.0)
            !Player.hasMedia -> runCatching { JSONObject(Session.prefs.savedQueue).let { q -> q.optLong("pos") / 1000.0 / q.getJSONArray("songs").getJSONObject(q.optInt("index")).getInt("duration") } }.getOrDefault(0.0)
            Player.isBook -> (Books.time() ?: 0.0) / (Books.now?.duration ?: 0.0).coerceAtLeast(1.0)
            else -> Player.position.toDouble() / Player.duration.coerceAtLeast(1)
        }
        return if (v.isNaN()) 0f else v.toFloat().coerceIn(0f, 1f)
    }

    /** Everything a style needs to draw it. */
    fun words(s: WidgetState = state()): WidgetSong {
        val left = if (Player.isBook) Books.now?.duration?.let { d -> Books.time()?.let { t -> ((d - t) / Session.prefs.bookSpeed).takeIf { it > 0 } } }?.let { "${span(it)} left" }.orEmpty() else s.length
        return WidgetSong(s.title, s.sub, s.playing, s.book, s.carryOn?.third, s.loved.takeIf { !s.book }, part(s), left, s.song?.takeIf { !s.book }?.let(Waves::saved), if (s.book || s.title.isBlank()) null else if (Player.hasMedia) Player.position else runCatching { JSONObject(Session.prefs.savedQueue).optLong("pos") }.getOrDefault(0L))
    }

    /** Every widget on the home screen, whichever size it was added as. */
    fun ids(c: Context): List<Int> { val m = AppWidgetManager.getInstance(c); return WidgetSize.entries.flatMap { m.getAppWidgetIds(ComponentName(c, it.provider)).toList() } }
    private fun none(c: Context) = runCatching { ids(c).isEmpty() }.getOrDefault(true)

    /** Called whenever the player changes. Does nothing unless there's a widget and something in it is different. */
    fun changed() {
        val now = state()
        // A jump to another part of the song, or it starting again, puts the counter out.
        val began = if (now.playing && !now.book) SystemClock.elapsedRealtime() - Player.position else 0L
        if (now == shown && kotlin.math.abs(began - this.began) < 1_500) return
        shown = now; this.began = began
        val c = Session.app
        if (none(c)) return
        job?.cancel(); job = scope.launch { delay(150); draw(c) }
    }
    /** Moves the progress along now and then, while someone could be looking. */
    fun tick() {
        val c = Session.app
        if (job?.isActive == true || !(c.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive || none(c)) return
        job = scope.launch { draw(c, moving = true) }
    }

    /** You may have just changed the theme or a heart, so bring them up to date as you leave the app. */
    fun refresh() { val c = Session.app; if (!none(c)) { job?.cancel(); job = scope.launch { draw(c) } } }

    suspend fun picture(c: Context, url: String?): Bitmap? {
        if (url == null) return null
        cover?.takeIf { it.first == url }?.let { return it.second }
        val r = c.imageLoader.execute(ImageRequest.Builder(c).data(url).size(640).allowHardware(false).build())
        return ((r as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap?.also { cover = url to it }
    }

    /** The shapes a widget may be shown in, in dp: usually one each for holding the phone upright and sideways. */
    fun sizes(c: Context, id: Int): List<SizeFdp> {
        val m = AppWidgetManager.getInstance(c); val o = m.getAppWidgetOptions(id)
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT >= 31) o.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES)?.map { SizeFdp(it.width, it.height) }?.filter { it.w > 0 && it.h > 0 }?.distinct()?.take(4)?.takeIf { it.isNotEmpty() }?.let { return it }
        fun v(k: String) = o.getInt(k, 0).toFloat()
        val up = SizeFdp(v(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH), v(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)); val side = SizeFdp(v(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH), v(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT))
        return listOf(up, side).filter { it.w > 0 && it.h > 0 }.distinct().ifEmpty { listOf((m.getAppWidgetInfo(id)?.provider?.className?.let { n -> WidgetSize.entries.firstOrNull { it.provider.name == n } } ?: WidgetSize.Wide).dp) }
    }

    suspend fun draw(c: Context, moving: Boolean = false) {
        val m = AppWidgetManager.getInstance(c); val s = state(); val w = words(s); val art = picture(c, s.art); val p = Session.prefs
        ids(c).forEach { id ->
            val look = p.widget(id)
            if (moving && !look.bar && look.style !in setOf(WidgetStyle.Mixtape, WidgetStyle.Wave)) return@forEach
            val v = withContext(Dispatchers.Default) { views(c, look, w, art, sizes(c, id)) }
            runCatching { m.updateAppWidget(id, v) }.onFailure { android.util.Log.w("Matazonic", "Widget", it) }
        }
        // The waveform style asks for the song's real shape, and is drawn again once it's known.
        val song = Player.current
        if (song != null && w.wave == null && !s.book && waveFor != song.id && ids(c).any { p.widget(it).style == WidgetStyle.Wave }) { waveFor = song.id; scope.launch { if (Waves.of(song) != null && Player.current?.id == song.id) draw(c) else if (waveFor == song.id && Player.current?.id != song.id) waveFor = null } }
    }

    /** Android only lets a widget use so much picture memory, which goes by the size of the screen. */
    private fun pixels(c: Context, share: Int): Int { val d = c.resources.displayMetrics; return minOf(1_100_000, d.widthPixels * d.heightPixels) / share }

    fun views(c: Context, look: WidgetLook, s: WidgetSong, art: Bitmap?, sizes: List<SizeFdp>): RemoteViews {
        val each = sizes.map { it to one(c, look, s, art, it, pixels(c, sizes.size)) }
        if (each.size == 1) return each[0].second
        if (Build.VERSION.SDK_INT >= 31) return RemoteViews(each.associate { (z, v) -> SizeF(z.w, z.h) to v })
        return RemoteViews(each[1].second, each[0].second)
    }

    private val slots = mapOf("prev" to (R.id.w_prev_at to R.id.w_prev), "play" to (R.id.w_play_at to R.id.w_play), "next" to (R.id.w_next_at to R.id.w_next), "heart" to (R.id.w_heart_at to R.id.w_heart), "book" to (R.id.w_book_at to R.id.w_book))

    /** One picture with clear buttons laid over it, each pushed into place by the space around it. */
    private fun one(c: Context, look: WidgetLook, s: WidgetSong, art: Bitmap?, z: SizeFdp, pixels: Int) = RemoteViews(c.packageName, R.layout.widget).apply {
        val f = WidgetArt.draw(c, look, s, art, z.w, z.h, pixels, live = true); val d = c.resources.displayMetrics.density
        setImageViewBitmap(R.id.w_face, f.picture); setContentDescription(R.id.w_face, f.says)
        // While a song plays, the counter is Android's own, which ticks every second without the app doing anything.
        val k = f.clock; setViewVisibility(R.id.w_clock_at, if (k == null) View.GONE else View.VISIBLE)
        if (k != null) {
            setViewPadding(R.id.w_clock_at, (k.at.left * d).toInt(), (k.at.top * d).toInt(), ((z.w - k.at.right) * d).toInt().coerceAtLeast(0), ((z.h - k.at.bottom) * d).toInt().coerceAtLeast(0))
            setTextViewTextSize(R.id.w_clock, android.util.TypedValue.COMPLEX_UNIT_DIP, k.size); setChronometer(R.id.w_clock, s.taken - (s.now ?: 0L), k.format, true)
        }
        slots.forEach { (what, at) ->
            val t = f.taps.firstOrNull { it.what == what }
            setViewVisibility(at.first, if (t == null) View.GONE else View.VISIBLE); if (t == null) return@forEach
            setViewPadding(at.first, (t.at.left * d).toInt(), (t.at.top * d).toInt(), ((z.w - t.at.right) * d).toInt().coerceAtLeast(0), ((z.h - t.at.bottom) * d).toInt().coerceAtLeast(0))
            setContentDescription(at.second, t.says)
            setOnClickPendingIntent(at.second, PendingIntent.getBroadcast(c, 41 + slots.keys.indexOf(what), Intent(c, WidgetProvider::class.java).setAction(DO).putExtra("do", what), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
        setOnClickPendingIntent(R.id.w_face, PendingIntent.getActivity(c, 40, Intent(c, MainActivity::class.java).putExtra("player", s.any), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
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
                    "heart" -> Player.current?.let(Player::toggleStar)
                }
                delay(1_200)
            } finally { done() }
        }
    }
    fun redraw(c: Context, done: () -> Unit = {}) { Session.ready(c); scope.launch { try { withTimeoutOrNull(8_000) { draw(c) } } finally { done() } } }
}

open class WidgetProvider : AppWidgetProvider() {
    override fun onReceive(c: Context, i: Intent) {
        super.onReceive(c, i)
        if (i.getStringExtra("do") != null) { val p = goAsync(); Widget.pressed(c, i) { p?.finish() } }
    }
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) { val p = goAsync(); Widget.redraw(c) { p?.finish() } }
    override fun onAppWidgetOptionsChanged(c: Context, m: AppWidgetManager, id: Int, o: Bundle?) { val p = goAsync(); Widget.redraw(c) { p?.finish() } }
    override fun onDeleted(c: Context, ids: IntArray) { Session.ready(c); ids.forEach { Session.prefs.dropWidget(it) } }
}
class WidgetSmall : WidgetProvider()
class WidgetLarge : WidgetProvider()
class WidgetFull : WidgetProvider()
