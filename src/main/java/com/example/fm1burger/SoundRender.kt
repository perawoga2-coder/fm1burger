package com.example.fm1burger

import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * The track's sound as you hear it from one note (moved out of SamplingScreen in 4.16 so the app can use it too):
 * the part kept, reverse, pitch, the small loop, the boost, and (bake) the effects with a tail for reverb / delay.
 * Mono 44.1 kHz.
 */
object SoundRender {
    /**
     * The track's sound as you hear it from one note: the part kept, reverse, pitch, the boost, and (bake) the
     * effects with a tail for reverb / delay. Mono 44.1 kHz.
     */
    fun render(e: Engine, tt: Track, bake: Boolean): FloatArray? {
        val d = tt.data ?: return null
        val i0 = (tt.start * d.size).toInt().coerceIn(0, d.size - 1)
        val i1 = (tt.end * d.size).toInt().coerceIn(i0 + 1, d.size)
        var x = d.copyOfRange(i0, i1)
        if (tt.reverse) x.reverse()
        // 4.84: SPEED: Keep pitch = the engine's own two-grain time stretch (what you hear is what is made), else like a tape
        val pr = 2.0.pow(tt.pitch / 12.0)
        val sp = tt.speed.toDouble().coerceIn(0.5, 2.0)
        if (tt.speedKeep && abs(sp - 1.0) > 0.001) {
            x = EditBake.grainStretch(x, pr, sp)
        } else if (tt.pitch != 0 || abs(sp - 1.0) > 0.001) {
            val r = pr * sp
            val n = max(1, (x.size / r).toInt())
            val y = FloatArray(n)
            for (k in 0 until n) {
                val p = k * r
                val j = p.toInt()
                val fr = (p - j).toFloat()
                val v0 = x[min(j, x.size - 1)]
                val v1 = x[min(j + 1, x.size - 1)]
                y[k] = v0 + (v1 - v0) * fr
            }
            x = y
        }
        // 3.41: the small loop, as it plays: its first part repeated for as long as the part kept lasts
        if (tt.micro > 0) {
            val len = (Pat.barFrames(e.bpmF) / tt.micro).toInt().coerceAtLeast(64)
            if (len < x.size) {
                val y = FloatArray(x.size)
                val fade = min(48, len / 4)
                for (k in y.indices) {
                    val j = k % len
                    val w = when {
                        j < fade && k >= len -> j / fade.toFloat()          // (no fade-in on the very first one)
                        j >= len - fade -> (len - 1 - j) / fade.toFloat()
                        else -> 1f
                    }
                    y[k] = x[j] * w
                }
                x = y
            }
        }
        val g = 10f.pow(tt.boostDb / 20f)
        if (g != 1f) for (k in x.indices) x[k] *= g
        if (bake) {
            val src = tt.fx
            val fx = FxChain()
            for (k in 0 until FxChain.N) {
                fx.on[k] = src.on[k]
                fx.a[k] = src.a[k]
                fx.b[k] = src.b[k]
            }
            fx.order = src.order.copyOf()
            fx.intensity = src.intensity
            val tail = if (src.on[2] || src.on[3] || src.on[FxChain.ECHO]) Cfg.SR * 3 / 2 else 0
            val out = FloatArray(x.size + tail)
            val bpm = e.bpmF
            var beat = 0.0
            val inc = bpm / 60.0 / Cfg.SR
            val rob = RobotFx()
            val ac = AcapellaFx()
            val at = AutoTuneFx()
            for (k in out.indices) {
                out[k] = fx.process(ac.process(at.process(rob.process(if (k < x.size) x[k] else 0f, tt.robot), tt.atune, tt.atuneKey, tt.atuneScale, tt.atuneSmooth), tt.acap, tt.acapMinor), bpm, beat)
                beat += inc
            }
            x = out
        }
        var pk = 0f
        for (v in x) pk = max(pk, abs(v))
        if (pk > 0.98f) for (k in x.indices) x[k] *= 0.98f / pk
        return x
    }
}

