package com.example.fm1burger

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * 4.30: the BG of the camera window, drawn live: a sun of waves and orbits whose waves move with the music.
 * Nothing is a still picture. The core follows the master level, each orbit follows one part (beat, drums, bass, synth, guitars/ambient/voice, samples).
 * It breathes slowly when nothing plays, so it is never still.
 */
class SolarWave {

    private var bmp: Bitmap? = null
    private var cv: Canvas? = null
    private var pix: IntArray? = null
    private val path = Path()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val lv = FloatArray(6)           // smoothed level of lane 1-6
    private var core = 0f                    // smoothed master level
    private val sx = FloatArray(70)
    private val sy = FloatArray(70)
    private val sp = FloatArray(70)
    private var bgW = 0
    private var bgH = 0
    private var bgShader: LinearGradient? = null
    private val twoPi = 2f * PI.toFloat()

    private val colors = intArrayOf(
        0xFFFFC857.toInt(), 0xFF5CC8FF.toInt(), 0xFFB07CFF.toInt(),
        0xFFFFC857.toInt(), 0xFF5CC8FF.toInt(), 0xFFFF8A5C.toInt()
    )

    init {
        var s = 12345L
        for (i in sx.indices) {
            s = (s * 1103515245L + 12345L) and 0x7fffffffL
            sx[i] = (s % 1000L) / 1000f
            s = (s * 1103515245L + 12345L) and 0x7fffffffL
            sy[i] = (s % 1000L) / 1000f
            s = (s * 1103515245L + 12345L) and 0x7fffffffL
            sp[i] = (s % 1000L) / 1000f * 6.28f
        }
    }

