package com.example.fm1burger

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.media.Image
import android.media.ImageReader
import android.widget.ImageView
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.projection.MediaProjectionManager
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
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * 4.20: the SPECIAL MODE (the CAM button in the top bar). A small window with the front camera (drag it where you
 * like), under it: MIC (the voice goes into the recording), FX (the screen effect: OFF, CLR, WRP, CYB) and
 * SCR (record the screen, with the window in a corner, the sound of the app and, when MIC is on, the voice).
 */
class SpecialMode(private val a: MainActivity) {
    companion object {
        const val REQ_CAM = 41
        const val REQ_MIC = 42
        const val REQ_SCREEN = 16
        val BG_NAMES = arrayOf("WAVE", "NEON", "MONO")
    }

    var open = false
        private set
    var onChange: (() -> Unit)? = null

    private val h = Handler(Looper.getMainLooper())
    private var panel: LinearLayout? = null
    private var tv: TextureView? = null
    private var fx: FxOverlay? = null
    private var micBtn: Button? = null
    private var fxBtn: Button? = null
    private var scrBtn: Button? = null
    private var bgBtn: Button? = null
    private var liveBtn: Button? = null
    private var lastLive = 0
    private var micOn = false
    private var fxStyle = 0
    private var wantOpen = false
    private var extraRot = 0                     // 4.23: ROT: the picture turned a quarter more each press
    private var sizeStep = 2                     // 4.23: − / +: the width of the window (steps below)
    private val widths = intArrayOf(104, 156, 208, 280, 360, 460)
    private var boxView: View? = null
    private var bgOn = false                     // 4.24: BG: the person cut out of the picture, the Solar Frequency image behind
    private var bgView: ImageView? = null
    private var reader: ImageReader? = null
    private var segmenter: com.google.mlkit.vision.segmentation.Segmenter? = null
    private var argb: IntArray? = null
    private var composed: IntArray? = null
    private var alphaA: FloatArray? = null
    private var alphaB: FloatArray? = null
    private val wave = SolarWave()
    private var bgMode = 0                       // 4.33: the BG picture: 0 WAVE (live waves), 1 NEON (colour picture, neon flashes), 2 MONO (black and white picture)
    private var imgBtn: Button? = null
    private val neonBg by lazy { NeonBg(a.resources, R.drawable.bg_neon, true) }
    private val monoBg by lazy { NeonBg(a.resources, R.drawable.bg_mono, false, R.drawable.fg_mono_mask) }
    private val lanePk = FloatArray(6)
    private val t0 = System.currentTimeMillis()
    @Volatile private var framePending = false
    private var keyLevel = 3                     // 4.26: KEY 1-5: how hard the cut is (1 soft, the room shows through; 5 hard edge)
    private var keyBtn: Button? = null
    private var prevMask: FloatArray? = null     // 4.26: the last picture's cut, mixed in so the edge does not shake
    private val keyLo = floatArrayOf(0.10f, 0.20f, 0.35f, 0.45f, 0.50f)
    private val keyHi = floatArrayOf(0.90f, 0.75f, 0.75f, 0.58f, 0.53f)     // 4.27: level 3 = the cut of 4.25 again

    private var camDev: CameraDevice? = null
    private var camSession: CameraCaptureSession? = null
    private var camThread: HandlerThread? = null
    private var camHandler: Handler? = null
    private var camSize: Size? = null
    private var sensor = 0
    private var opening = false

    private val tick = object : Runnable {
        override fun run() {
            if (!open) return
            refresh()
            transform()
            h.postDelayed(this, 500)
        }
    }

    // ---------------- open / close ----------------
    fun toggle() {
        if (open) close() else openPanel()
    }

