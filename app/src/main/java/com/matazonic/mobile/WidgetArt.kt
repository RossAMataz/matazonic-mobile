package com.matazonic.mobile

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.PathParser
import androidx.palette.graphics.Palette as ArtPalette
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/** The looks a home screen widget can have. */
enum class WidgetStyle(val label: String) { Classic("Classic"), Sunset("Sunset"), Mixtape("Mixtape"), Cover("Big cover"), Record("Record"), Tile("Tile"), Wave("Waveform"), Ticket("Gig ticket") }

/** How one widget has been set up. "colours" is own, theme, cover, wallpaper or black. */
data class WidgetLook(val style: WidgetStyle = WidgetStyle.Classic, val colours: String = "own", val see: Int = 6, val round: Int = 28, val bar: Boolean = true, val book: Boolean = true) {
    fun toJson(): String = JSONObject().put("style", style.name).put("colours", colours).put("see", see).put("round", round).put("bar", bar).put("book", book).toString()
    companion object {
        fun of(s: String): WidgetLook = runCatching {
            val o = JSONObject(s); val d = WidgetLook()
            WidgetLook(WidgetStyle.entries.firstOrNull { it.name == o.optString("style") } ?: d.style, o.optString("colours", d.colours), o.optInt("see", d.see).coerceIn(0, 90), o.optInt("round", d.round).coerceIn(0, 44), o.optBoolean("bar", true), o.optBoolean("book", true))
        }.getOrDefault(WidgetLook())
        val colourChoices = listOf("own" to "The style's own", "theme" to "App theme", "cover" to "Album cover", "wallpaper" to "Wallpaper", "black" to "Black")
    }
}

/** What a widget has to say. "part" is how far through, 0 to 1, and "length" is the song's length or what's left of a book. */
class WidgetSong(val title: String, val sub: String, val playing: Boolean, val book: Boolean, val carryOn: String?, val loved: Boolean?, val part: Float, val length: String, val wave: FloatArray?, /** How far into the song, in milliseconds, for a counter. */ val now: Long? = null) { val any get() = title.isNotBlank(); val taken = android.os.SystemClock.elapsedRealtime() }

/** Somewhere to press: what it does, what a screen reader calls it, and where it is in dp. */
class WidgetTap(val what: String, val says: String, val at: RectF)
/** Where a counter that ticks by itself goes, left blank in the picture. */
class WidgetClock(val at: RectF, val size: Float, val format: String)
class WidgetFace(val picture: Bitmap, val taps: List<WidgetTap>, val says: String, val clock: WidgetClock? = null)

private class Shades(val bg: Int, val ink: Int, val quiet: Int, val accent: Int, val onAccent: Int, val second: Int)

/** Draws a whole widget as one picture, so every style can look exactly as it should on any phone. All sizes are in dp. */
object WidgetArt {
    private const val PLAY = "M7 4v16l13-8z"; private const val PAUSE = "M6 4h4v16H6zM14 4h4v16h-4z"; private const val NEXT = "M17 5h2.5v14H17zM4.5 5v14l11-7z"; private const val PREV = "M4.5 5H7v14H4.5zM19.5 5v14l-11-7z"
    private const val BACK = "M12 4a8 8 0 1 1-7.7 5.8l1.9 0.5A6 6 0 1 0 12 6v3.4L7.2 5 12 0.6z"; private const val FORWARD = "M12 4a8 8 0 1 0 7.7 5.8l-1.9 0.5A6 6 0 1 1 12 6v3.4L16.800 5 12 0.6z"
    private const val HEART = "M12 20.5s-8.500-5-8.500-11A4.700 4.700 0 0 1 12 6.700a4.700 4.700 0 0 1 8.500 2.800c0 6-8.500 11-8.500 11z"
    private const val NOTE = "M12 3v10.550c-0.590-0.340-1.270-0.550-2-0.550-2.210 0-4 1.790-4 4s1.790 4 4 4 4-1.790 4-4V7h4V3h-6z"

    private fun lum(c: Int) = ColorUtils.calculateLuminance(c or (0xFF shl 24))
    private fun on(c: Int) = if (lum(c) > 0.36) 0xFF14101F.toInt() else -1
    private fun mix(a: Int, b: Int, t: Float) = ColorUtils.blendARGB(a, b, t)
    private fun fade(c: Int, a: Float) = ColorUtils.setAlphaComponent(c, (a * 255).toInt().coerceIn(0, 255))

    private fun themed(): Shades { val p = Look.palette; return Shades(Look.solid.toArgb(), p.ink.toArgb(), p.muted.copy(alpha = 1f).toArgb(), Look.accent.toArgb(), Look.onAccent.toArgb(), p.accent2.toArgb()) }

    /** Dark colours out of the cover, with an accent bright enough to stand out on them. */
    private fun fromCover(art: Bitmap?): Shades {
        if (art == null) return themed()
        val p = ArtPalette.from(art).generate()
        val deep = p.darkVibrantSwatch?.rgb ?: p.darkMutedSwatch?.rgb ?: p.dominantSwatch?.rgb ?: 0xFF241A3A.toInt()
        val bg = mix(deep, 0xFF000000.toInt(), if (lum(deep) > 0.05) 0.5f else 0.15f)
        var a = p.lightVibrantSwatch?.rgb ?: p.vibrantSwatch?.rgb ?: p.lightMutedSwatch?.rgb ?: 0xFFE8DDF5.toInt()
        while (ColorUtils.calculateContrast(a or (0xFF shl 24), bg or (0xFF shl 24)) < 5) { val n = mix(a, -1, 0.25f); if (n == a) break; a = n }
        return Shades(bg, -1, mix(bg, -1, 0.76f), a, on(a), mix(a, -1, 0.4f))
    }
    private fun fromWallpaper(c: Context): Shades {
        if (Build.VERSION.SDK_INT < 31) return themed()
        fun g(id: Int) = c.getColor(id)
        val a = g(android.R.color.system_accent1_200)
        return Shades(g(android.R.color.system_accent2_900), g(android.R.color.system_neutral1_50), g(android.R.color.system_neutral2_200), a, on(a), g(android.R.color.system_accent3_200))
    }
    private val black = Shades(0xFF000000.toInt(), -1, 0xFFC4C4C4.toInt(), -1, 0xFF000000.toInt(), 0xFFB0B0B0.toInt())

