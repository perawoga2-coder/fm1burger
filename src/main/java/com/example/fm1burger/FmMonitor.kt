package com.example.fm1burger

import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView

/**
 * 3.70 FM MONITOR: Home's button shows the FM-1's own screen, full size on the tablet, over the USB cable. It needs STACK
 * 4.19-beta or newer (fm1-base's screen mirror is built into it: MirrorCodec.kt has the wire format). The FM-1 sends only
 * the parts of its screen that change; the app draws them and shows the picture as large as the screen allows, sharp (each
 * pixel of the FM-1 a block of pixels, no smoothing). EXIT (or the tablet's Back) closes it and Home is there again.
 *
 * The FM-1 keeps sending only while it is asked again every few seconds (it goes quiet by itself when the app stops, is
 * closed or the cable is pulled). Nothing is written to the FM-1 and nothing on it changes.
 */
class FmMonitor(private val a: MainActivity) {

    private val main = Handler(Looper.getMainLooper())
    private var overlay: FrameLayout? = null
    private var view: PictureView? = null
    private var status: TextView? = null
    private var screen: MirrorScreen? = null
    private var openedMs = 0L
    private var lastAskMs = 0L
    private var lastRefreshMs = 0L

    val isOpen: Boolean get() = overlay != null

    fun open() {
        if (overlay != null) return
        if (!a.midi.connected) {
            AlertDialog.Builder(a).setTitle("FM MONITOR")
                .setMessage("No FM-1 is connected. Plug it in with the USB cable (it connects by itself), then press FM MONITOR again.")
                .setPositiveButton("OK", null).show()
            return
        }
        val ui = a.ui
        val scr = MirrorScreen()
        screen = scr
        val pv = PictureView(a, scr)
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
        // 3.71: under the FM-1's picture: the neo-punk frame, the waveform, the meters, the EQ AUDIO button
        val mon = a.engine.fm1In
        mon.eqLowDb = 0f
        mon.eqMidDb = 0f
        mon.eqHighDb = 0f
        val fx = MonitorFx(a, mon, { a.audioBox.monitorEq }) { on ->
            a.audioBox.monitorEq = on
            mon.eqOn = on
        }
        box.addView(fx, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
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
        scr.onPicture = { pv.changed() }
        scr.onGap = { refresh() }                       // (a frame went missing: the whole screen again)
        a.midi.mirrorListener = { data -> scr.feed(data) }
        a.audioBox.monitorEq = false
        a.audioBox.monitorOpen = true                   // 3.71: the USB audio is read to be looked at (AudioBox's ticker starts it)
        openedMs = System.currentTimeMillis()
        lastAskMs = 0L
        lastRefreshMs = 0L
        say("Asking the FM-1 for its screen…")
        ask(MirrorCodec.REFRESH)
        main.postDelayed(tick, 500)
    }

    fun close() {
        val box = overlay ?: return
        main.removeCallbacks(tick)
        a.audioBox.monitorOpen = false                  // 3.71: the USB audio let go, the FM-1 sounds by itself again
        a.audioBox.monitorEq = false
        a.engine.fm1In.eqOn = false
        a.midi.mirrorListener = null
        a.midi.sendSysexFm1(MirrorCodec.request(MirrorCodec.OFF))    // the FM-1 stops sending (it would, in 6 s, anyway)
        screen?.onPicture = null
        screen?.onGap = null
        try {
            (box.parent as? android.view.ViewGroup)?.removeView(box)
        } catch (e: Exception) {
        }
        overlay = null
        view = null
        status = null
        screen = null
    }

    private fun ask(op: Int) {
        lastAskMs = System.currentTimeMillis()
        a.midi.sendSysexFm1(MirrorCodec.request(op))
    }

    /** The whole screen again (a frame was lost or damaged), at most 3 times a second. */
    private fun refresh() {
        val now = System.currentTimeMillis()
        if (now - lastRefreshMs < 300L) return
        lastRefreshMs = now
        screen?.resync()
        ask(MirrorCodec.REFRESH)
    }

    private fun say(s: String) {
        main.post { status?.let { it.text = s; it.visibility = if (s.isEmpty()) View.GONE else View.VISIBLE } }
    }

    /** Twice a second: asked again every 2 s (the FM-1 stops after 6 s of silence), and what is the matter said. */
    private val tick = object : Runnable {
        override fun run() {
            val scr = screen ?: return
            val now = System.currentTimeMillis()
            if (!a.midi.connected) {
                say("The FM-1 is not connected.\nPlug it in with the USB cable.")
            } else {
                if (now - lastAskMs >= 2000L) ask(if (scr.lastPictureMs == 0L) MirrorCodec.REFRESH else MirrorCodec.ON)
                if (scr.lastPictureMs != 0L && now - scr.lastFrameMs < 3000L) {
                    say("")
                } else if (scr.helloVersion == 0 && now - openedMs > 2500L) {
                    say("The FM-1 did not answer.\nFM MONITOR needs STACK 4.19-beta or newer on the FM-1, connected with the USB cable (Bluetooth carries no screen).")
                } else if (scr.lastPictureMs != 0L) {
                    say("No signal from the FM-1…")
                } else {
                    say("Asking the FM-1 for its screen…")
                }
            }
            main.postDelayed(this, 500)
        }
    }

    /** The FM-1's picture, as large as fits, sharp. */
    private class PictureView(ctx: android.content.Context, private val scr: MirrorScreen) : View(ctx) {
        private val bmp = Bitmap.createBitmap(MirrorCodec.W, MirrorCodec.H, Bitmap.Config.ARGB_8888)
        private val buf = IntArray(MirrorCodec.W * MirrorCodec.H)
        private val paint = Paint().also { it.isFilterBitmap = false; it.isAntiAlias = false; it.isDither = false }
        private val src = Rect(0, 0, MirrorCodec.W, MirrorCodec.H)
        private val dst = Rect()
        @Volatile private var dirty = true

        // (3.71: no background of its own: the frame and the panels of MonitorFx are drawn under it)

        /** The picture changed (any thread): drawn at the next frame of the display. */
        fun changed() {
            dirty = true
            postInvalidateOnAnimation()
        }

        override fun onDraw(c: Canvas) {
            if (scr.lastPictureMs == 0L) return          // (nothing yet: the black, and what the status says)
            if (dirty) {
                dirty = false
                scr.snapshot(buf)
                bmp.setPixels(buf, 0, MirrorCodec.W, 0, 0, MirrorCodec.W, MirrorCodec.H)
            }
            MonitorFx.picture(width, height, dst)
            c.drawBitmap(bmp, src, dst, paint)
        }
    }
}
