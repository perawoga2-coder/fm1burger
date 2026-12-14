package com.example.fm1burger

import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * AUDIO BOX: one panel, like a hardware box, for how the app and the FM-1 play together.
 *
 *  MASTER CLOCK   BURGER: the app leads (it sends the MIDI clock, also while stopped, Start, Stop, Continue and Song
 *                 Position, and takes no notice of the FM-1's clock). DEVICE: the app sends nothing of the kind and
 *                 follows the FM-1's clock. The same LEAD / FOLLOW the SYNC button has always set.
 *  SOUND          SEPARATE: the app on the tablet's output (the system's choice), the FM-1 on its own speaker.
 *                 MERGED: 4.50: every FM-1's USB audio is read straight from the kernel ([UsbAudio], [Direct], taken
 *                 from STACK Module) and mixed into the app's own sound. The app plays it, so it comes out of the
 *                 tablet's 3.5 mm jack (or a USB-C headset, else the speaker), never into an FM-1. The FM-1 is not
 *                 muted by the app: set its own volume down for what you do not want to hear twice.
 *
 * Nothing here can leave the sound dead: a plug that goes lets the output go back to the system's, and the output is
 * opened again.
 */
class AudioBox(private val a: MainActivity) {

    companion object {
        const val SEPARATE = 0
        const val MERGED = 2
        private val WIRED = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_LINE_ANALOG
        )
    }

    private val prefs = a.getSharedPreferences("audiobox", Context.MODE_PRIVATE)
    private val am = a.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val main = Handler(Looper.getMainLooper())

    /** MASTER CLOCK: false BURGER (the app leads), true DEVICE (the app follows the FM-1). Remembered. */
    var clockDevice = prefs.getInt("clock", 0) == 1
        private set

    /** SOUND: SEPARATE / MERGED. Remembered. (Before 4.50 there were four places: BOTH 3.5 is SEPARATE now, MERGED → 3.5 is MERGED.) */
    var sound = if (prefs.getInt("sound", SEPARATE) >= MERGED) MERGED else SEPARATE
        private set

    private fun merged() = sound == MERGED

    private var forced = false                 // the output was pinned by MERGED (so leaving it gives it back)
    private var background = false
    private var yieldUntil = 0L
    private var note = ""                      // the box's status line: the last thing that happened
    private var ticks = 0
    private var rowsSig = ""

    private val audioCb = object : AudioDeviceCallback() {
        private var seenFirst = false
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
            if (!seenFirst) {                  // (Android tells of everything that is there, once, at the start)
                seenFirst = true
                return
            }
            if (added.any { it.isSink }) routeChanged(null)
        }

        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
            if (removed.any { it.isSink }) routeChanged(removed)
        }
    }

    fun start() {
        try {
            am.registerAudioDeviceCallback(audioCb, main)
        } catch (ex: Exception) {
        }
        a.usbAudio.start()
    }

    fun stop() {
        try {
            am.unregisterAudioDeviceCallback(audioCb)
        } catch (ex: Exception) {
        }
        a.usbAudio.stop()
    }

    // ---------------- MASTER CLOCK ----------------

    fun setClock(device: Boolean) {
        clockDevice = device
        prefs.edit().putInt("clock", if (device) 1 else 0).apply()
        applyClock()
        say(if (device) "MASTER CLOCK: DEVICE. The app follows the FM-1 and sends no clock."
            else "MASTER CLOCK: BURGER. The app sends the clock; the FM-1 follows.")
    }

    /** The SYNC menu chose LEAD or FOLLOW by hand: the switch shows the same. */
    fun noteSync(follow: Boolean) {
        clockDevice = follow
        prefs.edit().putInt("clock", if (follow) 1 else 0).apply()
        refresh()
    }

    /** Sets the app's sync from the switch, when a MIDI device is connected (none: nothing to do, harmless). */
    fun applyClock() {
        if (!a.midi.connected) return
        if (!clockDevice) a.engine.clockIdle = true      // BURGER: the clock runs while stopped too, so the FM-1 keeps following
        a.setSyncMode(if (clockDevice) DeviceHub.SYNC_FOLLOW else DeviceHub.SYNC_LEAD)
    }

    // ---------------- SOUND ----------------

    private fun wiredOut(): AudioDeviceInfo? = try {
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type in WIRED }
    } catch (ex: Exception) {
        null
    }

    private fun outOf(type: Int): AudioDeviceInfo? = try {
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == type }
    } catch (ex: Exception) {
        null
    }

    fun setSound(m: Int) {
        val to = if (m >= MERGED) MERGED else SEPARATE
        if (to == sound) return
        sound = to
        prefs.edit().putInt("sound", to).apply()
        if (to == MERGED) {
            pinOutput()
            say("SOUND: MERGED. The FM-1s play through the app.")
        } else {
            a.usbAudio.stopAll()
            releaseOutput()
            say("SOUND: SEPARATE. The app and the FM-1 each on their own output.")
        }
        refresh()
    }

    /**
     * MERGED: the app's mix must never go to an FM-1 (Android's own choice, with an FM-1 on USB, can be the FM-1 itself).
     * The 3.5 mm jack first, then a USB-C headset, then the speaker (as STACK Module does). Checked twice a second, so a
     * plug that comes or goes is followed. An output chosen by hand in the Mixer is left alone.
     */
    private fun pinOutput() {
        val cur = a.engine.outputId()
        if (cur >= 0 && !forced) return
        val d = wiredOut() ?: outOf(AudioDeviceInfo.TYPE_USB_HEADSET) ?: outOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) ?: return
        if (d.id == cur) return
        forced = true
        a.engine.setOutput(d)
    }

    private fun releaseOutput() {
        if (forced) {
            forced = false
            a.engine.setOutput(null)
        }
    }

    /** An output came or went. Never a dead output: what was chosen and is gone is let go, and the output is opened again. */
    private fun routeChanged(removed: Array<out AudioDeviceInfo>?) {
        val chosen = a.engine.outputId()
        if (removed != null && chosen >= 0 && removed.any { it.id == chosen }) {
            forced = false
            a.engine.setOutput(null)
            say("The chosen output was unplugged → the tablet's own output")
        } else {
            a.engine.reopenOutput()
        }
        if (merged() && !background) pinOutput()
        refresh()
    }

    /** RESTART AUDIO: the output opened again on the system's own choice (the Mixer's Output goes back to Default). */
    fun restartAudio() {
        a.engine.resetLimiter()                          // (a limiter held down by a bad sample comes back up)
        forced = false
        a.engine.setOutput(null)
        a.usbAudio.stopAll()                             // (MERGED opens every FM-1 again within a second)
        if (merged()) pinOutput()
        say("Audio output restarted")
    }

    /** A recording or the live voice is about to open an input: the FM-1s let go of theirs first (they come back after). */
    fun yieldInput() {
        a.usbAudio.stopAll()
        yieldUntil = System.currentTimeMillis() + 1500L
    }

    /** The app is not on screen (or closes): the FM-1s play by themselves only. */
    fun onBackground() {
        background = true
        a.usbAudio.stopAll()
    }

    fun onForeground() {
        background = false
    }

    /** 20 times a second, from the activity's ticker. */
    fun tick() {
        ticks++
        // 3.55: the Bluetooth link closed without Android saying so (MidiLink dropped it): looked for again
        if (a.ble.state == BleLink.CONNECTED && !a.midi.isOpen(a.ble.midiId)) a.ble.onMidiGone(a.ble.midiId)
        val busy = a.recorder.running || a.engine.vocal.on || System.currentTimeMillis() < yieldUntil
        a.usbAudio.tick(merged() && !background && !busy)
        if (merged() && !background && ticks % 10 == 0) pinOutput()
        if (dialog != null && ticks % 2 == 0) refresh()
    }

    private fun say(s: String) {
        note = s
        a.ui.toast(s)
    }

    // ---------------- the panel ----------------

    private var dialog: Dialog? = null
    private var clockSw: BoxSwitch? = null
    private var soundSw: BoxSwitch? = null
    private var meter: BoxMeter? = null
    private val leds = HashMap<String, BoxLed>()
    private var status: TextView? = null
    private var bleBtn: android.widget.Button? = null
    private var bleText: TextView? = null
    private var mixBox: LinearLayout? = null
    private var keysSeen = 0L
    private var keysMs = 0L

    fun show() {
        if (dialog != null) return
        val ui = a.ui
        val d = Dialog(a)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val face = BoxFace(a)
        face.orientation = LinearLayout.VERTICAL
        face.setPadding(ui.dp(22), ui.dp(20), ui.dp(22), ui.dp(18))

        val head = ui.row()
        val title = ui.text("AUDIO BOX", 20f, Theme.TEXT, true)
        title.letterSpacing = 0.18f
        head.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(led("FM-1", Theme.GREEN))
        face.addView(head)
        face.addView(ui.text("BURGER STUDIO  ×  FM-1", 10f, Theme.FAINT, true))

        face.addView(section("MASTER CLOCK"), ui.fullWidth(16))
        val cs = BoxSwitch(a, listOf("BURGER", "DEVICE")) { setClock(it == 1) }
        clockSw = cs
        face.addView(cs, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(92)))
        val cl = ui.row()
        cl.addView(led("CLOCK OUT", Theme.ACCENT), ui.w(1f, 2))
        cl.addView(led("CLOCK IN", Theme.BLUE), ui.w(1f, 2))
        face.addView(cl)

        face.addView(section("SOUND"), ui.fullWidth(16))
        val ss = BoxSwitch(a, listOf("SEPARATE", "MERGED")) { setSound(if (it == 1) MERGED else SEPARATE) }
        soundSw = ss
        face.addView(ss, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(92)))
        val sl = ui.row()
        sl.addView(led("3.5 PLUG", Theme.YELLOW), ui.w(1f, 2))
        sl.addView(led("USB AUDIO", Theme.BLUE), ui.w(1f, 2))
        face.addView(sl)

        // 4.50: the FM-1s in the mix: MIX, then VOL and PAN of each (rebuilt when an FM-1 comes or goes)
        face.addView(section("FM-1 MIX"), ui.fullWidth(16))
        val mb = ui.col()
        mixBox = mb
        face.addView(mb)
        rowsSig = "?"

        // 3.55: the FM-1 over Bluetooth MIDI
        face.addView(section("FM-1 BLUETOOTH"), ui.fullWidth(16))
        val bl = ui.row()
        val bb = ui.button("CONNECT") { if (a.ble.busy) a.ble.disconnect() else a.ble.connect() }
        bleBtn = bb
        bl.addView(bb, ui.w(1f, 2))
        bl.addView(led("BT", Theme.BLUE), ui.w(1f, 2))
        bl.addView(led("FM-1 KEYS", Theme.GREEN), ui.w(1f, 2))
        face.addView(bl)
        val bt = ui.text("", 11f, Theme.DIM)
        bleText = bt
        face.addView(bt, ui.fullWidth(4))

        face.addView(section("FM-1 LEVEL"), ui.fullWidth(16))
        val m = BoxMeter(a)
        meter = m
        face.addView(m, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(22)))

        val st = ui.text("", 12f, Theme.DIM)
        status = st
        face.addView(st, ui.fullWidth(14))

        val br = ui.row()
        // 3.56: the FM-1's whole song (STACK) onto Home's lanes 1 to 8
        face.addView(ui.button("VACUUM FM-1") {
            d.dismiss()
            Vacuum(a).start()
        }, ui.fullWidth(14))
        // 3.60: take a sample out of a slot of the FM-1 (MY 1..3 on STACK)
        face.addView(ui.button("ERASE A SAMPLE SLOT…") {
            d.dismiss()
            a.eraseFm1Slots()
        }, ui.fullWidth(8))
        br.addView(ui.button("RESTART AUDIO") { restartAudio() }, ui.w(1f, 3))
        br.addView(ui.button("CLOSE", true) { d.dismiss() }, ui.w(1f, 3))
        face.addView(br, ui.fullWidth(14))

        val sc = ScrollView(a)
        sc.addView(face)
        d.setContentView(sc)
        d.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        d.window?.setLayout(
            minOf(a.resources.displayMetrics.widthPixels - ui.dp(24), ui.dp(460)), ViewGroup.LayoutParams.WRAP_CONTENT
        )
        d.setOnDismissListener {
            dialog = null
            clockSw = null
            soundSw = null
            meter = null
            status = null
            bleBtn = null
            bleText = null
            mixBox = null
            leds.clear()
        }
        dialog = d
        refresh()
        d.show()
    }

    private fun section(s: String): TextView {
        val t = a.ui.text(s, 11f, Theme.DIM, true)
        t.letterSpacing = 0.2f
        return t
    }

    private fun led(name: String, color: Int): BoxLed {
        val l = BoxLed(a, name, color)
        leds[name] = l
        return l
    }

    /** The FM-1 MIX block: one MIX slider, and for each running FM-1 its name with VOL and PAN. Built again when the set of FM-1s changes. */
    private fun buildMix() {
        val box = mixBox ?: return
        val ui = a.ui
        val u = a.usbAudio
        val rows = u.rows()
        val sig = rows.joinToString(",") { it.id.toString() }
        if (sig == rowsSig) return
        rowsSig = sig
        box.removeAllViews()
        box.addView(ui.slider("MIX", 100, u.masterPct(), { "$it %" }) { u.setMasterPct(it) }.view)
        if (rows.isEmpty()) {
            box.addView(ui.text("—", 11f, Theme.FAINT), ui.fullWidth(2))
        }
        for (r in rows) {
            box.addView(ui.text(r.name, 12f, Theme.TEXT, true), ui.fullWidth(8))
            box.addView(ui.slider("VOL", 200, u.gainPct(r), { "$it %" }) { u.setGainPct(r, it) }.view)
            box.addView(ui.slider("PAN", 200, u.panPct(r) + 100, { v -> if (v == 100) "C" else if (v < 100) "L" + (100 - v) else "R" + (v - 100) }) {
                u.setPanPct(r, it - 100)
            }.view)
        }
    }

    private fun refresh() {
        if (dialog == null) return
        val e = a.engine
        val u = a.usbAudio
        val conn = a.midi.connected
        clockSw?.set(if (clockDevice) 1 else 0)
        soundSw?.set(if (merged()) 1 else 0)
        leds["FM-1"]?.set(conn)
        leds["CLOCK OUT"]?.set(conn && e.sendClock && !e.follow)
        leds["CLOCK IN"]?.set(conn && a.midi.clockActive())
        leds["3.5 PLUG"]?.set(wiredOut() != null)
        leds["USB AUDIO"]?.set(u.count() > 0)
        buildMix()
        // 3.55: Bluetooth, and the FM-1's keys arriving (kept off the pads: the lamp shows that they come)
        leds["BT"]?.set(a.ble.state == BleLink.CONNECTED)
        val nk = a.midi.fm1Notes
        if (nk != keysSeen) {
            keysSeen = nk
            keysMs = System.currentTimeMillis()
        }
        leds["FM-1 KEYS"]?.set(System.currentTimeMillis() - keysMs < 250L)
        val bbt = if (a.ble.busy) "DISCONNECT" else "CONNECT"
        if (bleBtn?.text.toString() != bbt) bleBtn?.text = bbt
        bleBtn?.let { a.ui.styleButton(it, a.ble.state == BleLink.CONNECTED) }
        val bs = a.ble.statusLine()
        if (bleText?.text.toString() != bs) bleText?.text = bs
        meter?.set(if (merged()) u.level() else 0f)
        val busy = a.recorder.running || e.vocal.on
        val line = when {
            merged() && busy -> "MERGED: PAUSED (MIC / REC)"
            merged() && u.note.isNotEmpty() -> "MERGED: " + u.note
            clockDevice && conn && !a.midi.clockActive() -> "MASTER CLOCK DEVICE: no clock from the FM-1 yet."
            else -> note
        }
        if (status?.text.toString() != line) status?.text = line
    }
}