    private fun shades(c: Context, l: WidgetLook, art: Bitmap?): Shades = when (l.colours) {
        "theme" -> themed(); "cover" -> fromCover(art); "wallpaper" -> fromWallpaper(c); "black" -> black
        else -> when (l.style) {
            WidgetStyle.Sunset -> Shades(0xFF1A0B3B.toInt(), -1, 0xFFE3D3F5.toInt(), 0xFFFF2975.toInt(), -1, 0xFFFF6AD5.toInt())
            WidgetStyle.Mixtape -> Shades(0xFFEDE4D0.toInt(), 0xFF221A33.toInt(), 0xFF6B2F7A.toInt(), 0xFFFF2975.toInt(), -1, 0xFF2EC4F1.toInt())
            WidgetStyle.Ticket -> Shades(0xFFFFD23F.toInt(), 0xFF1B1030.toInt(), 0xFF3A2A55.toInt(), 0xFF1B1030.toInt(), 0xFFFFD23F.toInt(), 0xFF1B1030.toInt())
            WidgetStyle.Cover, WidgetStyle.Tile -> fromCover(art)
            WidgetStyle.Wave -> themed().let { t -> Shades(0xFF07040F.toInt(), -1, 0xFFCFC6E6.toInt(), if (lum(t.second) > 0.25) t.second else 0xFFFF6AD5.toInt(), 0xFF14101F.toInt(), 0xFF7EE8FF.toInt()) }
            else -> themed()
        }
    }

