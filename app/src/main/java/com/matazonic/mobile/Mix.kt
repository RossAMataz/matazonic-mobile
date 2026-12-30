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