/** The box's face: brushed dark metal, a rim, a screw in each corner. */
private class BoxFace(ctx: Context) : LinearLayout(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    init {
        setWillNotDraw(false)
    }

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        r.set(0f, 0f, width.toFloat(), height.toFloat())
        p.style = Paint.Style.FILL
        p.color = Color.parseColor("#1B1B22")
        c.drawRoundRect(r, 18 * d, 18 * d, p)
        p.color = Color.parseColor("#20202A")
        var y = 3 * d
        while (y < height) {                           // the brushing: faint lines across
            c.drawRect(0f, y, width.toFloat(), y + d * 0.6f, p)
            y += 5 * d
        }
        p.style = Paint.Style.STROKE
        p.strokeWidth = 2 * d
        p.color = Color.parseColor("#3A3A48")
        r.inset(d, d)
        c.drawRoundRect(r, 17 * d, 17 * d, p)
        p.style = Paint.Style.FILL
        for (k in 0 until 4) {
            val x = if (k % 2 == 0) 11 * d else width - 11 * d
            val yy = if (k < 2) 11 * d else height - 11 * d
            p.color = Color.parseColor("#55555F")
            c.drawCircle(x, yy, 4.5f * d, p)
            p.color = Color.parseColor("#17171C")
            c.drawRect(x - 3.2f * d, yy - 0.7f * d, x + 3.2f * d, yy + 0.7f * d, p)
        }
        super.onDraw(c)
    }
}