    /** "pixels" is the most the picture may have. "live" leaves the counter out while a song plays, for Android to tick over it. */
    fun draw(c: Context, l: WidgetLook, s: WidgetSong, art: Bitmap?, w: Float, h: Float, pixels: Int, live: Boolean = false): WidgetFace {
        val scale = min(c.resources.displayMetrics.density, kotlin.math.sqrt(pixels / (w * h)))
        val b = Bitmap.createBitmap((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        // Phones differ in how big their squares are. One smaller than a style needs gets the same layout, shrunk to fit.
        val small = w < 230
        val fit = (if (small) max(170 / h, 150 / w) else if (h < 112) 1f else max(330 / w, 160 / h)).coerceIn(1f, 2f)
        val p = Pen(c, Canvas(b).apply { scale(scale / fit, scale / fit) }, l, s, art, shades(c, l, art), w * fit, h * fit, small, live && s.playing)
        p.all()
        return WidgetFace(b, p.taps.map { WidgetTap(it.what, it.says, RectF(it.at.left / fit, it.at.top / fit, it.at.right / fit, it.at.bottom / fit)) }, if (s.any) "${s.title}, ${s.sub}. Open Matazonic" else "Open Matazonic", p.clock?.let { WidgetClock(RectF(it.at.left / fit, it.at.top / fit, it.at.right / fit, it.at.bottom / fit), it.size / fit, it.format) })
    }

    private var fonts: List<Typeface?>? = null
    private fun font(c: Context, i: Int): Typeface {
        val f = fonts ?: listOf(R.font.inter, R.font.audiowide, R.font.marker, R.font.spacemono).map { runCatching { ResourcesCompat.getFont(c, it) }.getOrNull() }.also { fonts = it }
        return f[i] ?: Typeface.DEFAULT_BOLD
    }

    private const val INTER = 0; private const val AUDIO = 1; private const val MARKER = 2; private const val MONO = 3

    private class Pen(val ctx: Context, val c: Canvas, val l: WidgetLook, val s: WidgetSong, val art: Bitmap?, val k: Shades, val w: Float, val h: Float, val small: Boolean, val live: Boolean) {
        var clock: WidgetClock? = null
        val taps = mutableListOf<WidgetTap>()
        val solid = 1 - l.see / 100f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val title = if (s.any) s.title else "Matazonic"; val sub = if (s.any) s.sub else "Tap to choose something to play"
        val round = min(l.round.toFloat(), min(w, h) / 2)
        /** The book row goes under everything else when there's height for it. */
        val hasBook = l.book && s.carryOn != null && !small && h >= (if (l.style == WidgetStyle.Classic) 170 else 250)
        val bookH = 44f
        fun isTall(h: Float) = !small && h >= 232 && h / w >= 0.62f

        // ------------------------------------------------ pieces
        fun fill(color: Int, a: Float = 1f): Paint = paint.apply { reset(); isAntiAlias = true; isFilterBitmap = true; style = Paint.Style.FILL; this.color = color; alpha = ((color ushr 24) * a).toInt().coerceIn(0, 255) }
        fun line(color: Int, wide: Float, a: Float = 1f): Paint = fill(color, a).apply { style = Paint.Style.STROKE; strokeWidth = wide; strokeCap = Paint.Cap.ROUND }
        fun box(x: Float, y: Float, w: Float, h: Float, r: Float, p: Paint) = c.drawRoundRect(x, y, x + w, y + h, r, r, p)

        fun text(t: String, x: Float, y: Float, wide: Float, size: Float, color: Int = k.ink, face: Int = INTER, weight: Int = 700, lines: Int = 1, middle: Boolean = false, ink: Shader? = null, right: Boolean = false): Float {
            val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; this.color = color; typeface = font(ctx, face); if (face == INTER) fontVariationSettings = "'wght' $weight"; shader = ink }
            val sl = StaticLayout.Builder.obtain(t, 0, t.length, tp, wide.toInt().coerceAtLeast(1)).setMaxLines(lines).setEllipsize(TextUtils.TruncateAt.END).setIncludePad(false).setLineSpacing(0f, 1.06f)
                .setAlignment(if (middle) Layout.Alignment.ALIGN_CENTER else if (right) Layout.Alignment.ALIGN_OPPOSITE else Layout.Alignment.ALIGN_NORMAL).build()
            c.save(); c.translate(x, y); sl.draw(c); c.restore()
            return y + sl.height
        }
        /** The biggest size, going down in steps, at which it fits in so many lines without being cut short. */
        fun sizeFor(t: String, wide: Float, lines: Int, big: Float, little: Float, face: Int, weight: Int = 800): Float {
            var z = big
            while (z > little) {
                val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = z; typeface = font(ctx, face); if (face == INTER) fontVariationSettings = "'wght' $weight" }
                val sl = StaticLayout.Builder.obtain(t, 0, t.length, tp, wide.toInt().coerceAtLeast(1)).setIncludePad(false).build()
                // A word broken across two lines counts as not fitting.
                if (sl.lineCount <= lines && t.split(' ').all { tp.measureText(it) <= wide }) return z
                z -= 1f
            }
            return little
        }

        fun lines(t: String, wide: Float, size: Float, most: Int): Int { val tp = TextPaint().apply { textSize = size; typeface = font(ctx, INTER); fontVariationSettings = "'wght' 800" }; return StaticLayout.Builder.obtain(t, 0, t.length, tp, wide.toInt().coerceAtLeast(1)).setIncludePad(false).setMaxLines(most).setEllipsize(TextUtils.TruncateAt.END).build().lineCount.coerceAtMost(most) }

        fun icon(d: String, cx: Float, cy: Float, size: Float, color: Int, stroke: Boolean = false) {
            val p = PathParser.createPathFromPathData(d); p.transform(Matrix().apply { setScale(size / 24, size / 24); postTranslate(cx - size / 2, cy - size / 2) })
            c.drawPath(p, if (stroke) line(color, size / 12) else fill(color))
        }
        fun tap(what: String, cx: Float, cy: Float, size: Float, tall: Float = size) {
            val says = when (what) { "play" -> if (s.playing) "Pause" else "Play"; "prev" -> if (s.book) "Skip back" else "Previous"; "next" -> if (s.book) "Skip forward" else "Next"; "heart" -> if (s.loved == true) "Remove from favourites" else "Add to favourites"; else -> what }
            val z = max(size, 40f) / 2; val zt = max(tall, 40f) / 2
            taps += WidgetTap(what, says, RectF((cx - z).coerceAtLeast(0f), (cy - zt).coerceAtLeast(0f), (cx + z).coerceAtMost(w), (cy + zt).coerceAtMost(h)))
        }
        fun step(back: Boolean, cx: Float, cy: Float, size: Float, color: Int, reach: Float = 44f) { icon(if (s.book) (if (back) BACK else FORWARD) else if (back) PREV else NEXT, cx, cy, if (s.book) size * 1.2f else size, color); tap(if (back) "prev" else "next", cx, cy, reach, 48f) }
        /** The round play button. A triangle's middle sits a little to the left, so it's nudged. */
        fun play(cx: Float, cy: Float, size: Float, back: Int = k.accent, front: Int = k.onAccent, glow: Boolean = false, corner: Float = size / 2) {
            if (glow) { val g = fill(back); g.setShadowLayer(size * 0.35f, 0f, 0f, back); box(cx - size / 2, cy - size / 2, size, size, corner, g) }
            box(cx - size / 2, cy - size / 2, size, size, corner, fill(back)); icon(if (s.playing) PAUSE else PLAY, cx, cy, size * 0.44f, front); tap("play", cx, cy, size)
        }
        /** Back, play and on, spread around a middle. */
        fun buttons(cx: Float, cy: Float, size: Float, apart: Float, color: Int = k.ink, glow: Boolean = false) { if (!s.any) return; step(true, cx - apart, cy, size * 0.46f, color); play(cx, cy, size, glow = glow); step(false, cx + apart, cy, size * 0.46f, color) }
        fun bar(x: Float, y: Float, wide: Float, color: Int = k.accent, behind: Int = fade(k.ink, 0.24f)) { if (!l.bar || !s.any) return; box(x, y, wide, 5f, 2.5f, fill(behind)); if (s.part > 0) box(x, y, max(5f, wide * s.part), 5f, 2.5f, fill(color)) }

        fun picture(x: Float, y: Float, pw: Float, ph: Float, r: Float, circle: Boolean = false) {
            val a = art
            if (a == null) {
                val p = fill(mix(k.bg, k.accent, 0.35f)); if (circle) c.drawCircle(x + pw / 2, y + ph / 2, pw / 2, p) else box(x, y, pw, ph, r, p)
                if (!circle) icon(NOTE, x + pw / 2, y + ph / 2, min(pw, ph) * 0.42f, fade(-1, 0.85f)); return
            }
            val z = max(pw / a.width, ph / a.height); val sh = BitmapShader(a, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            sh.setLocalMatrix(Matrix().apply { setScale(z, z); postTranslate(x + (pw - a.width * z) / 2, y + (ph - a.height * z) / 2) })
            val p = fill(-1).apply { shader = sh }; if (circle) c.drawCircle(x + pw / 2, y + ph / 2, pw / 2, p) else box(x, y, pw, ph, r, p)
        }
        /** Trims whatever has been drawn to rounded corners, with smooth edges. */
        fun trim(tw: Float, th: Float) {
            if (round <= 0) return
            val hole = Path().apply { addRect(-1f, -1f, tw + 1, th + 1, Path.Direction.CW); addRoundRect(0f, 0f, tw, th, round, round, Path.Direction.CCW); fillType = Path.FillType.EVEN_ODD }
            c.drawPath(hole, fill(-1).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) })
        }
        fun bookRow(x: Float, y: Float, wide: Float, back: Int, ink: Int) {
            box(x, y, wide, bookH, min(round * 0.7f, bookH / 2), fill(back)); icon(PLAY, x + 21, y + bookH / 2, 16f, ink)
            text("Carry on: ${s.carryOn}", x + 38, y + 13, wide - 50, 14f, ink, weight = 650)
            taps += WidgetTap("book", "Carry on with ${s.carryOn}", RectF(x, y, x + wide, y + bookH))
        }

        // ------------------------------------------------ the styles
        fun all() {
            // A style with its own shape gets the book as a separate strip underneath; the others have it inside.
            if (!small && h < 112 && l.style !in setOf(WidgetStyle.Classic, WidgetStyle.Wave, WidgetStyle.Ticket)) { low(); return }
            val apart = l.style in setOf(WidgetStyle.Mixtape, WidgetStyle.Ticket)
            val room = if (hasBook) h - bookH - (if (apart) 8 else 12) else h
            when (l.style) {
                WidgetStyle.Classic -> { card(); classic(room) }; WidgetStyle.Sunset -> { sunset(room); trim(w, h) }; WidgetStyle.Mixtape -> { mixtape(room); trim(w, room) }
                WidgetStyle.Cover -> { cover(room); trim(w, h) }; WidgetStyle.Record -> record(room); WidgetStyle.Tile -> { tile(room); trim(w, h) }
                WidgetStyle.Wave -> { card(); wave(room) }; WidgetStyle.Ticket -> ticket(room)
            }
            if (hasBook) {
                if (apart) bookRow(0f, h - bookH, w, fade(if (lum(k.bg) > 0.4) k.ink else k.bg, 0.94f), -1)
                else if (l.style == WidgetStyle.Cover) bookRow(20f, h - bookH - 20, w - 40, fade(k.ink, 0.15f), k.ink)
                else bookRow(12f, h - bookH - 12, w - 24, fade(k.ink, 0.15f), k.ink)
            }
        }
        fun card() { box(0f, 0f, w, h, round, fill(k.bg, solid)); if (l.style == WidgetStyle.Wave) box(0.75f, 0.75f, w - 1.5f, h - 1.5f, round, line(k.second, 1.5f, 0.5f)) }

