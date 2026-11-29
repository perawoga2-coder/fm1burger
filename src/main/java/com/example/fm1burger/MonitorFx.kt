package com.example.fm1burger

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 3.71 FM MONITOR's own picture around the FM-1's screen: a neo-punk frame (hot red and magenta lines, yellow corner
 * brackets, a cyan ghost of the frame that jumps on each beat, scan lines) and, in the room the FM-1's square leaves free:
 *
 *   left   the waveform of the FM-1's sound, running down the screen (newest at the top), jumping red on a beat;
 *   right  LEVEL: the two VU meters (peak, with the peak and loudness as numbers in dB), BANDS: how loud LOW / MID / HIGH
 *          are, and the EQ AUDIO button. With EQ AUDIO on, the FM-1's sound plays through the app and the three bands
 *          become sliders (-12..+12 dB) that change the sound itself.
 *
 * On a tall screen the same parts sit above and below the square. The look is drawn from ordinary shapes of the genre
 * (it copies no picture, logo or character of any film). It only reads [Fm1Monitor]'s values; it writes the EQ values.
 */
class MonitorFx(
    ctx: Context,
    private val mon: Fm1Monitor,
    private val eqOn: () -> Boolean,
    private val onEq: (Boolean) -> Unit,
) : View(ctx) {

    companion object {
        /** Where the FM-1's square sits in a view of w x h (the picture view uses the same). */
        fun picture(w: Int, h: Int, out: Rect) {
            val s = minOf(w, h) / MirrorCodec.W.toFloat()
            val pw = (MirrorCodec.W * s).toInt()
            val ph = (MirrorCodec.H * s).toInt()
            val l = (w - pw) / 2
            val t = (h - ph) / 2
            out.set(l, t, l + pw, t + ph)
        }

        private val BG = Color.parseColor("#07060B")
        private val RED = Color.parseColor("#FF1744")
        private val PINK = Color.parseColor("#FF2BD6")
        private val CYAN = Color.parseColor("#00E5FF")
        private val YEL = Color.parseColor("#FFE600")
        private val DIM = Color.parseColor("#8A7F9E")
        private val LINE = Color.parseColor("#3A2A52")
        private const val SEGS = 24
    }

    private val d = ctx.resources.displayMetrics.density
    private fun dp(x: Float) = x * d

    private val pic = Rect()
    private val frame = RectF()
    private val pWave = RectF()
    private val pVu = RectF()
    private val pBands = RectF()
    private val btn = RectF()
    private val track = Array(3) { RectF() }
    private var panels = false
    private var activeSlider = -1

    private val fill = Paint().apply { style = Paint.Style.FILL; isAntiAlias = true }
    private val line = Paint().apply { style = Paint.Style.STROKE; isAntiAlias = true; strokeCap = Paint.Cap.SQUARE; strokeJoin = Paint.Join.MITER }
    private val text = Paint().apply { isAntiAlias = true; typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) }
    private val path = Path()
    private val rf = RectF()

    private var waveGain = 1f
    private var txtMs = 0L
    private var vuTxtL = ""
    private var vuTxtR = ""
    private var rmsTxtL = ""
    private var rmsTxtR = ""
    private val bandTxt = arrayOf("", "", "")
    private val waveCopy = FloatArray(Fm1Monitor.WAVE_N)

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        picture(w, h, pic)
        val pad = dp(14f)
        frame.set(pic.left - pad, pic.top - pad, pic.right + pad, pic.bottom + pad)
        val m = dp(12f)
        val gap = dp(38f)                               // (the frame's outer line and the corner brackets reach 30 dp out)
        val top = dp(66f)                               // (the EXIT button sits in the top right)
        if (w >= h) {
            panels = pic.left > dp(170f)
            pWave.set(m, m, pic.left - gap, h - m)
            val rl = pic.right + gap
            val rr = w - m
            val btnH = dp(64f)
            val g = dp(10f)
            val rest = h - m - top - btnH - g * 2
            pVu.set(rl, top, rr, top + rest * 0.48f)
            pBands.set(rl, pVu.bottom + g, rr, pVu.bottom + g + rest * 0.52f)
            btn.set(rl, pBands.bottom + g, rr, h - m)
        } else {
            panels = pic.top > dp(190f)
            pWave.set(m, top, w - m, pic.top - gap)
            val bt = pic.bottom + gap
            val bb = h - m
            val total = w - m * 2
            val g = dp(10f)
            pVu.set(m, bt, m + total * 0.36f, bb)
            pBands.set(pVu.right + g, bt, pVu.right + g + total * 0.38f, bb)
            btn.set(pBands.right + g, bt, w - m, bb)
        }
        // each band's column (the slider's track and the touch area)
        val inner = RectF(pBands.left + dp(10f), pBands.top + dp(30f), pBands.right - dp(10f), pBands.bottom - dp(28f))
        val cw = inner.width() / 3f
        for (i in 0..2) {
            track[i].set(inner.left + cw * i + cw * 0.5f - dp(5f), inner.top + dp(16f), inner.left + cw * i + cw * 0.5f + dp(5f), inner.bottom)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!panels) return false
        val x = e.x
        val y = e.y
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (btn.contains(x, y)) {
                    onEq(!eqOn())
                    return true
                }
                if (eqOn()) {
                    for (i in 0..2) {
                        val t = track[i]
                        if (x >= t.centerX() - t.width() * 3f && x <= t.centerX() + t.width() * 3f && y >= pBands.top && y <= pBands.bottom) {
                            activeSlider = i
                            setSlider(i, y)
                            return true
                        }
                    }
                }
                return false
            }
            MotionEvent.ACTION_MOVE -> if (activeSlider >= 0) {
                setSlider(activeSlider, y)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (activeSlider >= 0) {
                activeSlider = -1
                return true
            }
        }
        return false
    }

    private fun dbOf(i: Int) = when (i) {
        0 -> mon.eqLowDb
        1 -> mon.eqMidDb
        else -> mon.eqHighDb
    }

    private fun setSlider(i: Int, y: Float) {
        val t = track[i]
        var db = 12f - (y - t.top) / t.height() * 24f
        db = db.coerceIn(-12f, 12f)
        if (abs(db) < 0.8f) db = 0f                     // (flat is easy to find)
        db = (db * 2f).roundToInt() / 2f
        when (i) {
            0 -> mon.eqLowDb = db
            1 -> mon.eqMidDb = db
            else -> mon.eqHighDb = db
        }
    }

    // ---------------- drawing ----------------

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val now = System.nanoTime()
        val beatAge = if (mon.beatNs == 0L) 9f else (now - mon.beatNs) / 1_000_000_000f
        val pulse = (1f - beatAge / 0.26f).coerceIn(0f, 1f)
        val alive = mon.alive()

        c.drawColor(BG)
        refreshText()
        if (panels) {
            drawWave(c, pulse, alive)
            drawVu(c, alive)
            drawBands(c)
            drawButton(c, alive)
        }
        drawFrame(c, pulse, beatAge)
        // scan lines over everything under the FM-1's picture (the picture view is drawn above this view)
        line.strokeWidth = 1f
        line.color = Color.argb(34, 0, 0, 0)
        var y = 0f
        val step = max(3f, dp(2.5f))
        while (y < h) {
            c.drawLine(0f, y, w, y, line)
            y += step
        }
        postInvalidateOnAnimation()
    }

    /** The numbers on the screen change about 8 times a second (a number that flickers cannot be read). */
    private fun refreshText() {
        val ms = System.currentTimeMillis()
        if (ms - txtMs < 120L) return
        txtMs = ms
        vuTxtL = db(mon.vuL)
        vuTxtR = db(mon.vuR)
        rmsTxtL = db(mon.rmsL)
        rmsTxtR = db(mon.rmsR)
        for (i in 0..2) bandTxt[i] = signed(dbOf(i))
    }

    private fun db(x: Float): String {
        val v = Fm1Monitor.toDb(x)
        return if (v <= -90f) "-∞" else String.format("%.1f", v)
    }

    private fun signed(v: Float): String = if (v == 0f) "0" else String.format("%+.1f", v)

    private fun drawFrame(c: Canvas, pulse: Float, beatAge: Float) {
        // the cyan ghost: jumps sideways for a moment on each beat
        if (beatAge < 0.12f) {
            val ox = (((System.nanoTime() / 1_000_000L) % 7L) - 3L) * dp(1.6f)
            line.style = Paint.Style.STROKE
            line.strokeWidth = dp(2f)
            line.color = Color.argb(170, 0, 229, 255)
            rf.set(frame)
            rf.offset(ox, 0f)
            c.drawRect(rf, line)
        }
        // the outer magenta line, breathing out on a beat
        val grow = dp(7f) + pulse * dp(7f)
        rf.set(frame)
        rf.inset(-grow, -grow)
        line.strokeWidth = dp(1.5f)
        line.color = Color.argb((110 + 145 * pulse).toInt(), 255, 43, 214)
        c.drawRect(rf, line)
        // the hot red frame
        line.strokeWidth = dp(3f)
        line.color = Color.argb((200 + 55 * pulse).toInt(), 255, 23, 68)
        c.drawRect(frame, line)
        // yellow corner brackets
        val L = dp(30f)
        val o = dp(14f)
        rf.set(frame)
        rf.inset(-o, -o)
        line.strokeWidth = dp(4f)
        line.color = YEL
        c.drawLine(rf.left, rf.top, rf.left + L, rf.top, line)
        c.drawLine(rf.left, rf.top, rf.left, rf.top + L, line)
        c.drawLine(rf.right, rf.top, rf.right - L, rf.top, line)
        c.drawLine(rf.right, rf.top, rf.right, rf.top + L, line)
        c.drawLine(rf.left, rf.bottom, rf.left + L, rf.bottom, line)
        c.drawLine(rf.left, rf.bottom, rf.left, rf.bottom - L, line)
        c.drawLine(rf.right, rf.bottom, rf.right - L, rf.bottom, line)
        c.drawLine(rf.right, rf.bottom, rf.right, rf.bottom - L, line)
    }

    /** A panel's outline: a box with two cut corners, a title, and a little hazard stripe in the title row. */
    private fun panel(c: Canvas, r: RectF, title: String, hot: Boolean) {
        val cut = dp(14f)
        path.reset()
        path.moveTo(r.left + cut, r.top)
        path.lineTo(r.right, r.top)
        path.lineTo(r.right, r.bottom - cut)
        path.lineTo(r.right - cut, r.bottom)
        path.lineTo(r.left, r.bottom)
        path.lineTo(r.left, r.top + cut)
        path.close()
        fill.color = Color.argb(150, 16, 8, 26)
        c.drawPath(path, fill)
        line.strokeWidth = dp(1.5f)
        line.color = if (hot) RED else LINE
        c.drawPath(path, line)
        text.textSize = dp(11f)
        text.color = if (hot) RED else DIM
        text.textAlign = Paint.Align.LEFT
        text.letterSpacing = 0.18f
        c.drawText(title, r.left + dp(12f), r.top + dp(19f), text)
        text.letterSpacing = 0f
        // hazard stripe
        val sx = r.right - dp(46f)
        val sy = r.top + dp(8f)
        val sw = dp(34f)
        val sh = dp(8f)
        c.save()
        c.clipRect(sx, sy, sx + sw, sy + sh)
        line.strokeWidth = dp(3f)
        line.color = YEL
        var k = -sh
        while (k < sw) {
            c.drawLine(sx + k, sy + sh, sx + k + sh, sy, line)
            k += dp(8f)
        }
        c.restore()
    }

    private fun drawWave(c: Canvas, pulse: Float, alive: Boolean) {
        panel(c, pWave, "WAVE", pulse > 0.3f)
        val vertical = pWave.height() >= pWave.width()
        val a = RectF(pWave.left + dp(12f), pWave.top + dp(30f), pWave.right - dp(12f), pWave.bottom - dp(14f))
        val n = Fm1Monitor.WAVE_N
        val base = mon.waveW
        var peak = 0f
        for (i in 0 until n) {
            val v = mon.wave[(base - n + i) and (n - 1)]
            waveCopy[i] = v
            if (abs(v) > peak) peak = abs(v)
        }
        val target = if (peak < 0.02f) 1f else (0.9f / peak).coerceAtMost(8f)
        waveGain += (target - waveGain) * 0.08f
        val cx = a.centerX()
        val cy = a.centerY()
        // axis and ticks
        line.strokeWidth = 1f
        line.color = Color.argb(120, 138, 127, 158)
        if (vertical) {
            c.drawLine(cx, a.top, cx, a.bottom, line)
            for (i in 0..8) {
                val yy = a.top + a.height() * i / 8f
                c.drawLine(a.left, yy, a.left + dp(8f), yy, line)
                c.drawLine(a.right - dp(8f), yy, a.right, yy, line)
            }
        } else {
            c.drawLine(a.left, cy, a.right, cy, line)
            for (i in 0..8) {
                val xx = a.left + a.width() * i / 8f
                c.drawLine(xx, a.top, xx, a.top + dp(8f), line)
                c.drawLine(xx, a.bottom - dp(8f), xx, a.bottom, line)
            }
        }
        val half = (if (vertical) a.width() else a.height()) * 0.5f
        path.reset()
        for (i in 0 until n) {
            val f = i / (n - 1f)
            val v = (waveCopy[i] * waveGain).coerceIn(-1f, 1f) * half
            if (vertical) {
                val x = cx + v
                val y = a.top + (1f - f) * a.height()         // newest at the top, running down
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            } else {
                val x = a.left + f * a.width()
                val y = cy - v
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
        }
        line.strokeJoin = Paint.Join.ROUND
        // cyan ghost, magenta glow, then the bright line (red on a beat)
        c.save()
        if (vertical) c.translate(dp(3f), 0f) else c.translate(0f, dp(3f))
        line.strokeWidth = dp(1.5f)
        line.color = Color.argb(140, 0, 229, 255)
        c.drawPath(path, line)
        c.restore()
        line.strokeWidth = dp(6f)
        line.color = Color.argb(70, 255, 43, 214)
        c.drawPath(path, line)
        line.strokeWidth = dp(2f + pulse * 1.5f)
        line.color = if (pulse > 0.3f) RED else Color.parseColor("#FF9DF0")
        c.drawPath(path, line)
        line.strokeJoin = Paint.Join.MITER
        if (!alive) note(c, a, if (mon.error.isNotEmpty()) mon.error else "NO USB AUDIO", a.centerY(), RED, 11f)
        else {
            // 3.73: what was opened and what came in (the biggest sample "0.000" = the input gives only silence)
            note(c, a, mon.diag(), a.bottom - dp(46f), DIM, 9f)
            if (mon.peakTotal == 0f && mon.framesTotal > 20000L) note(c, a, "ONLY SILENCE COMES IN", a.centerY(), RED, 11f)
        }
    }

    private fun note(c: Canvas, a: RectF, s: String, y0: Float, color: Int, size: Float) {
        text.textSize = dp(size)
        text.color = color
        text.textAlign = Paint.Align.CENTER
        // wrapped on the spaces to the width, from y0 down
        val words = s.split(' ')
        var ln = ""
        var yy = y0
        for (wd in words) {
            val t = if (ln.isEmpty()) wd else "$ln $wd"
            if (text.measureText(t) > a.width() - dp(8f) && ln.isNotEmpty()) {
                c.drawText(ln, a.centerX(), yy, text)
                yy += dp(size + 3f)
                ln = wd
            } else ln = t
        }
        if (ln.isNotEmpty()) c.drawText(ln, a.centerX(), yy, text)
        text.textAlign = Paint.Align.LEFT
    }

    private fun drawVu(c: Canvas, alive: Boolean) {
        panel(c, pVu, "LEVEL", false)
        val a = RectF(pVu.left + dp(10f), pVu.top + dp(30f), pVu.right - dp(10f), pVu.bottom - dp(44f))
        val mw = min(dp(36f), a.width() * 0.3f)
        val gap = min(dp(22f), a.width() * 0.2f)
        val x0 = a.centerX() - (mw * 2 + gap) / 2f
        for (ch in 0..1) {
            val x = x0 + ch * (mw + gap)
            val v = if (ch == 0) mon.vuL else mon.vuR
            val lit = (Fm1Monitor.dbFrac(v) * SEGS).roundToInt()
            val sh = a.height() / SEGS
            for (s in 0 until SEGS) {
                val f = s / SEGS.toFloat()
                val on = s < lit
                val col = when {
                    f < 0.6f -> CYAN
                    f < 0.85f -> YEL
                    else -> RED
                }
                fill.color = if (on) col else Color.argb(40, Color.red(col), Color.green(col), Color.blue(col))
                val yb = a.bottom - s * sh
                rf.set(x, yb - sh + dp(1.5f), x + mw, yb)
                c.drawRect(rf, fill)
            }
            text.textAlign = Paint.Align.CENTER
            text.textSize = dp(10f)
            text.color = DIM
            c.drawText(if (ch == 0) "L" else "R", x + mw / 2f, a.bottom + dp(14f), text)
            text.textSize = dp(11f)
            text.color = if (v > 0.89f) RED else Color.WHITE
            c.drawText(if (alive) (if (ch == 0) vuTxtL else vuTxtR) else "--", x + mw / 2f, a.bottom + dp(27f), text)
            text.textSize = dp(9f)
            text.color = DIM
            c.drawText("rms " + (if (alive) (if (ch == 0) rmsTxtL else rmsTxtR) else "--"), x + mw / 2f, a.bottom + dp(38f), text)
        }
        text.textAlign = Paint.Align.LEFT
    }

    private fun drawBands(c: Canvas) {
        val on = eqOn()
        panel(c, pBands, if (on) "EQ  ·  dB" else "BANDS", on)
        val names = arrayOf("LOW", "MID", "HIGH")
        val cols = intArrayOf(RED, PINK, CYAN)
        val vals = floatArrayOf(mon.bandLow, mon.bandMid, mon.bandHigh)
        for (i in 0..2) {
            val t = track[i]
            val cx = t.centerX()
            val top = t.top
            val bottom = t.bottom
            // how loud the band is now (a bar from the bottom)
            val lv = Fm1Monitor.dbFrac(vals[i] * 2f)
            val bw = dp(18f)
            fill.color = Color.argb(45, Color.red(cols[i]), Color.green(cols[i]), Color.blue(cols[i]))
            rf.set(cx - bw / 2f, top, cx + bw / 2f, bottom)
            c.drawRect(rf, fill)
            fill.color = cols[i]
            rf.set(cx - bw / 2f, bottom - (bottom - top) * lv, cx + bw / 2f, bottom)
            c.drawRect(rf, fill)
            text.textAlign = Paint.Align.CENTER
            text.textSize = dp(10f)
            text.color = DIM
            c.drawText(names[i], cx, pBands.bottom - dp(10f), text)
            if (on) {
                // the slider: a line, a mark at 0 dB, the knob
                line.strokeWidth = dp(1.5f)
                line.color = Color.argb(160, 255, 255, 255)
                c.drawLine(cx, top, cx, bottom, line)
                val ymid = top + (bottom - top) / 2f
                c.drawLine(cx - dp(14f), ymid, cx + dp(14f), ymid, line)
                val db = dbOf(i)
                val ky = top + (12f - db) / 24f * (bottom - top)
                fill.color = YEL
                rf.set(cx - dp(16f), ky - dp(7f), cx + dp(16f), ky + dp(7f))
                c.drawRect(rf, fill)
                text.textSize = dp(11f)
                text.color = if (db == 0f) DIM else YEL
                c.drawText(bandTxt[i], cx, top - dp(5f), text)
            }
        }
        text.textAlign = Paint.Align.LEFT
    }

    private fun drawButton(c: Canvas, alive: Boolean) {
        val on = eqOn()
        val cut = dp(12f)
        path.reset()
        path.moveTo(btn.left + cut, btn.top)
        path.lineTo(btn.right, btn.top)
        path.lineTo(btn.right, btn.bottom - cut)
        path.lineTo(btn.right - cut, btn.bottom)
        path.lineTo(btn.left, btn.bottom)
        path.lineTo(btn.left, btn.top + cut)
        path.close()
        fill.color = if (on) YEL else Color.argb(150, 16, 8, 26)
        c.drawPath(path, fill)
        line.strokeWidth = dp(2f)
        line.color = if (on) YEL else PINK
        c.drawPath(path, line)
        text.textAlign = Paint.Align.CENTER
        text.letterSpacing = 0.12f
        text.textSize = dp(15f)
        text.color = if (on) Color.BLACK else PINK
        c.drawText("EQ AUDIO", btn.centerX(), btn.centerY() - dp(1f), text)
        text.letterSpacing = 0f
        text.textSize = dp(9f)
        text.color = if (on) Color.BLACK else DIM
        val cap = when {
            !on -> "OFF"
            alive -> "ON · through Burger"
            else -> "ON · waiting…"
        }
        c.drawText(cap, btn.centerX(), btn.centerY() + dp(16f), text)
        text.textAlign = Paint.Align.LEFT
    }
}