/** A slide switch with two or three places: a slot, a metal lever where it stands, the names under it. Tap a place. */
private class BoxSwitch(ctx: Context, private val names: List<String>, private val onSet: (Int) -> Unit) : View(ctx) {
    private var pos = 0
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    fun set(i: Int) {
        if (i != pos) {
            pos = i
            invalidate()
        }
    }

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        val n = names.size
        val cell = width.toFloat() / n
        val slotH = 34 * d
        val top = 8 * d
        // the slot
        r.set(cell * 0.5f - 30 * d, top, width - cell * 0.5f + 30 * d, top + slotH)
        p.style = Paint.Style.FILL
        p.color = Color.parseColor("#0A0A0D")
        c.drawRoundRect(r, slotH / 2, slotH / 2, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1.5f * d
        p.color = Color.parseColor("#3A3A48")
        c.drawRoundRect(r, slotH / 2, slotH / 2, p)
        // the lever
        val cx = cell * (pos + 0.5f)
        r.set(cx - 26 * d, top + 3 * d, cx + 26 * d, top + slotH - 3 * d)
        p.style = Paint.Style.FILL
        p.color = Theme.STEEL
        c.drawRoundRect(r, 12 * d, 12 * d, p)
        p.color = Color.parseColor("#8A90A0")
        for (k in -1..1) c.drawRect(cx + k * 7 * d - d, top + 9 * d, cx + k * 7 * d + d, top + slotH - 9 * d, p)
        // the names
        p.textAlign = Paint.Align.CENTER
        p.typeface = Typeface.DEFAULT_BOLD
        p.textSize = 12.5f * d
        for (i in 0 until n) {
            p.color = if (i == pos) Theme.ACCENT else Theme.DIM
            val lines = names[i].split("\n")
            var y = top + slotH + 20 * d
            for (ln in lines) {
                c.drawText(ln, cell * (i + 0.5f), y, p)
                y += 15 * d
            }
            if (i == pos) c.drawCircle(cell * (i + 0.5f), top + slotH + 6 * d, 2.5f * d, p)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_UP) {
            val i = (e.x / (width.toFloat() / names.size)).toInt().coerceIn(0, names.size - 1)
            if (i != pos) {
                pos = i
                invalidate()
                onSet(i)
            }
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

/** A small lamp with its name: lit in its colour, or dark. */
private class BoxLed(ctx: Context, name: String, private val color: Int) : LinearLayout(ctx) {
    private val dot = View(ctx)
    private var lit = false

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val d = resources.displayMetrics.density
        setPadding(0, (6 * d).toInt(), 0, (2 * d).toInt())
        val lp = LayoutParams((10 * d).toInt(), (10 * d).toInt())
        lp.rightMargin = (6 * d).toInt()
        addView(dot, lp)
        val t = TextView(ctx)
        t.text = name
        t.textSize = 10.5f
        t.setTextColor(Theme.DIM)
        t.typeface = Typeface.DEFAULT_BOLD
        addView(t)
        paint()
    }

    fun set(on: Boolean) {
        if (on != lit) {
            lit = on
            paint()
        }
    }

    private fun paint() {
        val g = android.graphics.drawable.GradientDrawable()
        g.shape = android.graphics.drawable.GradientDrawable.OVAL
        g.setColor(if (lit) color else Color.parseColor("#2A2A33"))
        g.setStroke((resources.displayMetrics.density).toInt().coerceAtLeast(1), Color.parseColor("#4A4A58"))
        dot.background = g
    }
}

/** The input level: a row of segments, green, then yellow, the last ones red. */
private class BoxMeter(ctx: Context) : View(ctx) {
    private var v = 0f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    fun set(x: Float) {
        if (x != v) {
            v = x
            invalidate()
        }
    }

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        val n = 24
        val gap = 3 * d
        val w = (width - gap * (n - 1)) / n
        // -48 dB .. 0 dB across the row
        val db = if (v > 0.000001f) 20f * kotlin.math.log10(v) else -100f
        val lit = ((db + 48f) / 48f * n).toInt().coerceIn(0, n)
        for (i in 0 until n) {
            val col = if (i >= n - 2) Theme.RED else if (i >= n - 6) Theme.YELLOW else Theme.GREEN
            p.color = if (i < lit) col else Color.parseColor("#26262E")
            c.drawRect(i * (w + gap), 4 * d, i * (w + gap) + w, height - 4 * d, p)
        }
    }
}