        /** One row high: a picture, the words and the buttons side by side. */
        fun strip(h: Float, front: (Float, Float, Float) -> Unit) {
            val a = min(h - 24, 72f); front(12f, (h - a) / 2, a)
            val right = if (s.any) 148f else 12f; val x = 12 + a + 12; val wide = w - x - right; val lift = if (l.bar && s.any) 24 else 19
            text(title, x, h / 2 - lift, wide, sizeFor(title, wide, 1, 15f, 13f, INTER), weight = 800); text(sub, x, h / 2 - lift + 21, wide, 13f, k.quiet, weight = 550); bar(x, h / 2 + 21, wide)
            buttons(w - 12 - 66, h / 2, 48f, 44f)
        }
        /** The styles whose own layout needs more height keep their colours and lose the scenery. */
        fun low() {
            val r = min(round * 0.6f, 18f)
            if (l.style == WidgetStyle.Tile || l.style == WidgetStyle.Cover) { picture(0f, 0f, w, h, 0f); c.drawRect(0f, 0f, w, h, fill(k.bg, 0.78f)) } else c.drawRect(0f, 0f, w, h, fill(k.bg, if (l.style == WidgetStyle.Record) solid else 1f))
            if (l.style == WidgetStyle.Sunset) c.drawRect(0f, 0f, w, h, fill(-1).apply { shader = LinearGradient(0f, 0f, 0f, h, k.bg, mix(k.bg, k.second, 0.38f), Shader.TileMode.CLAMP) })
            if (l.style == WidgetStyle.Mixtape) listOf(k.accent, 0xFFFF8A3D.toInt(), 0xFFFFC53D.toInt(), k.second).forEachIndexed { i, col -> c.drawRect(0f, h - 8 + i * 2, w, h - 6 + i * 2, fill(if (l.colours == "own") col else mix(k.accent, k.second, i / 3f))) }
            strip(h) { x, y, a -> when (l.style) {
                WidgetStyle.Record -> { disc(x + a / 2, h / 2, a / 2); c.drawCircle(x + a / 2, h / 2, a * 0.04f, fill(0xFF0C0A12.toInt())) }
                WidgetStyle.Sunset -> { val sun = a / 2; c.drawCircle(x + sun, h / 2, sun, fill(-1).apply { shader = LinearGradient(0f, y, 0f, y + a, mix(k.accent, if (l.colours == "own") 0xFFFFD27A.toInt() else -1, 0.8f), k.second, Shader.TileMode.CLAMP) }); for (i in 0..3) c.drawRect(x - 1, h / 2 + sun * (0.1f + i * 0.24f), x + a + 1, h / 2 + sun * (0.1f + i * 0.24f) + 1.5f + i, fill(mix(k.bg, k.second, 0.26f))) }
                else -> picture(x, y, a, a, r)
            } }
            trim(w, h)
        }
        fun classic(h: Float) {
            val r = min(round * 0.6f, 22f)
            if (small) {
                val a = min(h - 110, 84f).coerceAtLeast(44f)
                picture(14f, 14f, a, a, r); if (s.any) play(w - 14 - 24, 14 + a / 2, 48f)
                val y = text(title, 14f, 14 + a + 10, w - 28, 15f, weight = 800, lines = if (h - a > 105) 2 else 1); text(sub, 14f, y + 2, w - 28, 13f, k.quiet, weight = 550)
                bar(14f, h - 19, w - 28)
            } else if (h < 112) {
                strip(h) { x, y, a -> picture(x, y, a, a, r) }
            } else if (!isTall(h)) {
                val a = min(h - 28, w * 0.42f); picture(14f, 14f, a, a, r)
                val snug = h < 150; val x = 14 + a + 16; val wide = w - x - 14; val cy = h - (if (snug) 34 else 40)
                val y = text(title, x, if (snug) 11f else 16f, wide, 18f, weight = 800, lines = if (h > 150) 2 else 1); text(sub, x, y + (if (snug) 1 else 3), wide, 14f, k.quiet, weight = 550)
                bar(x, cy - (if (snug) 35 else 40), wide); buttons(x + wide / 2, cy, if (snug) 46f else 52f, min(58f, wide / 2 - 20))
            } else if (h < 300) {
                val a = min(h - 114, w * 0.46f); picture(16f, 16f, a, a, r * 1.1f)
                val x = 16 + a + 16; val wide = w - x - 16; val z = sizeFor(title, wide, 3, 22f, 16f, INTER); val n = lines(title, wide, z, 3)
                val t = text(title, x, max(14f, 16 + (a - n * z * 1.29f - 22) / 2), wide, z, weight = 800, lines = 3); text(sub, x, t + 4, wide, 14.5f, k.quiet, weight = 550)
                bar(18f, h - 84, w - 36); buttons(w / 2, h - 42, 56f, 72f)
            } else {
                val a = min(h - 166, w - 56).coerceAtLeast(60f); picture((w - a) / 2, 16f, a, a, r * 1.2f)
                val y = text(title, 18f, 16 + a + 13, w - 36, 19f, weight = 800, middle = true); text(sub, 18f, y + 3, w - 36, 14f, k.quiet, weight = 550, middle = true)
                bar(22f, h - 82, w - 44); buttons(w / 2, h - 42, 56f, 72f)
            }
        }

