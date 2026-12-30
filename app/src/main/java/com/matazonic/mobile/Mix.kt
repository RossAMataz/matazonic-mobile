package com.matazonic.mobile

/** When to start bringing the next song in, and over how long, in milliseconds. */
data class MixPlan(val at: Long, val length: Long)

/**
 * Crossfade and automix. A crossfade is always the same length. Automix looks at how loud each song is: it waits for the first one
 * to die down, and comes in sooner when the next one starts quietly.
 */
object Mixing {
    /** Songs shorter than this are left alone. */
    private const val SHORT = 30_000L

    fun plan(style: String, seconds: Int, duration: Long, out: FloatArray?, next: FloatArray?): MixPlan? {
        if (duration < SHORT || (style != "cross" && style != "auto")) return null
        if (style == "cross") { val l = (seconds.coerceIn(1, 12) * 1000L).coerceAtMost(duration / 4); return MixPlan(duration - l, l) }
        val quiet = out?.let { ending(it, duration) } ?: 4_000L
        val early = next?.let { opening(it) } ?: 0f
        // A quiet opening is worth up to three more seconds together.
        val l = (quiet + (early * 3_000).toLong()).coerceIn(2_000, 12_000).coerceAtMost(duration / 4)
        // A long silence at the end is skipped altogether.
        val at = (duration - maxOf(quiet, l)).coerceAtLeast(duration - 25_000)
        return MixPlan(at, l)
    }

    /** How long the song spends dying away, from the last time it was properly going. */
    fun ending(w: FloatArray, duration: Long): Long {
        val usual = w.sorted()[w.size / 2]; val bar = duration / w.size
        val last = w.indices.lastOrNull { w[it] > usual * 0.45f } ?: return 4_000
        return (duration - (last + 1) * bar).coerceIn(2_000, 25_000)
    }

    /** 0 for one that starts at full tilt, 1 for one that takes its time. */
    fun opening(w: FloatArray): Float { val usual = w.sorted()[w.size / 2].coerceAtLeast(0.01f); return (1 - w.take(3).average().toFloat() / usual).coerceIn(0f, 1f) }

    /** Volumes part-way through, 0 to 1: the one going out and the one coming in. Together they stay about as loud as either. */
    fun levels(part: Float): Pair<Float, Float> { val x = part.coerceIn(0f, 1f) * (Math.PI / 2); return kotlin.math.cos(x).toFloat() to kotlin.math.sin(x).toFloat() }
}


/**
 * Gets the second player exactly level with the first before anyone hears it. A phone's speaker takes a moment to get going, so the
 * second player is set off early with its sound off, a little ahead, then held back until the two are saying the same thing at once.
 */
class LineUp {
    /** How long it took to start last time. It hardly changes on the same phone. */
    var lag: Long? = null; private set
    /** What stopping and starting again costs on top of the wait itself. */
    private var cost: Long? = null
    private var last: Pair<Long, Long>? = null
    /** What it's learnt about this phone, to keep for next time. */
    var learnt: String
        get() = "${lag ?: ""},${cost ?: ""}"
        set(v) { val p = v.split(',').map(String::toLongOrNull); lag = p.getOrNull(0); cost = p.getOrNull(1) }

    /** How far ahead to set off. With little time left, or on a second try, aim to land dead level instead. */
    fun early(room: Long, again: Boolean = false): Long = if (again || room < 3_000) lag ?: 80 else ((lag ?: 0) + 150).coerceAtLeast(250)
    /** The first look at where it ended up, having set off [early] ahead. */
    fun started(early: Long, gap: Long) { lag = (early - gap).coerceIn(0, 1_000); last = null }
    /** How long to hold it, when it's [gap] ahead and there are [room] milliseconds left. 0 is near enough, or as near as it'll get. */
    fun hold(gap: Long, room: Long): Long {
        last?.let { (before, held) -> cost = (before - gap - held).coerceIn(0, 200) }; last = null
        if (gap <= 10) return 0
        // The first time, go carefully, as it can be held back again but not hurried along.
        val h = cost?.let { gap - it } ?: ((gap - 80) / 2)
        if (h < 5 || room < h + 1_600) return 0
        last = gap to h; return h
    }
}
