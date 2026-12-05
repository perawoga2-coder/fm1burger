package com.example.fm1burger

import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import java.util.concurrent.ConcurrentHashMap

/**
 * 3.70 FM MONITOR: Home's button shows the FM-1's own screen, full size on the tablet, over the USB cable. It needs STACK
 * 4.19-beta or newer (fm1-base's screen mirror is built into it: MirrorCodec.kt has the wire format). The FM-1 sends only
 * the parts of its screen that change; the app draws them and shows the picture as large as the screen allows, sharp (each
 * pixel of the FM-1 a block of pixels, no smoothing). EXIT (or the tablet's Back) closes it and Home is there again.
 *
 * The FM-1 keeps sending only while it is asked again every few seconds (it goes quiet by itself when the app stops, is
 * closed or the cable is pulled). Nothing is written to the FM-1 and nothing on it changes.
 *
 * 3.84: every FM-1 on the hub shows its own screen at the same time, up to four (MonitorGrid.kt: one has the whole display,
 * two share it, three or four a 2 x 2). Each screen has its own decoder, asked on its own port, and a name on top (with its
 * HUB role when it has one). A tap on a screen shows it full size and asks the others to stop; a tap again (or Back) brings
 * them all back. FM-1s that are plugged in or pulled out while FM MONITOR is open come and go by themselves.
 */
class FmMonitor(private val a: MainActivity) {

    private val main = Handler(Looper.getMainLooper())
    private var overlay: FrameLayout? = null
    @Volatile private var view: TilesView? = null
    private var status: TextView? = null

    /** The screens by device id (the MIDI thread looks the sender up here) and in the order the devices were connected. */
    private val byId = ConcurrentHashMap<Int, Tile>()
    private val tiles = ArrayList<Tile>()
    private var expanded: Tile? = null
    private var more = 0                                // FM-1s beyond the four shown

    val isOpen: Boolean get() = overlay != null

    private companion object {
        const val STRIP_DP = 40     // 3.86: the name strip on each screen (was 24) now holds the MOTHER and SLAVE buttons
        const val PAD_DP = 4
        const val BTN_DP = 84
    }

    /** One FM-1's screen. */
    private class Tile(val id: Int, var name: String, val openedMs: Long) {
        val scr = MirrorScreen()
        val bmp: Bitmap = Bitmap.createBitmap(MirrorCodec.W, MirrorCodec.H, Bitmap.Config.ARGB_8888)
        val buf = IntArray(MirrorCodec.W * MirrorCodec.H)
        @Volatile var dirty = true
        @Volatile var lastAskMs = 0L
        @Volatile var lastRefreshMs = 0L
        var label = name                                // name and HUB role, as shown
        var msg = ""                                    // what is the matter, "" when fine
    }