        fun sunset(h: Float) {
            val full = this.h; val bg = k.bg; val hot = k.second; val tall = isTall(h)
            val sea = if (small) full * 0.35f else if (tall) min(h * 0.56f, h - (if (h > 300) 158 else 142)) else h * 0.63f
            c.drawRect(0f, 0f, w, sea, fill(-1).apply { shader = LinearGradient(0f, 0f, 0f, sea, bg, mix(bg, hot, 0.38f), Shader.TileMode.CLAMP) })
            c.drawRect(0f, sea, w, full, fill(mix(bg, 0xFF000000.toInt(), 0.25f)))
            // The sun, in stripes that widen as it sinks.
            val r = if (small) min(w * 0.27f, sea * 0.62f) else if (tall) min(sea * 0.5f, w * 0.26f) else min(sea * 0.62f, 74f)
            val cx = if (small || tall) w / 2 else w - r - 26; val cy = sea - r * (if (tall) 0.5f else 0.46f)
            c.save(); c.clipRect(0f, 0f, w, sea)
            val warm = if (l.colours == "own") intArrayOf(0xFFFFD27A.toInt(), hot, k.accent) else intArrayOf(mix(k.accent, -1, 0.6f), k.accent, hot)
            c.drawCircle(cx, cy, r, fill(-1).apply { shader = LinearGradient(0f, cy - r, 0f, cy + r, warm, null, Shader.TileMode.CLAMP) })
            var y = cy - r * 0.12f; var gap = r * 0.045f
            while (y < sea) { c.drawRect(cx - r - 1, y, cx + r + 1, y + gap, fill(mix(bg, hot, 0.38f * y / sea))); y += r * 0.2f; gap *= 1.35f }
            c.restore()
            val net = line(hot, 1f, 0.5f)
            var step = 7f; y = sea + 1; while (y < full) { c.drawLine(0f, y, w, y, net); y += step; step *= 1.5f }
            for (i in -9..9) { val x = w / 2 + i * w / 11; c.drawLine(x, sea, w / 2 + i * w / 3.2f, full, net) }
            // Words glow like the logo.
            fun neon(top: Float, z: Float) = LinearGradient(0f, top, 0f, top + z * 1.25f, if (l.colours == "own") intArrayOf(-1, 0xFF7EE8FF.toInt(), 0xFFFF9BE3.toInt(), 0xFFDDA4FF.toInt()) else intArrayOf(-1, mix(k.accent, -1, 0.55f)), if (l.colours == "own") floatArrayOf(0f, 0.5f, 0.6f, 1f) else null, Shader.TileMode.REPEAT)
            if (small) {
                val z = sizeFor(title, w - 24, 2, 16f, 13f, AUDIO); val t = text(title, 12f, sea + 6, w - 24, z, face = AUDIO, lines = if (full - sea > 100) 2 else 1, middle = true, ink = neon(0f, z)); text(sub, 12f, t + 1, w - 24, 12.5f, -1, weight = 650, middle = true)
                if (s.any) buttons(w / 2, full - 27, 42f, 48f, -1, true)
            } else if (tall) {
                val z = sizeFor(title, w - 40, 1, 24f, 17f, AUDIO); val t = text(title, 20f, sea + 10, w - 40, z, face = AUDIO, middle = true, ink = neon(0f, z)); text(sub, 20f, t + 2, w - 40, 15f, -1, weight = 650, middle = true)
                buttons(w / 2, h - 42, 58f, 76f, -1, true); if (h > 300) bar(34f, h - 86, w - 68, hot)
            } else {
                val wide = w - 2 * r - 58; val z = sizeFor(title, wide, 2, 22f, 15f, AUDIO); val t = text(title, 18f, 16f, wide, z, face = AUDIO, lines = 2, ink = neon(0f, z)); text(sub, 18f, t + 3, wide, 14f, -1, weight = 650)
                val cyb = h - (if (h > 150) 38 else 30); buttons(18 + 22 + 48f, cyb, 50f, 50f, -1, true)
                if (h > 150) bar(18 + 22 + 48 + 50 + 34f, cyb - 2.5f, w - 172 - 20, hot)
            }
        }

