package com.matazonic.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** Plays test tones through the sound engine and measures what comes out. */
class DspTest {
    /** Level change in dB for a tone, as (left, right). */
    private fun tone(s: DspSettings, hz: Double, amp: Double = 0.1, left: Double = 1.0, right: Double = 1.0, rate: Int = 48000): Pair<Double, Double> {
        val d = Dsp(rate, s); var l = 0.0; var r = 0.0; var n = 0
        for (i in 0 until rate) {
            val x = amp * sin(2 * PI * hz * i / rate)
            d.l = x * left; d.r = x * right; d.run()
            if (i > rate / 2) { l += d.l * d.l; r += d.r * d.r; n++ }
        }
        fun db(e: Double) = 20 * log10(max(sqrt(e / n), 1e-9) / (amp / sqrt(2.0)))
        return db(l) to db(r)
    }

    @Test fun defaultsChangeNothing() {
        val d = Dsp(44100, DspSettings()); assertTrue(DspSettings().idle)
        for (i in 0..1000) { val x = sin(i * 0.1); d.l = x; d.r = -x; d.run(); assertEquals(x, d.l, 0.0); assertEquals(-x, d.r, 0.0) }
    }
    @Test fun equaliserBandHitsItsNote() {
        val s = DspSettings(Eq.filters(List(10) { if (it == 5) 6f else 0f }))
        assertEquals(6.0, tone(s, 1000.0).first, 0.05); assertEquals(0.0, tone(s, 60.0).first, 0.1)
    }
    @Test fun shelves() {
        assertEquals(6.0, tone(DspSettings(listOf(Filter("LS", 105.0, 6.0, 0.707))), 25.0).first, 0.4)
        assertEquals(0.0, tone(DspSettings(listOf(Filter("LS", 105.0, 6.0, 0.707))), 3000.0).first, 0.1)
        assertEquals(-6.0, tone(DspSettings(listOf(Filter("HS", 6500.0, -6.0, 0.707))), 18000.0).first, 0.4)
    }
    @Test fun drawnCurveMatchesTheSound() {
        val f = Filter("PK", 2000.0, -7.0, 1.0)
        listOf(500.0, 1500.0, 2000.0, 4000.0).forEach { assertEquals(Eq.responseDb(f, it), tone(DspSettings(listOf(f)), it).first, 0.05) }
    }
    @Test fun roomStopsBoostsClipping() = Eq.presets.forEach { (name, g) ->
        val f = Eq.filters(g); val s = DspSettings(f, -Eq.peak(f))
        Eq.bands.forEach { hz -> assertTrue(name, tone(s, hz.toDouble()).first < 0.15) }
    }
    @Test fun balanceMonoWidth() {
        val (l, r) = tone(DspSettings(balance = -0.5), 1000.0); assertEquals(0.0, l, 0.01); assertEquals(-6.02, r, 0.05)
        assertTrue(tone(DspSettings(mono = true), 1000.0, right = -1.0).first < -100)
        assertTrue(tone(DspSettings(width = 0.0), 1000.0, right = -1.0).first < -100)
    }
    @Test fun crossfeedSharesBassMoreThanTreble() {
        val s = DspSettings(crossfeed = 1.0)
        val low = tone(s, 100.0, right = 0.0).second; val high = tone(s, 8000.0, right = 0.0).second
        assertTrue(low > -12 && low < -6); assertTrue(high < low - 12)
    }
    @Test fun limiterNeverGoesOver() {
        val d = Dsp(44100, DspSettings(preampDb = 12.0, limiter = true))
        for (i in 0 until 44100) { d.l = sin(i * 0.05); d.r = sin(i * 0.31); d.run(); assertTrue(abs(d.l) <= 0.9851 && abs(d.r) <= 0.9851) }
    }
    @Test fun nightModeEvensOut() {
        val s = DspSettings(compressor = true)
        val quiet = tone(s, 1000.0, 0.01).first; val loud = tone(s, 1000.0, 0.8).first
        assertTrue(quiet > 7); assertTrue(loud < -4)
    }
    @Test fun readsAutoEqFiles() {
        val (pre, f) = Eq.parse("Preamp: -6.3 dB\nFilter 1: ON LSC Fc 105 Hz Gain 5.5 dB Q 0.70\nFilter 2: ON PK Fc 2010.5 Hz Gain -3.4 dB Q 1.52\nFilter 3: OFF PK Fc 100 Hz Gain 9 dB Q 1\nFilter 4: ON HSC Fc 10000 Hz Gain -1.0 dB Q 0.70")!!
        assertEquals(-6.3, pre, 0.0); assertEquals(listOf("LS", "PK", "HS"), f.map { it.type }); assertEquals(2010.5, f[1].hz, 0.0)
        assertNull(Eq.parse("hello"))
    }
}
