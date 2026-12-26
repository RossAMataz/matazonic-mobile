package com.matazonic.mobile

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** One equaliser filter. Types: PK (bell), LS (low shelf), HS (high shelf). */
data class Filter(val type: String, val hz: Double, val gain: Double, val q: Double)

/** Everything the sound engine does to the music. The defaults change nothing. */
data class DspSettings(
    val filters: List<Filter> = emptyList(),
    val preampDb: Double = 0.0,
    val width: Double = 1.0,
    /** 0 = off, up to 1 = strong. */
    val crossfeed: Double = 0.0,
    val mono: Boolean = false,
    /** -1 = left only, 1 = right only. */
    val balance: Double = 0.0,
    val compressor: Boolean = false,
    val limiter: Boolean = false,
) {
    val idle get() = filters.none { it.gain != 0.0 } && preampDb == 0.0 && width == 1.0 && crossfeed == 0.0 && !mono && balance == 0.0 && !compressor
}

private class Biquad(f: Filter, rate: Int) {
    private val b0: Double; private val b1: Double; private val b2: Double; private val a1: Double; private val a2: Double
    private var z1l = 0.0; private var z2l = 0.0; private var z1r = 0.0; private var z2r = 0.0

    init {
        // The standard "Audio EQ Cookbook" filters.
        val a = 10.0.pow(f.gain / 40.0)
        val w = 2 * PI * f.hz / rate
        val c = cos(w); val alpha = sin(w) / (2 * f.q.coerceIn(0.1, 30.0))
        val n: DoubleArray
        when (f.type) {
            "LS" -> { val s = 2 * sqrt(a) * alpha
                n = doubleArrayOf(a * ((a + 1) - (a - 1) * c + s), 2 * a * ((a - 1) - (a + 1) * c), a * ((a + 1) - (a - 1) * c - s), (a + 1) + (a - 1) * c + s, -2 * ((a - 1) + (a + 1) * c), (a + 1) + (a - 1) * c - s) }
            "HS" -> { val s = 2 * sqrt(a) * alpha
                n = doubleArrayOf(a * ((a + 1) + (a - 1) * c + s), -2 * a * ((a - 1) + (a + 1) * c), a * ((a + 1) + (a - 1) * c - s), (a + 1) - (a - 1) * c + s, 2 * ((a - 1) - (a + 1) * c), (a + 1) - (a - 1) * c - s) }
            else -> n = doubleArrayOf(1 + alpha * a, -2 * c, 1 - alpha * a, 1 + alpha / a, -2 * c, 1 - alpha / a)
        }
        b0 = n[0] / n[3]; b1 = n[1] / n[3]; b2 = n[2] / n[3]; a1 = n[4] / n[3]; a2 = n[5] / n[3]
    }

    fun left(x: Double): Double { val y = b0 * x + z1l; z1l = b1 * x - a1 * y + z2l; z2l = b2 * x - a2 * y; return y }
    fun right(x: Double): Double { val y = b0 * x + z1r; z1r = b1 * x - a1 * y + z2r; z2r = b2 * x - a2 * y; return y }
}

/** The sound engine: works on one left/right pair at a time, at full precision. */
class Dsp(private val rate: Int, private val s: DspSettings) {
    private val eq = s.filters.filter { it.gain != 0.0 && it.hz < rate * 0.45 }.map { Biquad(it, rate) }.toTypedArray()
    private val pre = 10.0.pow(s.preampDb / 20.0)
    private val balL = if (s.balance > 0) 1 - s.balance else 1.0
    private val balR = if (s.balance < 0) 1 + s.balance else 1.0

    // Crossfeed: a little of each side, softened and very slightly late, in the other ear, like speakers in a room.
    private val cf = s.crossfeed * 0.5
    private val cfNorm = 1 / (1 + cf)
    private val cfK = 1 - exp(-2 * PI * 700.0 / rate)
    private val delay = DoubleArray(max(1, (rate * 0.0003).toInt()) * 2)
    private var dp = 0; private var lpL = 0.0; private var lpR = 0.0

