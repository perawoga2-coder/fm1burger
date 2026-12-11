package com.example.fm1burger

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import kotlin.math.min

/** 4.05: a panel with its corners cut off (the look of a device's plates): a fill and an optional thin edge line. */
class ChamferDrawable(
    private val fill: Int,
    private val stroke: Int,
    private val strokePx: Float,
    private val cutPx: Float
) : Drawable() {

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    override fun onBoundsChange(b: Rect) {
        val h = strokePx / 2f
        val l = b.left + h
        val t = b.top + h
        val r = b.right - h
        val bt = b.bottom - h
        val c = min(cutPx, min(r - l, bt - t) / 2f).coerceAtLeast(0f)
        path.reset()
        path.moveTo(l + c, t)
        path.lineTo(r - c, t)
        path.lineTo(r, t + c)
        path.lineTo(r, bt - c)
        path.lineTo(r - c, bt)
        path.lineTo(l + c, bt)
        path.lineTo(l, bt - c)
        path.lineTo(l, t + c)
        path.close()
    }

    override fun draw(c: Canvas) {
        p.style = Paint.Style.FILL
        p.color = fill
        c.drawPath(path, p)
        if (strokePx > 0f && Color.alpha(stroke) > 0) {
            p.style = Paint.Style.STROKE
            p.strokeWidth = strokePx
            p.color = stroke
            c.drawPath(path, p)
        }
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: ColorFilter?) {}
    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