    /** one frame of w x h pixels; master and lanes are the engine's levels (0..1) */
    fun render(w: Int, h: Int, master: Float, lanes: FloatArray, tMs: Long, overlay: Boolean = false): IntArray {
        var b = bmp
        if (b == null || b.width != w || b.height != h) {
            b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp = b
            cv = Canvas(b)
            pix = IntArray(w * h)
        }
        val c = cv!!
        val t = tMs / 1000f
        // levels: up at once, down slowly; a slow breath keeps everything moving
        val breath = 0.10f + 0.06f * sin(t * 1.3f)
        core = max(master.coerceIn(0f, 1f), core * 0.90f)
        for (i in 0 until 6) {
            val raw = if (i < lanes.size) lanes[i].coerceIn(0f, 1f) else 0f
            lv[i] = max(raw, lv[i] * 0.90f)
        }
        val coreL = max(core, breath)

        if (overlay) {
            c.drawColor(0, PorterDuff.Mode.CLEAR)          // 4.37: over a camera picture: only the waves, no space behind them
        } else {
            // space
            if (bgShader == null || bgW != w || bgH != h) {
                bgShader = LinearGradient(0f, 0f, 0f, h.toFloat(),
                    intArrayOf(0xFF03040C.toInt(), 0xFF0A0D26.toInt(), 0xFF05060F.toInt()), null, Shader.TileMode.CLAMP)
                bgW = w
                bgH = h
            }
            fill.shader = bgShader
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), fill)
            fill.shader = null
            nebula(c, w * 0.22f, h * 0.30f, w * 0.55f, 0x335B3BFF)
            nebula(c, w * 0.80f, h * 0.72f, w * 0.60f, 0x2A1E8CFF)
            // stars
            for (i in sx.indices) {
                val a = (0.25f + 0.75f * (0.5f + 0.5f * sin(t * 2f + sp[i]))) * 255f
                fill.color = Color.argb(a.toInt().coerceIn(0, 255), 255, 255, 255)
                c.drawCircle(sx[i] * w, sy[i] * h, 0.9f + (i % 3) * 0.5f, fill)
            }

        }

        val cx = w / 2f
        val cy = h / 2f
        val unit = min(w, h).toFloat()

        // orbits: ellipse rings with a travelling wave packet on each
        for (i in 0 until 6) {
            val f = 0.26f + 0.145f * i
            val rx = w * 0.5f * f * 1.05f
            val ry = h * 0.5f * f * 0.62f
            val col = colors[i]
            line.color = (col and 0x00FFFFFF) or 0x40000000
            line.strokeWidth = max(1f, unit * 0.004f)
            c.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, line)
            // the wave on it
            val lev = max(lv[i], breath * 0.8f)
            val amp = unit * (0.006f + 0.055f * lev)
            val dir = if (i % 2 == 0) 1f else -1f
            val packet = (t * (0.35f + 0.08f * i) * dir + twoPi * 4f) % twoPi
            val n = 160
            val k = (7 + i * 2).toFloat()
            path.reset()
            for (s in 0..n) {
                val th = s.toFloat() / n * twoPi
                var d = abs(th - packet)
                if (d > PI.toFloat()) d = twoPi - d
                val env = 0.12f + exp(-d * d * 1.6f)            // the packet is the wave, the rest stays a thin ripple
                val off = amp * env * sin(th * k * 2f + t * 9f)
                val x = cx + (rx + off) * cos(th)
                val y = cy + (ry + off * 0.8f) * sin(th)
                if (s == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            glow(c, path, col, unit * 0.012f, 0.25f + 0.45f * lev)
            // the planet: a glow riding the packet
            val px = cx + rx * cos(packet)
            val py = cy + ry * sin(packet)
            val pr = unit * (0.014f + 0.030f * lev)
            fill.shader = RadialGradient(px, py, pr * 2.4f,
                (col and 0x00FFFFFF) or 0xE0000000.toInt(), col and 0x00FFFFFF, Shader.TileMode.CLAMP)
            c.drawCircle(px, py, pr * 2.4f, fill)
            fill.shader = null
            fill.color = Color.WHITE
            c.drawCircle(px, py, pr * 0.45f, fill)
        }

        // the core: a sun of waves
        val cr = unit * (0.13f + 0.20f * coreL)
        fill.shader = RadialGradient(cx, cy, cr * 1.6f,
            intArrayOf(0xCCFFF2C8.toInt(), 0x66FFB84D, 0x00FF9A3C), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, cr * 1.6f, fill)
        fill.shader = null
        val half = w * 0.30f
        for (layer in 0 until 5) {
            val ph = layer * 1.1f
            val fr = 5f + layer * 2.3f
            path.reset()
            val n = 120
            for (s in 0..n) {
                val u = s.toFloat() / n
                val x = cx - half + 2f * half * u
                val env = sin(u * PI.toFloat())
                val sign = if (layer % 2 == 0) 1f else -1f
                val y = cy + env * env * unit * (0.05f + 0.25f * coreL) * (1f - layer * 0.14f) *
                    sin(u * fr * PI.toFloat() + t * (4f + layer) + ph) * sign
                if (s == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            glow(c, path, if (layer % 2 == 0) 0xFFFFE9B0.toInt() else 0xFFFFA64D.toInt(), unit * 0.010f, 0.55f + 0.4f * coreL)
        }

        val out = pix!!
        b.getPixels(out, 0, w, 0, 0, w, h)
        return out
    }

    private fun nebula(c: Canvas, x: Float, y: Float, r: Float, argb: Int) {
        fill.shader = RadialGradient(x, y, r, argb, argb and 0x00FFFFFF, Shader.TileMode.CLAMP)
        c.drawCircle(x, y, r, fill)
        fill.shader = null
    }

    /** a line with a wide soft halo under it (no blur filters: they are slow) */
    private fun glow(c: Canvas, p: Path, col: Int, wd: Float, alpha: Float) {
        val rgb = col and 0x00FFFFFF
        line.shader = null
        line.strokeWidth = wd * 3.2f
        line.color = (((alpha * 0.18f * 255f).toInt().coerceIn(0, 255)) shl 24) or rgb
        c.drawPath(p, line)
        line.strokeWidth = wd * 1.7f
        line.color = (((alpha * 0.40f * 255f).toInt().coerceIn(0, 255)) shl 24) or rgb
        c.drawPath(p, line)
        line.strokeWidth = max(1f, wd * 0.7f)
        line.color = (((alpha * 255f).toInt().coerceIn(0, 255)) shl 24) or (rgb or 0x00606060)
        c.drawPath(p, line)
    }
}