        /** The way Android's own counter writes it, so nothing jumps when it takes over. */
        fun tape(sec: Long) = android.text.format.DateUtils.formatElapsedTime(sec.coerceAtLeast(0))
        fun mixtape(h: Float) {
            box(0f, 0f, w, h, round, fill(k.bg)); box(1.5f, 1.5f, w - 3, h - 3, max(round - 1.5f, 0f), line(mix(k.bg, k.ink, 0.18f), 3f))
            val tall = isTall(h); val short = !small && !tall && h < 185; val m = if (small) 11f else if (short) 12f else 16f
            val keyH = if (h < 130) 0f else if (small) 40f else if (tall) 54f else if (short) 38f else 46f
            val lh = h - m - (if (keyH > 0) keyH + (if (short) 20 else 25) else m); val lw = w - 2 * m; val paper = if (lum(k.bg) > 0.4) -1 else mix(k.bg, -1, 0.92f); val pen = 0xFF221A33.toInt()
            // The paper label.
            box(m, m, lw, lh, 10f, fill(paper))
            val stripes = if (l.colours == "own") intArrayOf(0xFFFF2975.toInt(), 0xFFFF8A3D.toInt(), 0xFFFFC53D.toInt(), 0xFF2EC4F1.toInt()) else intArrayOf(k.accent, mix(k.accent, k.second, 0.5f), k.second, mix(k.second, -1, 0.5f)).map { if (lum(it) > 0.9) 0xFFB9B4C4.toInt() else it }.toIntArray()
            val sh = lh * (if (small) 0.5f else if (short) 0.46f else 0.53f); val top = m + lh - sh
            c.save(); c.clipPath(Path().apply { addRoundRect(m, m, m + lw, m + lh, 10f, 10f, Path.Direction.CW) }); stripes.forEachIndexed { i, col -> c.drawRect(m, top + sh * i / 4, m + lw, top + sh * (i + 1) / 4 + 0.5f, fill(col)) }; c.restore()
            val head = top - m - 6; val roomy = tall && head > 85; val big = if (small) 17f else if (roomy) 28f else if (tall) 23f else if (short) 17f else 18f; val wide = lw - 24; val sz = if (small) 12f else if (roomy) 18f else if (tall) 15f else 13f
            // On a tall tape there's a small picture stuck on the label.
            val stuck = if (tall && art != null && head > 70) min(head - 10, 84f) else 0f
            val tw = wide - (if (stuck > 0) stuck + 12 else 0f); val z = sizeFor(title, tw, if (roomy) 2 else 1, big, if (small) 12f else 14f, MARKER)
            val block = z * 1.5f + sz * 1.45f; val y0 = if (roomy) m + 9 else m + max(1f, (head + 6 - block) / 2)
            val t = text(title, m + 12, y0, tw, z, pen, MARKER, lines = if (roomy) 2 else 1); if (t + 13 < top) text(sub, m + 12, t - 1, tw, sz, if (l.colours == "own") 0xFF6B2F7A.toInt() else 0xFF4A3D5C.toInt(), MARKER)
            if (stuck > 0) picture(m + lw - stuck - 9, m + 9, stuck, stuck, 6f)
            // The window: as it plays, the tape moves from the left reel to the right one.
            val wh = min(sh * 0.76f, if (tall) 84f else 56f); val ww = min(lw * (if (small) 0.86f else 0.68f), wh * 5.2f); val wx = w / 2 - ww / 2; val wy = top + (sh - wh) / 2
            box(wx, wy, ww, wh, wh / 2, fill(pen)); val rr = wh / 2 - 3; val hub = rr * 0.5f
            listOf(wx + wh / 2 to 1 - s.part, wx + ww - wh / 2 to s.part).forEach { (x, full) ->
                c.drawCircle(x, wy + wh / 2, hub + 2 + (rr - hub - 2) * full, fill(0xFF7A5740.toInt())); c.drawCircle(x, wy + wh / 2, hub, fill(0xFFF3ECDC.toInt()))
                c.save(); c.translate(x, wy + wh / 2); c.rotate(360 * 3 * s.part); val sp = line(pen, max(1.6f, hub * 0.22f)); repeat(6) { c.drawLine(0f, -hub * 0.45f, 0f, -hub * 0.85f, sp); c.rotate(60f) }; c.restore()
            }
            val gx = wx + wh + 4; val gw = ww - 2 * wh - 8; if (gw > 30) { val gh = wh * 0.56f; box(gx, wy + (wh - gh) / 2, gw, gh, 5f, fill(0xFF3A2F52.toInt())); fun size(t: String) = min(min(gh * 0.62f, 16f), (gw - 5) / (t.length.coerceAtLeast(1) * 0.62f))
                // A song counts up, with its length beside it when there's room. A book says what's left.
                val at = s.now?.let { tape(it / 1000) }; val says = (if (at != null) listOfNotNull(s.length.takeIf { it.isNotBlank() }?.let { "$at / $it" }, at) else listOf(s.length, s.length.removeSuffix(" left"))).firstOrNull { size(it) >= 9 }
                if (!says.isNullOrBlank()) { val fz = size(says); if (live && at != null) clock = WidgetClock(RectF(gx, wy + (wh - gh) / 2, gx + gw, wy + (wh + gh) / 2), fz, says.replaceFirst(at, "%1\$s")) else text(says, gx, wy + (wh - fz * 1.45f) / 2, gw, fz, -1, MONO, middle = true) } }
            if (!s.any) return
            if (keyH == 0f) { tap("play", w / 2, h / 2, ww, wh); return }
            // Chunky keys.
            val gap = 8f; val kw = min((lw - 2 * gap) / 3, if (tall) 96f else 78f); val x0 = w / 2 - (3 * kw + 2 * gap) / 2; val ky = h - keyH - (if (short) 9 else 12)
            listOf("prev", "play", "next").forEachIndexed { i, what ->
                val x = x0 + i * (kw + gap); val mid = what == "play"; val col = if (mid) k.accent.let { if (lum(it) > 0.9 && lum(k.bg) > 0.4) pen else it } else paper; val ink = if (mid) on(col) else pen
                box(x, ky + 3, kw, keyH, 9f, fill(mix(col, 0xFF000000.toInt(), 0.32f))); box(x, ky, kw, keyH, 9f, fill(col))
                icon(when (what) { "play" -> if (s.playing) PAUSE else PLAY; "prev" -> if (s.book) BACK else PREV; else -> if (s.book) FORWARD else NEXT }, x + kw / 2, ky + keyH / 2, 23f, ink); tap(what, x + kw / 2, ky + keyH / 2, kw, keyH)
            }
        }

        /** The whole widget is the album cover. */
        fun backdrop(words: Float?) {
            picture(0f, 0f, w, h, 0f)
            // Darkens from just above the words, so they read on any cover.
            if (words != null) c.drawRect(0f, 0f, w, h, fill(-1).apply { shader = LinearGradient(0f, words - 64, 0f, h, intArrayOf(fade(k.bg, 0f), fade(k.bg, 0.7f), fade(k.bg, 0.97f)), floatArrayOf(0f, (62 / (h - words + 64)).coerceIn(0.05f, 0.9f), 1f), Shader.TileMode.CLAMP) })
        }
        fun cover(h: Float) {
            backdrop(null); val m = if (small) 7f else 10f
            val ph = (if (small) 60f else 80f) + if (hasBook) bookH + 10 else 0f; val y = this.h - ph - m; val inner = if (small) 60f else 80f
            box(m, y, w - 2 * m, ph, max(round - m, 4f), fill(k.bg, max(solid, 0.55f)))
            val b = if (small) 40f else 54f; val end = w - m - 10; val rest = if (!s.any) 0f else if (small) b + 6 else if (w > 330) b + 100 else b + 56
            val x = m + if (small) 11 else 17; val wide = end - rest - x; val lift = if (l.bar && s.any && !small) 29 else 21
            text(title, x, y + inner / 2 - lift + (if (small) 2 else 0), wide, sizeFor(title, wide, 1, if (small) 14f else 17f, if (small) 12f else 14f, INTER), weight = 800); text(sub, x, y + inner / 2 - lift + (if (small) 21 else 22), wide, if (small) 12f else 14f, k.quiet, weight = 550)
            if (!small) bar(x, y + inner / 2 + 20, wide - 4)
            if (!s.any) return
            if (small) play(end - b / 2 + 3, y + inner / 2, b) else { step(false, end - 20, y + inner / 2, 25f, k.ink); play(end - 44 - b / 2, y + inner / 2, b); if (w > 330) step(true, end - 44 - b - 23, y + inner / 2, 25f, k.ink) }
        }
        fun tile(h: Float) {
            val tall = isTall(h); val b = if (small) 48f else 60f; val m = if (small) 13f else 20f; val low = if (hasBook) h - 6 else h - m
            val r = min(round * 0.6f, b / 2)
            val wide = w - 2 * m - (if (!s.any) 0f else if (small || tall) (if (tall) 0f else b + 6) else b + 104)
            val z = sizeFor(title, wide, 2, if (small) 16f else if (tall) 28f else 21f, 13f, INTER)
            // Built up from the bottom, so one line or two both sit neatly.
            val n = lines(title, wide, z, 2)
            val th = n * z * 1.29f; val sz = if (small) 12.5f else 15f; val bottom = if (tall) low - b - 16 else low - (if (l.bar && !small) 12 else 0)
            val y = bottom - sz * 1.3f - 2 - th; backdrop(y)
            if (s.any) { play(w - m - b / 2, low - b / 2, b, corner = r); if (!small) { step(false, w - m - b / 2 - b / 2 - 30, low - b / 2, 27f, k.ink); if (w > 330) step(true, w - m - b - 74, low - b / 2, 27f, k.ink) } }
            val t = text(title, m, y, wide, z, weight = 800, lines = 2); text(sub, m, t + 2, wide, sz, k.quiet, weight = 600)
            if (!small) bar(m, if (tall) low - b / 2 - 2.5f else low - 5, if (tall) w - 2 * m - b - 110 else wide)
        }