    private var env = 0.0
    private val att = 1 - exp(-1.0 / (0.005 * rate)); private val rel = 1 - exp(-1.0 / (0.15 * rate))
    private var lim = 1.0
    private val limRel = 1 - exp(-1.0 / (0.08 * rate))

    var l = 0.0; var r = 0.0

    fun run() {
        var x = l; var y = r
        for (f in eq) { x = f.left(x); y = f.right(y) }
        if (s.width != 1.0) { val m = (x + y) / 2; val d = (x - y) / 2 * s.width; x = m + d; y = m - d }
        if (cf > 0) {
            val dl = delay[dp]; val dr = delay[dp + 1]
            delay[dp] = x; delay[dp + 1] = y; dp = (dp + 2) % delay.size
            lpL += (dl - lpL) * cfK; lpR += (dr - lpR) * cfK
            x = (x + lpR * cf) * cfNorm; y = (y + lpL * cf) * cfNorm
        }
        if (s.mono) { val m = (x + y) / 2; x = m; y = m }
        x *= pre * balL; y *= pre * balR
        if (s.compressor) {
            // Night mode: turns loud parts down 3:1 above -24 dB, then lifts everything.
            val p = max(abs(x), abs(y))
            env += (p - env) * if (p > env) att else rel
            val over = 20 * log10(max(env, 1e-6)) + 24
            val g = 10.0.pow(((if (over > 0) -over * (2.0 / 3.0) else 0.0) + 8) / 20)
            x *= g; y *= g
        }
        if (s.limiter) {
            val p = max(abs(x), abs(y))
            lim += (1 - lim) * limRel
            if (p * lim > 0.985) lim = 0.985 / p
            x *= lim; y *= lim
        }
        l = x; r = y
    }
}

object Eq {
    val bands = listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
    val presets: List<Pair<String, List<Float>>> = listOf(
        "Flat" to List(10) { 0f },
        "Bass boost" to listOf(6f, 5f, 4f, 2f, 0f, 0f, 0f, 0f, 0f, 0f),
        "Bass cut" to listOf(-6f, -5f, -4f, -2f, 0f, 0f, 0f, 0f, 0f, 0f),
        "Treble boost" to listOf(0f, 0f, 0f, 0f, 0f, 0f, 2f, 3f, 4f, 5f),
        "Loudness" to listOf(5f, 4f, 2f, 0f, -1f, 0f, 1f, 2f, 4f, 4f),
        "Rock" to listOf(4f, 3f, 2f, 0f, -1f, -1f, 1f, 2f, 3f, 3f),
        "Metal" to listOf(4f, 4f, 2f, -1f, -2f, -1f, 2f, 3f, 3f, 2f),
        "Pop" to listOf(-1f, 1f, 2f, 3f, 2f, 1f, 0f, 1f, 1f, 1f),
        "Dance" to listOf(6f, 5f, 2f, 0f, -1f, 0f, 1f, 2f, 3f, 3f),
        "Hip-hop" to listOf(5f, 5f, 3f, 1f, -1f, -1f, 1f, 0f, 2f, 2f),
        "Jazz" to listOf(3f, 2f, 1f, 2f, -1f, -1f, 0f, 1f, 2f, 3f),
        "Classical" to listOf(3f, 2f, 1f, 0f, 0f, 0f, -1f, 0f, 2f, 3f),
        "Acoustic" to listOf(3f, 3f, 2f, 1f, 1f, 1f, 2f, 2f, 2f, 1f),
        "Vocals" to listOf(-3f, -2f, -1f, 1f, 3f, 4f, 4f, 2f, 0f, -1f),
        "Small speaker" to listOf(-6f, -3f, 2f, 3f, 2f, 1f, 1f, 2f, 2f, 1f),
    )

    fun filters(g: List<Float>) = bands.mapIndexedNotNull { i, hz -> g.getOrNull(i)?.takeIf { it != 0f }?.let { Filter("PK", hz.toDouble(), it.toDouble(), 1.41) } }

