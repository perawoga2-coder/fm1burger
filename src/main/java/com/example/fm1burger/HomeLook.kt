package com.example.fm1burger

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable

/**
 * 4.52 Home look (design D): the STACK Module picture behind the whole Home page, the work areas as dark glass over it,
 * Orbitron / Share Tech Mono. Only Home wears it; every other page keeps the flat dark background.
 */
object HomeLook {
    /** a track row: dark violet glass (rgba 8,4,24 at .72) */
    val ROW: Int = Color.argb(204, 8, 4, 24)
    /** the bars over the picture (page bar, header): the panel colors at about .72 */
    val BAR: Int = Color.argb(232, 7, 16, 26)

    /** 4.54: a work panel as dark glass with a thin light edge (design D) */
    fun glass(ui: Ui): android.graphics.drawable.Drawable =
        ui.chamfer(Color.argb(204, 8, 4, 24), 12, Color.argb(60, 255, 255, 255), 1)

    /** 4.55: Orbitron on every button of a page, Share Tech Mono on the small texts, the panels as glass (sizes kept close: Orbitron is wide). */
    fun skin(a: MainActivity, v: android.view.View) {
        if (v.getTag(R.id.burger_panel) == true) v.background = glass(a.ui)
        if (v is android.widget.TextView) {
            if (v is android.widget.Button) {
                v.typeface = orbitron(a, false)
                v.textSize = v.textSize / v.resources.displayMetrics.scaledDensity * 0.9f
            } else if (v !is android.widget.EditText && v !is android.widget.CheckBox) {
                v.typeface = mono(a)
            }
        }
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) skin(a, v.getChildAt(i))
    }

    private var orbi = HashMap<Boolean, Typeface>()
    private var mono: Typeface? = null

    /** Orbitron; bold = the heavy cut. From Android 8 the one variable font gives both; older: its normal cut. */
    fun orbitron(ctx: Context, bold: Boolean): Typeface = orbi.getOrPut(bold) {
        var t: Typeface? = null
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                t = Typeface.Builder(ctx.assets, "fonts/Orbitron.ttf")
                    .setFontVariationSettings("'wght' " + (if (bold) 800 else 500))
                    .build()
            } else {
                t = Typeface.createFromAsset(ctx.assets, "fonts/Orbitron.ttf")
            }
        } catch (e: Exception) {
            t = null
        }
        t ?: (if (bold) Ui.BOLD else Ui.MEDIUM)
    }

    fun mono(ctx: Context): Typeface {
        mono?.let { return it }
        val t = try { Typeface.createFromAsset(ctx.assets, "fonts/ShareTechMono.ttf") } catch (e: Exception) { Typeface.MONOSPACE }
        mono = t
        return t
    }
}

/** The root's background: flat dark on every page, the picture (cover-fit, almost full strength, dark edges) on Home. */
class HomeBgDrawable(private val ctx: Context) : Drawable() {
    /** 0 = flat dark; 1 Home, 2 SAMPLE, 3 Instruments, 4 Mixer, 5 Song, 6 Setup: the picture of that page (loaded when first needed) */
    var pic = 0
        set(v) {
            if (field != v) { field = v; invalidateSelf() }
        }

    private val pics = arrayOfNulls<Bitmap>(7)
    private val tried = BooleanArray(7)

    private fun bitmap(k: Int): Bitmap? {
        if (!tried[k]) {
            tried[k] = true
            val id = when (k) { 1 -> R.drawable.home_bg; 2 -> R.drawable.bg_sample; 3 -> R.drawable.bg_instr
                4 -> R.drawable.bg_mixer; 5 -> R.drawable.bg_song; 6 -> R.drawable.bg_setup; else -> 0 }
            if (id != 0) pics[k] = try { BitmapFactory.decodeResource(ctx.resources, id) } catch (e: Throwable) { null }
        }
        return pics[k]
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val vig = Paint()
    private val src = Rect()
    private val dst = Rect()

    override fun onBoundsChange(b: Rect) {
        // the dark edges: clear in the middle, 35 % black at the corners (the picture's own look stays)
        val r = Math.hypot(b.width().toDouble(), b.height().toDouble()).toFloat() / 2f
        vig.shader = RadialGradient(b.exactCenterX(), b.exactCenterY() * 0.9f, r.coerceAtLeast(1f),
            intArrayOf(Color.argb(0, 5, 2, 15), Color.argb(0, 5, 2, 15), Color.argb(90, 5, 2, 15)),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
    }

    override fun draw(c: Canvas) {
        val b = bounds
        c.drawColor(Theme.BG)
        if (pic == 0 || b.width() <= 0 || b.height() <= 0) return
        val m = bitmap(pic) ?: return
        // cover: scale to fill, crop the long side
        val sw = m.width.toFloat()
        val sh = m.height.toFloat()
        val k = Math.max(b.width() / sw, b.height() / sh)
        val cw = (b.width() / k).toInt()
        val ch = (b.height() / k).toInt()
        val x0 = ((m.width - cw) / 2).coerceAtLeast(0)
        val y0 = ((m.height - ch) / 2).coerceAtLeast(0)
        src.set(x0, y0, Math.min(m.width, x0 + cw), Math.min(m.height, y0 + ch))
        dst.set(b)
        paint.alpha = 242
        c.drawBitmap(m, src, dst, paint)
        c.drawRect(b, vig)
    }

    override fun setAlpha(a: Int) {}
    override fun setColorFilter(f: ColorFilter?) {}
    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}
