package com.example.fm1burger

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 4.78: the master effects of Home: a 3-band EQ (LOW shelf 120 Hz, MID peak 1 kHz, HIGH shelf 6 kHz, +-12 dB) and
 * FILTER (left LP, right HP), ECHO, ROOM, DRIVE, on the whole mix before the master limiter. BYP = all off.
 * When nothing is set the engine does not call it (the sound stays as it was).
 */
class MasterFx {

    private class Bq {
        var b0 = 1f; var b1 = 0f; var b2 = 0f; var a1 = 0f; var a2 = 0f
        val x1 = FloatArray(2); val x2 = FloatArray(2); val y1 = FloatArray(2); val y2 = FloatArray(2)

        fun set(nb0: Double, nb1: Double, nb2: Double, na0: Double, na1: Double, na2: Double) {
            b0 = (nb0 / na0).toFloat(); b1 = (nb1 / na0).toFloat(); b2 = (nb2 / na0).toFloat()
            a1 = (na1 / na0).toFloat(); a2 = (na2 / na0).toFloat()
        }

        fun process(c: Int, x: Float): Float {
            val y = b0 * x + b1 * x1[c] + b2 * x2[c] - a1 * y1[c] - a2 * y2[c]
            x2[c] = x1[c]; x1[c] = x; y2[c] = y1[c]; y1[c] = y
            return y
        }

        fun shelf(high: Boolean, f0: Double, db: Double) {
            val a = 10.0.pow(db / 40.0)
            val w = 2.0 * PI * f0 / Cfg.SR
            val cw = cos(w)
            val al = sin(w) / 2.0 * sqrt(2.0)               // shelf slope 1
            val sa = 2.0 * sqrt(a) * al
            if (!high) set(a * ((a + 1) - (a - 1) * cw + sa), 2 * a * ((a - 1) - (a + 1) * cw), a * ((a + 1) - (a - 1) * cw - sa),
                (a + 1) + (a - 1) * cw + sa, -2 * ((a - 1) + (a + 1) * cw), (a + 1) + (a - 1) * cw - sa)
            else set(a * ((a + 1) + (a - 1) * cw + sa), -2 * a * ((a - 1) + (a + 1) * cw), a * ((a + 1) + (a - 1) * cw - sa),
                (a + 1) - (a - 1) * cw + sa, 2 * ((a - 1) - (a + 1) * cw), (a + 1) - (a - 1) * cw - sa)
        }

        fun peak(f0: Double, db: Double, q: Double) {
            val a = 10.0.pow(db / 40.0)
            val w = 2.0 * PI * f0 / Cfg.SR
            val cw = cos(w)
            val al = sin(w) / (2.0 * q)
            set(1 + al * a, -2 * cw, 1 - al * a, 1 + al / a, -2 * cw, 1 - al / a)
        }
    }

    private val low = Bq()
    private val mid = Bq()
    private val high = Bq()
    private val fx = arrayOf(FxChain(), FxChain())

    @Volatile var bypass = false
    @Volatile var lowDb = 0
    @Volatile var midDb = 0
    @Volatile var highDb = 0
    @Volatile var filter = 0      // -100 (low-pass) .. +100 (high-pass)
    @Volatile var echo = 0        // 0..100
    @Volatile var room = 0
    @Volatile var drive = 0

    @Volatile private var eqOn = false
    @Volatile private var fxOn = false

    val active: Boolean get() = !bypass && (eqOn || fxOn)

    /** call after any value changed (the UI thread) */
    fun apply() {
        low.shelf(false, 120.0, lowDb.toDouble())
        mid.peak(1000.0, midDb.toDouble(), 0.9)
        high.shelf(true, 6000.0, highDb.toDouble())
        eqOn = lowDb != 0 || midDb != 0 || highDb != 0
        for (c in fx) {
            c.on[0] = filter < 0
            c.on[1] = filter > 0
            c.a[0] = 1f + filter.coerceAtMost(0) / 100f * 0.75f
            c.a[1] = filter.coerceAtLeast(0) / 100f * 0.75f
            c.on[10] = echo > 0
            c.a[10] = echo / 100f
            c.on[2] = room > 0
            c.a[2] = room / 100f * 0.6f
            c.on[4] = drive > 0
            c.a[4] = drive / 100f
        }
        fxOn = filter != 0 || echo > 0 || room > 0 || drive > 0
    }

    fun reset() {
        for (c in fx) c.reset()
    }

    /** one sample of channel [c] (0 left, 1 right) */
    fun process(c: Int, x0: Float, bpm: Double): Float {
        var x = x0
        if (eqOn) x = high.process(c, mid.process(c, low.process(c, x)))
        if (fxOn) x = fx[c].process(x, bpm, 0.0)
        return x
    }
}