        fun disc(cx: Float, cy: Float, r: Float) {
            c.drawCircle(cx, cy, r, fill(0xFF0C0A12.toInt())); val g = line(-1, 0.8f, 0.13f); for (i in 0..5) c.drawCircle(cx, cy, r * (0.64f + i * 0.05f), g)
            // Light catching the grooves.
            c.save(); c.clipPath(Path().apply { addCircle(cx, cy, r * 0.91f, Path.Direction.CW); addCircle(cx, cy, r * 0.6f, Path.Direction.CCW); fillType = Path.FillType.EVEN_ODD })
            for (a in listOf(-62f, 118f)) c.drawArc(cx - r, cy - r, cx + r, cy + r, a, 26f, true, fill(-1, 0.09f)); c.restore()
            val ring = r - 3.5f; if (l.bar && s.any) { c.drawCircle(cx, cy, ring, line(fade(-1, 0.18f), 5f)); val p = line(k.accent.let { if (lum(it) < 0.12) 0xFF7EE8FF.toInt() else it }, 5f); if (s.part > 0) c.drawArc(cx - ring, cy - ring, cx + ring, cy + ring, -90f, 360 * s.part, false, p) }
            val a = r * 0.59f; picture(cx - a, cy - a, a * 2, a * 2, 0f, circle = true)
        }
        fun record(h: Float) {
            if (small) {
                val r = min(w, h) / 2 - 2; val cx = w / 2; val cy = h / 2; disc(cx, cy, r)
                if (s.any) { val b = max(r * 0.5f, 44f); c.drawCircle(cx, cy, b / 2, fill(0xE00C0A12.toInt())); icon(if (s.playing) PAUSE else PLAY, cx, cy, b * 0.44f, -1); tap("play", cx, cy, r * 1.2f) } else c.drawCircle(cx, cy, r * 0.07f, fill(0xFF0C0A12.toInt()))
                return
            }
            box(0f, 0f, w, this.h, round, fill(k.bg, solid))
            if (!isTall(h)) {
                val r = min(h - 20, w * 0.5f) / 2; disc(12 + r, h / 2, r); c.drawCircle(12 + r, h / 2, r * 0.07f, fill(0xFF0C0A12.toInt()))
                val x = 12 + 2 * r + 14; val wide = w - x - 12; val low = h < 125; val cy = h - (if (low) 30 else 40)
                val z = sizeFor(title, wide, if (low) 1 else 2, 19f, 14f, INTER); val t = text(title, x, if (low) 12f else 20f, wide, z, weight = 800, lines = if (low) 1 else if (h > 160) 3 else 2); text(sub, x, t + 3, wide, 14f, k.quiet, weight = 550)
                buttons(x + wide / 2, cy, if (low) 44f else 50f, min(56f, wide / 2 - 18))
            } else if (h < 300) {
                val a = min(h - 86, w * 0.5f); disc(14 + a / 2, 14 + a / 2, a / 2); c.drawCircle(14 + a / 2, 14 + a / 2, a * 0.035f, fill(0xFF0C0A12.toInt()))
                val x = 14 + a + 16; val wide = w - x - 16; val z = sizeFor(title, wide, 3, 22f, 16f, INTER); val n = lines(title, wide, z, 3)
                val t = text(title, x, max(14f, 16 + (a - n * z * 1.29f - 22) / 2), wide, z, weight = 800, lines = 3); text(sub, x, t + 4, wide, 14.5f, k.quiet, weight = 550)
                buttons(w / 2, h - 36, 54f, 72f)
            } else {
                val r = min((h - 132) / 2, w / 2 - 24); disc(w / 2, 12 + r, r); c.drawCircle(w / 2, 12 + r, r * 0.07f, fill(0xFF0C0A12.toInt()))
                val y = text(title, 18f, 12 + 2 * r + 9, w - 36, 18f, weight = 800, middle = true); text(sub, 18f, y + 2, w - 36, 14f, k.quiet, weight = 550, middle = true); buttons(w / 2, h - 37, 54f, 72f)
            }
        }

