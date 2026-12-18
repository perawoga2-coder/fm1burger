package com.example.fm1burger

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 4.67: AUTOTUNE, the SAMPLING page's pitch correction for a voice.
 * The pitch is read about every 12 ms (YIN on a copy at a quarter of the rate, then refined on the full-rate copy, 70 .. 800 Hz), the nearest note of the
 * KEY and SCALE (MAJ / MIN / CHR) is the target, and a delay-line shifter (two crossfaded taps, 35 ms window) moves the voice
 * to it. [smooth]: 0 = at once (the hard robot-singer sound), 1 = slow (about 0.12 s, natural).
 * Where no pitch is found (breath, noise, silence) the voice is left as it is. One per track (audio thread).
 */
class AutoTuneFx {
    private val size = 4096
    private val buf = FloatArray(size)
    private var w = 0
    private var ph = 0.0
    private var ratio = 1.0
    private var target = 1.0
    // the analysis copy: 11.025 kHz (4 samples averaged)
    private val dw = 512
    private val dec = FloatArray(dw)
    private var dp = 0
    private var acc = 0f
    private var accN = 0
    private var hop = 0
    private val cm = FloatArray(160)

    private fun tap(d: Double): Float {
        var pos = w - d
        while (pos < 0) pos += size
        val i = pos.toInt()
        val f = (pos - i).toFloat()
        val a = buf[i % size]
        val b = buf[(i + 1) % size]
        return a + (b - a) * f
    }

    private fun detect(): Double {          // Hz, or 0 if no clear pitch
        val win = 320
        val maxLag = 157
        val minLag = 14
        // the last (win + maxLag) samples, oldest first
        val n = win + maxLag
        var run = 0.0
        cm[0] = 1f
        var best = -1
        for (lag in 1..maxLag) {
            var s = 0.0
            for (i in 0 until win) {
                val a = dec[(dp - n + i + dw * 2) % dw]
                val b = dec[(dp - n + i + lag + dw * 2) % dw]
                val df = (a - b).toDouble()
                s += df * df
            }
            run += s
            cm[lag] = if (run > 0.0) (s * lag / run).toFloat() else 1f
            if (best < 0 && lag >= minLag && cm[lag] < 0.15f && lag > 1 && cm[lag] <= cm[lag - 1]) {
                var l = lag
                while (l + 1 <= maxLag) {
                    // (the dip's bottom)
                    if (l + 1 > maxLag) break
                    var s2 = 0.0
                    for (i in 0 until win) {
                        val a = dec[(dp - n + i + dw * 2) % dw]
                        val b = dec[(dp - n + i + l + 1 + dw * 2) % dw]
                        val df = (a - b).toDouble()
                        s2 += df * df
                    }
                    run += s2
                    val c = if (run > 0.0) (s2 * (l + 1) / run).toFloat() else 1f
                    if (c < cm[l]) { cm[l + 1] = c; l++ } else break
                }
                best = l
                break
            }
        }
        if (best < minLag) return 0.0
        val a = cm[best - 1]
        val b = cm[best]
        val c = if (best + 1 <= maxLag) cm[best + 1] else b
        val den = a - 2 * b + c
        val shift = if (abs(den) > 1e-6f) 0.5 * (a - c) / den else 0.0
        val lagF = best + shift.coerceIn(-0.5, 0.5)
        // refine on the full-rate copy: the lag at 11 kHz is too coarse (up to 25 cents off)
        val l0 = (lagF * 4.0).roundToInt()
        var bestL = l0
        var bestD = Double.MAX_VALUE
        val ds = DoubleArray(13)
        for (k in 0..12) {
            val L = l0 - 6 + k
            if (L < 28) { ds[k] = Double.MAX_VALUE; continue }
            var sum = 0.0
            for (i in 0 until 1024) {
                val a2 = buf[((w - i) % size + size) % size]
                val b2 = buf[((w - i - L) % size + size * 2) % size]
                val df = (a2 - b2).toDouble()
                sum += df * df
            }
            ds[k] = sum
            if (sum < bestD) { bestD = sum; bestL = L }
        }
        val kb = bestL - (l0 - 6)
        var sh = 0.0
        if (kb in 1..11 && ds[kb - 1] != Double.MAX_VALUE) {
            val dn = ds[kb - 1] - 2 * ds[kb] + ds[kb + 1]
            if (dn > 1e-9) sh = (0.5 * (ds[kb - 1] - ds[kb + 1]) / dn).coerceIn(-0.5, 0.5)
        }
        return Cfg.SR / (bestL + sh)
    }

    fun process(x: Float, on: Boolean, key: Int, scale: Int, smooth: Float): Float {
        if (!on) return x
        buf[w] = x
        // analysis copy
        acc += x; accN++
        if (accN == 4) {
            dec[dp] = acc * 0.25f; dp = (dp + 1) % dw; acc = 0f; accN = 0
        }
        hop++
        if (hop >= 512) {
            hop = 0
            val f0 = detect()
            target = 1.0
            if (f0 in 70.0..800.0) {
                val midi = 69.0 + 12.0 * ln(f0 / 440.0) / ln(2.0)
                var bestM = midi.roundToInt()
                var bestD = 99.0
                for (m in bestM - 2..bestM + 2) {
                    val pc = ((m - key) % 12 + 12) % 12
                    val ok = when (scale) {
                        0 -> pc == 0 || pc == 2 || pc == 4 || pc == 5 || pc == 7 || pc == 9 || pc == 11
                        1 -> pc == 0 || pc == 2 || pc == 3 || pc == 5 || pc == 7 || pc == 8 || pc == 10
                        else -> true
                    }
                    if (ok && abs(m - midi) < bestD) { bestD = abs(m - midi); bestM = m }
                }
                target = 2.0.pow((bestM - midi) / 12.0).coerceIn(0.7, 1.4)
            }
        }
        val tau = 0.002 + 0.12 * smooth.coerceIn(0f, 1f)
        ratio += (target - ratio) * (1.0 - exp(-1.0 / (tau * Cfg.SR)))
        val win = 1536.0
        var p = ph + (1.0 - ratio) / win
        p -= Math.floor(p)
        ph = p
        var p2 = p + 0.5
        if (p2 >= 1.0) p2 -= 1.0
        val g1 = 1f - abs(2f * p.toFloat() - 1f)
        val g2 = 1f - abs(2f * p2.toFloat() - 1f)
        val y = tap(2.0 + p * win) * g1 + tap(2.0 + p2 * win) * g2
        w = (w + 1) % size
        return y
    }
}
