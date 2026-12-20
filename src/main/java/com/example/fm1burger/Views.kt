package com.example.fm1burger

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Waveform with an optional selection (drag) and a play position line. */
class WaveformView(ctx: Context) : View(ctx) {

    var editable = false
    /** 4.57: room left and right of the waveform (px) so the ends can be grabbed, and trim lines that are dragged */
    var inset = 0f
    var handles = false
    var onSelect: ((Float, Float) -> Unit)? = null

    /** 4.82 CHOP: the cut lines (fractions of the whole sound, sorted); a tap adds / takes out, a drag moves, a hold = a piece */
    var chopOn = false
    var chopCuts: ArrayList<Float>? = null
    var onChopHold: ((Float, Float) -> Unit)? = null
    /** 3.47: when set, the part being selected is reported while the finger moves (it becomes the part kept at once) */
    var onLive: ((Float, Float) -> Unit)? = null
    var color = Theme.ACCENT
    var playhead = -1f
        set(v) {
            field = v
            invalidate()
        }

    private var data: FloatArray? = null
    private var mn = FloatArray(0)
    private var mx = FloatArray(0)
    private var cachedW = -1
    private var selA = 0f
    private var selB = 0f
    private var regA = 0f
    private var regB = 1f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    fun setData(d: FloatArray?) {
        data = d
        cachedW = -1
        invalidate()
    }

    fun setRegion(a: Float, b: Float) {
        regA = a
        regB = b
        invalidate()
    }

    fun setSelection(a: Float, b: Float) {
        selA = a
        selB = b
        invalidate()
    }

    fun hasSelection(): Boolean = selB - selA > 0.002f
    fun selStart(): Float = selA
    fun selEnd(): Float = selB

    private fun buildCache(w: Int) {
        val d = data
        mn = FloatArray(w)
        mx = FloatArray(w)
        cachedW = w
        if (d == null || d.isEmpty()) return
        for (x in 0 until w) {
            val i0 = (x.toLong() * d.size / w).toInt()
            val i1 = max(i0 + 1, ((x + 1).toLong() * d.size / w).toInt())
            val stride = max(1, (i1 - i0) / 48)
            var lo = 0f
            var hi = 0f
            var i = i0
            while (i < i1 && i < d.size) {
                val v = d[i]
                if (v < lo) lo = v
                if (v > hi) hi = v
                i += stride
            }
            mn[x] = lo
            mx[x] = hi
        }
    }

