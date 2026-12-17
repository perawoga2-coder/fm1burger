package com.example.fm1burger

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LightingColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable

/**
 * 4.57: the face of the MPC machine. The studio picture is the sticker over the whole machine (darkened), the corners
 * are rounded like a real case, the edges fall into shadow, and four screws sit in the corners.
 */
class MachineDrawable(private val ctx: Context) : Drawable() {

    private var bmp: Bitmap? = null
    private var tried = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val path = Path()
    private val box = RectF()
    private val src = Rect()
    private val d = ctx.resources.displayMetrics.density

    private fun bitmap(): Bitmap? {
        if (!tried) {
            tried = true
            bmp = try { BitmapFactory.decodeResource(ctx.resources, R.drawable.bg_instr) } catch (e: Throwable) { null }
        }
        return bmp
    }

    override fun draw(c: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        if (w <= 0f || h <= 0f) return
        val r = 26f * d
        box.set(b)
        path.reset()
        path.addRoundRect(box, r, r, Path.Direction.CW)
        c.save()
        c.clipPath(path)
        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.color = Color.parseColor("#07050F")
        c.drawRect(box, paint)
        val m = bitmap()
        if (m != null) {
            val k = Math.max(w / m.width, h / m.height)
            val cw = (w / k).toInt()
            val ch = (h / k).toInt()
            val x0 = ((m.width - cw) / 2).coerceAtLeast(0)
            val y0 = ((m.height - ch) / 2).coerceAtLeast(0)
            src.set(x0, y0, Math.min(m.width, x0 + cw), Math.min(m.height, y0 + ch))
            paint.colorFilter = LightingColorFilter(Color.rgb(158, 158, 158), 0)
            c.drawBitmap(m, src, b, paint)
            paint.colorFilter = null
        }
        // the middle clear, the corners dark
        paint.shader = RadialGradient(
            b.exactCenterX(), b.exactCenterY(), Math.max(w, h) * 0.7f,
            intArrayOf(Color.argb(0, 5, 3, 12), Color.argb(0, 5, 3, 12), Color.argb(150, 5, 3, 12)),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
        )
        c.drawRect(box, paint)
        // the edges of the case fall into shadow
        val e = 24f * d
        val dark = Color.argb(200, 0, 0, 0)
        val none = Color.argb(0, 0, 0, 0)
        edge(c, b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.top + e, 0f, b.top.toFloat(), 0f, b.top + e, dark, none)
        edge(c, b.left.toFloat(), b.bottom - e, b.right.toFloat(), b.bottom.toFloat(), 0f, b.bottom.toFloat(), 0f, b.bottom - e, dark, none)
        edge(c, b.left.toFloat(), b.top.toFloat(), b.left + e, b.bottom.toFloat(), b.left.toFloat(), 0f, b.left + e, 0f, dark, none)
        edge(c, b.right - e, b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), b.right.toFloat(), 0f, b.right - e, 0f, dark, none)
        // a thin light edge along the top, like light on the rim
        paint.shader = null
        paint.color = Color.argb(60, 255, 255, 255)
        c.drawRect(b.left + r, b.top.toFloat(), b.right - r, b.top + 2f * d, paint)
        // screws
        val sx = 15f * d
        for (p in arrayOf(floatArrayOf(sx, sx), floatArrayOf(w - sx, sx), floatArrayOf(sx, h - sx), floatArrayOf(w - sx, h - sx))) {
            val cx = b.left + p[0]
            val cy = b.top + p[1]
            paint.shader = RadialGradient(cx - 2f * d, cy - 2f * d, 7f * d, Color.parseColor("#8D89A6"), Color.parseColor("#2A2740"), Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy, 6f * d, paint)
            paint.shader = null
            paint.color = Color.parseColor("#0B0918")
            paint.strokeWidth = 1.6f * d
            c.drawLine(cx - 3.5f * d, cy + 2f * d, cx + 3.5f * d, cy - 2f * d, paint)
        }
        c.restore()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f * d
        paint.shader = null
        paint.color = Color.argb(70, 255, 255, 255)
        box.inset(d, d)
        c.drawRoundRect(box, r, r, paint)
        paint.style = Paint.Style.FILL
    }

    private fun edge(c: Canvas, l: Float, t: Float, r: Float, bt: Float, x0: Float, y0: Float, x1: Float, y1: Float, c0: Int, c1: Int) {
        val sx0 = if (x0 == 0f && x1 == 0f) 0f else x0
        val sx1 = if (x0 == 0f && x1 == 0f) 0f else x1
        val sy0 = if (y0 == 0f && y1 == 0f) 0f else y0
        val sy1 = if (y0 == 0f && y1 == 0f) 0f else y1
        paint.shader = LinearGradient(sx0, sy0, sx1, sy1, c0, c1, Shader.TileMode.CLAMP)
        c.drawRect(l, t, r, bt, paint)
        paint.shader = null
    }

    override fun setAlpha(a: Int) {}
    override fun setColorFilter(f: ColorFilter?) {}
    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