/**
 * 4.16: the edits of a Sampler track (the part kept, reverse, pitch, boost, the small loop, and the effects) become a new
 * sound in the Maker Bank when the app is opened again: the name says what was added (_edit, _fx, _edit_fx), the track
 * takes that sound with the edits reset, and the first sound stays in the bank untouched. Delete the new one to go back.
 */
object EditBake {
    private fun at(x: FloatArray, p: Double): Float {
        val i = p.toInt()
        if (i < 0 || i >= x.size) return 0f
        val s0 = x[i]
        val s1 = if (i + 1 < x.size) x[i + 1] else 0f
        return s0 + (s1 - s0) * (p - i).toFloat()
    }

    /** Time stretch as the engine does it: two Hann grains half a grain apart, read at the pitch rate [pr], the place moves at [sp]. */
    fun grainStretch(x: FloatArray, pr: Double, sp: Double): FloatArray {
        val g = Engine.GRAIN
        val out = FloatArray(max(1, (x.size / sp).toInt()))
        val pos = DoubleArray(2)
        val age = intArrayOf(0, g / 2)
        for (n in out.indices) {
            val tl = n * sp
            var s = 0f
            for (k in 0 until 2) {
                if (age[k] == 0) pos[k] = tl
                val w = 0.5f - 0.5f * kotlin.math.cos(6.2831855f * age[k] / g)
                s += at(x, pos[k]) * w
                pos[k] = (pos[k] + pr).coerceIn(0.0, x.size - 1.0)
                age[k] = (age[k] + 1) % g
            }
            out[n] = s
        }
        return out
    }

    private val SUFFIX = Regex("(_edit)?(_fx)?$")

    /** The part kept, reverse, pitch, boost or the small loop. */
    fun hasEdit(t: Track): Boolean =
        t.start > 0.001f || t.end < 0.999f || t.reverse || t.pitch != 0 || t.boostDb > 0.05f || t.micro > 0 || abs(t.speed - 1f) > 0.001f

    /** Any effect on (the robot is one). */
    fun hasFx(t: Track): Boolean = t.fx.on.any { it } || t.robot > 0.001f || t.acap > 0.001f || t.atune

    fun isEdited(t: Track): Boolean = hasEdit(t) || hasFx(t)

    /** The name for the new sound: the old name without a kind it already had, then what is in it now. */
    fun name(oldName: String, edit: Boolean, fx: Boolean): String {
        val n = oldName.removeSuffix(".wav")
        val had = SUFFIX.find(n)
        val hadEdit = had?.groupValues?.get(1)?.isNotEmpty() == true
        val hadFx = had?.groupValues?.get(2)?.isNotEmpty() == true
        val base = n.removeSuffix(had?.value ?: "").ifEmpty { "Sound" }
        return base + (if (edit || hadEdit) "_edit" else "") + (if (fx || hadFx) "_fx" else "")
    }

    /** Track i: bake its edits into a new bank sound and put it on the track with the edits reset. False: nothing to do. */
    fun bake(a: MainActivity, i: Int): Boolean {
        val e = a.engine
        val t = e.tracks[i]
        if (t.data == null || !isEdited(t)) return false
        val edit = hasEdit(t)
        val fx = hasFx(t)
        val x = SoundRender.render(e, t, true) ?: return false
        val nm = name(t.sampleName, edit, fx)
        val f: File = try { a.store.saveNew(nm, x, Cfg.SR) } catch (ex: Exception) { return false }
        e.setSample(i, f.name, x)
        t.start = 0f; t.end = 1f; t.reverse = false; t.pitch = 0; t.boostDb = 0f; t.micro = 0; t.speed = 1f; t.speedKeep = false; t.robot = 0f; t.acap = 0f; t.atune = false
        for (k in 0 until FxChain.N) t.fx.on[k] = false
        a.ui.toast("Sam Track ${i + 1}: the edits are in a new sound, ${f.nameWithoutExtension}")
        return true
    }
}
