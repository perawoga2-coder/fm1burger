package com.example.fm1burger

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView

/**
 * MPC, 4.57: one machine. The studio picture is the sticker over the whole case (rounded corners, shadowed edges).
 *  - on top: the sample strip (the SAMPLE page's cutting on a Sam Track: waveform with trim lines you drag, LOAD, CLEAR,
 *    EDIT, TO PAD, PLAY / STOP / REC, LOOP and its lengths, REV, NORM);
 *  - the middle: the 4 x 4 pads (32 pads in banks A and B, all empty at first), the LCD, and the faders on the pad
 *    (VOL, PITCH, FILTER, DECAY: 4.58);
 *  - the bottom (4.58): NOTE REPEAT, 16 LEVELS, SWING, QUANTIZE and HOLD, all working.
 * Hold a pad: the Maker Bank opens, tap a sound to hear it, TAKE puts it on the pad. EDIT carries the pad's sound to the
 * SAMPLE page (effects and all); TAKE there brings the result back to the same pad.
 */
class MpcScreen(private val a: MainActivity) : Screen {

    private val ui = a.ui
    private val e = a.engine
    override val root = ScrollView(a)
    private val machine = LinearLayout(a)
    private val pads = ArrayList<Button>()
    private val flash = LongArray(Cfg.PAD_BANK)
    private var bank = 0
    private var selQ = 0
    private lateinit var bankA: Button
    private lateinit var bankB: Button
    private lateinit var recBtn: Button
    private lateinit var recPad: Button
    private lateinit var lcd: TextView
    private var recTaps = false
    private val main = Handler(Looper.getMainLooper())
    private val prep = PrepareBar(a, false) { Engine.PREP_PADS }

    // the sample strip
    private val wave = WaveformView(a)
    private val chop = ChopBar(a, wave) { a.sel }
    private val nameText = TextView(a)
    private lateinit var loopBtn: Button
    private lateinit var revBtn: Button
    private val microBtns = ArrayList<Pair<Int, Button>>()
    private var lastData: FloatArray? = null
    private var lastSel = -1

    // the faders on the selected pad
    private val volFader = FaderView(a)
    private val volText = TextView(a)
    private val pitchFader = FaderView(a)
    private val pitchText = TextView(a)
    private val filterFader = FaderView(a)
    private val filterText = TextView(a)
    private val decayFader = FaderView(a)
    private val decayText = TextView(a)

    // 4.58: the MPC functions
    private val prefs = a.getSharedPreferences("mpc", 0)
    private var noteRep = 0                 // 0 off, else 4 / 8 / 16 / 32 (1/4 .. 1/32)
    private var levels = 0                  // 0 off, 1 PITCH, 2 VEL
    private var levelQ = 0                  // the pad the 16 LEVELS play
    private var quantMode = prefs.getInt("quant", 0)     // 0 OFF, 1 = 1/8, 2 = 1/16, 3 = 1/32
    private val repBtns = ArrayList<Pair<Int, Button>>()
    private val levBtns = ArrayList<Pair<Int, Button>>()
    private val quantBtns = ArrayList<Pair<Int, Button>>()
    private val srcChips = ArrayList<Pair<Int, Button>>()
    private val locked = BooleanArray(Cfg.PADS)         // 4.63: pads whose red head is locked on
    private lateinit var swingText: TextView
    private var repRun: Runnable? = null

    // pad colours: one per row of four, like the coloured pads of a hardware sampler
    private val rowColors = intArrayOf(Theme.RED, Theme.ACCENT, Theme.YELLOW, Theme.TEAL)

    private val ORANGE = Color.parseColor("#FFB02E")
    private val CYAN = Color.parseColor("#7DF9FF")
    private val GREENN = Color.parseColor("#39FFA0")
    private val REDD = Color.parseColor("#FF3050")
    private val VIOLET = Color.parseColor("#B88CFF")
    private val MAGENTA = Color.parseColor("#FF3CC8")
    private val INK = Color.parseColor("#05020F")

    private fun pi(i: Int) = bank * Cfg.PAD_BANK + i
    private fun t(): Track = e.tracks[a.sel.coerceIn(0, Cfg.TRACKS - 1)]

    private fun lp(w: Int, h: Int, weight: Float = 0f, l: Int = 0, tp: Int = 0, r: Int = 0, b: Int = 0): LinearLayout.LayoutParams {
        val p = LinearLayout.LayoutParams(w, h, weight)
        p.setMargins(ui.dp(l), ui.dp(tp), ui.dp(r), ui.dp(b))
        return p
    }

    /** a button of the machine: dark plate with a bright edge (or filled), Orbitron */
    private fun mb(label: String, color: Int, filled: Boolean = false, size: Float = 11f, onClick: () -> Unit): Button {
        val b = ui.button(label, false) { onClick() }
        b.typeface = HomeLook.orbitron(a, true)
        b.textSize = size
        b.minHeight = 0
        b.minimumHeight = 0
        b.maxLines = 1
        b.setPadding(ui.dp(4), ui.dp(2), ui.dp(4), ui.dp(2))
        paintBtn(b, color, filled)
        return b
    }