    private fun openPanel() {
        if (a.rear.open && !a.rear.concurrentOk()) {
            a.ui.toast("2 cameras at once: not on this device")
            return
        }
        if (a.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            wantOpen = true
            a.requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAM)
            return
        }
        build()
        open = true
        onChange?.invoke()
        h.post(tick)
    }

    fun close() {
        if (!open) return
        if (ScreenRecService.rec != null) ScreenRecService.rec?.stopAndSave()
        closeCamera()
        h.removeCallbacks(tick)
        fx?.style = 0
        (fx?.parent as? ViewGroup)?.removeView(fx)
        (panel?.parent as? ViewGroup)?.removeView(panel)
        fx = null
        panel = null
        tv = null
        open = false
        onChange?.invoke()
    }

    fun shutdown() {
        close()
        try { segmenter?.close() } catch (e: Exception) { }
    }

    /** 4.30: keeps the camera window (and the effect) on top of anything that was added over the page later (FM MONITOR). */
    fun raise() {
        if (!open) return
        try {
            panel?.bringToFront()
            fx?.bringToFront()
        } catch (e: Exception) {
        }
    }

    fun onPause() {
        closeCamera()
    }

    fun onResume() {
        if (open) startCamera()
    }

    fun onPermission(code: Int, results: IntArray) {
        val ok = results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }
        if (code == REQ_CAM) {
            if (ok && wantOpen) openPanel() else if (!ok) a.ui.toast("Camera permission is off")
            wantOpen = false
        } else if (code == REQ_MIC) {
            if (ok) setMic(true) else a.ui.toast("Mic permission is off")
        }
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
        box.clipToOutline = true
        box.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) {
                o.setRoundRect(0, 0, v.width, v.height, ui.dp(8).toFloat())
            }
        }
        tv = t

        val p = LinearLayout(a)
        p.orientation = LinearLayout.VERTICAL
        p.background = ui.bg(Theme.alpha(Theme.BG, 235), 10, Theme.LINE, 1)
        p.setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6))
        p.addView(box, LinearLayout.LayoutParams(ui.dp(widths[sizeStep]), ui.dp(widths[sizeStep] * 3 / 4)))
        boxView = box
        val iv = ImageView(a)
        iv.scaleType = ImageView.ScaleType.CENTER_CROP
        iv.visibility = if (bgOn) View.VISIBLE else View.GONE
        box.addView(iv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        bgView = iv

        val row = ui.row()
        micBtn = small("MIC") { toggleMic() }
        fxBtn = small("FX OFF") { cycleFx() }
        scrBtn = small("● SCR") { toggleRec() }
        row.addView(micBtn, ui.w(1f, 2))
        row.addView(fxBtn, ui.w(1f, 2))
        row.addView(scrBtn, ui.w(1f, 2))
        p.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val row2 = ui.row()
        row2.addView(small("ROT") { extraRot = (extraRot + 90) % 360; transform() }, ui.w(1f, 2))
        row2.addView(small("\u2212") { resize(-1) }, ui.w(1f, 2))
        row2.addView(small("+") { resize(1) }, ui.w(1f, 2))
        bgBtn = small("BG") { toggleBg() }
        row2.addView(bgBtn, ui.w(1f, 2))
        keyBtn = small("KEY 3") { keyLevel = (keyLevel + 1) % 7; refresh() }
        row2.addView(keyBtn, ui.w(1f, 2))
        p.addView(row2, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val row3 = ui.row()
        bgMode = a.getSharedPreferences("special", Context.MODE_PRIVATE).getInt("bg_mode", 0).coerceIn(0, 2)
        imgBtn = small(BG_NAMES[bgMode]) {
            bgMode = (bgMode + 1) % 3
            a.getSharedPreferences("special", Context.MODE_PRIVATE).edit().putInt("bg_mode", bgMode).apply()
            refresh()
        }
        row3.addView(imgBtn, ui.w(1f, 2))
        liveBtn = small("LIVE") { toggleLive() }
        row3.addView(liveBtn, ui.w(1f, 2))
        p.addView(row3, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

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
            Gravity.BOTTOM or Gravity.END)
        lp.setMargins(0, 0, ui.dp(14), ui.dp(18))
        a.addContentView(p, lp)
        panel = p

        // the effect goes on last, over everything (it does not take touches)
        val f = FxOverlay(a)
        a.addContentView(f, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        f.style = fxStyle
        fx = f
        refresh()
    }

    private fun resize(d: Int) {
        sizeStep = (sizeStep + d).coerceIn(0, widths.size - 1)
        val b = boxView ?: return
        val lp = b.layoutParams
        lp.width = a.ui.dp(widths[sizeStep])
        lp.height = a.ui.dp(widths[sizeStep] * 3 / 4)
        b.layoutParams = lp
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

    private fun refresh() {
        val ui = a.ui
        val rec = ScreenRecService.rec
        micBtn?.let { ui.styleButton(it, micOn, Theme.GREEN) }
        bgBtn?.let { ui.styleButton(it, bgOn, Theme.GREEN) }
        imgBtn?.let {
            it.text = BG_NAMES[bgMode]
            ui.styleButton(it, bgOn, Theme.GREEN)
        }
        keyBtn?.let {
            it.text = if (keyLevel == 0) "KEY OFF" else if (keyLevel == 6) "KEY MIX" else "KEY $keyLevel"
            ui.styleButton(it, bgOn && keyLevel > 0, Theme.GREEN)
        }
        fxBtn?.let {
            it.text = when (fxStyle) { 1 -> "FX CLR"; 2 -> "FX WRP"; 3 -> "FX CYB"; else -> "FX OFF" }
            ui.styleButton(it, fxStyle > 0, Theme.PURPLE)
        }
        liveBtn?.let {
            val st = rec?.liveStatus() ?: 0
            if (st == 3 && lastLive != 3) a.ui.toast(rec?.liveError ?: "The live stopped")
            lastLive = st
            when (st) {
                1 -> { it.text = "LIVE..."; ui.styleButton(it, true, Theme.ACCENT) }
                2 -> {
                    val sec = (android.os.SystemClock.elapsedRealtime() - (rec?.startedAt ?: 0L)) / 1000
                    it.text = "\u25A0 LIVE " + String.format(java.util.Locale.US, "%d:%02d", sec / 60, sec % 60)
                    ui.styleButton(it, true, Theme.RED)
                }
                3 -> { it.text = "LIVE !"; ui.styleButton(it, true, Theme.ACCENT) }
                else -> { it.text = "LIVE"; ui.styleButton(it, false) }
            }
        }
        scrBtn?.let {
            if (rec != null && rec.running) {
                val s = (android.os.SystemClock.elapsedRealtime() - rec.startedAt) / 1000
                it.text = "■ " + String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60)
                ui.styleButton(it, true, Theme.RED)
            } else if (rec != null) {
                it.text = "SAVING"
                ui.styleButton(it, false)
            } else {
                it.text = "● SCR"
                ui.styleButton(it, false)
            }
        }
    }

    // ---------------- MIC, FX, SCR ----------------
    private fun toggleMic() {
        if (micOn) {
            setMic(false)
        } else if (a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            a.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
        } else {
            setMic(true)
        }
    }

    private fun setMic(on: Boolean) {
        micOn = on
        ScreenRecService.rec?.micOn = on
        refresh()
    }

    private fun toggleBg() {
        bgOn = !bgOn
        bgView?.visibility = if (bgOn) View.VISIBLE else View.GONE
        refresh()
        closeCamera()                      // the camera starts again with the other picture path
        startCamera()
    }

    private fun cycleFx() {
        fxStyle = (fxStyle + 1) % 4
        fx?.style = fxStyle
        refresh()
    }

    private fun toggleLive() {
        val rec = ScreenRecService.rec
        if (rec != null) {
            if (rec.running && rec.liveStatus() != 0) rec.stopAndSave()
            else a.ui.toast("Stop SCR first")
            return
        }
        val ui = a.ui
        val prefs = a.getSharedPreferences("special", Context.MODE_PRIVATE)
        val col = LinearLayout(a)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(ui.dp(20), ui.dp(12), ui.dp(20), 0)
        val urlBox = android.widget.EditText(a)
        urlBox.setSingleLine(true)
        urlBox.hint = "rtmp://..."
        urlBox.setText(prefs.getString("live_url", "rtmp://a.rtmp.youtube.com/live2"))
        val keyBox = android.widget.EditText(a)
        keyBox.setSingleLine(true)
        keyBox.hint = "KEY"
        keyBox.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        val presets = ui.row()
        presets.addView(ui.button("YT") { urlBox.setText("rtmp://a.rtmp.youtube.com/live2") }, ui.w(1f, 2))
        presets.addView(ui.button("FB") { urlBox.setText("rtmps://live-api-s.facebook.com:443/rtmp/") }, ui.w(1f, 2))
        col.addView(presets)
        col.addView(urlBox)
        col.addView(keyBox)
        android.app.AlertDialog.Builder(a)
            .setTitle("LIVE")
            .setView(col)
            .setPositiveButton("START") { _, _ ->
                val u = urlBox.text.toString().trim()
                val k = keyBox.text.toString().trim()
                if (u.isEmpty() || k.isEmpty()) {
                    a.ui.toast("Server and key are needed")
                } else {
                    prefs.edit().putString("live_url", u).apply()       // only the address is kept; the key never is
                    ScreenRecService.liveUrl = u
                    ScreenRecService.liveKey = k
                    askScreen()
                }
            }
            .setNegativeButton("CANCEL", null)
            .show()
    }

    @Suppress("DEPRECATION")
    private fun askScreen() {
        val mpm = a.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        a.startActivityForResult(mpm.createScreenCaptureIntent(), REQ_SCREEN)
    }

    @Suppress("DEPRECATION")
    private fun toggleRec() {
        val rec = ScreenRecService.rec
        if (rec != null) {
            if (rec.running) rec.stopAndSave()
            return
        }
        val mpm = a.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        a.startActivityForResult(mpm.createScreenCaptureIntent(), REQ_SCREEN)
    }

    fun onScreenResult(resultCode: Int, data: Intent?) {
        if (resultCode != Activity.RESULT_OK || data == null) {
            ScreenRecService.liveUrl = null
            ScreenRecService.liveKey = null
            a.ui.toast("Screen recording was not allowed")
            return
        }
        ScreenRecService.code = resultCode
        ScreenRecService.data = data
        ScreenRecService.micOnAtStart = micOn
        ScreenRecService.onFinished = { place ->
            a.ui.toast(if (place != null) "Saved: $place" else "Screen recording failed")
            refresh()
        }
        val i = Intent(a, ScreenRecService::class.java)
        if (Build.VERSION.SDK_INT >= 26) a.startForegroundService(i) else a.startService(i)
    }

    // ---------------- the front camera (Camera2) ----------------
    @SuppressLint("MissingPermission")
    private fun startCamera() {
        val t = tv ?: return
        if (camDev != null || opening || (!bgOn && !t.isAvailable)) return
        if (a.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        try {
            val mgr = a.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = mgr.cameraIdList.firstOrNull {
                mgr.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
            } ?: mgr.cameraIdList.firstOrNull()
            if (id == null) {
                a.ui.toast("No camera")
                return
            }
            val ch = mgr.getCameraCharacteristics(id)
            val sizes = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!.getOutputSizes(SurfaceTexture::class.java)
            val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
            camSize = if (bgOn) {
                val ys = map.getOutputSizes(ImageFormat.YUV_420_888)
                ys.filter { it.width <= 640 && it.width * 3 == it.height * 4 }.maxByOrNull { it.width * it.height }
                    ?: ys.filter { it.width <= 800 }.maxByOrNull { it.width * it.height } ?: ys[0]
            } else {
                sizes.filter { it.width <= 1280 }.maxByOrNull { it.width * it.height } ?: sizes[0]
            }
            sensor = ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
            val th = HandlerThread("cam")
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
                    bgFail("CAMERA", RuntimeException("error $e"))
                }
            }, hd)
        } catch (e: Exception) {
            opening = false
            a.ui.toast("The camera did not open")
        }
    }

    @Suppress("DEPRECATION")
    private fun makeSession(d: CameraDevice) {
        val t = tv ?: return
        val sz = camSize ?: return
        try {
            val surface: Surface
            if (bgOn) {
                val r = ImageReader.newInstance(sz.width, sz.height, ImageFormat.YUV_420_888, 2)
                r.setOnImageAvailableListener({ rd -> onFrame(rd) }, camHandler)
                reader = r
                surface = r.surface
            } else {
                val st = t.surfaceTexture ?: return
                st.setDefaultBufferSize(sz.width, sz.height)
                surface = Surface(st)
            }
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

                override fun onConfigureFailed(s: CameraCaptureSession) {
                    bgFail("SESSION", RuntimeException("configure failed"))
                }
            }, camHandler)
        } catch (e: Exception) {
            bgFail("SESSION", e)
        }
    }

    private fun closeCamera() {
        try { camSession?.close() } catch (e: Exception) { }
        try { camDev?.close() } catch (e: Exception) { }
        camSession = null
        camDev = null
        opening = false
        try { reader?.close() } catch (e: Exception) { }
        reader = null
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

    // ---------------- BG: the person stays, the room is replaced ----------------
    private var lastErrMs = 0L

    /** 4.51: a BG that fails used to fail silently (the button lit, nothing came). Now the reason is shown, at most every 4 s. */
    private fun bgFail(where: String, e: Throwable) {
        val now = System.currentTimeMillis()
        if (now - lastErrMs < 4000L) return
        lastErrMs = now
        val c = e.cause ?: e
        val msg = "BG " + where + ": " + c.javaClass.simpleName + (c.message?.let { " " + it.take(70) } ?: "")
        h.post { a.ui.toast(msg) }
    }

    private fun onFrame(rd: ImageReader) {
        val img = rd.acquireLatestImage() ?: return
        if (framePending) { img.close(); return }
        try {
            framePending = true
            val out = compose(img)
            if (out != null) h.post { bgView?.setImageBitmap(out) }
        } catch (e: Throwable) {
            bgFail("FRAME", e)
        } finally {
            try { img.close() } catch (e: Exception) { }
            framePending = false
        }
    }

    private fun compose(img: Image): Bitmap? {
        val w = img.width
        val hh = img.height
        var px = argb
        if (px == null || px.size != w * hh) { px = IntArray(w * hh); argb = px }
        yuvToArgb(img, px, w, hh)
        val src = Bitmap.createBitmap(px, w, hh, Bitmap.Config.ARGB_8888)
        val m = Matrix()
        m.postRotate(((sensor - displayDeg() + extraRot + 360) % 360).toFloat())
        // 4.51: not mirrored: the picture is as the viewers see it
        val up = Bitmap.createBitmap(src, 0, 0, w, hh, m, true)
        val uw = up.width
        val uh = up.height
        var seg = segmenter
        if (seg == null) {
            seg = Segmentation.getClient(SelfieSegmenterOptions.Builder()
                .setDetectorMode(SelfieSegmenterOptions.STREAM_MODE).build())
            segmenter = seg
        }
        val mask = Tasks.await(seg!!.process(InputImage.fromBitmap(up, 0)))
        val pix = IntArray(uw * uh)
        up.getPixels(pix, 0, uw, 0, 0, uw, uh)
        val bg = background(uw, uh) ?: return up
        val buf = mask.buffer
        val mw = mask.width
        val mh = mask.height
        val kl = keyLevel
        val li = if (kl == 6) 2 else maxOf(kl, 1) - 1      // 4.28: MIX cuts like level 3 (the chair stays out) ...
        val lo = keyLo[li]
        val span = keyHi[li] - lo
        val cap = if (kl == 6) 0.62f else 1f               // ... but the whole person is a little see-through, the room glows through evenly
        // 4.34: NEON is a room: the person stands in the middle of it (a little smaller), the work desk and keyboards in front
        // of the lower body, the room behind. The other pictures keep the person at full size.
        val room = bgMode == 1
        val sc = if (room) 0.9f else 1f
        val ox = uw * (1f - sc) / 2f
        val oy = uh * (1f - sc)                            // (the bottom of the picture stays at the bottom of the room)
        var res = composed
        if (res == null || res.size != uw * uh) { res = IntArray(uw * uh); composed = res }
        var ar = alphaA
        var tm = alphaB
        if (ar == null || tm == null || ar.size != uw * uh) {
            ar = FloatArray(uw * uh); tm = FloatArray(uw * uh); alphaA = ar; alphaB = tm
        }
        // pass 1: how much of each pixel is the person (smoothstep, so the edge is not a hard ramp)
        for (y in 0 until uh) {
            val sy = ((y - oy) / sc).toInt()
            for (x in 0 until uw) {
                val sx = ((x - ox) / sc).toInt()
                ar[y * uw + x] = if (sx < 0 || sx >= uw || sy < 0 || sy >= uh || sx >= mw || sy >= mh) 0f
                else if (kl == 0) 1f
                else {
                    val t = ((buf.getFloat((sy * mw + sx) * 4) - lo) / span).coerceIn(0f, 1f)
                    t * t * (3f - 2f * t) * cap
                }
            }
        }
        // pass 2 (4.34): a light blur of the edge (1 pixel each way, in x then in y), so it is soft and not stair-stepped
        if (kl != 0) {
            for (y in 0 until uh) {
                val o = y * uw
                for (x in 0 until uw) {
                    val l = ar[o + maxOf(x - 1, 0)]
                    val r = ar[o + minOf(x + 1, uw - 1)]
                    tm[o + x] = (l + 2f * ar[o + x] + r) * 0.25f
                }
            }
            for (y in 0 until uh) {
                val up0 = maxOf(y - 1, 0) * uw
                val dn0 = minOf(y + 1, uh - 1) * uw
                val o = y * uw
                for (x in 0 until uw) {
                    ar[o + x] = (tm[up0 + x] + 2f * tm[o + x] + tm[dn0 + x]) * 0.25f
                }
            }
        }
        // pass 3: the person over the picture; in front of the person: the room's desk (NEON) or the instruments of the foreground (MONO)
        val fgm = if (bgMode == 2) monoBg.foreground(uw, uh) else null
        for (y in 0 until uh) {
            val sy = ((y - oy) / sc).toInt()
            val faRow = if (room) ((y.toFloat() / uh - 0.70f) / 0.03f).coerceIn(0f, 1f) else 0f      // 1 = the desk is in front here
            for (x in 0 until uw) {
                val i = y * uw + x
                val b0 = bg[i]
                val al = ar[i]
                val fa = if (fgm != null) (fgm[i] and 255) / 255f else faRow
                val sx = ((x - ox) / sc).toInt()
                val inside = !(sx < 0 || sx >= uw || sy < 0 || sy >= uh)
                val p0 = if (inside && al > 0f) pix[sy * uw + sx] else b0
                var r = (((p0 shr 16) and 255) * al + ((b0 shr 16) and 255) * (1f - al)).toInt()
                var g = (((p0 shr 8) and 255) * al + ((b0 shr 8) and 255) * (1f - al)).toInt()
                var b = ((p0 and 255) * al + (b0 and 255) * (1f - al)).toInt()
                if (fa > 0f) {
                    r = (r * (1f - fa) + ((b0 shr 16) and 255) * fa).toInt()
                    g = (g * (1f - fa) + ((b0 shr 8) and 255) * fa).toInt()
                    b = (b * (1f - fa) + (b0 and 255) * fa).toInt()
                }
                res[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        val out = Bitmap.createBitmap(uw, uh, Bitmap.Config.ARGB_8888)
        out.setPixels(res, 0, uw, 0, 0, uw, uh)
        return out
    }

    /** 4.30: the BG is no picture: the Solar Frequency waves are drawn live and move with the music (SolarWave) */
    private fun background(w: Int, hh: Int): IntArray? {
        val e = a.engine
        if (bgMode != 0) {
            // 4.33: NEON: the neon colours flash with the beat and the drums (and a little with the master); MONO: the picture as it is
            val beat = if (e.playing) (1f - e.beatPhase) * (1f - e.beatPhase) else 0f
            val pulse = maxOf(0.12f, beat, minOf(1f, e.partPeak[0] * 3f), minOf(1f, e.masterPeak * 1.5f))
            return try {
                (if (bgMode == 1) neonBg else monoBg).frame(w, hh, pulse)
            } catch (ex: Exception) {
                bgFail("PICTURE", ex)
                null
            }
        }
        // 4.32: orbit 1 = the beat, 2 = drums, 3 = bass, 4 = synth, 5 = guitars + ambient + voice, 6 = the sampler tracks
        val pp = e.partPeak
        var smp = 0f
        for (i in 0 until Cfg.TRACKS) smp = maxOf(smp, e.tracks[i].peak)
        lanePk[0] = if (e.playing) (1f - e.beatPhase) * (1f - e.beatPhase) else 0f
        lanePk[1] = pp[0] * 2f
        lanePk[2] = pp[1] * 2.5f
        lanePk[3] = pp[2] * 2.5f
        lanePk[4] = maxOf(pp[3], pp[4]) * 2.5f
        lanePk[5] = smp
        return try {
            wave.render(w, hh, e.masterPeak, lanePk, System.currentTimeMillis() - t0)
        } catch (ex: Exception) {
            bgFail("WAVE", ex)
            null
        }
    }

    private fun yuvToArgb(img: Image, out: IntArray, w: Int, hh: Int) {
        val yp = img.planes[0]
        val up = img.planes[1]
        val vp = img.planes[2]
        val yb = yp.buffer
        val ub = up.buffer
        val vb = vp.buffer
        for (y in 0 until hh) {
            for (x in 0 until w) {
                val yy = yb.get(y * yp.rowStride + x).toInt() and 255
                val u = (ub.get((y shr 1) * up.rowStride + (x shr 1) * up.pixelStride).toInt() and 255) - 128
                val v = (vb.get((y shr 1) * vp.rowStride + (x shr 1) * vp.pixelStride).toInt() and 255) - 128
                val r = (yy + 1.402f * v).toInt().coerceIn(0, 255)
                val g = (yy - 0.344f * u - 0.714f * v).toInt().coerceIn(0, 255)
                val b = (yy + 1.772f * u).toInt().coerceIn(0, 255)
                out[y * w + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
    }

    /** Turns the picture upright (not mirrored: as it is), filling the window. */
    private fun transform() {
        if (bgOn) return
        val v = tv ?: return
        val sz = camSize ?: return
        val vw = v.width.toFloat()
        val vh = v.height.toFloat()
        if (vw == 0f || vh == 0f) return
        val res = (sensor - displayDeg() + extraRot + 360) % 360       // the turn that makes the picture upright
        val cx = vw / 2f
        val cy = vh / 2f
        val m = Matrix()
        m.setScale(sz.width / vw, sz.height / vh, cx, cy)       // back to the real size of the picture
        m.postRotate(res.toFloat(), cx, cy)
        val ex = if (res == 90 || res == 270) sz.height.toFloat() else sz.width.toFloat()
        val ey = if (res == 90 || res == 270) sz.width.toFloat() else sz.height.toFloat()
        val s = maxOf(vw / ex, vh / ey)
        m.postScale(s, s, cx, cy)                                   // 4.51: not mirrored (it was, as a selfie view, until 4.50)
        v.setTransform(m)
    }
}

/**
 * 4.20: the screen effect of the special mode: an old TV / circuit-bent look over a modern grid.
 * 1 = CLR (readable: soft lines, light vignette), 2 = WRP (harder to read: tearing, jitter, noise),
 * 3 = CYB (cyberpunk: neon edges, a moving perspective grid, short glitches). It draws over the app and takes no touch.
 */
class FxOverlay(private val a: MainActivity) : View(a) {
    var style = 0
        set(v) {
            field = v
            visibility = if (v == 0) GONE else VISIBLE
            if (v == 0) {
                running = false
                removeCallbacks(step)
                shake(0f, 0f)
            } else if (!running) {
                running = true
                postDelayed(step, 42)
            }
        }

    private val d = resources.displayMetrics.density
    private val p = Paint()
    private val rnd = java.util.Random()
    private var t = 0
    private var running = false
    private var vig: Shader? = null
    private var scan: Shader? = null
    private var roll: Shader? = null
    private var edgeTop: Shader? = null
    private var edgeBot: Shader? = null
    private var target: View? = null

    private val step = object : Runnable {
        override fun run() {
            if (style == 0) return
            t++
            if (style == 2) {
                if (rnd.nextInt(6) == 0) shake((rnd.nextInt(13) - 6) * d, (rnd.nextInt(5) - 2) * d) else shake(0f, 0f)
            } else if (style == 3) {
                if (rnd.nextInt(10) == 0) shake((rnd.nextInt(7) - 3) * d, 0f) else shake(0f, 0f)
            }
            invalidate()
            postDelayed(this, 42)
        }
    }

    /** moves the app's own page a little (not this overlay, not the camera window) */
    private fun shake(x: Float, y: Float) {
        if (target == null) {
            val c = a.findViewById<ViewGroup>(android.R.id.content)
            target = if (c != null && c.childCount > 0) c.getChildAt(0) else null
        }
        target?.translationX = x
        target?.translationY = y
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val wf = w.toFloat()
        val hf = h.toFloat()
        vig = RadialGradient(wf / 2f, hf / 2f, Math.hypot(wf.toDouble(), hf.toDouble()).toFloat() / 2f,
            intArrayOf(0, 0, Color.BLACK), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        val bmp = Bitmap.createBitmap(1, 4, Bitmap.Config.ARGB_8888)
        bmp.setPixel(0, 0, Color.BLACK)
        bmp.setPixel(0, 1, Color.BLACK)
        bmp.setPixel(0, 2, Color.TRANSPARENT)
        bmp.setPixel(0, 3, Color.TRANSPARENT)
        val bs = BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        val m = Matrix()
        m.setScale(1f, maxOf(1f, d / 1.5f))
        bs.setLocalMatrix(m)
        scan = bs
        roll = LinearGradient(0f, 0f, 0f, 100f * d, intArrayOf(0, 0x33FFFFFF, 0), null, Shader.TileMode.CLAMP)
        edgeTop = LinearGradient(0f, 0f, 0f, 70f * d, 0x77FF2AD4, 0, Shader.TileMode.CLAMP)
        edgeBot = LinearGradient(0f, hf - 70f * d, 0f, hf, 0, 0x7700F0FF, Shader.TileMode.CLAMP)
    }

    override fun onTouchEvent(event: MotionEvent?): Boolean = false

    override fun onDraw(c: Canvas) {
        val st = style
        if (st == 0) return
        val w = width.toFloat()
        val h = height.toFloat()
        rnd.setSeed(t.toLong() * 7919L + 13L)

        // soft dark corners
        p.reset()
        p.shader = vig
        p.alpha = when (st) { 1 -> 90; 2 -> 170; else -> 140 }
        c.drawRect(0f, 0f, w, h, p)

        // scan lines
        p.reset()
        p.shader = scan
        p.alpha = when (st) { 1 -> 34; 2 -> 90; else -> 55 }
        c.drawRect(0f, 0f, w, h, p)

        // the grid
        p.reset()
        p.strokeWidth = maxOf(1f, d)
        if (st == 3) drawPerspective(c, w, h) else {
            p.color = if (st == 1) Color.argb(18, 255, 255, 255) else Color.argb(30, 41, 230, 242)
            val gap = 48f * d
            val wob = if (st == 2) Math.sin(t / 5.0).toFloat() * 3f * d else 0f
            var x = 0f
            while (x < w) { c.drawLine(x + wob, 0f, x + wob, h, p); x += gap }
            var y = 0f
            while (y < h) { c.drawLine(0f, y, w, y, p); y += gap }
        }

        // the slow bright bar rolling down (the old TV)
        p.reset()
        p.shader = roll
        p.alpha = if (st == 1) 150 else 255
        val ry = ((t * 5f * d) % (h + 200f * d)) - 100f * d
        c.save()
        c.translate(0f, ry)
        c.drawRect(0f, 0f, w, 100f * d, p)
        c.restore()

        if (st == 3) {
            p.reset()
            p.shader = edgeTop
            c.drawRect(0f, 0f, w, 70f * d, p)
            p.shader = edgeBot
            c.drawRect(0f, h - 70f * d, w, h, p)
        }

        if (st >= 2) {
            // glitch bands: sometimes, a few, in colour
            val burst = if (st == 2) rnd.nextInt(100) < 38 else rnd.nextInt(100) < 22
            if (burst) {
                val n = 1 + rnd.nextInt(if (st == 2) 4 else 3)
                val cols = if (st == 2) intArrayOf(0xFFFFFF, 0x00E5FF, 0xFF2A6D, 0x000000)
                else intArrayOf(0xFF2AD4, 0x00F0FF, 0xF5F542, 0xFF2A6D)
                for (k in 0 until n) {
                    val y = rnd.nextFloat() * h
                    val bh = (3 + rnd.nextInt(if (st == 2) 34 else 18)) * d
                    val x0 = if (rnd.nextBoolean()) 0f else rnd.nextFloat() * w * 0.6f
                    val x1 = if (rnd.nextBoolean()) w else minOf(w, x0 + rnd.nextFloat() * w * 0.8f + 80f * d)
                    p.reset()
                    val cc = cols[rnd.nextInt(cols.size)]
                    p.color = Color.argb(45 + rnd.nextInt(70), (cc shr 16) and 255, (cc shr 8) and 255, cc and 255)
                    c.drawRect(x0, y, x1, y + bh, p)
                    p.color = Color.argb(140, 255, 255, 255)
                    c.drawRect(x0, y, x1, y + maxOf(1f, d), p)
                }
            }
        }

        // grain
        val grain = when (st) { 1 -> 10; 2 -> 130; else -> 45 }
        for (k in 0 until grain) {
            p.reset()
            p.color = if (rnd.nextBoolean()) Color.argb(70, 255, 255, 255) else Color.argb(90, 0, 0, 0)
            val x = rnd.nextFloat() * w
            val y = rnd.nextFloat() * h
            c.drawRect(x, y, x + 2f * d, y + d, p)
        }

        if (st == 2) {
            // colour fringe on the sides, a flicker, and the noisy foot of a worn tape
            p.reset()
            p.color = Color.argb(40, 255, 0, 60)
            c.drawRect(0f, 0f, 6f * d, h, p)
            p.color = Color.argb(40, 0, 220, 255)
            c.drawRect(w - 6f * d, 0f, w, h, p)
            if (rnd.nextInt(8) == 0) c.drawColor(Color.argb(8 + rnd.nextInt(16), 255, 255, 255))
            p.color = Color.argb(110, 255, 255, 255)
            for (k in 0 until 22) {
                val y = h - rnd.nextFloat() * h * 0.05f
                val x = rnd.nextFloat() * w
                c.drawRect(x, y, x + rnd.nextFloat() * 160f * d, y + d, p)
            }
        }
    }

    /** CYB: a neon floor that runs toward you under a bright horizon. */
    private fun drawPerspective(c: Canvas, w: Float, h: Float) {
        val hy = h * 0.58f
        val cx = w / 2f
        p.color = Color.argb(95, 255, 42, 212)
        val k0 = (t % 30) / 30f
        for (k in 0 until 14) {
            val f = Math.pow(((k + k0) / 14f).toDouble(), 2.2).toFloat()
            val y = hy + f * (h - hy)
            c.drawLine(0f, y, w, y, p)
        }
        for (i in -10..10) {
            c.drawLine(cx + i * w * 0.02f, hy, cx + i * w * 0.14f, h, p)
        }
        p.color = Color.argb(150, 0, 240, 255)
        p.strokeWidth = 2f * d
        c.drawLine(0f, hy, w, hy, p)
    }
}
