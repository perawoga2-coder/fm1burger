package com.example.fm1burger

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout

/**
 * 4.37: the BACK camera as a second floating window, like the front one: it is dragged by the picture, turned with ROT,
 * made smaller or larger with - and +. WAVE lays the Solar waves over the picture, strongest around the edges and faint
 * in the middle, so the hands and the FM-1 stay fully visible. (No screen effects here yet.)
 * FRONT only, BACK only, or both at once: both windows are on the screen, so the screen recording and LIVE carry both.
 */
class RearCam(private val a: MainActivity) {

    companion object {
        const val REQ_REAR = 43
        private const val OW = 320
        private const val OH = 240
    }

    var open = false
    var onChange: (() -> Unit)? = null

    private val h = Handler(Looper.getMainLooper())
    private var panel: LinearLayout? = null
    private var tv: TextureView? = null
    private var boxView: View? = null
    private var waveView: ImageView? = null
    private var waveBtn: Button? = null
    private var camDev: CameraDevice? = null
    private var camSession: CameraCaptureSession? = null
    private var camThread: HandlerThread? = null
    private var camHandler: Handler? = null
    private var camSize: Size? = null
    private var sensor = 0
    private var opening = false
    private var wantOpen = false
    private var extraRot = 0
    private var sizeStep = 2
    private var waveOn = false
    private val widths = intArrayOf(104, 156, 208, 280, 360, 460)
    private val solar = SolarWave()
    private val lanes = FloatArray(6)
    private val t0 = System.currentTimeMillis()
    private var waveBmp: Bitmap? = null
    private var vig: IntArray? = null

    private val tick = object : Runnable {
        override fun run() {
            if (!open) return
            if (waveOn) drawWave()
            h.postDelayed(this, 70)
        }
    }