    override fun onDraw(c: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        val ins = inset.toInt().coerceAtLeast(0)
        val ew = max(1, w - 2 * ins)
        paint.style = Paint.Style.FILL
        paint.color = Theme.PANEL2
        rect.set(0f, 0f, w.toFloat(), h.toFloat())
        c.drawRoundRect(rect, 10f, 10f, paint)
        if (cachedW != ew) buildCache(ew)
        val mid = h / 2f
        paint.color = Theme.DIM
        paint.strokeWidth = 1f
        c.drawLine(ins.toFloat(), mid, (w - ins).toFloat(), mid, paint)
        val ra = (regA * ew).toInt()
        val rb = (regB * ew).toInt()
        paint.strokeWidth = 1f
        for (x in 0 until ew) {
            val inside = x in ra..rb
            paint.color = if (inside) color else Theme.DIM
            c.drawLine((ins + x).toFloat(), mid - mx[x] * mid * 0.95f, (ins + x).toFloat(), mid - mn[x] * mid * 0.95f - 1f, paint)
        }
        val cc = chopCuts
        if (chopOn && cc != null) {
            val lw = 3f * resources.displayMetrics.density
            val edges = ArrayList<Float>()
            edges.add(regA)
            for (v in cc) if (v > regA && v < regB) edges.add(v)
            edges.add(regB)
            paint.textSize = 12f * resources.displayMetrics.density
            for (k in 0 until edges.size - 1) {
                if (k % 2 == 1) {
                    paint.color = Color.argb(40, 255, 61, 139)
                    c.drawRect(ins + edges[k] * ew, 0f, ins + edges[k + 1] * ew, h.toFloat(), paint)
                }
                paint.color = Color.WHITE
                val tx = ins + (edges[k] + edges[k + 1]) / 2f * ew
                c.drawText("${k + 1}", tx - paint.measureText("${k + 1}") / 2f, paint.textSize + 2f, paint)
            }
            for (k in 1 until edges.size - 1) {
                val x = ins + edges[k] * ew
                paint.color = Color.argb(80, 255, 61, 139)
                c.drawRect(x - lw * 2.2f, 0f, x + lw * 2.2f, h.toFloat(), paint)
                paint.color = Color.parseColor("#FF3D8B")
                c.drawRect(x - lw / 2f, 0f, x + lw / 2f, h.toFloat(), paint)
            }
        }
        if (hasSelection()) {
            paint.color = Color.argb(70, 255, 255, 255)
            c.drawRect(ins + selA * ew, 0f, ins + selB * ew, h.toFloat(), paint)
            paint.color = Color.WHITE
            c.drawRect(ins + selA * ew - 1f, 0f, ins + selA * ew + 1f, h.toFloat(), paint)
            c.drawRect(ins + selB * ew - 1f, 0f, ins + selB * ew + 1f, h.toFloat(), paint)
        }
        if (handles) {
            val lw = 3f * resources.displayMetrics.density
            for (f in floatArrayOf(regA, regB)) {
                val x = ins + f * ew
                paint.color = Color.argb(70, 255, 176, 46)
                c.drawRect(x - lw * 2.2f, 0f, x + lw * 2.2f, h.toFloat(), paint)
                paint.color = Color.parseColor("#FFB02E")
                c.drawRect(x - lw / 2f, 0f, x + lw / 2f, h.toFloat(), paint)
            }
        }
        if (playhead in 0f..1f) {
            paint.color = Color.WHITE
            paint.strokeWidth = 3f
            c.drawLine(ins + playhead * ew, 0f, ins + playhead * ew, h.toFloat(), paint)
        }
    }

    private var anchor = 0f
    private var drag = 0          // 0 = a new selection, 1 = the start line, 2 = the end line

    private var chopDrag = -1
    private var chopMoved = false
    private var chopHeld = false
    private var chopDownX = 0f
    private var chopDownF = 0f
    private val chopHold = Runnable {
        chopHeld = true
        val cc = chopCuts ?: return@Runnable
        val edges = ArrayList<Float>()
        edges.add(regA)
        for (v in cc) if (v > regA && v < regB) edges.add(v)
        edges.add(regB)
        for (k in 0 until edges.size - 1) if (chopDownF >= edges[k] && chopDownF <= edges[k + 1]) {
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            onChopHold?.invoke(edges[k], edges[k + 1])
            break
        }
    }