    /** Reads an AutoEQ / Equalizer APO "ParametricEQ" text: the preamp and its filters. Null if there are none in it. */
    fun parse(text: String): Pair<Double, List<Filter>>? {
        val num = "([-+]?[0-9]*\\.?[0-9]+)"
        val pre = Regex("Preamp:\\s*$num", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
        val list = Regex("ON\\s+(PK|PEQ|LSC?|LSQ|HSC?|HSQ)\\s+Fc\\s+$num\\s*Hz\\s+Gain\\s+$num\\s*dB(?:\\s+Q\\s+$num)?", RegexOption.IGNORE_CASE).findAll(text).mapNotNull { m ->
            val (t, hz, g, q) = m.destructured
            val type = when (t.uppercase().first()) { 'L' -> "LS"; 'H' -> "HS"; else -> "PK" }
            val f = hz.toDoubleOrNull() ?: return@mapNotNull null
            if (f < 5 || f > 24000) null else Filter(type, f, (g.toDoubleOrNull() ?: 0.0).coerceIn(-30.0, 30.0), q.toDoubleOrNull() ?: 0.707)
        }.take(40).toList()
        return if (list.isEmpty()) null else pre.coerceIn(-30.0, 12.0) to list
    }

    /** The loudest any note gets (dB), so the preamp can make room for it. */
    fun peak(filters: List<Filter>, rate: Int = 48000): Double {
        if (filters.isEmpty()) return 0.0
        var top = 0.0
        var hz = 20.0
        while (hz < 20000) { top = max(top, filters.sumOf { responseDb(it, hz, rate) }); hz *= 1.06 }
        return top
    }

    /** How much one filter changes a note, in dB. Also draws the curve on screen. */
    fun responseDb(f: Filter, hz: Double, rate: Int = 48000): Double {
        if (f.gain == 0.0 || f.hz >= rate * 0.45) return 0.0
        val a = 10.0.pow(f.gain / 40.0); val w0 = 2 * PI * f.hz / rate; val c = cos(w0); val al = sin(w0) / (2 * f.q); val s = 2 * sqrt(a) * al
        val n = when (f.type) {
            "LS" -> doubleArrayOf(a * ((a + 1) - (a - 1) * c + s), 2 * a * ((a - 1) - (a + 1) * c), a * ((a + 1) - (a - 1) * c - s), (a + 1) + (a - 1) * c + s, -2 * ((a - 1) + (a + 1) * c), (a + 1) + (a - 1) * c - s)
            "HS" -> doubleArrayOf(a * ((a + 1) + (a - 1) * c + s), -2 * a * ((a - 1) + (a + 1) * c), a * ((a + 1) + (a - 1) * c - s), (a + 1) - (a - 1) * c + s, 2 * ((a - 1) - (a + 1) * c), (a + 1) - (a - 1) * c - s)
            else -> doubleArrayOf(1 + al * a, -2 * c, 1 - al * a, 1 + al / a, -2 * c, 1 - al / a)
        }
        val w = 2 * PI * hz / rate
        fun mag(b0: Double, b1: Double, b2: Double): Double { val re = b0 + b1 * cos(w) + b2 * cos(2 * w); val im = b1 * sin(w) + b2 * sin(2 * w); return re * re + im * im }
        return 10 * log10(max(mag(n[0], n[1], n[2]), 1e-12) / max(mag(n[3], n[4], n[5]), 1e-12))
    }

    /** Turns the person's saved choices into what the engine does. */
    fun settings(p: Prefs): DspSettings {
        val list = mutableListOf<Filter>()
        var pre = 0.0
        if (p.eqOn) {
            list += filters(p.eqGains); pre += p.eqPreamp
        }
        if (p.headphoneOn) parse(p.headphoneEq)?.let { (g, f) -> list += f; pre += g }
        if (p.bass != 0) list += Filter("LS", 105.0, p.bass.toDouble(), 0.707)
        if (p.treble != 0) list += Filter("HS", 6500.0, p.treble.toDouble(), 0.707)
        // Make room for any boost, so turning a slider up can't distort. A headphone file's own preamp already counts.
        if (p.eqAutoRoom) pre = min(pre, -peak(list))
        return DspSettings(list, pre + p.boost, p.width / 100.0, p.crossfeed / 100.0, p.mono, p.balance / 100.0, p.nightMode, p.limiter)
    }
}
