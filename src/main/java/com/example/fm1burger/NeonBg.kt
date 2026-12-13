package com.example.fm1burger

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint

/**
 * 4.33: a picture for the camera BG, filled to the size of the camera picture.
 * neon = true: the neon colours of the picture (saturated, bright; cyan, blue, purple, magenta) flash with the beat,
 * with a soft halo around them. neon = false: the picture as it is (black and white: no flashing).
 */
class NeonBg(private val res: Resources, private val resId: Int, private val neon: Boolean, private val fgResId: Int = 0) {

    private var w = 0
    private var h = 0
    private var base: IntArray? = null
    private var mask: IntArray? = null          // 0..255: how neon the pixel is
    private var haR: IntArray? = null           // the halo: the neon colours, spread (0..255)
    private var haG: IntArray? = null
    private var haB: IntArray? = null
    private var out: IntArray? = null
    private var fg: IntArray? = null            // 0..255: 255 where the furniture of the picture is in FRONT of the person
    private var fgW = 0
    private var fgH = 0

    private fun ensure(nw: Int, nh: Int): Boolean {
        if (base != null && w == nw && h == nh) return true
        val src = BitmapFactory.decodeResource(res, resId) ?: return false
        val s = maxOf(nw.toFloat() / src.width, nh.toFloat() / src.height)
        val bmp = Bitmap.createBitmap(nw, nh, Bitmap.Config.ARGB_8888)
        val m = Matrix()
        m.postScale(s, s)
        m.postTranslate((nw - src.width * s) / 2f, (nh - src.height * s) / 2f)
        Canvas(bmp).drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG))
        src.recycle()
        val b = IntArray(nw * nh)
        bmp.getPixels(b, 0, nw, 0, 0, nw, nh)
        bmp.recycle()
        base = b
        w = nw
        h = nh
        out = if (neon) IntArray(nw * nh) else null
        if (neon) buildMask(b, nw, nh)
        return true
    }

    private fun buildMask(b: IntArray, nw: Int, nh: Int) {
        val n = nw * nh
        val mk = IntArray(n)
        val pr = IntArray(n)
        val pg = IntArray(n)
        val pb = IntArray(n)
        for (i in 0 until n) {
            val c = b[i]
            val r = (c shr 16) and 255
            val g = (c shr 8) and 255
            val bl = c and 255
            val mx = maxOf(r, g, bl)
            val mn = minOf(r, g, bl)
            if (mx < 140 || mx == mn) continue
            val v = mx / 255f
            val sat = (mx - mn).toFloat() / mx
            if (sat < 0.35f) continue
            // hue in degrees
            val d = (mx - mn).toFloat()
            var hue = when (mx) {
                r -> 60f * (((g - bl) / d) % 6f)
                g -> 60f * ((bl - r) / d + 2f)
                else -> 60f * ((r - g) / d + 4f)
            }
            if (hue < 0f) hue += 360f
            if (hue < 165f || hue > 335f) continue                 // only cyan, blue, purple, magenta
            val m = (((v - 0.55f) / 0.45f).coerceIn(0f, 1f) * ((sat - 0.35f) / 0.5f).coerceIn(0f, 1f) * 255f).toInt()
            if (m <= 0) continue
            mk[i] = m
            pr[i] = r * m / 255
            pg[i] = g * m / 255
            pb[i] = bl * m / 255
        }
        val rad = maxOf(2, nw / 110)
        mask = mk
        haR = blur(blur(pr, nw, nh, rad), nw, nh, rad)
        haG = blur(blur(pg, nw, nh, rad), nw, nh, rad)
        haB = blur(blur(pb, nw, nh, rad), nw, nh, rad)
    }

    /** box blur, one pass in x and one in y (running sums) */
    private fun blur(src: IntArray, nw: Int, nh: Int, r: Int): IntArray {
        val tmp = IntArray(nw * nh)
        val dst = IntArray(nw * nh)
        val d = 2 * r + 1
        for (y in 0 until nh) {
            val o = y * nw
            var sum = 0
            for (x in -r..r) sum += src[o + x.coerceIn(0, nw - 1)]
            for (x in 0 until nw) {
                tmp[o + x] = sum / d
                sum += src[o + minOf(x + r + 1, nw - 1)] - src[o + maxOf(x - r, 0)]
            }
        }
        for (x in 0 until nw) {
            var sum = 0
            for (y in -r..r) sum += tmp[y.coerceIn(0, nh - 1) * nw + x]
            for (y in 0 until nh) {
                dst[y * nw + x] = sum / d
                sum += tmp[minOf(y + r + 1, nh - 1) * nw + x] - tmp[maxOf(y - r, 0) * nw + x]
            }
        }
        return dst
    }

    /**
     * 4.36: the "in front" layer of the picture (drawn by the owner on the picture: the line along the tops of the
     * instruments in the foreground), filled to nw x nh like the picture. 255 = in front of the person. Null: there is none.
     */
    fun foreground(nw: Int, nh: Int): IntArray? {
        if (fgResId == 0) return null
        val c = fg
        if (c != null && fgW == nw && fgH == nh) return c
        val src = BitmapFactory.decodeResource(res, fgResId) ?: return null
        val sc = Bitmap.createScaledBitmap(src, nw, nh, true)
        val px = IntArray(nw * nh)
        sc.getPixels(px, 0, nw, 0, 0, nw, nh)
        for (i in px.indices) px[i] = px[i] and 255
        if (sc !== src) sc.recycle()
        src.recycle()
        fg = px
        fgW = nw
        fgH = nh
        return px
    }

    /** one frame; pulse 0..1 is how strongly the neon flashes now (it does not matter for the black and white picture) */
    fun frame(nw: Int, nh: Int, pulse: Float): IntArray? {
        if (!ensure(nw, nh)) return null
        val b = base!!
        if (!neon) return b
        val mk = mask!!
        val hr = haR!!
        val hg = haG!!
        val hb = haB!!
        val o = out!!
        val p = pulse.coerceIn(0f, 1f)
        val k1 = (p * 200f).toInt()               // the neon itself: up to ~ +78 %
        val k2 = (p * 500f).toInt()               // the halo: its colours added (the blur made them faint)
        for (i in 0 until b.size) {
            val c = b[i]
            val m0 = mk[i]
            val ar = hr[i]
            val ag = hg[i]
            val ab = hb[i]
            if (m0 == 0 && ar == 0 && ag == 0 && ab == 0) {
                o[i] = c
                continue
            }
            var r = (c shr 16) and 255
            var g = (c shr 8) and 255
            var bl = c and 255
            r += ((r * m0 * k1) shr 16) + ((ar * k2) shr 8)
            g += ((g * m0 * k1) shr 16) + ((ag * k2) shr 8)
            bl += ((bl * m0 * k1) shr 16) + ((ab * k2) shr 8)
            if (r > 255) r = 255
            if (g > 255) g = 255
            if (bl > 255) bl = 255
            o[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
        }
        return o
    }
}