    /** two cameras at once need the device to allow it (Android 11+): the answer for the front + back pair */
    fun concurrentOk(): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        return try {
            val mgr = a.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val front = idOf(mgr, CameraCharacteristics.LENS_FACING_FRONT)
            val back = idOf(mgr, CameraCharacteristics.LENS_FACING_BACK)
            if (front == null || back == null) false
            else mgr.concurrentCameraIds.any { it.contains(front) && it.contains(back) }
        } catch (e: Exception) {
            false
        }
    }

    private fun idOf(mgr: CameraManager, facing: Int): String? = mgr.cameraIdList.firstOrNull {
        mgr.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == facing
    }

    fun toggle() {
        if (open) close() else openPanel()
    }

    private fun openPanel() {
        if (a.special.open && !concurrentOk()) {
            a.ui.toast("2 cameras at once: not on this device")
            return
        }
        if (a.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            wantOpen = true
            a.requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_REAR)
            return
        }
        build()
        open = true
        onChange?.invoke()
        h.post(tick)
    }

    fun close() {
        if (!open) return
        closeCamera()
        h.removeCallbacks(tick)
        (panel?.parent as? android.view.ViewGroup)?.removeView(panel)
        panel = null
        tv = null
        boxView = null
        waveView = null
        open = false
        onChange?.invoke()
    }

    fun shutdown() = close()

    fun raise() {
        if (!open) return
        try { panel?.bringToFront() } catch (e: Exception) { }
    }

    fun onPause() = closeCamera()

    fun onResume() {
        if (open) startCamera()
    }

    fun onPermission(code: Int, results: IntArray) {
        if (code != REQ_REAR) return
        val ok = results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }
        if (ok && wantOpen) openPanel() else if (!ok) a.ui.toast("Camera permission is off")
        wantOpen = false
    }

    // ---------------- the window ----------------
    private fun build() {
        val ui = a.ui
        val box = FrameLayout(a)
        val t = TextureView(a)
        t.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, hh: Int) {
                startCamera()
            }

            override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, hh: Int) {
                transform()
            }

            override fun onSurfaceTextureDestroyed(s: SurfaceTexture): Boolean = true
            override fun onSurfaceTextureUpdated(s: SurfaceTexture) {}
        }
        box.addView(t, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val iv = ImageView(a)
        iv.scaleType = ImageView.ScaleType.FIT_XY
        iv.visibility = View.GONE
        box.addView(iv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        box.clipToOutline = true
        box.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) {
                o.setRoundRect(0, 0, v.width, v.height, ui.dp(8).toFloat())
            }
        }
        tv = t
        waveView = iv
        waveOn = false

        val p = LinearLayout(a)
        p.orientation = LinearLayout.VERTICAL
        p.background = ui.bg(Theme.alpha(Theme.BG, 235), 10, Theme.LINE, 1)
        p.setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6))
        p.addView(box, LinearLayout.LayoutParams(ui.dp(widths[sizeStep]), ui.dp(widths[sizeStep] * 3 / 4)))
        boxView = box
        val row = ui.row()
        row.addView(small("ROT") { extraRot = (extraRot + 90) % 360; transform() }, ui.w(1f, 2))
        row.addView(small("−") { resize(-1) }, ui.w(1f, 2))
        row.addView(small("+") { resize(1) }, ui.w(1f, 2))
        val wb = small("WAVE") {
            waveOn = !waveOn
            waveView?.visibility = if (waveOn) View.VISIBLE else View.GONE
            refresh()
        }
        waveBtn = wb
        row.addView(wb, ui.w(1f, 2))
        p.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // drag the window by the picture
        var dx = 0f
        var dy = 0f
        var tx = 0f
        var ty = 0f
        box.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dx = e.rawX; dy = e.rawY; tx = p.translationX; ty = p.translationY
                }
                MotionEvent.ACTION_MOVE -> {
                    p.translationX = tx + (e.rawX - dx)
                    p.translationY = ty + (e.rawY - dy)
                }
            }
            true
        }
        val lp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.START)
        lp.setMargins(ui.dp(14), 0, 0, ui.dp(18))
        a.addContentView(p, lp)
        panel = p
        refresh()
    }

    private fun refresh() {
        waveBtn?.let { a.ui.styleButton(it, waveOn, Theme.GREEN) }
    }

    private fun small(text: String, onClick: () -> Unit): Button {
        val b = a.ui.button(text, false, onClick)
        b.textSize = 11f
        b.minHeight = a.ui.dp(34)
        b.minimumHeight = a.ui.dp(34)
        b.setPadding(a.ui.dp(4), a.ui.dp(4), a.ui.dp(4), a.ui.dp(4))
        b.maxLines = 1
        return b
    }

    private fun resize(d: Int) {
        sizeStep = (sizeStep + d).coerceIn(0, widths.size - 1)
        val b = boxView ?: return
        val lp = b.layoutParams
        lp.width = a.ui.dp(widths[sizeStep])
        lp.height = a.ui.dp(widths[sizeStep] * 3 / 4)
        b.layoutParams = lp
    }

    // ---------------- the waves over the picture ----------------
    private fun drawWave() {
        val e = a.engine
        BgLevels.fill(e, lanes)
        val px = try {
            solar.render(OW, OH, e.masterPeak, lanes, System.currentTimeMillis() - t0, true)
        } catch (ex: Exception) {
            return
        }
        var v = vig
        if (v == null) {
            v = IntArray(OW * OH)
            for (y in 0 until OH) {
                val dy = (y / (OH - 1f) - 0.5f) * 2f
                for (x in 0 until OW) {
                    val dx = (x / (OW - 1f) - 0.5f) * 2f
                    val d = kotlin.math.sqrt(dx * dx + dy * dy) / 1.4142f
                    val t = ((d - 0.30f) / 0.70f).coerceIn(0f, 1f)
                    val e2 = t * t * (3f - 2f * t)
                    v[y * OW + x] = ((0.16f + 0.84f * e2) * 255f).toInt()       // faint in the middle, strong at the edges
                }
            }
            vig = v
        }
        for (i in px.indices) {
            val c = px[i]
            val al = (c ushr 24) * v[i] / 255
            px[i] = (al shl 24) or (c and 0x00FFFFFF)
        }
        var b = waveBmp
        if (b == null) {
            b = Bitmap.createBitmap(OW, OH, Bitmap.Config.ARGB_8888)
            waveBmp = b
            waveView?.setImageBitmap(b)
        }
        b.setPixels(px, 0, OW, 0, 0, OW, OH)
        waveView?.invalidate()
    }

    // ---------------- the camera ----------------
    private fun startCamera() {
        val t = tv ?: return
        if (camDev != null || opening || !t.isAvailable) return
        if (a.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        try {
            val mgr = a.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = idOf(mgr, CameraCharacteristics.LENS_FACING_BACK)
            if (id == null) {
                a.ui.toast("No back camera")
                return
            }
            val ch = mgr.getCameraCharacteristics(id)
            val sizes = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!.getOutputSizes(SurfaceTexture::class.java)
            camSize = sizes.filter { it.width <= 1280 }.maxByOrNull { it.width * it.height } ?: sizes[0]
            sensor = ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
            val th = HandlerThread("camBack")
            th.start()
            camThread = th
            val hd = Handler(th.looper)
            camHandler = hd
            opening = true
            mgr.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    opening = false
                    camDev = d
                    makeSession(d)
                }

                override fun onDisconnected(d: CameraDevice) {
                    opening = false
                    d.close()
                    camDev = null
                }

                override fun onError(d: CameraDevice, e: Int) {
                    opening = false
                    d.close()
                    camDev = null
                }
            }, hd)
        } catch (e: Exception) {
            opening = false
            a.ui.toast("The back camera did not open")
        }
    }

    private fun makeSession(d: CameraDevice) {
        val t = tv ?: return
        val sz = camSize ?: return
        try {
            val st = t.surfaceTexture ?: return
            st.setDefaultBufferSize(sz.width, sz.height)
            val surface = Surface(st)
            d.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (camDev == null) return
                    camSession = s
                    try {
                        val rb = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                        rb.addTarget(surface)
                        rb.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                        s.setRepeatingRequest(rb.build(), null, camHandler)
                    } catch (e: Exception) { }
                    h.post { transform() }
                }

                override fun onConfigureFailed(s: CameraCaptureSession) {}
            }, camHandler)
        } catch (e: Exception) { }
    }

    private fun closeCamera() {
        try { camSession?.close() } catch (e: Exception) { }
        try { camDev?.close() } catch (e: Exception) { }
        camSession = null
        camDev = null
        opening = false
        camThread?.quitSafely()
        camThread = null
        camHandler = null
    }

    @Suppress("DEPRECATION")
    private fun displayDeg(): Int = when ((a.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.rotation) {
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }

    /** upright, filling the window, not mirrored (the back camera shows the world as it is) */
    private fun transform() {
        val v = tv ?: return
        val sz = camSize ?: return
        val vw = v.width.toFloat()
        val vh = v.height.toFloat()
        if (vw == 0f || vh == 0f) return
        val res = (sensor - displayDeg() + extraRot + 360) % 360
        val cx = vw / 2f
        val cy = vh / 2f
        val m = Matrix()
        m.setScale(sz.width / vw, sz.height / vh, cx, cy)
        m.postRotate(res.toFloat(), cx, cy)
        val ex = if (res == 90 || res == 270) sz.height.toFloat() else sz.width.toFloat()
        val ey = if (res == 90 || res == 270) sz.width.toFloat() else sz.height.toFloat()
        val s = maxOf(vw / ex, vh / ey)
        m.postScale(s, s, cx, cy)
        v.setTransform(m)
    }
}

/** 4.37: how strongly each orbit of the Solar waves moves now, from the engine's meters (the same for the front BG and the back WAVE) */
object BgLevels {
    fun fill(e: Engine, out: FloatArray) {
        val pp = e.partPeak
        var smp = 0f
        for (i in 0 until Cfg.TRACKS) smp = maxOf(smp, e.tracks[i].peak)
        out[0] = if (e.playing) (1f - e.beatPhase) * (1f - e.beatPhase) else 0f
        out[1] = pp[0] * 2f
        out[2] = pp[1] * 2.5f
        out[3] = pp[2] * 2.5f
        out[4] = maxOf(pp[3], pp[4]) * 2.5f
        out[5] = smp
    }
}
