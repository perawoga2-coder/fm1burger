package com.example.fm1burger

import kotlin.math.abs
import kotlin.math.pow

/**
 * 4.66: ACAPELLA, the SAMPLING page's choir. The voice is stacked with three pitch-shifted copies of itself:
 * MAJ = up a 3rd (+4), up a 5th (+7), down an octave (-12); MIN = up a minor 3rd (+3), up a 5th (+7), down an octave.
 * Each copy is a delay line read by two crossfaded taps (46 ms window), so the length stays the same.
 * [side] is the stereo part (the 5th minus the 3rd copy), to be scaled by the WIDTH and added to the left, taken from the right.
 * One per track (audio thread); a fresh one for an offline render.
 */
class AcapellaFx {
    private val size = 4096
    private val buf = FloatArray(size)
    private var w = 0
    private val ph = doubleArrayOf(0.0, 0.33, 0.66)
    @Volatile var side = 0f
    private var last = false

    private fun tap(d: Double): Float {
        var pos = w - d
        while (pos < 0) pos += size
        val i = pos.toInt()
        val f = (pos - i).toFloat()
        val a = buf[i % size]
        val b = buf[(i + 1) % size]
        return a + (b - a) * f
    }

    fun process(x: Float, amount: Float, minor: Boolean): Float {
        if (amount <= 0f) { side = 0f; return x }
        buf[w] = x
        val win = 2048.0
        val third = if (minor) 3 else 4
        val st = intArrayOf(third, 7, -12)
        val out = FloatArray(3)
        for (v in 0 until 3) {
            val ratio = 2.0.pow(st[v] / 12.0)
            var p = ph[v] + (1.0 - ratio) / win
            p -= Math.floor(p)
            ph[v] = p
            var p2 = p + 0.5
            if (p2 >= 1.0) p2 -= 1.0
            val g1 = 1f - abs(2f * p.toFloat() - 1f)
            val g2 = 1f - abs(2f * p2.toFloat() - 1f)
            out[v] = tap(2.0 + p * win) * g1 + tap(2.0 + p2 * win) * g2
        }
        w = (w + 1) % size
        side = (out[1] - out[0]) * amount * 0.6f
        return (x + amount * 0.6f * (out[0] + out[1] + out[2])) * 0.8f
    }
}