    fun open() {
        if (overlay != null) return
        if (!a.midi.connected) {
            AlertDialog.Builder(a).setTitle("FM MONITOR")
                .setMessage("No FM-1 is connected. Plug it in with the USB cable (it connects by itself), then press FM MONITOR again.")
                .setPositiveButton("OK", null).show()
            return
        }
        val ui = a.ui
        val pv = TilesView(a)
        view = pv
        val st = ui.text("", 14f, Theme.TEXT, true)
        st.gravity = Gravity.CENTER
        st.setPadding(ui.dp(24), ui.dp(12), ui.dp(24), ui.dp(12))
        status = st
        val exit = ui.button("✕  Exit FM MONITOR") { close() }
        ui.styleButton(exit, true, Theme.ACCENT, 24)
        exit.textSize = 14f
        exit.setPadding(ui.dp(18), 0, ui.dp(20), 0)
        val box = FrameLayout(a)
        box.setBackgroundColor(Color.BLACK)
        box.keepScreenOn = true                         // (a screen that goes dark is no monitor)
        box.isClickable = true                          // (touches do not go through to the page under it)
        box.addView(pv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        box.addView(st, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        val fl = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, ui.dp(48), Gravity.TOP or Gravity.END)
        fl.setMargins(0, ui.dp(12), ui.dp(16), 0)
        box.addView(exit, fl)
        if (android.os.Build.VERSION.SDK_INT >= 35) {   // (as the app's frame: out of the bars and the camera cut-out)
            box.setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        overlay = box
        a.addContentView(box, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        box.requestApplyInsets()
        a.midi.mirrorListener = { id, data -> byId[id]?.scr?.feed(data) }
        expanded = null
        tick.run()                                      // the FM-1s found and asked now, then twice a second
    }

    fun close() {
        val box = overlay ?: return
        main.removeCallbacks(tick)
        a.midi.mirrorListener = null
        a.midi.sendSysexFm1(MirrorCodec.request(MirrorCodec.OFF))    // the FM-1s stop sending (they would, in 6 s, anyway)
        for (t in tiles) {
            t.scr.onPicture = null
            t.scr.onGap = null
        }
        tiles.clear()
        byId.clear()
        expanded = null
        try {
            (box.parent as? android.view.ViewGroup)?.removeView(box)
        } catch (e: Exception) {
        }
        overlay = null
        view = null
        status = null
    }

    /** The phone's Back: a screen shown full size goes back among the others first, then FM MONITOR closes. */
    fun back() {
        if (expanded != null) collapse() else close()
    }

    private fun ask(t: Tile, op: Int) {
        t.lastAskMs = System.currentTimeMillis()
        a.midi.sendSysexFm1To(t.id, MirrorCodec.request(op))
    }

    /** One screen again whole (a frame was lost or damaged), at most 3 times a second. */
    private fun refresh(t: Tile) {
        val now = System.currentTimeMillis()
        if (now - t.lastRefreshMs < 300L) return
        t.lastRefreshMs = now
        t.scr.resync()
        ask(t, MirrorCodec.REFRESH)
    }

    /** 3.86 MOTHER / SLAVE button of a screen (the same HUB roles as MIDI sync > HUB): a tap sets the role, a tap on the role
     * it already has turns it OFF. A new MOTHER takes the place of the old one (only one MOTHER). */
    private fun toggleRole(t: Tile, role: Int) {
        a.midi.setRole(t.id, if (a.midi.roleOf(t.id) == role) 0 else role)
        syncTiles(System.currentTimeMillis())
        view?.invalidate()
    }

    /** A tap on a screen: it alone is shown (full size), the others are told to stop. */
    private fun expand(t: Tile) {
        expanded = t
        for (o in tiles) if (o !== t) a.midi.sendSysexFm1To(o.id, MirrorCodec.request(MirrorCodec.OFF))
        view?.invalidate()
    }

    /** All the screens back: each is asked for the whole picture again. */
    private fun collapse() {
        expanded = null
        for (t in tiles) {
            t.scr.resync()
            ask(t, MirrorCodec.REFRESH)
        }
        view?.invalidate()
    }

    /** The screens on show now: the one shown full size, else all. */
    private fun shown(): List<Tile> = expanded?.let { listOf(it) } ?: tiles.toList()

    /** The connected FM-1s (up to four) against the screens: new ones get a screen, those pulled out lose theirs. */
    private fun syncTiles(now: Long) {
        val all = a.midi.fm1Devices()
        val want = all.take(MonitorGrid.MAX)
        var changed = more != all.size - want.size
        more = all.size - want.size
        val iter = tiles.iterator()
        while (iter.hasNext()) {
            val t = iter.next()
            val w = want.firstOrNull { p -> p.first == t.id }
            if (w == null) {
                iter.remove()
                byId.remove(t.id)
                t.scr.onPicture = null
                t.scr.onGap = null
                if (expanded === t) expanded = null
                changed = true
            } else if (t.name != w.second) {
                t.name = w.second
            }
        }
        for (w in want) {
            if (byId[w.first] != null) continue
            val t = Tile(w.first, w.second, now)
            t.scr.onPicture = {
                t.dirty = true
                view?.postInvalidateOnAnimation()
            }
            t.scr.onGap = { refresh(t) }                // (a frame went missing: the whole screen again)
            tiles.add(t)
            byId[t.id] = t
            changed = true
        }
        for (t in tiles) {
            val r = a.midi.roleOf(t.id)
            val l = if (r != 0) t.name + "  ·  " + a.midi.roleName(r) else t.name
            if (l != t.label) {
                t.label = l
                changed = true
            }
        }
        if (changed) view?.postInvalidateOnAnimation()
    }

    private fun say(s: String) {
        main.post { status?.let { it.text = s; it.visibility = if (s.isEmpty()) View.GONE else View.VISIBLE } }
    }

    /** What is the matter with one screen, "" when it is fine. */
    private fun matter(t: Tile, now: Long): String {
        val s = t.scr
        return if (s.lastPictureMs != 0L && now - s.lastFrameMs < 3000L) ""
        else if (s.helloVersion == 0 && now - t.openedMs > 2500L)
            "The FM-1 did not answer.\nFM MONITOR needs STACK 4.19-beta or newer on the FM-1, connected with the USB cable (Bluetooth carries no screen)."
        else if (s.lastPictureMs != 0L) "No signal from the FM-1…"
        else "Asking the FM-1 for its screen…"
    }

    /** Twice a second: the FM-1s that came or went, each one on show asked again every 2 s (an FM-1 stops after 6 s of
     * silence), and what is the matter said. */
    private val tick = object : Runnable {
        override fun run() {
            if (overlay == null) return
            val now = System.currentTimeMillis()
            syncTiles(now)
            if (tiles.isEmpty()) {
                say("No FM-1 is connected.\nPlug it in with the USB cable.")
            } else {
                say("")
                for (t in shown()) {
                    if (now - t.lastAskMs >= 2000L) ask(t, if (t.scr.lastPictureMs == 0L) MirrorCodec.REFRESH else MirrorCodec.ON)
                    val m = matter(t, now)
                    if (m != t.msg) {
                        t.msg = m
                        view?.invalidate()
                    }
                }
            }
            main.postDelayed(this, 500)
        }
    }

    /** The FM-1s' pictures, each as large as its cell fits, sharp. */
    private inner class TilesView(ctx: Context) : View(ctx) {
        private val paint = Paint().also { it.isFilterBitmap = false; it.isAntiAlias = false; it.isDither = false }
        private val line = Paint().also { it.style = Paint.Style.STROKE; it.strokeWidth = 2f; it.color = Theme.LINE }
        private val veil = Paint().also { it.color = 0xCC000000.toInt() }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val txt = TextPaint(Paint.ANTI_ALIAS_FLAG).also { it.color = Theme.TEXT }
        private val src = Rect(0, 0, MirrorCodec.W, MirrorCodec.H)
        private val dst = Rect()

        init {
            setBackgroundColor(Color.BLACK)
        }

        private fun sp(v: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

        /** The screens on show with their cells (from two on: a bar on top, a name strip on each cell). */
        private fun cellsFor(list: List<Tile>): List<MonitorGrid.Cell> =
            MonitorGrid.cells(list.size, width, height, if (list.size >= 2) a.ui.dp(60) else 0)

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (tiles.size < 2) return false
            if (e.actionMasked != MotionEvent.ACTION_UP) return true
            performClick()
            if (expanded != null) {
                collapse()
            } else {
                val list = shown()
                val cells = cellsFor(list)
                val rb = MonitorGrid.hitRole(cells, a.ui.dp(STRIP_DP), a.ui.dp(PAD_DP), a.ui.dp(BTN_DP), e.x.toInt(), e.y.toInt())
                if (rb >= 0 && rb / 2 in list.indices) {        // 3.86: MOTHER / SLAVE button (does not open the screen)
                    toggleRole(list[rb / 2], if (rb % 2 == 0) 1 else 3)
                    return true
                }
                val i = MonitorGrid.hit(cells, e.x.toInt(), e.y.toInt())
                if (i in list.indices) expand(list[i])
            }
            return true
        }

        /** Draws one role button: filled when that is the screen's role, an outline when not. */
        private fun roleButton(c: Canvas, r: MonitorGrid.Cell, text: String, on: Boolean) {
            val rad = a.ui.dp(8).toFloat()
            fill.color = if (on) Theme.ACCENT else Theme.PANEL2
            c.drawRoundRect(r.l.toFloat(), r.t.toFloat(), r.r.toFloat(), r.b.toFloat(), rad, rad, fill)
            if (!on) c.drawRoundRect(r.l + 1f, r.t + 1f, r.r - 1f, r.b - 1f, rad, rad, line)
            txt.textSize = sp(11f)
            txt.isFakeBoldText = true
            txt.color = if (on) Theme.onColor(Theme.ACCENT) else Theme.TEXT
            val s = TextUtils.ellipsize(text, txt, maxOf(0, r.w - a.ui.dp(4)).toFloat(), TextUtils.TruncateAt.END)
            val tw = txt.measureText(s, 0, s.length)
            c.drawText(s, 0, s.length, r.l + (r.w - tw) / 2f, r.t + r.h / 2f - (txt.ascent() + txt.descent()) / 2f, txt)
            txt.isFakeBoldText = false
        }

        override fun performClick(): Boolean = super.performClick()

        private fun message(c: Canvas, cell: MonitorGrid.Cell, size: Float, m: String) {
            val w = maxOf(1, (cell.w * 0.85f).toInt())
            txt.textSize = sp(size)
            txt.color = Theme.TEXT
            val sl = StaticLayout.Builder.obtain(m, 0, m.length, txt, w).setAlignment(Layout.Alignment.ALIGN_CENTER).build()
            val pad = a.ui.dp(10).toFloat()
            val x = cell.l + (cell.w - sl.width) / 2f
            val y = cell.t + (cell.h - sl.height) / 2f
            c.drawRect(x - pad, y - pad, x + sl.width + pad, y + sl.height + pad, veil)
            c.save()
            c.translate(x, y)
            sl.draw(c)
            c.restore()
        }

        override fun onDraw(c: Canvas) {
            val list = shown()
            val multi = list.size >= 2
            val cells = cellsFor(list)
            val strip = if (multi) a.ui.dp(STRIP_DP) else 0
            if (multi) {
                txt.textSize = sp(14f)
                txt.color = Theme.TEXT
                var title = "FM MONITOR  ·  " + list.size + " FM-1"
                if (more > 0) title += "  (+" + more + " not shown)"
                c.drawText(title, a.ui.dp(16).toFloat(), a.ui.dp(36).toFloat(), txt)
                txt.textSize = sp(11f)
                txt.color = Theme.DIM
                c.drawText("Tap a screen to see it full size", a.ui.dp(16).toFloat(), a.ui.dp(54).toFloat(), txt)
            } else if (tiles.size >= 2) {
                txt.textSize = sp(11f)
                txt.color = Theme.DIM
                c.drawText("Tap the screen to go back", a.ui.dp(16).toFloat(), a.ui.dp(24).toFloat(), txt)
            }
            for (i in list.indices) {
                val t = list[i]
                val cell = cells[i]
                val p = MonitorGrid.picture(cell, strip)
                if (t.scr.lastPictureMs != 0L && p[2] > 0) {   // (nothing yet: the black, and what the message says)
                    if (t.dirty) {
                        t.dirty = false
                        t.scr.snapshot(t.buf)
                        t.bmp.setPixels(t.buf, 0, MirrorCodec.W, 0, 0, MirrorCodec.W, MirrorCodec.H)
                    }
                    dst.set(p[0], p[1], p[0] + p[2], p[1] + p[2])
                    c.drawBitmap(t.bmp, src, dst, paint)
                }
                if (multi) {
                    c.drawRect(cell.l + 1f, cell.t + 1f, cell.r - 1f, cell.b - 1f, line)
                    val rb = MonitorGrid.roleButtons(cell, strip, a.ui.dp(PAD_DP), a.ui.dp(BTN_DP))
                    val role = a.midi.roleOf(t.id)
                    roleButton(c, rb[0], "MOTHER", role == 1)
                    roleButton(c, rb[1], "SLAVE", role == 3)
                    txt.textSize = sp(12f)
                    txt.color = Theme.TEXT
                    val s = TextUtils.ellipsize(t.label, txt, maxOf(0, rb[0].l - cell.l - a.ui.dp(14)).toFloat(), TextUtils.TruncateAt.END)
                    c.drawText(s, 0, s.length, cell.l + a.ui.dp(8).toFloat(), cell.t + strip / 2f - (txt.ascent() + txt.descent()) / 2f, txt)
                }
                if (t.msg.isNotEmpty()) message(c, cell, if (multi) 12f else 14f, t.msg)
            }
        }
    }
}