    private fun paintBtn(b: Button, color: Int, filled: Boolean) {
        b.background = ui.touchBg(ui.bg(if (filled) color else Color.argb(214, 5, 3, 12), 9, color, 1), 9)
        b.setTextColor(if (filled) INK else color)
    }

    private fun label(s: String): TextView {
        val tv = TextView(a)
        tv.text = s
        tv.textSize = 10.5f
        tv.typeface = HomeLook.mono(a)
        tv.setTextColor(Color.parseColor("#CFC8F5"))
        tv.letterSpacing = 0.12f
        tv.setPadding(ui.dp(2), 0, ui.dp(4), 0)
        return tv
    }

    init {
        // 4.58: what the faders and HOLD were left at (per pad) and the swing
        for (q in e.pads.indices) {
            val pd = e.pads[q]
            pd.pitch = prefs.getFloat("pitch$q", 0f)
            pd.filter = prefs.getFloat("filter$q", 1f)
            pd.decay = prefs.getFloat("decay$q", 1f)
            pd.hold = false                       // 4.62: HOLD taken off the page
        }
        e.swingTicks = prefs.getInt("swing", 0).coerceIn(0, 3)
        root.isFillViewport = true
        machine.orientation = LinearLayout.VERTICAL
        machine.background = MachineDrawable(a)
        machine.minimumHeight = ui.dp(520)
        machine.setPadding(ui.dp(26), ui.dp(24), ui.dp(26), ui.dp(24))
        root.addView(machine, ViewGroup2.matchParent())
        root.setPadding(ui.dp(6), ui.dp(4), ui.dp(6), ui.dp(86))
        root.clipToPadding = false

        machine.addView(buildStrip(), lp(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val mid = LinearLayout(a)
        mid.orientation = LinearLayout.HORIZONTAL
        mid.addView(buildLeft(), lp(ui.dp(184), LinearLayout.LayoutParams.MATCH_PARENT))
        mid.addView(buildPads(), lp(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f, 12, 0, 12, 0))
        mid.addView(buildFaders(), lp(ui.dp(232), LinearLayout.LayoutParams.MATCH_PARENT))
        machine.addView(mid, lp(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f, 0, 10, 0, 10))

        machine.addView(buildBottom(), lp(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    /** layout params helper (a tiny object so the init above reads clearly) */
    private object ViewGroup2 {
        fun matchParent() = android.view.ViewGroup.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
    }

    // ---------------- the sample strip ----------------

    private fun buildStrip(): View {
        val box = LinearLayout(a)
        box.orientation = LinearLayout.VERTICAL
        box.background = ui.bg(Color.argb(214, 5, 3, 12), 12, Color.argb(50, 255, 255, 255), 1)
        box.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8))

        val top = ui.row()
        nameText.typeface = HomeLook.orbitron(a, true)
        nameText.textSize = 13f
        nameText.setTextColor(CYAN)
        nameText.maxLines = 1
        nameText.ellipsize = TextUtils.TruncateAt.END
        nameText.setOnClickListener {                       // a tap on the name: the next Sam Track
            a.sel = (a.sel + 1) % Cfg.TRACKS
            refreshStrip()
        }
        top.addView(nameText, lp(0, ui.dp(34), 1f))
        top.addView(mb("LOAD", ORANGE) { load() }, lp(ui.dp(66), ui.dp(34), 0f, 6))
        top.addView(mb("CLEAR", REDD) { clear() }, lp(ui.dp(66), ui.dp(34), 0f, 6))
        top.addView(mb("EDIT", GREENN) { edit() }, lp(ui.dp(66), ui.dp(34), 0f, 6))
        top.addView(mb("TO PAD", MAGENTA, true) { toPad() }, lp(ui.dp(86), ui.dp(34), 0f, 6))
        box.addView(top)

        val body = ui.row()
        wave.editable = true
        wave.inset = ui.dp(26).toFloat()
        wave.handles = true
        wave.onSelect = { s0, s1 -> waveSelect(s0, s1) }
        wave.onLive = { s0, s1 -> waveLive(s0, s1) }
        body.addView(wave, lp(0, ui.dp(96), 1.25f, 0, 4, 10, 0))

        val right = LinearLayout(a)
        right.orientation = LinearLayout.VERTICAL

        val r1 = ui.row()
        val play = mb("PLAY", GREENN, true, 15f) { play() }
        val stop = mb("STOP", Color.parseColor("#E9E6F5"), true, 15f) { stopSound() }
        recBtn = mb("REC", REDD, true, 15f) { a.tracksScreen.recFromMpc() }
        for (b in listOf(play, stop, recBtn)) b.elevation = ui.dp(4).toFloat()
        r1.addView(play, lp(0, ui.dp(42), 1f, 0, 0, 5))
        r1.addView(stop, lp(0, ui.dp(42), 1f, 0, 0, 5))
        r1.addView(recBtn, lp(0, ui.dp(42), 1f, 0, 0, 5))
        loopBtn = mb("LOOP", GREENN) { toggleLoop() }
        r1.addView(loopBtn, lp(0, ui.dp(42), 0.8f, 0, 0, 0))
        right.addView(r1)

        // 4.60: where REC takes the sound from (the same choice as on the SAMPLE page)
        val rs = ui.row()
        rs.addView(label("SRC"), lp(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        for ((k, n) in listOf("MIC", "INSTR", "APP").withIndex()) {
            val b = mb(n, REDD) { a.tracksScreen.recSource = k; paintModes() }
            srcChips.add(Pair(k, b))
            rs.addView(b, lp(0, ui.dp(32), 1f, 3, 0, 0))
        }
        right.addView(rs, lp(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, 0f, 0, 6))

        val r2 = ui.row()
        r2.addView(label("LOOP"), lp(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        for (dv in intArrayOf(1, 2, 4, 8)) {
            val b = mb(if (dv == 1) "1" else "1/$dv", CYAN) { setLoopLen(dv) }
            microBtns.add(Pair(dv, b))
            r2.addView(b, lp(0, ui.dp(32), 1f, 3, 0, 0))
        }
        right.addView(r2, lp(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, 0f, 0, 6))

        val r3 = ui.row()
        revBtn = mb("REV", VIOLET) { toggleRev() }
        r3.addView(revBtn, lp(0, ui.dp(32), 1f, 0, 0, 3))
        r3.addView(mb("NORM", VIOLET) { louder() }, lp(0, ui.dp(32), 1f, 3, 0, 0))
        right.addView(r3, lp(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, 0f, 0, 6))

        body.addView(right, lp(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(body)
        box.addView(chop.view, lp(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        return box
    }

    private fun waveSelect(s0: Float, s1: Float) {
        val tt = t()
        if (s1 - s0 > 0.01f) {
            tt.start = s0
            tt.end = s1
            wave.setSelection(0f, 0f)
            refreshStrip()
            hear()
        }
    }

    private fun waveLive(s0: Float, s1: Float) {
        val tt = t()
        if (tt.data != null) {
            tt.start = s0
            tt.end = s1
            hear()
        }
    }

    /** the change reaches a sound that plays at once; if nothing plays, it plays */
    private fun hear() {
        val tt = t()
        if (tt.data == null) return
        if (tt.playing) tt.slideReq = true else e.audition(a.sel)
    }

    private fun play() {
        if (t().data == null) ui.toast("SAM ${a.sel + 1} EMPTY") else e.audition(a.sel)
    }

    private fun stopSound() {
        e.previewStop()
        t().playing = false
    }

    private fun toggleLoop() {
        val tt = t()
        tt.micro = if (tt.micro > 0) 0 else tt.microLast
        refreshStrip()
        hear()
    }

    private fun setLoopLen(dv: Int) {
        val tt = t()
        tt.micro = dv
        tt.microLast = dv
        refreshStrip()
        hear()
    }

    private fun toggleRev() {
        val tt = t()
        tt.reverse = !tt.reverse
        refreshStrip()
        hear()
    }

    /** NORM: the part kept, up to full level (the track's boost) */
    private fun louder() {
        val tt = t()
        val d = tt.data ?: return ui.toast("SAM ${a.sel + 1} EMPTY")
        val i0 = (tt.start * d.size).toInt().coerceIn(0, d.size - 1)
        val i1 = (tt.end * d.size).toInt().coerceIn(i0 + 1, d.size)
        var pk = 0f
        for (i in i0 until i1) pk = Math.max(pk, Math.abs(d[i]))
        if (pk < 1e-5f) return ui.toast("SILENT")
        val db = (-20.0 * Math.log10(pk.toDouble() / 0.98)).toFloat().coerceIn(0f, 12f)
        tt.boostDb = db
        ui.toast(if (db < 0.2f) "FULL" else String.format(java.util.Locale.US, "+%.1f dB", db))
        hear()
    }

    private fun load() {
        val ti = a.sel
        a.pickSound("Load into Sam Track ${ti + 1}", "(empty this track)", hear = true) { f -> a.assignTrack(ti, f, fresh = true) }
    }

    private fun clear() {
        val ti = a.sel
        if (t().data == null) return
        AlertDialog.Builder(a)
            .setTitle("Clear Sam Track ${ti + 1}?")
            .setMessage("Its sound leaves the track (it stays in the Maker Bank).")
            .setPositiveButton("Clear") { _, _ ->
                a.assignTrack(ti, null)
                val tt = e.tracks[ti]
                tt.start = 0f; tt.end = 1f; tt.reverse = false; tt.boostDb = 0f
                refreshStrip()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** EDIT: the pad's sound goes to a Sam Track (an empty one if there is one) and the SAMPLE page opens; TAKE there comes back to this pad */
    private fun edit() {
        val q = selQ
        val pd = e.pads[q]
        if (pd.name.isEmpty()) return ui.toast("PAD ${Cfg.padName(q)} EMPTY")
        val f = a.store.file(pd.name)
        if (!f.exists()) return ui.toast("NO FILE")
        val go = { tr: Int ->
            a.sel = tr
            a.assignTrack(tr, f, fresh = true)
            a.mpcEditPad = q
            a.showTab(MainActivity.TAB_TRACKS)
        }
        val free = (0 until Cfg.TRACKS).firstOrNull { e.tracks[it].data == null }
        if (free != null) {
            go(free)
        } else {
            val tr = a.sel.coerceIn(0, Cfg.TRACKS - 1)
            AlertDialog.Builder(a)
                .setTitle("Replace Sam Track ${tr + 1}?")
                .setMessage("All 5 Sam Tracks hold a sound. Pad ${Cfg.padName(q)} goes to Sam Track ${tr + 1}; its sound there is replaced (it stays in the Maker Bank).")
                .setPositiveButton("EDIT") { _, _ -> go(tr) }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    /** TO PAD: the part kept (with the effects as you hear it) goes on the selected pad as a new sound in the Maker Bank */
    private fun toPad() {
        val tt = t()
        if (tt.data == null) return ui.toast("SAM ${a.sel + 1} EMPTY")
        val q = selQ
        val bake = a.getSharedPreferences("sampling", 0).getBoolean("bake", true)
        val base = tt.sampleName.removeSuffix(".wav").ifEmpty { "Track${a.sel + 1}" }
        Thread {
            val f = try {
                val d = SoundRender.render(e, tt, bake) ?: throw IllegalStateException()
                a.store.saveNew("MPC_$base", d, Cfg.SR)
            } catch (ex: Exception) {
                null
            }
            a.runOnUiThread {
                if (f == null) {
                    ui.toast("Could not make the sound")
                } else {
                    a.assignPad(q, f)
                    a.libraryScreen.refresh()
                    ui.toast("PAD ${Cfg.padName(q)}: ${f.nameWithoutExtension}")
                    main.postDelayed({ onShow() }, 300)
                }
            }
        }.start()
    }

    private fun refreshStrip() {
        val sel = a.sel.coerceIn(0, Cfg.TRACKS - 1)
        val tt = e.tracks[sel]
        val d = tt.data
        nameText.text = "SAM ${sel + 1} · " + tt.sampleName.removeSuffix(".wav").ifEmpty { "EMPTY" } +
            (if (d != null) String.format(java.util.Locale.US, " · %.1f S", d.size / Cfg.SR.toDouble()) else "")
        if (d !== lastData || sel != lastSel) {
            wave.setData(d)
            lastData = d
            lastSel = sel
        }
        wave.color = CYAN
        wave.setRegion(tt.start, tt.end)
        chop.refresh()
        paintBtn(loopBtn, GREENN, tt.micro > 0)
        paintBtn(revBtn, VIOLET, tt.reverse)
        for ((dv, b) in microBtns) paintBtn(b, CYAN, tt.micro == dv)
    }

    // ---------------- the left side: logo, LCD, banks ----------------

    private fun buildLeft(): View {
        val col = LinearLayout(a)
        col.orientation = LinearLayout.VERTICAL

        val logo = ImageView(a)
        logo.setImageResource(R.drawable.logo_burger)
        logo.adjustViewBounds = true
        logo.scaleType = ImageView.ScaleType.FIT_CENTER
        col.addView(logo, lp(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(58)))

        lcd = TextView(a)
        lcd.typeface = HomeLook.mono(a)
        lcd.textSize = 13f
        lcd.setTextColor(Color.parseColor("#7DFFE8"))
        lcd.setShadowLayer(8f, 0f, 0f, Color.parseColor("#3BE8D0"))
        lcd.background = ui.bg(Color.parseColor("#031418"), 10, Color.argb(160, 0, 0, 0), 3)
        lcd.setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6))
        lcd.maxLines = 4
        col.addView(lcd, lp(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, 0f, 0, 6))

        val banks = ui.row()
        bankA = mb("A", CYAN, true, 12f) { setBank(0) }
        bankB = mb("B", CYAN, false, 12f) { setBank(1) }
        banks.addView(bankA, lp(0, ui.dp(36), 1f, 0, 0, 3))
        banks.addView(bankB, lp(0, ui.dp(36), 1f, 3, 0, 0))
        col.addView(banks, lp(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, 0f, 0, 6))

        val r1 = ui.row()
        prep.pButton.typeface = HomeLook.orbitron(a, true)
        prep.pButton.textSize = 12f
        prep.pButton.minHeight = 0
        prep.pButton.minimumHeight = 0
        r1.addView(prep.pButton, lp(ui.dp(40), ui.dp(36), 0f, 0, 0, 3))
        recPad = mb("REC TAPS", REDD) { toggleRec() }
        r1.addView(recPad, lp(0, ui.dp(36), 1f, 3, 0, 0))
        col.addView(r1, lp(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, 0f, 0, 6))

        col.addView(mb("DRUM STEPS", ORANGE) { a.showTab(MainActivity.TAB_PADS) },
            lp(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(36), 0f, 0, 6))

        col.addView(mb("CLEAR PAD", REDD) { clearPad() },
            lp(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(36), 0f, 0, 6))

        val spacer = View(a)
        col.addView(spacer, lp(0, 0, 1f))

        val kits = ui.row()
        kits.addView(mb("ROCK", REDD, false, 10f) { kit(true) }, lp(0, ui.dp(36), 1f, 0, 0, 2))
        kits.addView(mb("ELEC", Color.parseColor("#3BE8D0"), false, 10f) { kit(false) }, lp(0, ui.dp(36), 1f, 2, 0, 2))
        kits.addView(mb("MAKER", ORANGE, false, 10f) { a.showTab(MainActivity.TAB_LIBRARY) }, lp(0, ui.dp(36), 1f, 2, 0, 0))
        col.addView(kits, lp(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        return col
    }

    // ---------------- the pads ----------------

    @SuppressLint("ClickableViewAccessibility")
    private fun buildPads(): View {
        val grid = LinearLayout(a)
        grid.orientation = LinearLayout.VERTICAL
        val made = arrayOfNulls<Button>(Cfg.PAD_BANK)
        // 4 x 4, pad 1 at the bottom left as on hardware samplers
        for (rowIdx in 3 downTo 0) {
            val row = ui.row()
            for (c in 0 until 4) {
                val i = rowIdx * 4 + c
                val b = makePad(i)
                made[i] = b
                row.addView(b, lp(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f, 5, 5, 5, 5))
            }
            grid.addView(row, lp(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        pads.clear()
        for (b in made) pads.add(b!!)
        return grid
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makePad(i: Int): Button {
        val b = Button(a)
        b.isAllCaps = false
        b.textSize = 11f
        b.typeface = HomeLook.orbitron(a, true)
        b.gravity = Gravity.CENTER
        b.maxLines = 3
        b.ellipsize = TextUtils.TruncateAt.END
        b.stateListAnimator = null
        var longRun: Runnable? = null
        var onHead = false
        b.setOnTouchListener { v, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                onHead = levels == 0 && ev.y < v.height * 0.26f
                if (onHead) toggleLock(i)
            }
            if (onHead) return@setOnTouchListener true        // 4.63: a touch on the red head only locks / unlocks
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    hit(i)
                    startRepeat(i)
                    if (noteRep == 0 && levels == 0 && !(e.pads[pi(i)].hold && e.pads[pi(i)].data != null)) {          // (with NOTE REPEAT or 16 LEVELS on, a hold does not open the Maker Bank)
                        val r = Runnable { choose(i) }
                        longRun = r
                        main.postDelayed(r, 650)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    longRun?.let { main.removeCallbacks(it) }
                    longRun = null
                    stopRepeat()
                    release(i)
                }
            }
            true
        }
        return b
    }

    /** the pad a touch of grid pad [i] plays: itself, or (16 LEVELS) the pad chosen when it was switched on */
    private fun targetQ(i: Int): Int = if (levels != 0) levelQ else pi(i)

    /** one sound of grid pad [i]: normal, or one of the 16 LEVELS (a pitch or a velocity), and a tap into the drum steps while recording */
    private fun play(i: Int) {
        val q = targetQ(i)
        var vel = 1f
        var semis = 0
        if (levels == 1) semis = i - 7
        else if (levels == 2) vel = (i + 1) / 16f
        e.padHit(q, vel, semis)
        flash[i] = System.currentTimeMillis()
        paint(i)
        if (recTaps && e.playing && !e.paused) {
            // the step a tap lands on: the one playing, or (QUANTIZE) the nearest
            val s = e.quantStep(quantMode)
            if (s in 0 until Cfg.STEPS) {
                val p = e.pads[q]
                p.on[s] = true
                p.lvl[s] = vel
            }
        }
    }

    private fun hit(i: Int) {
        if (levels == 0) {
            val q = pi(i)
            val was = selQ
            selQ = q
            if (was != q) {
                for (k in 0 until Cfg.PAD_BANK) if (pi(k) == was) paint(k)
                refreshPadInfo()
            }
        }
        play(i)
    }

    private fun release(i: Int) {
        val q = targetQ(i)
        if (e.pads[q].hold && !locked[q]) e.padRelease(q)
    }

    /** 4.63: the red head of a pad: lock the pad (its sound goes round until the head is touched again) */
    private fun toggleLock(i: Int) {
        val q = pi(i)
        val pd = e.pads[q]
        if (pd.data == null) { ui.toast("PAD EMPTY"); return }
        if (!locked[q]) {
            locked[q] = true
            pd.hold = true
            e.padHit(q, 1f)
        } else {
            locked[q] = false
            e.padRelease(q)                                 // (the engine lets go of hold when the fade ends)
        }
        paint(i)
    }

    /** NOTE REPEAT: while the finger is on the pad, it plays again every 1/4, 1/8, 1/16 or 1/32 of a note at the tempo */
    private fun startRepeat(i: Int) {
        stopRepeat()
        if (noteRep <= 0) return
        val ms = 60000.0 / e.bpmF * 4.0 / noteRep
        val t0 = SystemClock.uptimeMillis()
        var n = 1
        val r = object : Runnable {
            override fun run() {
                play(i)
                n++
                main.postAtTime(this, t0 + (ms * n).toLong())
            }
        }
        repRun = r
        main.postAtTime(r, t0 + ms.toLong())
    }

    private fun stopRepeat() {
        repRun?.let { main.removeCallbacks(it) }
        repRun = null
    }

    /** hold a pad: the Maker Bank opens; tap a sound to hear it, TAKE puts it on the pad */
    /** 4.61: a pad takes a new sound: its PITCH / FILTER / DECAY / HOLD go back to neutral (an old low FILTER or short DECAY made a new sound silent) */
    fun resetPadFx(q: Int) {
        if (q !in e.pads.indices) return
        val pd = e.pads[q]
        pd.pitch = 0f; pd.filter = 1f; pd.decay = 1f; pd.hold = false
        locked[q] = false
        prefs.edit().putFloat("pitch$q", 0f).putFloat("filter$q", 1f).putFloat("decay$q", 1f).putBoolean("hold$q", false).apply()
        if (q == selQ) refreshPadInfo()
    }

    /** 4.61: CLEAR PAD: the selected pad is emptied (sound and settings) */
    private fun clearPad() {
        val q = selQ
        e.padRelease(q)
        e.padHit(q, -1f)
        resetPadFx(q)
        a.assignPad(q, null)
        main.postDelayed({ onShow() }, 200)
        ui.toast("PAD ${Cfg.padName(q)} CLEARED")
    }

    private fun choose(i: Int) {
        val q = pi(i)
        selQ = q
        e.padRelease(q)
        stopRepeat()
        val files = a.store.list()
        if (files.isEmpty()) {
            a.pickSound("Sound for pad ${Cfg.padName(q)}", hear = true) { f ->
                a.assignPad(q, f)
                main.postDelayed({ onShow() }, 300)
            }
            return
        }
        val names = Array(files.size) { files[it].nameWithoutExtension }
        var picked = -1
        val dlg = AlertDialog.Builder(a)
            .setTitle("PAD ${Cfg.padName(q)}")
            .setSingleChoiceItems(names, -1) { _, w ->
                picked = w
                val f = files[w]
                Thread {
                    val d = try { a.store.loadEngine(f.name) } catch (ex: Exception) { null }
                    if (d != null) a.runOnUiThread { e.previewPlay(d) }
                }.start()
            }
            .setPositiveButton("TAKE", null)
            .setNeutralButton("MORE…") { _, _ ->
                e.previewStop()
                a.pickSound("Sound for pad ${Cfg.padName(q)}", hear = true) { f ->
                    a.assignPad(q, f)
                    main.postDelayed({ onShow() }, 300)
                }
            }
            .setNegativeButton("CLOSE", null)
            .create()
        dlg.setOnDismissListener { e.previewStop() }
        dlg.show()
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (picked < 0) {
                ui.toast("TAP A SOUND")
            } else {
                e.previewStop()
                a.assignPad(q, files[picked])
                dlg.dismiss()
                main.postDelayed({ onShow() }, 300)
            }
        }
    }

    private fun toggleRec() {
        recTaps = !recTaps
        paintBtn(recPad, REDD, recTaps)
        if (recTaps && !e.playing) ui.toast("PRESS ▶")
    }

    private fun setBank(k: Int) {
        val n = Cfg.PADS / Cfg.PAD_BANK
        val nb = ((k % n) + n) % n
        if (nb > 0 && !Features.gate(a, Features.PAD_BANK_B)) return
        bank = nb
        onShow()
    }

    private fun kit(rock: Boolean) {
        ui.toast("Loading the kit...")
        Thread {
            val ok = try {
                if (rock) RockKit.install(a, a.store) else DrumKit.ensureAll(a.store)
                true
            } catch (ex: Exception) {
                false
            }
            a.runOnUiThread {
                if (!ok) {
                    ui.toast("Could not load the kit")
                    return@runOnUiThread
                }
                if (rock) {
                    for (j in RockKit.pads.indices) a.assignPad(pi(j), a.store.file(RockKit.fileName(RockKit.pads[j])))
                    for (j in RockKit.extras.indices) a.assignPad(pi(RockKit.pads.size + j), a.store.file(RockKit.fileName(RockKit.extras[j])))
                } else {
                    for (j in DrumKit.padKit.indices) a.assignPad(pi(j), a.store.file(DrumKit.fileName(DrumKit.padKit[j])))
                }
                main.postDelayed({ onShow() }, 400)
                ui.toast("Kit on bank ${'A' + bank}")
            }
        }.start()
    }

    private fun paint(i: Int) {
        val q = pi(i)
        val p = e.pads[q]
        val col = rowColors[i / 4]
        val lit = System.currentTimeMillis() - flash[i] < 140
        val empty = (if (levels != 0) e.pads[levelQ] else p).name.isEmpty()
        val chosen = levels == 0 && q == selQ
        val fill = when {
            lit -> col
            empty -> Color.argb(230, 16, 12, 34)
            else -> Theme.alpha(col, 120)
        }
        val g = ui.bg(fill, 14, if (chosen) Color.WHITE else if (empty) Color.argb(120, 255, 255, 255) else col, if (chosen) 3 else 2)
        pads[i].background = android.graphics.drawable.LayerDrawable(arrayOf(g, HeadDrawable(ui.dp(1).toFloat(), locked[q] && levels == 0)))
        pads[i].setTextColor(if (lit) Theme.onColor(col) else if (empty) Theme.DIM else Theme.TEXT)
    }

    // ---------------- the faders ----------------

    private fun buildFaders(): View {
        val row = LinearLayout(a)
        row.orientation = LinearLayout.HORIZONTAL
        row.addView(faderColumn("VOL", GREENN, volFader, volText), lp(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        row.addView(faderColumn("PITCH", CYAN, pitchFader, pitchText), lp(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        row.addView(faderColumn("FILTER", ORANGE, filterFader, filterText), lp(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        row.addView(faderColumn("DECAY", MAGENTA, decayFader, decayText), lp(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        volFader.onChange = { v ->
            e.pads[selQ].volume = v
            volText.text = "${(v * 100f).toInt()}"
        }
        pitchFader.onChange = { v ->
            val st = Math.round((v - 0.5f) * 24f)               // whole semitones, -12 .. +12 (the middle is no change)
            pitchFader.value = st / 24f + 0.5f
            e.pads[selQ].pitch = st.toFloat()
            prefs.edit().putFloat("pitch$selQ", st.toFloat()).apply()
            pitchText.text = pitchLabel(st.toFloat())
        }
        filterFader.onChange = { v ->
            e.pads[selQ].filter = v
            prefs.edit().putFloat("filter$selQ", v).apply()
            filterText.text = "${(v * 100f).toInt()}"
        }
        decayFader.onChange = { v ->
            e.pads[selQ].decay = v
            prefs.edit().putFloat("decay$selQ", v).apply()
            decayText.text = "${(v * 100f).toInt()}"
        }
        return row
    }

    private fun pitchLabel(st: Float): String = if (st > 0f) "+${st.toInt()}" else "${st.toInt()}"

    private fun faderColumn(name: String, color: Int, f: FaderView, valueText: TextView): LinearLayout {
        val c = LinearLayout(a)
        c.orientation = LinearLayout.VERTICAL
        c.gravity = Gravity.CENTER_HORIZONTAL
        valueText.typeface = HomeLook.mono(a)
        valueText.textSize = 13f
        valueText.setTextColor(color)
        valueText.gravity = Gravity.CENTER
        f.color = color
        c.addView(valueText, lp(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        c.addView(f, lp(ui.dp(46), 0, 1f, 0, 2, 0, 2))
        val n = TextView(a)
        n.text = name
        n.typeface = HomeLook.orbitron(a, true)
        n.textSize = 10f
        n.setTextColor(Theme.TEXT)
        n.gravity = Gravity.CENTER
        c.addView(n, lp(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        return c
    }

    // ---------------- the bottom bar (placed, waiting for the next version) ----------------

    private fun buildBottom(): View {
        val scroll = HorizontalScrollView(a)
        scroll.isHorizontalScrollBarEnabled = false
        scroll.background = ui.bg(Color.argb(214, 5, 3, 12), 12, Color.argb(50, 255, 255, 255), 1)
        val row = LinearLayout(a)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6))
        row.addView(label("NOTE REPEAT"))
        for (dv in intArrayOf(4, 8, 16, 32)) {
            val b = mb("1/$dv", CYAN) { setRepeat(dv) }
            repBtns.add(Pair(dv, b))
            row.addView(b, lp(ui.dp(46), ui.dp(34), 0f, 3))
        }
        row.addView(View(a), lp(ui.dp(14), 1))
        row.addView(label("SNIP"))
        for (dv in intArrayOf(4, 8, 16, 32)) {
            val b = mb("1/$dv", REDD) {}
            b.setOnTouchListener { v, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { e.snipDiv = dv; paintBtn(b, REDD, true) }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { e.snipDiv = 0; paintBtn(b, REDD, false) }
                }
                true
            }
            row.addView(b, lp(ui.dp(46), ui.dp(34), 0f, 3))
        }
        row.addView(View(a), lp(ui.dp(14), 1))
        row.addView(label("16 LEVELS"))
        for ((k, name) in listOf(Pair(1, "PITCH"), Pair(2, "VEL"))) {
            val b = mb(name, VIOLET) { setLevels(k) }
            levBtns.add(Pair(k, b))
            row.addView(b, lp(ui.dp(60), ui.dp(34), 0f, 3))
        }
        row.addView(View(a), lp(ui.dp(14), 1))
        row.addView(label("SWING"))
        val sw = SeekBar(a)
        sw.max = 3
        sw.progress = e.swingTicks
        sw.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                e.swingTicks = p
                swingText.text = swingLabel(p)
                if (fromUser) prefs.edit().putInt("swing", p).apply()
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        row.addView(sw, lp(ui.dp(140), LinearLayout.LayoutParams.WRAP_CONTENT))
        swingText = TextView(a)
        swingText.typeface = HomeLook.mono(a)
        swingText.textSize = 13f
        swingText.setTextColor(MAGENTA)
        swingText.text = swingLabel(e.swingTicks)
        row.addView(swingText, lp(ui.dp(40), LinearLayout.LayoutParams.WRAP_CONTENT))
        row.addView(View(a), lp(ui.dp(10), 1))
        row.addView(label("QUANTIZE"))
        for ((k, name) in listOf(Pair(0, "OFF"), Pair(1, "1/8"), Pair(2, "1/16"), Pair(3, "1/32"))) {
            val b = mb(name, ORANGE) { setQuant(k) }
            quantBtns.add(Pair(k, b))
            row.addView(b, lp(ui.dp(46), ui.dp(34), 0f, 3))
        }
        scroll.addView(row)
        return scroll
    }

    /** the swing as the share of a step pair the first step takes: 50 % = straight (3 ticks late = 75 %) */
    private fun swingLabel(ticks: Int): String = "${50 + ticks * 25 / 3}%"

    private fun setRepeat(dv: Int) {
        noteRep = if (noteRep == dv) 0 else dv
        paintModes()
    }

    private fun setLevels(k: Int) {
        levels = if (levels == k) 0 else k
        if (levels != 0) levelQ = selQ
        paintModes()
        onShow()
    }

    private fun setQuant(k: Int) {
        quantMode = k
        prefs.edit().putInt("quant", k).apply()
        paintModes()
    }

    private fun paintModes() {
        for ((dv, b) in repBtns) paintBtn(b, CYAN, noteRep == dv)
        for ((k, b) in levBtns) paintBtn(b, VIOLET, levels == k)
        for ((k, b) in quantBtns) paintBtn(b, ORANGE, quantMode == k)
        for ((k, b) in srcChips) paintBtn(b, REDD, a.tracksScreen.recSource == k)
    }

    // ---------------- the page ----------------

    private fun refreshPadInfo() {
        val q = selQ
        val n = e.pads[q].name.removeSuffix(".wav").removePrefix("Drum_").replace('_', ' ')
        lcd.text = "BANK ${'A' + q / Cfg.PAD_BANK}\nPAD ${Cfg.padName(q)}\n" + (if (n.isEmpty()) "EMPTY" else n.uppercase()) +
            "\nVOL ${(e.pads[q].volume * 100f).toInt()}"
        val pd = e.pads[q]
        if (!volFader.touching) volFader.value = pd.volume
        volText.text = "${(pd.volume * 100f).toInt()}"
        if (!pitchFader.touching) pitchFader.value = pd.pitch / 24f + 0.5f
        pitchText.text = pitchLabel(pd.pitch)
        if (!filterFader.touching) filterFader.value = pd.filter
        filterText.text = "${(pd.filter * 100f).toInt()}"
        if (!decayFader.touching) decayFader.value = pd.decay
        decayText.text = "${(pd.decay * 100f).toInt()}"
    }

    override fun onShow() {
        paintBtn(bankA, CYAN, bank == 0)
        paintBtn(bankB, CYAN, bank == 1)
        paintBtn(recPad, REDD, recTaps)
        for (i in 0 until Cfg.PAD_BANK) {
            val q = pi(i)
            val n = e.pads[q].name.removeSuffix(".wav").removePrefix("Drum_").replace('_', ' ')
            pads[i].text = when (levels) {
                1 -> pitchLabel((i - 7).toFloat())
                2 -> "${(i + 1) * 100 / 16}%"
                else -> "${i + 1}\n" + n.uppercase()
            }
            paint(i)
        }
        refreshPadInfo()
        refreshStrip()
        paintModes()
    }

    override fun onTick() {
        prep.refresh()
        val tt = t()
        wave.playhead = tt.playFraction()
        if (tt.data !== lastData) refreshStrip()
        val running = a.recorder.running
        recBtn.text = if (running) "STOP" else "REC"
        if (!volFader.touching) {
            val v = e.pads[selQ].volume
            if (Math.abs(volFader.value - v) > 0.005f) volFader.value = v
        }
        val now = System.currentTimeMillis()
        for (i in 0 until Cfg.PAD_BANK) if (flash[i] != 0L && now - flash[i] < 400) {
            paint(i)
            if (now - flash[i] >= 140) flash[i] = 0L
        }
    }
}

/** 4.63: the red head on the top of every pad (bright while the pad is locked) */
private class HeadDrawable(private val dp: Float, private val on: Boolean) : android.graphics.drawable.Drawable() {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    override fun draw(c: android.graphics.Canvas) {
        val b = bounds
        paint.color = if (on) Color.rgb(255, 40, 60) else Color.argb(150, 190, 25, 45)
        val r = android.graphics.RectF(b.left + 8 * dp, b.top + 6 * dp, b.right - 8 * dp, b.top + 6 * dp + (b.height() * 0.2f))
        c.drawRoundRect(r, 6 * dp, 6 * dp, paint)
    }
    override fun setAlpha(a: Int) {}
    override fun setColorFilter(f: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}