    private fun chopTouch(e: MotionEvent): Boolean {
        val cc = chopCuts ?: return false
        val ins = inset.toInt().coerceAtLeast(0)
        val ew = max(1, width - 2 * ins)
        val f = ((e.x - ins) / ew).coerceIn(0f, 1f)
        val dp = resources.displayMetrics.density
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                cc.removeAll { it <= regA || it >= regB }
                chopMoved = false
                chopHeld = false
                chopDownX = e.x
                chopDownF = f
                chopDrag = -1
                var best = 30f * dp
                for (k in cc.indices) {
                    val dx = abs(e.x - (ins + cc[k] * ew))
                    if (dx < best) { best = dx; chopDrag = k }
                }
                postDelayed(chopHold, 550)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!chopMoved && abs(e.x - chopDownX) > 10f * dp) {
                    chopMoved = true
                    removeCallbacks(chopHold)
                }
                if (chopMoved && chopDrag in cc.indices) {
                    val lo = (if (chopDrag > 0) cc[chopDrag - 1] else regA) + 0.004f
                    val hi = (if (chopDrag < cc.size - 1) cc[chopDrag + 1] else regB) - 0.004f
                    if (hi > lo) cc[chopDrag] = f.coerceIn(lo, hi)
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(chopHold)
                if (e.actionMasked == MotionEvent.ACTION_UP && !chopMoved && !chopHeld) {
                    if (chopDrag in cc.indices) cc.removeAt(chopDrag)
                    else if (f > regA + 0.004f && f < regB - 0.004f) {
                        cc.add(f)
                        cc.sort()
                    }
                    invalidate()
                }
            }
        }
        return true
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!editable) return false
        if (chopOn) return chopTouch(e)
        val ins = inset.toInt().coerceAtLeast(0)
        val ew = max(1, width - 2 * ins)
        val f = ((e.x - ins) / ew).coerceIn(0f, 1f)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                drag = 0
                if (handles && data != null) {
                    val reach = 44f * resources.displayMetrics.density
                    val dA = abs(e.x - (ins + regA * ew))
                    val dB = abs(e.x - (ins + regB * ew))
                    if (dA <= reach || dB <= reach) drag = if (dA <= dB) 1 else 2
                }
                if (drag == 0) {
                    anchor = f
                    selA = f
                    selB = f
                    invalidate()
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (drag != 0) {
                    if (drag == 1) regA = min(f, regB - 0.01f) else regB = max(f, regA + 0.01f)
                    regA = regA.coerceIn(0f, 1f)
                    regB = regB.coerceIn(0f, 1f)
                    onLive?.invoke(regA, regB)
                    invalidate()
                } else {
                    selA = min(anchor, f)
                    selB = max(anchor, f)
                    // 3.47: the frame is the part kept at once (in colour), and what plays follows it
                    val live = onLive
                    if (live != null && selB - selA > 0.01f) {
                        regA = selA
                        regB = selB
                        live(selA, selB)
                    }
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (drag != 0) {
                    drag = 0
                    onSelect?.invoke(regA, regB)
                } else {
                    onSelect?.invoke(selA, selB)
                }
            }
        }
        return true
    }
}

/** 16 steps x 13 pitch rows (-6 .. +6 semitones) and a level strip under it. */
class StepGridView(ctx: Context) : View(ctx) {

    companion object {
        const val ROWS = 13
    }

    var track: Track? = null
    var playStep = -1
    var color = Theme.ACCENT
    var onEdit: (() -> Unit)? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var paintMode = 0   // 1 = paint, 2 = erase
    private var levelDrag = false