        fun waves(x: Float, y: Float, wide: Float, tall: Float) {
            val n = (wide / 7.6f).toInt().coerceAtLeast(8); val gap = wide / n; val v = s.wave?.let { Waves.fit(it, n) }
            for (i in 0 until n) { val a = if (v == null) 0.1f else 0.1f + 0.9f * v[i]; val hh = max(4f, tall * a) / 2; val px = x + gap * (i + 0.5f); c.drawLine(px, y + tall / 2 - hh + 2, px, y + tall / 2 + hh - 2, line(if ((i + 0.5f) / n <= s.part) k.accent else fade(k.ink, 0.34f), 4f)) }
        }
        fun wave(h: Float) {
            val m = if (small) 14f else 20f; val time = if (s.any) s.length else ""
            if (small) {
                val t = text(title, m, 14f, w - 2 * m, 15f, weight = 800); text(sub, m, t + 1, w - 2 * m, 12.5f, k.quiet, weight = 550)
                waves(m, 56f, w - 2 * m, h - 56 - 60); if (s.any) buttons(w / 2, h - 32, 42f, 48f); return
            }
            val tall = isTall(h)
            if (tall) {
                val a = min(h * 0.26f, 92f); picture(m - 4, 16f, a, a, min(round * 0.6f, 20f)); val x = m + a + 10; val z = sizeFor(title, w - x - m, 2, 21f, 16f, INTER)
                val t = text(title, x, 20f, w - x - m, z, weight = 800, lines = 2); text(sub, x, t + 3, w - x - m, 14f, k.quiet, weight = 550)
                val y = 16 + a + 14; waves(m, y, w - 2 * m, h - y - 88); buttons(w / 2, h - 42, 56f, 72f)
                if (s.any && w > 310) { text(time, m, h - 50, 80f, 13f, k.quiet, weight = 650); heart(w - m - 14, h - 42) }
            } else {
                val low = h < 125
                text(title, m, if (low) 10f else 15f, w - 2 * m - 74, 16f, weight = 800); text(time, w - m - 72, if (low) 12f else 17f, 72f, 13f, k.quiet, weight = 650, right = true)
                val cy = h - (if (low) 24 else 32); val top = if (low) 32f else 44f; waves(m, top, w - 2 * m, cy - 26 - top)
                if (!s.any) { text(sub, m, cy - 9, w - 2 * m, 14f, k.quiet, weight = 550); return }
                if (w > 290) text(sub, m, cy - 9, w - 2 * m - 186, 14f, k.quiet, weight = 550)
                heart(w - m - 160, cy); step(true, w - m - 112, cy, 22f, k.ink); icon(if (s.playing) PAUSE else PLAY, w - m - 63, cy, 27f, k.second); tap("play", w - m - 63, cy, 48f); step(false, w - m - 14, cy, 22f, k.ink)
            }
        }
        fun heart(cx: Float, cy: Float) { if (s.loved == null) return; icon(HEART, cx, cy, 23f, if (s.loved) k.accent else k.ink, stroke = !s.loved); tap("heart", cx, cy, 44f, 48f) }

        fun ticket(h: Float) {
            val r = min(round, 24f); val bite = if (small) 9f else 12f; val side = !small && !isTall(h); val at = if (side) w - 100 else h - (if (small) 62f else 92f)
            val shape = Path().apply { addRoundRect(0f, 0f, w, h, r, r, Path.Direction.CW) }
            val bites = Path().apply { if (side) { addCircle(at, 0f, bite, Path.Direction.CW); addCircle(at, h, bite, Path.Direction.CW) } else { addCircle(0f, at, bite, Path.Direction.CW); addCircle(w, at, bite, Path.Direction.CW) } }
            shape.op(bites, Path.Op.DIFFERENCE); c.drawPath(shape, fill(k.bg))
            val tear = line(k.ink, 2f, 0.8f).apply { strokeCap = Paint.Cap.BUTT; pathEffect = android.graphics.DashPathEffect(floatArrayOf(5f, 6f), 0f) }
            if (side) c.drawLine(at, bite + 8, at, h - bite - 6, tear) else c.drawLine(bite + 7, at, w - bite - 7, at, tear)
            val m = if (small) 14f else 20f; val head = if (small) "NOW PLAYING" else "MATAZONIC LIVE · NOW PLAYING"; val hz = if (small) 11f else 12f
            // Black and yellow for the ticket itself; other colours need their own contrast.
            val btn = k.accent; val mark = k.onAccent
            if (side) {
                val wide = at - m - 16; text(head, m, 14f, wide, hz, k.ink, MONO); val low = h < 125
                val up = title.uppercase(java.util.Locale.UK); val z = sizeFor(up, wide, if (low) 1 else 2, if (h > 165) 25f else 21f, 15f, INTER); val t = text(up, m, 34f, wide, z, weight = 800, lines = if (low) 1 else 2); text(sub, m, t + 3, wide, 14f, k.ink, MONO)
                if (!low) barcode(m, h - 36, wide, 22f)
                if (s.any) { val cx = (at + w) / 2; if (h > 130) { play(cx, h / 2 - 25, 60f, btn, mark); step(false, cx, h / 2 + 37, 27f, k.ink) } else play(cx, h / 2, 60f, btn, mark) }
                return
            }
            val up = title.uppercase(java.util.Locale.UK); text(head, m, if (small) 13f else 17f, w - 2 * m, hz, k.ink, MONO); var y = if (small) 32f else 42f
            if (!small) {
                val a = min(at - y - 86, w * 0.42f); if (a > 50) { picture(m, y, a, a, 8f); val x = m + a + 16; val wide = w - x - m; val z = sizeFor(up, wide, 3, 25f, 15f, INTER); val t = text(up, x, y - 2, wide, z, weight = 800, lines = 3); text(sub, x, t + 4, wide, 14f, k.ink, MONO, lines = 2); y += a + 14; barcode(m, y, w - 2 * m, (at - y - 16).coerceIn(14f, 60f)) }
                else { val z = sizeFor(up, w - 2 * m, 2, 25f, 16f, INTER); val t = text(up, m, y, w - 2 * m, z, weight = 800, lines = 2); text(sub, m, t + 3, w - 2 * m, 14f, k.ink, MONO); barcode(m, at - 36, w - 2 * m, 22f) }
                if (s.any) { step(true, w / 2 - 78, (at + h) / 2, 28f, k.ink); play(w / 2, (at + h) / 2, 64f, btn, mark); step(false, w / 2 + 78, (at + h) / 2, 28f, k.ink) }
            } else {
                val z = sizeFor(up, w - 2 * m, 3, 19f, 13f, INTER); val t = text(up, m, y, w - 2 * m, z, weight = 800, lines = if (at > 120) 3 else 2); if (t + 14 < at) text(sub, m, t + 2, w - 2 * m, 12f, k.ink, MONO)
                if (s.any) { step(true, w / 2 - 50, (at + h) / 2, 22f, k.ink); play(w / 2, (at + h) / 2, 44f, btn, mark); step(false, w / 2 + 50, (at + h) / 2, 22f, k.ink) }
            }
        }
        /** How far through, as a barcode filling up. */
        fun barcode(x: Float, y: Float, wide: Float, tall: Float) {
            if (!l.bar) return
            var px = x; var i = 0; val gaps = floatArrayOf(4f, 7f, 3.5f, 8f, 6f, 3.5f, 9f, 4.5f); val bars = floatArrayOf(3f, 2f, 4f, 2f, 3f, 5f, 2f)
            while (px + bars[i % 7] <= x + wide) { c.drawRect(px, y, px + bars[i % 7], y + tall, fill(k.ink, if ((px - x) / wide <= s.part) 1f else 0.3f)); px += bars[i % 7] + gaps[i % 8]; i++ }
        }
    }
}