    private fun gridH(): Float = height * 0.74f
    private fun stripTop(): Float = gridH() + height * 0.04f

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val t = track
        val base = Pat.base()
        val nb = Pat.spb()                                   // (3.28: the meter's bar)
        val cw = w / nb
        val gh = gridH()
        val rh = gh / ROWS
        paint.style = Paint.Style.FILL
        paint.color = Theme.BG
        c.drawRect(0f, 0f, w, h, paint)
        for (r in 0 until ROWS) {
            for (s in 0 until nb) {
                paint.color = when {
                    r == ROWS / 2 -> Theme.PANEL3
                    Pat.beatOf(s) % 2 == 0 -> Theme.PANEL2
                    else -> Theme.PANEL
                }
                c.drawRect(s * cw + 1.5f, r * rh + 1.5f, (s + 1) * cw - 1.5f, (r + 1) * rh - 1.5f, paint)
            }
        }
        val strip = stripTop()
        val sh = h - strip
        if (t != null) {
            for (s in 0 until nb) {
                val st = t.steps[base + s]
                if (st.on) {
                    val row = (ROWS / 2 - st.pitch).coerceIn(0, ROWS - 1)
                    paint.color = color
                    c.drawRect(s * cw + 1.5f, row * rh + 1.5f, (s + 1) * cw - 1.5f, (row + 1) * rh - 1.5f, paint)
                }
                paint.color = if (st.on) color else Theme.PANEL3
                val bh = sh * st.level
                c.drawRect(s * cw + 3f, h - bh, (s + 1) * cw - 3f, h, paint)
            }
        }
        val ps = playStep - base
        if (playStep >= 0 && ps in 0 until nb) {
            paint.color = Color.argb(60, 255, 255, 255)
            c.drawRect(ps * cw, 0f, (ps + 1) * cw, h, paint)
        }
    }

    private fun apply(x: Float, y: Float, first: Boolean) {
        val t = track ?: return
        val cw = width.toFloat() / Pat.spb()
        val s = Pat.base() + (x / cw).toInt().coerceIn(0, Pat.spb() - 1)
        val gh = gridH()
        if (y < gh) {
            val row = (y / (gh / ROWS)).toInt().coerceIn(0, ROWS - 1)
            val pitch = ROWS / 2 - row
            val st = t.steps[s]
            if (first) {
                if (st.on && st.pitch == pitch) {
                    paintMode = 2
                } else {
                    paintMode = 1
                }
            }
            if (paintMode == 1) {
                st.on = true
                st.pitch = pitch
            } else if (paintMode == 2) {
                if (st.on && st.pitch == pitch) st.on = false
            }
        } else if (y >= stripTop() || levelDrag) {
            val sh = height - stripTop()
            val lv = (1f - (y - stripTop()) / sh).coerceIn(0.1f, 1f)
            t.steps[s].level = lv
        }
        invalidate()
        onEdit?.invoke()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                levelDrag = e.y >= stripTop()
                apply(e.x, e.y, true)
            }
            MotionEvent.ACTION_MOVE -> {
                val y = if (levelDrag) e.y.coerceAtLeast(stripTop()) else min(e.y, gridH() - 1f).coerceAtLeast(0f)
                apply(e.x.coerceIn(0f, width - 1f), y, false)
            }
        }
        return true
    }
}

/** Vertical fader (0..1) with a level meter drawn next to it. */
class FaderView(ctx: Context) : View(ctx) {

    var value = 0.8f
        set(v) {
            field = v
            invalidate()
        }
    var meter = 0f
        set(v) {
            field = v
            invalidate()
        }
    var color = Theme.ACCENT
    var onChange: ((Float) -> Unit)? = null
    /** 3.38: a finger is on the fader now (the Mixer does not move it under the finger) */
    var touching = false
        private set
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        paint.style = Paint.Style.FILL
        paint.color = Theme.PANEL2
        c.drawRoundRect(RectF(0f, 0f, w, h), 16f, 16f, paint)
        val pad = 16f
        val top = pad
        val bot = h - pad
        // meter
        val m = abs(meter).coerceIn(0f, 1f)
        paint.color = if (m > 0.9f) Theme.RED else Theme.GREEN
        c.drawRect(w * 0.10f, bot - (bot - top) * m, w * 0.22f, bot, paint)
        // groove
        paint.color = Theme.BG
        c.drawRoundRect(RectF(w * 0.5f - 4f, top, w * 0.5f + 4f, bot), 4f, 4f, paint)
        // fill
        val y = bot - (bot - top) * value
        paint.color = color
        c.drawRoundRect(RectF(w * 0.5f - 4f, y, w * 0.5f + 4f, bot), 4f, 4f, paint)
        // handle: a light cap with a colored line in the middle
        paint.color = Color.parseColor("#E8E8EE")
        c.drawRoundRect(RectF(w * 0.28f, y - 14f, w * 0.88f, y + 14f), 10f, 10f, paint)
        paint.color = color
        c.drawRect(w * 0.34f, y - 2f, w * 0.82f, y + 2f, paint)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                touching = true
                val pad = 16f
                val v = 1f - ((e.y - pad) / max(1f, height - 2 * pad))
                value = v.coerceIn(0f, 1f)
                onChange?.invoke(value)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> touching = false
        }
        return true
    }
}
