package com.example.fm1burger

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** The instruments a lane on the Home page can show. */
object Inst {
    const val EMPTY = 0
    const val SAMPLE = 1
    const val DRUM = 2
    const val BASS = 3
    const val SYNTH = 4
    const val VOICE = 5
    const val SONG = 6
    const val AMBIENT = 7
    const val RHYTHM = 8
    const val RIFF = 9
    const val COUNT = 10

    val NAMES = arrayOf("Empty", "Sampler", "Drum", "Bassline", "Analog synth", "Voice", "Song rec", "New Ambient", "Rhythm gtr", "Riff gtr")

    fun color(t: Int): Int = when (t) {
        SAMPLE -> Theme.ACCENT
        DRUM -> Theme.RED
        BASS -> Theme.BLUE
        SYNTH -> Theme.PURPLE
        VOICE -> Theme.PINK
        SONG -> Theme.GREEN
        AMBIENT -> Theme.TEAL
        RHYTHM -> Theme.STEEL
        RIFF -> Theme.LIME
        else -> Theme.FAINT
    }

    /** 4.74: a lane's colour: a Sampler lane takes the colour of its Sam Track (as on the SAMPLE page), the rest their own */
    fun laneColor(t: Int, idx: Int): Int =
        if (t == SAMPLE) Theme.TRACK_COLORS[idx.coerceIn(0, Theme.TRACK_COLORS.size - 1)] else color(t)

    /** How many sources of this kind the engine has (4 sample tracks, 8 drum pads, one of the rest). */
    fun slots(t: Int): Int = when (t) {
        SAMPLE -> Cfg.TRACKS
        DRUM -> Cfg.PADS
        EMPTY -> 0
        else -> 1
    }
}

/** What each of the 17 lanes on the Home page shows. Saved with the project. */
class LaneSetup {
    companion object {
        const val N = 19
    }

    val type = IntArray(N)
    val idx = IntArray(N)

    init {
        reset()
    }

    /** Default: sample 1-4, drum pads 1-8, bass, synth, voice, song recording, New Ambient = 17 lanes. */
    fun reset() {
        var k = 0
        for (i in 0 until Cfg.TRACKS) { type[k] = Inst.SAMPLE; idx[k] = i; k++ }
        for (i in 0 until 8) { type[k] = Inst.DRUM; idx[k] = i; k++ }
        for (t in intArrayOf(Inst.BASS, Inst.SYNTH, Inst.SONG, Inst.AMBIENT, Inst.RHYTHM, Inst.RIFF)) {   // (3.19: no Voice; sampler 5)
            if (k < N) { type[k] = t; idx[k] = 0; k++ }
        }
        while (k < N) { type[k] = Inst.EMPTY; idx[k] = 0; k++ }
    }

    /** Tap on a lane number: the next instrument. A sample / drum lane takes a free slot when there is one. */
    fun cycle(lane: Int) {
        var t = (type[lane] + 1) % Inst.COUNT
        if (t == Inst.VOICE) t = (t + 1) % Inst.COUNT     // (3.19: the Voice page is gone: sampler track 5 records voices)
        type[lane] = t
        val n = Inst.slots(t)
        idx[lane] = 0
        if (n > 1) {
            for (s in 0 until n) {
                val used = (0 until N).any { it != lane && type[it] == t && idx[it] == s }
                if (!used) {
                    idx[lane] = s
                    break
                }
            }
        }
    }

    /** 4.76: the lane shows instrument [t] at once (a long press on its number): a Sampler / Drum lane takes a free slot when there is one. */
    fun set(lane: Int, t: Int) {
        type[lane] = t
        val n = Inst.slots(t)
        idx[lane] = 0
        if (n > 1) {
            for (s in 0 until n) {
                val used = (0 until N).any { it != lane && type[it] == t && idx[it] == s }
                if (!used) {
                    idx[lane] = s
                    break
                }
            }
        }
    }

    fun label(lane: Int): String {
        val t = type[lane]
        return if (t == Inst.DRUM) "Drum ${Cfg.padName(idx[lane])}"
        else if (t == Inst.SAMPLE) "Sam Track ${idx[lane] + 1}"
        else if (Inst.slots(t) > 1) "${Inst.NAMES[t]} ${idx[lane] + 1}" else Inst.NAMES[t]
    }

    fun toJson(): JSONObject {
        val o = JSONObject()
        val ta = JSONArray()
        val ia = JSONArray()
        for (i in 0 until N) {
            ta.put(type[i])
            ia.put(idx[i])
        }
        o.put("type", ta)
        o.put("idx", ia)
        return o
    }

    fun fromJson(o: JSONObject?) {
        if (o == null) return
        val ta = o.optJSONArray("type") ?: return
        val ia = o.optJSONArray("idx")
        for (i in 0 until min(N, ta.length())) {
            val t = ta.optInt(i, 0)
            type[i] = if (t in 0 until Inst.COUNT) t else Inst.EMPTY
            val n = Inst.slots(type[i])
            idx[i] = (ia?.optInt(i, 0) ?: 0).coerceIn(0, max(0, n - 1))
        }
        // 3.19: a Voice lane becomes sampler track 5 (when no lane shows it yet)
        for (i in 0 until N) if (type[i] == Inst.VOICE) {
            val used = (0 until N).any { type[it] == Inst.SAMPLE && idx[it] == Cfg.TRACKS - 1 }
            type[i] = if (used) Inst.EMPTY else Inst.SAMPLE
            idx[i] = Cfg.TRACKS - 1
        }
    }
}

/** 3.83: what Home's C and C ALL do (kept out of HomeScreen so tools/vacuum_check can check it). */
object LaneClear {
    /**
     * 3.83 C: the steps of what lane i plays, off: a Sampler track's steps, a drum pad's steps, the bassline's,
     * the analog synth's grid, New Ambient's steps, a guitar's strums. The sound, its settings, mute and CUE stay;
     * nothing in the library or in Q1-Q6 is touched. False: the lane has no steps to clear (Empty, Song rec).
     */
    fun lane(e: Engine, lanes: LaneSetup, i: Int): Boolean {
        val k = lanes.idx[i]
        when (lanes.type[i]) {
            Inst.SAMPLE -> e.tracks[k].clearSteps()
            Inst.DRUM -> {
                e.pads[k].on.fill(false)
                e.pads[k].lvl.fill(1f)
            }
            Inst.BASS -> e.bass.clear()
            Inst.SYNTH -> e.analogSeq.clear()
            Inst.AMBIENT -> { e.ambient.steps.fill(false); e.ambient.silence() }   // 4.11: FREE (calls by itself) off too
            Inst.RHYTHM, Inst.RIFF -> {
                val g = if (lanes.type[i] == Inst.RHYTHM) e.rhythmGtr else e.riffGtr
                g.art.fill(MetalGuitar.OFF)
                g.fret.fill(0)
                g.audition(MetalGuitar.OFF, 0)
            }
            else -> return false
        }
        return true
    }

    /**
     * 4.10 C: a fresh start. The lane's steps off (as [lane]), its sound taken out of the Sampler track / drum pad,
     * mute off, and the lane itself becomes Empty: tap its number and pick what goes there. The library, the
     * recordings in Q1-Q6, and the instruments' own pages are not touched. False: nothing to clear (Empty, Song rec).
     */
    fun fresh(e: Engine, lanes: LaneSetup, i: Int): Boolean {
        val t = lanes.type[i]
        val k = lanes.idx[i]
        if (!lane(e, lanes, i)) return false
        when (t) {
            Inst.SAMPLE -> { e.setSample(k, "", null); e.tracks[k].freshSound(); e.tracks[k].mute = false }
            Inst.DRUM -> { e.setPad(k, "", null); e.pads[k].mute = false }
        }
        lanes.type[i] = Inst.EMPTY
        lanes.idx[i] = 0
        return true
    }

    /** True when nothing is on the page: no sound on a track or a pad, no step anywhere. */
    fun isBlank(e: Engine): Boolean =
        e.tracks.all { it.data == null && it.steps.none { s -> s.on } } &&
        e.pads.all { it.data == null && it.on.none { x -> x } } &&
        e.bass.on.none { it } && e.analogSeq.grid.all { it == 0 } && e.ambient.steps.none { it } &&
        e.rhythmGtr.art.all { it == MetalGuitar.OFF } && e.riffGtr.art.all { it == MetalGuitar.OFF }

    /**
     * 4.15 NEW: a blank page. Every track and pad loses its steps and its sound, the bassline, the analog synth,
     * New Ambient and the guitars lose their steps, every lane but the Song rec becomes Empty. The library and the
     * song parts Q1-Q6 are not touched.
     */
    fun everything(e: Engine, lanes: LaneSetup) {
        // (no stop / previewStop here: the app's start calls this too, and the title jingle plays then. NEW and RESUME stop first.)
        for (i in 0 until Cfg.TRACKS) {
            e.tracks[i].clearSteps()
            e.setSample(i, "", null)
            e.tracks[i].freshSound()
            e.tracks[i].mute = false
        }
        for (i in 0 until Cfg.PADS) {
            e.pads[i].on.fill(false)
            e.pads[i].lvl.fill(1f)
            e.setPad(i, "", null)
            e.pads[i].mute = false
        }
        e.bass.clear()
        e.analogSeq.clear()
        e.ambient.steps.fill(false)
        e.ambient.silence()
        for (g in listOf(e.rhythmGtr, e.riffGtr)) {
            g.art.fill(MetalGuitar.OFF)
            g.fret.fill(0)
            g.audition(MetalGuitar.OFF, 0)
        }
        for (i in 0 until LaneSetup.N) if (lanes.type[i] != Inst.SONG) { lanes.type[i] = Inst.EMPTY; lanes.idx[i] = 0 }
    }
}

/**
 * Home: one page with all 17 lanes.
 * Left: the lane number (tap again and again to choose the instrument; the color follows it),
 * then the instrument icon (tap it to open that instrument's own page; 3.28: on a Sampler / Drum lane it is the icon
 * of the sound's group, a tap opens the sound picker and a long press opens the instrument's page),
 * then a picture of what the lane holds (waveform or pattern; 3.27: tap a Sampler / Drum lane's to edit its steps,
 * long press to hear it; a finger dragged sideways along it sets the lane's volume), a mute button and
 * (3.40) a CUE button: the lane is silent in the main output and heard in the headphones.
 */
class HomeScreen(private val a: MainActivity) : Screen {

    private val ui = a.ui
    private val e = a.engine
    private val lanes = a.lanes
    private val scroll = ScrollView(a)
    // 4.06: the N / T / bar row stays at the top; only the lanes scroll under it
    override val root = android.widget.FrameLayout(a)
    private val body = LinearLayout(a)
    /** 4.09: the SAMPLE sheet, slid down over the top third of the page */
    val sheet = SampleSheet(a)
    private val content = ui.col()
    private val numBtns = ArrayList<Button>()
    private val icons = ArrayList<InstIconView>()
    private val views = ArrayList<LaneView>()
    private val muteBtns = ArrayList<Button>()
    private val clearBtns = ArrayList<Button>()       // 3.83: C, in front of M
    private val cueBtns = ArrayList<Button>()
    private var lastStep = -2

    private var rowH = 0

    // 4.01: the bar the lanes' cells show (the same bar as the step editors: Pat.view), when the pattern has more than one
    private val barRow = ui.row()
    private val barBtns = ArrayList<Button>()
    private val followBtn: Button
    private val tieBtn: Button
    private val noteBtn: Button
    private var seenPage = -1L
    private lateinit var fxTab: Button
    private lateinit var bankTab: Button
    private val bankPanel = ui.panel()
    private var bankOpen = false
    private var bankSel: java.io.File? = null
    private var bankGen = 0
    private val fxPanel = ui.panel()
    private var fxOpen = false

    /** 4.78: MASTER FX: EQ (LOW MID HIGH), FILTER, ECHO, ROOM, DRIVE and BYP on the whole mix */
    private fun buildFxPanel() {
        val m = e.mfx
        fxPanel.visibility = View.GONE
        fxPanel.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8))
        val head = ui.row()
        head.addView(ui.text("MASTER FX", 14f, Theme.ACCENT, true), ui.w(1f, 0))
        val byp = ui.button("BYP") { }
        byp.minHeight = 0
        byp.minimumHeight = 0
        byp.setOnClickListener {
            m.bypass = !m.bypass
            ui.styleButton(byp, m.bypass, Theme.PINK)
            fxTab.alpha = if (m.bypass) 0.6f else 1f
        }
        ui.styleButton(byp, m.bypass, Theme.PINK)
        head.addView(byp, LinearLayout.LayoutParams(ui.dp(64), ui.dp(34)))
        fxPanel.addView(head, ui.fullWidth(2))
        fun db(n: Int) = if (n > 0) "+$n dB" else "$n dB"
        fun add(name: String, max: Int, v: Int, fmt: (Int) -> String, set: (Int) -> Unit) {
            val sr = ui.slider(name, max, v, fmt) { set(it); m.apply() }
            fxPanel.addView(sr.view, ui.fullWidth(0))
        }
        add("LOW", 24, m.lowDb + 12, { db(it - 12) }) { m.lowDb = it - 12 }
        add("MID", 24, m.midDb + 12, { db(it - 12) }) { m.midDb = it - 12 }
        add("HIGH", 24, m.highDb + 12, { db(it - 12) }) { m.highDb = it - 12 }
        add("FILTER", 200, m.filter + 100, { val f = it - 100; if (f < 0) "LP ${-f}" else if (f > 0) "HP $f" else "off" }) { m.filter = it - 100 }
        add("ECHO", 100, m.echo, { if (it == 0) "off" else "$it%" }) { m.echo = it }
        add("ROOM", 100, m.room, { if (it == 0) "off" else "$it%" }) { m.room = it }
        add("DRIVE", 100, m.drive, { if (it == 0) "off" else "$it%" }) { m.drive = it }
        HomeLook.skin(a, fxPanel)
    }

    private fun slide(p: View, show: Boolean, w: Int) {
        if (show) {
            p.visibility = View.VISIBLE
            p.measure(View.MeasureSpec.makeMeasureSpec(ui.dp(w), View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            p.translationY = -p.measuredHeight.toFloat()
            p.animate().translationY(0f).setDuration(180).start()
        } else {
            p.animate().translationY(-p.height.toFloat()).setDuration(160).withEndAction { p.visibility = View.GONE }.start()
        }
    }

    /** 4.83: the Maker Bank as a panel: a group, a name to hear, then the lane number to put it on */
    private fun buildBankPanel() {
        bankPanel.visibility = View.GONE
        bankPanel.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8))
        bankPanel.addView(ui.text("MAKER BANK", 14f, Theme.ACCENT, true), ui.fullWidth(2))
    }

    private fun fillBankPanel() {
        bankPanel.removeAllViews()
        bankPanel.addView(ui.text("MAKER BANK", 14f, Theme.ACCENT, true), ui.fullWidth(2))
        val all = a.store.list()
        if (all.isEmpty()) {
            bankPanel.addView(ui.text("empty", 12f, Theme.DIM), ui.fullWidth(0))
            return
        }
        val cats = Store.CATS.filter { c -> all.any { a.store.categoryOf(it.name) == c } }
        val chips = ui.row()
        val hs = android.widget.HorizontalScrollView(a)
        hs.isHorizontalScrollBarEnabled = false
        hs.addView(chips)
        bankPanel.addView(hs, ui.fullWidth(2))
        val list = android.widget.ListView(a)
        val shown = ArrayList<java.io.File>()
        val names = ArrayList<String>()
        val adapter = object : android.widget.ArrayAdapter<String>(a, android.R.layout.simple_list_item_1, names) {
            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                val v = super.getView(position, convertView, parent) as android.widget.TextView
                v.textSize = 14f
                val on = shown.getOrNull(position) == bankSel
                v.setTextColor(if (on) Theme.GREEN else Theme.TEXT)
                v.setBackgroundColor(if (on) Theme.alpha(Theme.GREEN, 40) else android.graphics.Color.TRANSPARENT)
                return v
            }
        }
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ ->
            val f = shown.getOrNull(pos) ?: return@setOnItemClickListener
            bankSel = f
            adapter.notifyDataSetChanged()
            val my = ++bankGen
            Thread {
                val d = a.store.loadEngine(f.name)
                a.runOnUiThread { if (my == bankGen && d != null) e.previewPlay(d) }
            }.start()
        }
        val chipBtns = ArrayList<Button>()
        var cur = -1
        fun load(k: Int) {
            cur = k
            shown.clear()
            shown.addAll(if (k < 0) all else a.store.listCat(cats[k]))
            names.clear()
            names.addAll(shown.map { it.nameWithoutExtension })
            adapter.notifyDataSetChanged()
            for ((i, b) in chipBtns.withIndex()) ui.styleButton(b, i - 1 == k, Theme.NEON)
        }
        val labels = listOf("All") + cats
        for ((i, n) in labels.withIndex()) {
            val b = ui.button(n) { load(i - 1) }
            b.textSize = 12f
            b.minHeight = 0
            b.minimumHeight = 0
            chipBtns.add(b)
            chips.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, ui.dp(34)).also { it.setMargins(0, 0, ui.dp(4), 0) })
        }
        bankPanel.addView(list, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(230)))
        // the lanes that take a sound: tap a number and the heard sound goes there
        bankPanel.addView(ui.text("TO TRACK", 12f, Theme.DIM), ui.fullWidth(2))
        val lh = android.widget.HorizontalScrollView(a)
        lh.isHorizontalScrollBarEnabled = false
        val lr = ui.row()
        lh.addView(lr)
        for (i in 0 until LaneSetup.N) {
            val t = lanes.type[i]
            if (t != Inst.SAMPLE && t != Inst.DRUM) continue
            val b = ui.button("${i + 1}") {
                val f = bankSel
                if (f == null || !f.exists()) ui.toast("Tap a name first")
                else {
                    if (lanes.type[i] == Inst.DRUM) a.assignPad(lanes.idx[i], f) else a.assignTrack(lanes.idx[i], f, fresh = true)
                    ui.toast("Track ${i + 1}: ${f.nameWithoutExtension}")
                }
            }
            b.textSize = 14f
            b.minHeight = 0
            b.minimumHeight = 0
            lr.addView(b, LinearLayout.LayoutParams(ui.dp(46), ui.dp(40)).also { it.setMargins(0, ui.dp(2), ui.dp(4), 0) })
        }
        if (lr.childCount == 0) lr.addView(ui.text("no Sampler / Drum lane (hold a lane number)", 12f, Theme.DIM))
        bankPanel.addView(lh, ui.fullWidth(0))
        load(-1)
    }

    private fun toggleBankPanel() {
        if (!bankOpen) {
            if (fxOpen) toggleFxPanel()
            fillBankPanel()
        } else {
            bankGen++
            e.previewStop()
        }
        bankOpen = !bankOpen
        ui.styleButton(bankTab, bankOpen, Theme.ACCENT)
        slide(bankPanel, bankOpen, 330)
    }

    private fun toggleFxPanel() {
        if (!fxOpen && bankOpen) toggleBankPanel()
        fxOpen = !fxOpen
        ui.styleButton(fxTab, fxOpen, Theme.ACCENT)
        if (fxOpen) {
            fxPanel.visibility = View.VISIBLE
            fxPanel.measure(View.MeasureSpec.makeMeasureSpec(ui.dp(300), View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            fxPanel.translationY = -fxPanel.measuredHeight.toFloat()
            fxPanel.animate().translationY(0f).setDuration(180).start()
        } else {
            fxPanel.animate().translationY(-fxPanel.height.toFloat()).setDuration(160).withEndAction { fxPanel.visibility = View.GONE }.start()
        }
    }

    init {
        // 3.23: the name, the version, the hint and Reset lanes are in the page bar's row (MainActivity); the lanes
        // take the room, as tall as the screen lets them (48 dp at least)
        content.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8))
        body.orientation = LinearLayout.VERTICAL
        scroll.addView(content)
        val list = ui.col()
        list.background = ui.chamfer(android.graphics.Color.TRANSPARENT, 12, Theme.alpha(Theme.NEON, 90), 1)   // 4.52: the picture shows through
        list.setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6))
        // 4.02 T: with T on, dragging along a placed Analog synth step ties it on (a longer note)
        // 4.04 N: with N on, a tap on a lane opens its note page (Sampler / Drum: the step editor with the piano keys;
        // Bassline / Analog synth: the synth page); with N off a tap places a step
        noteBtn = ui.button("N") {
            LaneView.noteMode = !LaneView.noteMode
            if (LaneView.noteMode) LaneView.tie = false
            paintBars()
            if (LaneView.noteMode) ui.toast("N: tap a track to open its notes")
        }
        noteBtn.textSize = 13f
        noteBtn.typeface = HomeLook.orbitron(a, true)
        noteBtn.minHeight = 0
        noteBtn.minimumHeight = 0
        noteBtn.setPadding(0, 0, 0, 0)
        barRow.addView(noteBtn, LinearLayout.LayoutParams(ui.dp(44), ui.dp(32)).also { it.marginEnd = ui.dp(6) })
        tieBtn = ui.button("T") {
            LaneView.tie = !LaneView.tie
            if (LaneView.tie) LaneView.noteMode = false
            paintBars()
            if (LaneView.tie) ui.toast("T: drag along a placed synth step")
        }
        tieBtn.textSize = 13f
        tieBtn.typeface = HomeLook.orbitron(a, true)
        tieBtn.minHeight = 0
        tieBtn.minimumHeight = 0
        tieBtn.setPadding(0, 0, 0, 0)
        barRow.addView(tieBtn, LinearLayout.LayoutParams(ui.dp(44), ui.dp(32)).also { it.marginEnd = ui.dp(10) })
        for (k in 0 until Pat.MAX_BARS) {
            val b = ui.button("${k + 1}") {
                Pat.view = k
                Pat.follow = false
                seenPage = -1L
                paintBars()
                for (v in views) v.invalidate()
            }
            b.textSize = 12f
            b.typeface = HomeLook.orbitron(a, true)
            b.minHeight = 0
            b.minimumHeight = 0
            b.setPadding(0, 0, 0, 0)
            barBtns.add(b)
            barRow.addView(b, LinearLayout.LayoutParams(ui.dp(40), ui.dp(32)).also { it.marginEnd = ui.dp(4) })
        }
        followBtn = ui.button("Follow") {
            Pat.follow = !Pat.follow
            seenPage = -1L
            paintBars()
        }
        followBtn.textSize = 12f
        followBtn.typeface = HomeLook.orbitron(a, false)
        followBtn.minHeight = 0
        followBtn.minimumHeight = 0
        barRow.addView(followBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, ui.dp(32)).also { it.marginStart = ui.dp(6) })
        // 4.59: a button on Home that opens the MPC page
        val mpcBtn = ui.button("MPC") { a.showTab(MainActivity.TAB_MPC) }
        val mpcCol = android.graphics.Color.parseColor("#FF3D8B")          // 4.65: big, colored, easy to find
        mpcBtn.background = ui.touchBg(ui.chamfer(mpcCol, 8), 12, 8)
        mpcBtn.setTextColor(Theme.onColor(mpcCol))
        mpcBtn.textSize = 20f
        mpcBtn.typeface = HomeLook.orbitron(a, true)
        mpcBtn.minHeight = 0
        mpcBtn.minimumHeight = 0
        mpcBtn.setPadding(0, 0, 0, 0)
        barRow.addView(mpcBtn, LinearLayout.LayoutParams(ui.dp(96), ui.dp(44)).also { it.marginStart = ui.dp(12) })
        // 4.78: the FX tab in the top right; its panel slides down over the lanes' right side
        barRow.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
        fxTab = ui.button("FX") { toggleFxPanel() }
        fxTab.minHeight = 0
        fxTab.minimumHeight = 0
        fxTab.textSize = 15f
        fxTab.typeface = HomeLook.orbitron(a, true)
        barRow.addView(fxTab, LinearLayout.LayoutParams(ui.dp(64), ui.dp(36)).also { it.marginEnd = ui.dp(14) })
        // 4.83: BANK slides down the same way: hear the Maker Bank's sounds and put one on a lane, Home stays behind it
        bankTab = ui.button("BANK") { toggleBankPanel() }
        bankTab.minHeight = 0
        bankTab.minimumHeight = 0
        bankTab.textSize = 15f
        bankTab.typeface = HomeLook.orbitron(a, true)
        barRow.addView(bankTab, LinearLayout.LayoutParams(ui.dp(76), ui.dp(36)).also { it.marginEnd = ui.dp(8); it.setMargins(0, 0, ui.dp(8), 0) })
        barRow.setPadding(ui.dp(4), 0, 0, ui.dp(6))
        barRow.setPadding(ui.dp(14), ui.dp(6), 0, ui.dp(4))
        body.addView(barRow, ui.fullWidth(0))
        body.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(body, android.widget.FrameLayout.LayoutParams(-1, -1))
        root.addView(sheet.view, android.widget.FrameLayout.LayoutParams(-1, ui.dp(200), android.view.Gravity.TOP).also {
            it.setMargins(ui.dp(10), ui.dp(6), ui.dp(10), 0)
        })
        buildFxPanel()
        buildBankPanel()
        root.addView(bankPanel, android.widget.FrameLayout.LayoutParams(ui.dp(330), android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
            android.view.Gravity.TOP or android.view.Gravity.END).also { it.topMargin = ui.dp(56); it.marginEnd = ui.dp(12) })
        root.addView(fxPanel, android.widget.FrameLayout.LayoutParams(ui.dp(300), android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
            android.view.Gravity.TOP or android.view.Gravity.END).also { it.topMargin = ui.dp(56); it.marginEnd = ui.dp(12) })
        sheet.onClose = { closeSheet() }
        root.addOnLayoutChangeListener { _, _, t, _, b, _, _, _, _ ->
            val h = ((b - t) / 3).coerceAtLeast(ui.dp(170))
            val lp = sheet.view.layoutParams
            if (lp.height != h) { lp.height = h; sheet.view.layoutParams = lp }
        }
        for (i in 0 until LaneSetup.N) list.addView(buildLane(i))
        content.addView(list, ui.fullWidth(0))
        paintBars()
        scroll.viewTreeObserver.addOnGlobalLayoutListener { fitLanes() }
    }

    /** The lanes' height: the page's height shared out (48 .. 110 dp a lane), the buttons in proportion. */
    private fun fitLanes() {
        val h = scroll.height
        if (h <= 0) return
        val free = h - ui.dp(8 + 8 + 12) - LaneSetup.N * ui.dp(4)
        val want = (free / LaneSetup.N).coerceIn(ui.dp(48), ui.dp(110))
        if (want == rowH) return
        rowH = want
        for (i in numBtns.indices) {
            fun size(v: View, w: Int) {
                val lp = v.layoutParams
                lp.height = want
                if (w > 0) lp.width = w
                v.layoutParams = lp
            }
            size(numBtns[i], want * 40 / 48)
            size(icons[i], want)
            size(views[i], 0)
            size(clearBtns[i], want * 38 / 48)
            clearBtns[i].textSize = 14f * want / ui.dp(48)
            size(muteBtns[i], want * 38 / 48)
            numBtns[i].textSize = 14f * want / ui.dp(48)
            muteBtns[i].textSize = 14f * want / ui.dp(48)
            size(cueBtns[i], want * 38 / 48)
            cueBtns[i].textSize = 13f * want / ui.dp(48)
        }
    }

    private fun buildLane(i: Int): View {
        val row = ui.row()
        row.setPadding(0, ui.dp(2), 0, ui.dp(2))

        val num = Button(a)
        num.text = "${i + 1}"
        num.textSize = 14f
        num.typeface = HomeLook.orbitron(a, true)      // 4.52
        num.isAllCaps = false
        num.minWidth = 0
        num.minimumWidth = 0
        num.minHeight = 0
        num.minimumHeight = 0
        num.stateListAnimator = null
        num.setPadding(0, 0, 0, 0)
        num.gravity = Gravity.CENTER
        num.setOnClickListener {
            lanes.cycle(i)
            paintLane(i)
            ui.toast("Track ${i + 1}: ${lanes.label(i)}")
        }
        // 4.76: long press on the number: all the instruments in one box, pick one (no more tapping round)
        num.setOnLongClickListener { pickInstrument(i); true }
        row.addView(num, LinearLayout.LayoutParams(ui.dp(40), ui.dp(48)).also { it.marginEnd = ui.dp(5) })

        val icon = InstIconView(a)
        // 3.28: the icon of a Sampler / Drum lane manages its sound (tap: the sound picker); long press: the old tap
        icon.setOnClickListener {
            if (lanes.type[i] == Inst.SAMPLE || lanes.type[i] == Inst.DRUM) SoundPicker(a, i).show() else openLane(i)
        }
        icon.setOnLongClickListener { openLane(i); true }
        row.addView(icon, LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)).also { it.marginEnd = ui.dp(5) })

        val lv = LaneView(a, e, lanes, i)
        // 3.27: a tap on a Sampler / Drum lane's picture opens its steps (the FM-1 way); long press: hear it
        lv.setOnClickListener {
            if (lanes.type[i] == Inst.SAMPLE || lanes.type[i] == Inst.DRUM) StepEditor(a, i).show()
            else if (LaneView.noteMode) openLane(i)       // 4.04 N: the page where this instrument's notes are made
            else hearLane(i)
        }
        lv.setOnLongClickListener { if (!lv.longPressCell()) hearLane(i); true }
        row.addView(lv, LinearLayout.LayoutParams(0, ui.dp(48), 1f))

        // 3.83 C: this lane's steps off (asks first); its sound and settings stay
        val cl = ui.button("C") { confirmClear(i) }
        cl.minHeight = 0
        cl.minimumHeight = 0
        cl.setPadding(0, 0, 0, 0)
        cl.contentDescription = "Clear track"
        row.addView(cl, LinearLayout.LayoutParams(ui.dp(38), ui.dp(48)).also { it.marginStart = ui.dp(5) })
        clearBtns.add(cl)

        val m = ui.button("M") { toggleMute(i) }
        m.minHeight = 0
        m.minimumHeight = 0
        m.setPadding(0, 0, 0, 0)
        row.addView(m, LinearLayout.LayoutParams(ui.dp(38), ui.dp(48)).also { it.marginStart = ui.dp(4) })

        // 3.40 CUE: this lane to the headphones only
        val c = ui.button("\uD83C\uDFA7") { toggleCue(i) }
        c.minHeight = 0
        c.minimumHeight = 0
        c.setPadding(0, 0, 0, 0)
        c.contentDescription = "CUE"
        row.addView(c, LinearLayout.LayoutParams(ui.dp(38), ui.dp(48)).also { it.marginStart = ui.dp(4) })
        cueBtns.add(c)

        numBtns.add(num)
        icons.add(icon)
        views.add(lv)
        muteBtns.add(m)
        return row
    }

    // ---------------- actions ----------------

    /** 4.76: a box with every instrument of the Home page (its icon and name): one tap puts it on lane [i]. */
    private fun pickInstrument(i: Int) {
        val box = ui.col()
        box.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12))
        val types = (0 until Inst.COUNT).filter { it != Inst.VOICE }
        var dlg: android.app.AlertDialog? = null
        var r: LinearLayout? = null
        for ((n, t) in types.withIndex()) {
            if (n % 3 == 0) {
                r = ui.row()
                box.addView(r, ui.fullWidth(4))
            }
            val cell = ui.col()
            cell.gravity = Gravity.CENTER_HORIZONTAL
            val ic = InstIconView(a)
            ic.kind = t
            cell.addView(ic, LinearLayout.LayoutParams(ui.dp(56), ui.dp(56)))
            val nm = ui.text(Inst.NAMES[t], 12f, if (t == lanes.type[i]) Theme.TEXT else Theme.DIM, t == lanes.type[i])
            nm.gravity = Gravity.CENTER
            cell.addView(nm, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            cell.setOnClickListener {
                lanes.set(i, t)
                refresh()
                ui.toast("Track ${i + 1}: ${lanes.label(i)}")
                dlg?.dismiss()
            }
            r!!.addView(cell, ui.w(1f, 4))
        }
        dlg = android.app.AlertDialog.Builder(a)
            .setTitle("Track ${i + 1}")
            .setView(android.widget.ScrollView(a).also { it.addView(box) })
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Tap on the icon (long press on a Sampler / Drum lane): jump to the page where this instrument is made. */
    private fun openLane(i: Int) {
        val k = lanes.idx[i]
        when (lanes.type[i]) {
            Inst.SAMPLE -> {
                a.sel = k
                a.showTab(MainActivity.TAB_TRACKS)
            }
            Inst.DRUM -> a.showTab(MainActivity.TAB_PADS)
            Inst.BASS -> a.openSynth(0)
            Inst.SYNTH -> a.openSynth(1)
            Inst.VOICE -> a.showTab(MainActivity.TAB_TRACKS)
            Inst.SONG -> a.showTab(MainActivity.TAB_SONG)
            Inst.AMBIENT -> a.showTab(MainActivity.TAB_AMBIENT)
            Inst.RHYTHM -> a.openGuitar(0)
            Inst.RIFF -> a.openGuitar(1)
            else -> ui.toast("This track is empty. Tap the number ${i + 1} to choose an instrument.")
        }
    }

    /** Tap on the picture: play the sound of this lane once (samples and drums). */
    private fun hearLane(i: Int) {
        val k = lanes.idx[i]
        when (lanes.type[i]) {
            Inst.SAMPLE -> {
                if (e.tracks[k].data == null) ui.toast("Sample ${k + 1} is empty. Tap the icon to load or record one.")
                else e.audition(k)
            }
            Inst.DRUM -> {
                if (e.pads[k].data == null) ui.toast("Drum pad ${Cfg.padName(k)} has no sound. Tap the icon to choose one.")
                else e.padHit(k, 1f)
            }
            Inst.AMBIENT -> e.ambient.callReq = true
            Inst.RHYTHM -> e.rhythmGtr.audition(MetalGuitar.CHUG, 0)
            Inst.RIFF -> e.riffGtr.audition(MetalGuitar.OPEN, 12)
            Inst.EMPTY -> ui.toast("Tap the number ${i + 1} to choose an instrument")
            else -> openLane(i)
        }
    }

    private fun isMuted(i: Int): Boolean {
        val k = lanes.idx[i]
        return when (lanes.type[i]) {
            Inst.SAMPLE -> e.tracks[k].mute
            Inst.DRUM -> e.pads[k].mute
            Inst.BASS -> e.bass.mute
            Inst.SYNTH -> e.analog.mute
            Inst.VOICE -> e.vocal.mute
            Inst.SONG -> e.bank.clipMute
            Inst.AMBIENT -> e.ambient.mute
            Inst.RHYTHM -> e.rhythmGtr.mute
            Inst.RIFF -> e.riffGtr.mute
            else -> false
        }
    }

    /**
     * 3.34 TAKE ALL: how many lanes are in use now: not muted, and with something to play (a step that is on; a
     * Sampler track that loops its sound). The Song rec lane is not counted: a part's recording stays in its part.
     */
    fun lanesInUse(): Int {
        var n = 0
        for (i in 0 until LaneSetup.N) {
            if (isMuted(i)) continue
            val k = lanes.idx[i]
            val on = when (lanes.type[i]) {
                Inst.SAMPLE -> e.tracks[k].data != null && (e.tracks[k].loop || e.tracks[k].steps.any { it.on })
                Inst.DRUM -> e.pads[k].data != null && e.pads[k].on.any { it }
                Inst.BASS -> e.bass.on.any { it }
                Inst.SYNTH -> e.analogSeq.enabled && e.analogSeq.grid.any { it > 0 }
                Inst.AMBIENT -> e.ambient.steps.any { it }
                Inst.RHYTHM -> e.rhythmGtr.art.any { it == MetalGuitar.CHUG || it == MetalGuitar.OPEN }
                Inst.RIFF -> e.riffGtr.art.any { it == MetalGuitar.CHUG || it == MetalGuitar.OPEN }
                else -> false
            }
            if (on) n++
        }
        return n
    }

    /** 3.40: the engine's CUE source of lane i (Engine.CUE_*), or -1. */
    private fun cueIdx(i: Int): Int {
        val k = lanes.idx[i]
        return when (lanes.type[i]) {
            Inst.SAMPLE -> k
            Inst.DRUM -> Engine.CUE_PAD + k
            Inst.BASS -> Engine.CUE_BASS
            Inst.SYNTH -> Engine.CUE_SYNTH
            Inst.VOICE -> Engine.CUE_VOICE
            Inst.SONG -> Engine.CUE_SONG
            Inst.AMBIENT -> Engine.CUE_AMBIENT
            Inst.RHYTHM -> Engine.CUE_RHYTHM
            Inst.RIFF -> Engine.CUE_RIFF
            else -> -1
        }
    }

    private fun toggleCue(i: Int) {
        val c = cueIdx(i)
        if (c < 0) return
        val was = e.cueAny
        e.setCue(c, !e.isCue(c))
        if (!was && e.cueAny) ui.toast("CUE: this track plays in the headphones only (Mixer: Output)")
        refresh()
    }

    fun clearLane(i: Int): Boolean = LaneClear.fresh(e, lanes, i)

    private fun confirmClear(i: Int) {
        if (lanes.type[i] == Inst.EMPTY || lanes.type[i] == Inst.SONG || lanes.type[i] == Inst.VOICE) return
        android.app.AlertDialog.Builder(a)
            .setTitle("Clear track ${i + 1}?")
            .setMessage("${lanes.label(i)}: steps off, sound out, track Empty. Tap its number to pick again.")
            .setPositiveButton("Clear") { _, _ ->
                clearLane(i)
                refresh()
                ui.toast("Track ${i + 1} cleared")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** 3.83 C ALL (Home's bar): C on every lane, asked once. */
    fun confirmClearAll() {
        android.app.AlertDialog.Builder(a)
            .setTitle("Clear all tracks?")
            .setMessage("Every track: steps off, sound out, track Empty. Tap a number to pick again. " +
                "The library and the recordings in Q1–Q6 are not touched.")
            .setPositiveButton("Clear all") { _, _ ->
                for (i in 0 until LaneSetup.N) clearLane(i)
                refresh()
                ui.toast("All tracks cleared")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun toggleMute(i: Int) {
        val k = lanes.idx[i]
        val m = !isMuted(i)
        when (lanes.type[i]) {
            Inst.SAMPLE -> e.tracks[k].mute = m
            Inst.DRUM -> e.pads[k].mute = m
            Inst.BASS -> e.bass.mute = m
            Inst.SYNTH -> e.analog.mute = m
            Inst.VOICE -> e.vocal.mute = m
            Inst.SONG -> e.bank.clipMute = m
            Inst.AMBIENT -> e.ambient.mute = m
            Inst.RHYTHM -> e.rhythmGtr.mute = m
            Inst.RIFF -> e.riffGtr.mute = m
            else -> return
        }
        // several lanes can show the same instrument: repaint them all
        refresh()
    }

    // ---------------- drawing ----------------

    private fun paintLane(i: Int) {
        val t = lanes.type[i]
        val col = Inst.laneColor(t, lanes.idx[i])
        val num = numBtns[i]
        if (t == Inst.EMPTY) {
            num.background = ui.touchBg(ui.chamfer(Theme.PANEL2, 8, Theme.LINE, 1), 12, 8)
            num.setTextColor(Theme.DIM)
        } else {
            num.background = ui.touchBg(ui.chamfer(col, 8), 12, 8)
            num.setTextColor(Theme.onColor(col))
        }
        icons[i].kind = t
        // a Sampler / Drum lane that holds a sound shows the icon of that sound's group
        val snd = laneSound(i)
        icons[i].group = if (snd.isEmpty()) null else SoundIcons.groupOf(a, a.store, snd)
        // (3.83: no C on an empty lane, nor on Song rec: its recordings live in Q1-Q6)
        clearBtns[i].visibility = if (t == Inst.EMPTY || t == Inst.SONG || t == Inst.VOICE) View.INVISIBLE else View.VISIBLE
        val m = muteBtns[i]
        m.visibility = if (t == Inst.EMPTY) View.INVISIBLE else View.VISIBLE
        ui.styleButton(m, isMuted(i), Theme.RED)
        val cb = cueBtns[i]
        cb.visibility = if (t == Inst.EMPTY) View.INVISIBLE else View.VISIBLE
        ui.styleButton(cb, e.isCue(cueIdx(i)), Theme.BLUE)
        views[i].muted = isMuted(i)
        views[i].changed()
    }

    /** the file name of the sound a Sampler / Drum track holds ("" for an empty track and for the other instruments) */
    private fun laneSound(i: Int): String = when (lanes.type[i]) {
        Inst.SAMPLE -> e.tracks[lanes.idx[i]].sampleName
        Inst.DRUM -> e.pads[lanes.idx[i]].name
        else -> ""
    }

    fun refresh() {
        for (i in 0 until LaneSetup.N) paintLane(i)
    }

    /** the bar buttons: only when the pattern has more than one bar */
    private fun paintBars() {
        val bars = Pat.bars()
        val vb = Pat.viewBar()
        for (k in barBtns.indices) {
            barBtns[k].visibility = if (k < bars && bars > 1) View.VISIBLE else View.GONE
            ui.styleButton(barBtns[k], k == vb, Theme.TEAL)
        }
        followBtn.visibility = if (bars > 1) View.VISIBLE else View.GONE
        ui.styleButton(followBtn, Pat.follow, Theme.TEAL)
        ui.styleButton(tieBtn, LaneView.tie, Theme.ACCENT)
        ui.styleButton(noteBtn, LaneView.noteMode, Theme.BLUE)
    }

    /** 4.01 COPY \u2192 Q2: everything on Home goes into Q2 of the song (asks first) */
    fun confirmCopyToQ2() {
        val b = e.bank
        if (!b.loose && b.cur == 1) {
            ui.toast("Home is Q2 already")
            return
        }
        android.app.AlertDialog.Builder(a)
            .setTitle("Copy Home to Q2")
            .setMessage(if (b.parts[1].used) "Q2 will be replaced." else "Q2 is empty.")
            .setPositiveButton("Copy") { _, _ ->
                b.keep()
                b.parts[1].copyFrom(if (b.loose) b.work else b.parts[b.cur])
                ui.toast("Home copied to Q2")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** 4.09: the SAMPLE button on Home: slide the sheet down (or back up) */
    fun toggleSheet() { if (sheet.isOpen) closeSheet() else openSheet() }

    private fun openSheet() {
        sheet.paint()
        sheet.view.visibility = View.VISIBLE
        sheet.view.translationY = -sheet.view.height.toFloat().coerceAtLeast(ui.dp(200).toFloat())
        sheet.view.animate().translationY(0f).setDuration(180).start()
        body.animate().alpha(0.6f).setDuration(180).start()
        a.refreshSampleButton()
    }

    private fun closeSheet() {
        body.animate().alpha(1f).setDuration(160).start()
        sheet.view.animate().translationY(-sheet.view.height.toFloat()).setDuration(160).withEndAction {
            sheet.view.visibility = View.GONE
        }.start()
        a.refreshSampleButton()
    }

    override fun onShow() {
        seenPage = -1L
        paintBars()
        refresh()
    }

    // what onTick last saw of each lane (no string is built each tick)
    private val seenMute = BooleanArray(LaneSetup.N)
    private val seenCue = BooleanArray(LaneSetup.N)
    private val seenSound = arrayOfNulls<String>(LaneSetup.N)
    private val seenVol = FloatArray(LaneSetup.N) { -1f }

    override fun onTick() {
        sheet.tick()
        // a mute changed on another page (Mixer, Synth, Pads...): show it here too
        // (3.28: or a lane got another sound: its icon follows)
        var changed = false
        for (i in 0 until LaneSetup.N) {
            val m = isMuted(i)
            val n = laneSound(i)
            val cu = e.isCue(cueIdx(i))
            if (m != seenMute[i] || n != seenSound[i] || cu != seenCue[i]) {
                seenCue[i] = cu
                seenMute[i] = m
                seenSound[i] = n
                changed = true
            }
        }
        if (changed) refresh()
        // the bar the cells show follows the playing bar (Follow), or the one that was picked
        if (Pat.follow && e.playing && !e.paused && e.curStep >= 0) {
            val vb = e.curStep / Pat.slot()
            if (vb != Pat.view) Pat.view = vb
        }
        val page = Pat.len * 100000L + Pat.viewBar() * 1000L + Pat.meter * 10L + (if (Pat.follow) 1L else 0L)
        if (page != seenPage) {
            seenPage = page
            paintBars()
            for (v in views) v.invalidate()
        }
        val step = if (e.playing) e.curStep else -1
        val stepChanged = step != lastStep
        lastStep = step
        for (i in 0 until LaneSetup.N) {
            val v = views[i]
            // moving things: the play line, a playing sample, the live voice
            val live = when (lanes.type[i]) {
                Inst.SAMPLE -> e.tracks[lanes.idx[i]].playing
                Inst.VOICE -> e.vocal.on
                Inst.SONG -> e.playing
                Inst.AMBIENT -> e.ambient.active()
                Inst.RHYTHM -> e.rhythmGtr.ringing()
                Inst.RIFF -> e.riffGtr.ringing()
                else -> false
            }
            // the volume overlay follows a change made elsewhere (the Mixer page, an automation...)
            val vol = v.laneVolume()
            val volChanged = vol != seenVol[i]
            seenVol[i] = vol
            if (stepChanged || live || volChanged) v.invalidate()
        }
    }
}

/** A small drawn picture of an instrument, on a dark rounded tile. */
class InstIconView(ctx: Context) : View(ctx) {

    var kind = Inst.EMPTY
        set(v) {
            field = v
            invalidate()
        }

    /** a sound group (SoundIcons) to draw instead of the instrument, in the instrument's colour; null: the instrument */
    var group: String? = null
        set(v) {
            if (field != v) {
                field = v
                invalidate()
            }
        }

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private val path = Path()
    private val dash = DashPathEffect(floatArrayOf(6f, 6f), 0f)

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val d = resources.displayMetrics.density
        val col = Inst.color(kind)
        // tile
        p.style = Paint.Style.FILL
        p.color = if (kind == Inst.EMPTY) Theme.PANEL2 else Theme.alpha(col, 40)
        r.set(0f, 0f, w, h)
        c.drawRoundRect(r, 12 * d, 12 * d, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1 * d
        p.color = if (kind == Inst.EMPTY) Theme.LINE else Theme.alpha(col, 150)
        c.drawRoundRect(r.apply { inset(0.5f * d, 0.5f * d) }, 12 * d, 12 * d, p)

        val cx = w / 2f
        val cy = h / 2f
        val s = min(w, h) * 0.30f   // half size of the drawing
        p.color = col
        p.strokeWidth = 2.2f * d
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        p.pathEffect = null
        val g = group
        if (g != null && (kind == Inst.SAMPLE || kind == Inst.DRUM)) {
            SoundIcons.draw(c, g, cx, cy, s, d, col, p, r, path)
            return
        }
        when (kind) {
            Inst.SAMPLE -> {
                // a waveform
                p.style = Paint.Style.STROKE
                val hs = floatArrayOf(0.3f, 0.7f, 1f, 0.5f, 0.85f, 0.4f, 0.2f)
                for (k in hs.indices) {
                    val x = cx - s + k * (2 * s / (hs.size - 1))
                    c.drawLine(x, cy - s * hs[k], x, cy + s * hs[k], p)
                }
            }
            Inst.DRUM -> {
                // a drum with two sticks
                p.style = Paint.Style.STROKE
                r.set(cx - s, cy - s * 0.25f, cx + s, cy + s * 0.25f)
                c.drawOval(r, p)
                c.drawLine(cx - s, cy, cx - s, cy + s * 0.7f, p)
                c.drawLine(cx + s, cy, cx + s, cy + s * 0.7f, p)
                r.set(cx - s, cy + s * 0.45f, cx + s, cy + s * 0.95f)
                c.drawArc(r, 0f, 180f, false, p)
                c.drawLine(cx - s * 0.2f, cy - s * 0.1f, cx - s * 0.9f, cy - s * 0.95f, p)
                c.drawLine(cx + s * 0.2f, cy - s * 0.1f, cx + s * 0.9f, cy - s * 0.95f, p)
            }
            Inst.BASS -> {
                // a bass guitar: body, neck, head
                p.style = Paint.Style.FILL
                c.drawCircle(cx - s * 0.35f, cy + s * 0.45f, s * 0.42f, p)
                c.drawCircle(cx - s * 0.05f, cy + s * 0.15f, s * 0.32f, p)
                p.style = Paint.Style.STROKE
                p.strokeWidth = 3f * d
                c.drawLine(cx - s * 0.1f, cy + s * 0.1f, cx + s * 0.8f, cy - s * 0.8f, p)
                p.strokeWidth = 5f * d
                c.drawLine(cx + s * 0.75f, cy - s * 0.75f, cx + s * 0.95f, cy - s * 0.95f, p)
                p.color = Theme.PANEL
                p.style = Paint.Style.FILL
                c.drawCircle(cx - s * 0.3f, cy + s * 0.4f, s * 0.11f, p)
            }
            Inst.SYNTH -> {
                // a keyboard: white keys with black keys on top
                p.style = Paint.Style.STROKE
                r.set(cx - s, cy - s * 0.65f, cx + s, cy + s * 0.65f)
                c.drawRoundRect(r, 3 * d, 3 * d, p)
                val kw = 2 * s / 5
                p.strokeWidth = 1.4f * d
                for (k in 1 until 5) c.drawLine(cx - s + k * kw, cy - s * 0.65f, cx - s + k * kw, cy + s * 0.65f, p)
                p.style = Paint.Style.FILL
                for (k in intArrayOf(1, 2, 4)) {
                    r.set(cx - s + k * kw - kw * 0.3f, cy - s * 0.65f, cx - s + k * kw + kw * 0.3f, cy + s * 0.1f)
                    c.drawRect(r, p)
                }
            }
            Inst.VOICE -> {
                // a microphone
                p.style = Paint.Style.FILL
                r.set(cx - s * 0.38f, cy - s, cx + s * 0.38f, cy + s * 0.25f)
                c.drawRoundRect(r, s * 0.38f, s * 0.38f, p)
                p.style = Paint.Style.STROKE
                r.set(cx - s * 0.65f, cy - s * 0.55f, cx + s * 0.65f, cy + s * 0.5f)
                c.drawArc(r, 20f, 140f, false, p)
                c.drawLine(cx, cy + s * 0.5f, cx, cy + s * 0.9f, p)
                c.drawLine(cx - s * 0.4f, cy + s * 0.9f, cx + s * 0.4f, cy + s * 0.9f, p)
            }
            Inst.SONG -> {
                // a cassette tape
                p.style = Paint.Style.STROKE
                r.set(cx - s, cy - s * 0.65f, cx + s, cy + s * 0.65f)
                c.drawRoundRect(r, 4 * d, 4 * d, p)
                c.drawCircle(cx - s * 0.42f, cy - s * 0.05f, s * 0.2f, p)
                c.drawCircle(cx + s * 0.42f, cy - s * 0.05f, s * 0.2f, p)
                path.reset()
                path.moveTo(cx - s * 0.55f, cy + s * 0.65f)
                path.lineTo(cx - s * 0.4f, cy + s * 0.38f)
                path.lineTo(cx + s * 0.4f, cy + s * 0.38f)
                path.lineTo(cx + s * 0.55f, cy + s * 0.65f)
                c.drawPath(path, p)
            }
            Inst.RHYTHM, Inst.RIFF -> {
                // a pointy metal guitar: V body, long neck, headstock
                p.style = Paint.Style.FILL
                path.reset()
                path.moveTo(cx - s * 0.95f, cy + s * 0.15f)
                path.lineTo(cx - s * 0.1f, cy + s * 0.95f)
                path.lineTo(cx - s * 0.05f, cy + s * 0.35f)
                path.lineTo(cx + s * 0.15f, cy + s * 0.15f)
                path.lineTo(cx - s * 0.35f, cy + s * 0.05f)
                path.close()
                c.drawPath(path, p)
                p.style = Paint.Style.STROKE
                p.strokeWidth = 3f * d
                c.drawLine(cx - s * 0.2f, cy + s * 0.4f, cx + s * 0.75f, cy - s * 0.55f, p)
                p.strokeWidth = 5f * d
                c.drawLine(cx + s * 0.7f, cy - s * 0.5f, cx + s * 0.95f, cy - s * 0.85f, p)
                if (kind == Inst.RIFF) {
                    // a lightning bolt for the lead
                    p.strokeWidth = 1.8f * d
                    c.drawLine(cx + s * 0.35f, cy + s * 0.25f, cx + s * 0.6f, cy + s * 0.5f, p)
                    c.drawLine(cx + s * 0.6f, cy + s * 0.5f, cx + s * 0.45f, cy + s * 0.55f, p)
                    c.drawLine(cx + s * 0.45f, cy + s * 0.55f, cx + s * 0.75f, cy + s * 0.85f, p)
                }
            }
            Inst.AMBIENT -> {
                // a little sky whale: body, tail, eye, and a sparkle
                p.style = Paint.Style.FILL
                r.set(cx - s * 0.95f, cy - s * 0.45f, cx + s * 0.45f, cy + s * 0.5f)
                c.drawOval(r, p)
                path.reset()
                path.moveTo(cx + s * 0.3f, cy)
                path.lineTo(cx + s, cy - s * 0.45f)
                path.lineTo(cx + s * 0.85f, cy + s * 0.05f)
                path.lineTo(cx + s, cy + s * 0.45f)
                path.close()
                c.drawPath(path, p)
                p.color = Theme.PANEL
                c.drawCircle(cx - s * 0.5f, cy - s * 0.08f, s * 0.1f, p)
                p.color = col
                p.style = Paint.Style.STROKE
                p.strokeWidth = 1.6f * d
                c.drawLine(cx - s * 0.2f, cy - s * 0.95f, cx - s * 0.2f, cy - s * 0.6f, p)
                c.drawLine(cx - s * 0.37f, cy - s * 0.78f, cx - s * 0.03f, cy - s * 0.78f, p)
            }
            else -> {
                // empty: a dashed plus
                p.style = Paint.Style.STROKE
                p.color = Theme.DIM
                p.pathEffect = dash
                c.drawLine(cx - s * 0.6f, cy, cx + s * 0.6f, cy, p)
                c.drawLine(cx, cy - s * 0.6f, cx, cy + s * 0.6f, p)
                p.pathEffect = null
            }
        }
    }
}

/**
 * The picture of one lane: the waveform of a sample / drum sound / recording,
 * the note pattern of the bass and synth, the live mic for the voice.
 * A light column shows the step that is playing.
 * A thin overlay in the lane's colour, from the left, shows the lane's volume: a finger dragged sideways along
 * the picture sets it (the same value as the Mixer page's fader of that source).
 */
class LaneView(
    ctx: Context,
    private val e: Engine,
    private val lanes: LaneSetup,
    private val lane: Int
) : View(ctx) {

    companion object {
        /** the note of a new Analog synth step (C3) */
        const val DEF_NOTE = 48

        /** 4.02 T: on = a drag along a placed Analog synth step makes its note longer (instead of the volume drag) */
        @Volatile var tie = false

        /** 4.04 N: on = a tap on a lane opens that lane's note page (the step editor / the synth page) instead of placing a step */
        @Volatile var noteMode = false
    }

    var muted = false
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private val cp = Path()

    /** 4.05: a rectangle with its corners cut off */
    private fun chamferRect(c: Canvas, rc: RectF, cut: Float, paint: Paint) {
        val k = min(cut, min(rc.width(), rc.height()) / 2f).coerceAtLeast(0f)
        cp.reset()
        cp.moveTo(rc.left + k, rc.top)
        cp.lineTo(rc.right - k, rc.top)
        cp.lineTo(rc.right, rc.top + k)
        cp.lineTo(rc.right, rc.bottom - k)
        cp.lineTo(rc.right - k, rc.bottom)
        cp.lineTo(rc.left + k, rc.bottom)
        cp.lineTo(rc.left, rc.bottom - k)
        cp.lineTo(rc.left, rc.top + k)
        cp.close()
        c.drawPath(cp, paint)
    }
    private val d = resources.displayMetrics.density

    // waveform cache: min / max per screen column, rebuilt when the sound or the width changes
    private var cacheSrc: Any? = null
    private var cacheW = -1
    private var mn = FloatArray(0)
    private var mx = FloatArray(0)
    private var wavePts = FloatArray(0)      // 3.59: the waveform as one drawLines (it was one drawRect a column)

    // the volume drag: a small move is still a tap, a sideways one sets the volume, an upright one scrolls the page
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var longDone = false
    private var tieGesture = false
    private var tieStep = -1
    private var tieCell = 0

    init {
        tp.textSize = 10f * d
        tp.typeface = HomeLook.orbitron(ctx, false)      // 4.52
    }

    /** The lane's volume, 0..1: the value the Mixer page's fader of this source shows; -1: an empty lane. */
    fun laneVolume(): Float {
        val k = lanes.idx[lane]
        return when (lanes.type[lane]) {
            Inst.SAMPLE -> e.tracks[k].volume
            Inst.DRUM -> e.pads[k].volume
            Inst.BASS -> e.bass.volume
            Inst.SYNTH -> e.analog.volume
            Inst.VOICE -> e.vocal.volume
            Inst.SONG -> e.bank.clipVol
            Inst.AMBIENT -> e.ambient.volume
            Inst.RHYTHM -> e.rhythmGtr.volume
            Inst.RIFF -> e.riffGtr.volume
            else -> -1f
        }
    }

    /** All these volumes run 0..1 (as the Mixer's faders do), so 0..100 % of the bar is the value itself. */
    private fun setLaneVolume(v: Float) {
        val k = lanes.idx[lane]
        when (lanes.type[lane]) {
            Inst.SAMPLE -> e.tracks[k].volume = v
            Inst.DRUM -> e.pads[k].volume = v
            Inst.BASS -> e.bass.volume = v
            Inst.SYNTH -> e.analog.volume = v
            Inst.VOICE -> e.vocal.volume = v
            Inst.SONG -> e.bank.clipVol = v
            Inst.AMBIENT -> e.ambient.volume = v
            Inst.RHYTHM -> e.rhythmGtr.volume = v
            Inst.RIFF -> e.riffGtr.volume = v
        }
    }

    override fun performLongClick(): Boolean {
        val done = super.performLongClick()
        if (done) longDone = true
        return done
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (tie || tieGesture) {
            if (handleTie(ev)) return true
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                dragging = false
                longDone = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && !longDone && lanes.type[lane] != Inst.EMPTY) {
                    val dx = abs(ev.x - downX)
                    val dy = abs(ev.y - downY)
                    if (dx > slop && dx > dy) {
                        // a sideways drag: no tap / long press any more, and the page must not scroll
                        dragging = true
                        val cancel = MotionEvent.obtain(ev)
                        cancel.action = MotionEvent.ACTION_CANCEL
                        super.onTouchEvent(cancel)
                        cancel.recycle()
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                }
                if (dragging) {
                    setLaneVolume((ev.x / max(1, width)).coerceIn(0f, 1f))
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    dragging = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    invalidate()
                    return true
                }
                // 4.01: a tap on a cell of a lane that shows its steps places / removes the step (no click)
                // (4.03: not on the name strip at the top of the lane: a tap there opens the lane's step editor as before)
                if (ev.actionMasked == MotionEvent.ACTION_UP && !longDone && !noteMode && steppable() && ev.y > 17f * d &&
                    abs(ev.x - downX) < slop && abs(ev.y - downY) < slop) {
                    val cancel = MotionEvent.obtain(ev)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.onTouchEvent(cancel)
                    cancel.recycle()
                    tapCell(ev.x)
                    return true
                }
            }
        }
        return super.onTouchEvent(ev)
    }

    fun changed() {
        cacheSrc = null
        invalidate()
    }

    private fun cacheFloats(src: FloatArray, w: Int) {
        if (cacheSrc === src && cacheW == w) return
        cacheSrc = src
        cacheW = w
        mn = FloatArray(w)
        mx = FloatArray(w)
        if (src.isEmpty()) return
        for (x in 0 until w) {
            val i0 = (x.toLong() * src.size / w).toInt()
            val i1 = max(i0 + 1, ((x + 1).toLong() * src.size / w).toInt())
            val stride = max(1, (i1 - i0) / 32)
            var lo = 0f
            var hi = 0f
            var i = i0
            while (i < i1 && i < src.size) {
                val v = src[i]
                if (v < lo) lo = v
                if (v > hi) hi = v
                i += stride
            }
            mn[x] = lo
            mx[x] = hi
        }
    }

    /** Interleaved stereo 16 bit (the song recordings), shown as one mono waveform. */
    private fun cacheShorts(src: ShortArray, w: Int) {
        if (cacheSrc === src && cacheW == w) return
        cacheSrc = src
        cacheW = w
        mn = FloatArray(w)
        mx = FloatArray(w)
        val frames = src.size / 2
        if (frames == 0) return
        for (x in 0 until w) {
            val f0 = (x.toLong() * frames / w).toInt()
            val f1 = max(f0 + 1, ((x + 1).toLong() * frames / w).toInt())
            val stride = max(1, (f1 - f0) / 32)
            var lo = 0f
            var hi = 0f
            var f = f0
            while (f < f1 && f < frames) {
                val v = (src[f * 2] + src[f * 2 + 1]) / 65536f
                if (v < lo) lo = v
                if (v > hi) hi = v
                f += stride
            }
            mn[x] = lo
            mx[x] = hi
        }
    }

    /** 3.59: one drawLines for the whole waveform, not a drawRect a column: the lanes are drawn again every step while
     * the song plays, and a thousand operations a lane, recorded on the UI thread and drawn by the render thread, were
     * CPU taken from the audio thread while the screen was dragged. It looks the same: a 1 px line a column. */
    private fun drawWave(c: Canvas, w: Float, h: Float, col: Int) {
        val mid = h / 2f
        p.color = col
        val n = min(mn.size, w.toInt())
        if (n <= 0) return
        if (wavePts.size < n * 4) wavePts = FloatArray(n * 4)
        val pts = wavePts
        for (x in 0 until n) {
            val top = mid - mx[x].coerceIn(-1f, 1f) * mid * 0.85f
            val bot = mid - mn[x].coerceIn(-1f, 1f) * mid * 0.85f
            val k = x * 4
            pts[k] = x + 0.5f
            pts[k + 1] = top
            pts[k + 2] = x + 0.5f
            pts[k + 3] = max(bot, top + 1f)
        }
        val sw = p.strokeWidth
        val cap = p.strokeCap
        p.strokeWidth = 1f
        p.strokeCap = Paint.Cap.BUTT
        c.drawLines(pts, 0, n * 4, p)
        p.strokeWidth = sw
        p.strokeCap = cap
        p.style = Paint.Style.FILL
    }

    /** 16 step blocks: height = note (or level), for bass, synth and drums. */
    private fun drawSteps(c: Canvas, w: Float, h: Float, col: Int, on: (Int) -> Boolean, height: (Int) -> Float) {
        val cw = w / Pat.len
        p.style = Paint.Style.FILL
        for (s in 0 until Pat.len) {
            if (!on(s)) continue
            val hh = (h - 10 * d) * height(s).coerceIn(0.15f, 1f)
            p.color = col
            r.set(s * cw + 1.5f * d, h - 4 * d - hh, (s + 1) * cw - 1.5f * d, h - 4 * d)
            c.drawRoundRect(r, 3 * d, 3 * d, p)
        }
    }

    // ---------------- 4.01: the steps of the bar shown, as cells (tap = place / remove, hold = the note) ----------------

    /** The lanes that show their steps as cells: a Sampler (with a sound, not a loop), Drum, Bassline, Analog synth. */
    private fun steppable(): Boolean = when (lanes.type[lane]) {
        Inst.SAMPLE -> { val tr = e.tracks[lanes.idx[lane]]; tr.data != null && !tr.loop }
        Inst.DRUM, Inst.BASS, Inst.SYNTH -> true
        else -> false
    }

    private fun nCells(): Int = min(Pat.spb(), Cfg.STEPS)

    private fun cellOn(s: Int): Boolean {
        if (s !in 0 until Cfg.STEPS) return false
        val k = lanes.idx[lane]
        return when (lanes.type[lane]) {
            Inst.SAMPLE -> e.tracks[k].steps[s].on
            Inst.DRUM -> e.pads[k].on[s]
            Inst.BASS -> e.bass.on[s]
            Inst.SYNTH -> e.analogSeq.has(s)
            else -> false
        }
    }

    private fun noteTxt(n: Int): String =
        arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")[Math.floorMod(n, 12)] + (Math.floorDiv(n, 12) - 1)

    /** the note a placed step plays, as text ("" for a Sampler / Drum step) */
    private fun cellNote(s: Int): String = when (lanes.type[lane]) {
        Inst.BASS -> noteTxt(e.bass.rootMidi() + e.bass.note[s])
        Inst.SYNTH -> e.analogSeq.notesAt(s).lastOrNull()?.let { noteTxt(it) } ?: ""
        Inst.SAMPLE -> noteTxt(60 + e.tracks[lanes.idx[lane]].steps[s].pitch)
        else -> ""
    }

    private fun drawCells(c: Canvas, w: Float, h: Float, col: Int) {
        val n = nCells()
        val base = Pat.base()
        val top = 17f * d
        val bot = h - 4f * d
        if (bot - top < 6f * d) return
        val cw = w / n
        val playing = if (e.playing) e.curStep else -1
        val k = lanes.idx[lane]
        val saveSize = tp.textSize
        tp.textSize = 9f * d
        // 4.02: the cells a longer Analog synth note runs over (its tail), joined to the cell it starts on
        val tail = BooleanArray(n)
        if (lanes.type[lane] == Inst.SYNTH) {
            for (i in 0 until n) {
                val l = synthLen(base + i)
                for (j in 1 until l) if (i + j < n) tail[i + j] = true
            }
        }
        for (i in 0 until n) {
            val s = base + i
            if (s >= Cfg.STEPS) break
            if (tail[i] && !cellOn(s)) {
                r.set(i * cw - 0.5f * d, top, (i + 1) * cw - 1.5f * d, bot)
                p.style = Paint.Style.FILL
                p.color = Theme.alpha(col, 150)
                chamferRect(c, r, 2f * d, p)
                if (s == playing) {
                    p.color = Theme.alpha(Theme.TEXT, 70)
                    chamferRect(c, r, 2f * d, p)
                }
                continue
            }
            val on = cellOn(s)
            val beat = Pat.accent(i)
            r.set(i * cw + 1.5f * d, top, (i + 1) * cw - 1.5f * d, bot)
            p.style = Paint.Style.FILL
            if (on) {
                val lv = if (lanes.type[lane] == Inst.DRUM) e.pads[k].lvl[s].coerceIn(0f, 1f) else 1f
                p.color = Theme.alpha(col, (120 + 135 * lv).toInt())
            } else {
                p.color = Theme.alpha(Theme.NEON, if (beat) 30 else 14)
            }
            // 4.52: round step pads (design D)
            val pcx = r.centerX()
            val pcy = r.centerY()
            val prad = min(r.width(), r.height()) / 2f - 0.5f * d
            c.drawCircle(pcx, pcy, prad, p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = d
            p.color = if (on) col else Theme.alpha(Theme.NEON, if (beat) 100 else 55)
            c.drawCircle(pcx, pcy, prad, p)
            p.style = Paint.Style.FILL
            if (s == playing) {
                p.color = Theme.alpha(Theme.TEXT, 70)
                c.drawCircle(pcx, pcy, prad, p)
            }
            if (on) {
                val nt = cellNote(s)
                if (nt.isNotEmpty() && cw > 20f * d) {
                    tp.color = Theme.onColor(col)
                    c.drawText(nt, r.centerX() - tp.measureText(nt) / 2f, r.centerY() + 3.5f * d, tp)
                }
            }
        }
        tp.textSize = saveSize
    }

    /** a tap on a cell: the step goes on / off (a Bassline / Analog synth step sounds once as it is placed) */
    private fun tapCell(x: Float) {
        val n = nCells()
        val i = ((x / max(1, width)) * n).toInt().coerceIn(0, n - 1)
        val s = Pat.base() + i
        if (s !in 0 until Cfg.STEPS) return
        val k = lanes.idx[lane]
        when (lanes.type[lane]) {
            Inst.SAMPLE -> { val st = e.tracks[k].steps[s]; st.on = !st.on }
            Inst.DRUM -> {
                val pd = e.pads[k]
                pd.on[s] = !pd.on[s]
                if (pd.on[s]) {
                    if (pd.lvl[s] <= 0.05f) pd.lvl[s] = 1f
                    e.padHit(k, pd.lvl[s])
                }
            }
            Inst.BASS -> { val b = e.bass; b.on[s] = !b.on[s]; if (b.on[s]) b.previewReq = b.note[s] }
            Inst.SYNTH -> { val sq = e.analogSeq; if (sq.has(s)) sq.clearStep(s) else sq.set(s, DEF_NOTE, 1) }
            else -> return
        }
        invalidate()
    }

    /** hold on a placed Bassline / Analog synth step: choose its note. False: nothing to do here (the lane is heard). */
    fun longPressCell(): Boolean {
        val t = lanes.type[lane]
        if (t != Inst.BASS && t != Inst.SYNTH && t != Inst.SAMPLE) return false
        val n = nCells()
        val i = ((downX / max(1, width)) * n).toInt().coerceIn(0, n - 1)
        val s = Pat.base() + i
        if (!cellOn(s)) return false
        val names: Array<String>
        val first: Int
        if (t == Inst.BASS) {
            first = 0
            names = Array(25) { noteTxt(e.bass.rootMidi() + it) }
        } else if (t == Inst.SAMPLE) {
            // 4.03: the note of a Sampler step is its pitch against the sound's own note (C4 = unchanged), -24 .. +24
            first = -24
            names = Array(49) { noteTxt(60 + first + it) + "  (" + (if (first + it > 0) "+" else "") + (first + it) + ")" }
        } else {
            first = 36
            names = Array(49) { noteTxt(36 + it) }
        }
        android.app.AlertDialog.Builder(context)
            .setTitle("Step ${i + 1}: note")
            .setItems(names) { _, which ->
                if (t == Inst.BASS) {
                    e.bass.note[s] = (first + which).coerceIn(0, 24)
                    e.bass.previewReq = e.bass.note[s]
                } else if (t == Inst.SAMPLE) {
                    e.tracks[lanes.idx[lane]].steps[s].pitch = first + which
                } else {
                    val cur = e.analogSeq.notesAt(s).lastOrNull() ?: DEF_NOTE
                    e.analogSeq.transposeStep(s, first + which - cur)
                }
                invalidate()
            }
            .setNegativeButton("Close", null)
            .show()
        return true
    }

    private fun cellAt(x: Float): Int = ((x / max(1, width)) * nCells()).toInt().coerceIn(0, nCells() - 1)

    /** the length of the note that starts on step s (0: none), in steps */
    private fun synthLen(s: Int): Int {
        val sq = e.analogSeq
        var l = 0
        for (n in sq.notesAt(s)) l = max(l, sq.lenAt(s, n))
        return l
    }

    /**
     * 4.02 T: with T on, a finger put on a placed Analog synth step and dragged forward makes its note longer (back:
     * shorter). Other lanes: nothing happens (their length is set on their own page). True: the touch is used here.
     */
    private fun handleTie(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tieGesture = false
                tieStep = -1
                if (!steppable()) return false
                tieGesture = true
                if (lanes.type[lane] != Inst.SYNTH) {
                    android.widget.Toast.makeText(context, "T: Analog synth tracks only", android.widget.Toast.LENGTH_SHORT).show()
                    return true
                }
                val c = cellAt(ev.x)
                val s = Pat.base() + c
                if (s in 0 until Cfg.STEPS && cellOn(s)) {
                    tieStep = s
                    tieCell = c
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!tieGesture) return false
                if (tieStep >= 0) {
                    val len = (cellAt(ev.x) - tieCell + 1).coerceIn(1, min(AnalogSeq.MAX_LEN, nCells() - tieCell))
                    if (len != synthLen(tieStep)) {
                        e.analogSeq.setStepLen(tieStep, len)
                        invalidate()
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!tieGesture) return false
                tieGesture = false
                tieStep = -1
                parent?.requestDisallowInterceptTouchEvent(false)
                invalidate()
                return true
            }
        }
        return tieGesture
    }

    private fun label(c: Canvas, text: String, color: Int) {
        tp.color = color
        c.drawText(text, 8 * d, 14 * d, tp)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val t = lanes.type[lane]
        val k = lanes.idx[lane]
        val col = if (muted) Theme.FAINT else Inst.laneColor(t, k)
        val cells = steppable()

        p.style = Paint.Style.FILL
        p.color = HomeLook.ROW                    // 4.52: dark glass, the picture shows through
        r.set(0f, 0f, w, h)
        chamferRect(c, r, 8 * d, p)

        // beat grid: a faint line every 4 steps
        p.color = Theme.PANEL2
        val nb = 4 * Pat.bars()
        if (!cells) for (b in 1 until nb) {
            p.color = if (b % 4 == 0) Theme.PANEL3 else Theme.PANEL2
            c.drawRect(w * b / nb - 0.5f, 0f, w * b / nb + 0.5f, h, p)
        }

        // the lane's volume: a thin overlay from the left up to the level (drag a finger along the lane to set it)
        val vol = laneVolume().coerceAtMost(1f)
        if (vol >= 0f) {
            val vx = w * vol
            c.save()
            c.clipRect(0f, 0f, vx, h)
            p.color = Theme.alpha(col, if (dragging) 80 else 0)
            chamferRect(c, r, 8 * d, p)
            c.restore()
            p.color = Theme.alpha(col, if (dragging) 220 else 110)
            c.drawRect(max(0f, vx - d), 0f, max(d, vx), h, p)
        }

        // the step that is playing
        val step = if (e.playing) e.curStep else -1
        if (step >= 0 && t != Inst.EMPTY && !cells) {
            p.color = Theme.alpha(Theme.TEXT, 22)
            c.drawRect(step * w / Pat.len, 0f, (step + 1) * w / Pat.len, h, p)
        }

        val wi = w.toInt()
        var name = lanes.label(lane)
        when (t) {
            Inst.SAMPLE -> {
                val tr = e.tracks[k]
                val dat = tr.data
                if (dat != null) {
                    cacheFloats(dat, wi)
                    drawWave(c, w, h, Theme.alpha(col, if (cells) 90 else 200))
                    // the steps that trigger it, as small marks along the bottom
                    if (cells) drawCells(c, w, h, col)
                    if (!tr.loop && !cells) {
                        p.color = col
                        for (s in 0 until Pat.len) {
                            if (tr.steps[s].on) c.drawRect(s * w / Pat.len.toFloat() + 2 * d, h - 4 * d, (s + 1) * w / Pat.len.toFloat() - 2 * d, h - 1.5f * d, p)
                        }
                    }
                    val f = tr.playFraction()
                    if (f >= 0f) {
                        p.color = Theme.TEXT
                        c.drawRect(f * w - d, 0f, f * w + d, h, p)
                    }
                    name += " · " + tr.sampleName + (if (tr.loop) " · loop" else "")
                } else {
                    name += " · empty"
                }
            }
            Inst.DRUM -> {
                val pad = e.pads[k]
                val dat = pad.data
                if (dat != null) {
                    cacheFloats(dat, wi)
                    drawWave(c, w, h, Theme.alpha(col, 42))
                    name += " · " + pad.name
                } else {
                    name += " · no sound"
                }
                if (cells) drawCells(c, w, h, col) else drawSteps(c, w, h, col, { pad.on[it] }, { pad.lvl[it] })
            }
            Inst.BASS -> {
                val b = e.bass
                if (cells) drawCells(c, w, h, col) else drawSteps(c, w, h, col, { b.on[it] }, { (b.note[it] + 2) / 26f })
            }
            Inst.SYNTH -> {
                val sq = e.analogSeq
                var lo = 127
                var hi = 0
                val top = IntArray(Pat.len) { st -> sq.notesAt(st).lastOrNull() ?: -1 }
                for (v in top) if (v >= 0) { lo = min(lo, v); hi = max(hi, v) }
                val span = max(12, hi - lo)
                if (cells) drawCells(c, w, h, col) else drawSteps(c, w, h, col, { top[it] >= 0 }, { 0.25f + 0.75f * (top[it] - lo) / span.toFloat() })
                if (!sq.enabled) name += " · keyboard only"
            }
            Inst.VOICE -> {
                val v = e.vocal
                val n = VocalChannel.WF
                val cw = w / n
                val mid = h / 2f
                p.color = col
                val pos = v.wfPos
                for (i in 0 until n) {
                    val idx = (pos + i) % n
                    val top = mid - v.wfMax[idx].coerceIn(-1f, 1f) * mid * 0.85f
                    val bot = mid - v.wfMin[idx].coerceIn(-1f, 1f) * mid * 0.85f
                    c.drawRect(i * cw, top, i * cw + cw + 0.5f, max(bot, top + 1f), p)
                }
                name += if (v.on) " · mic on" else " · mic off"
            }
            Inst.SONG -> {
                val part = e.bank.parts[e.bank.cur]
                val clip = part.clip
                if (part.hasClip() && clip != null) {
                    cacheShorts(clip, wi)
                    drawWave(c, w, h, Theme.alpha(col, 200))
                    name += " · " + PartNames.NAMES[e.bank.cur] + " · ${part.clipBars} bars"
                } else {
                    name += " · nothing recorded in " + PartNames.NAMES[e.bank.cur]
                }
            }
            Inst.RHYTHM, Inst.RIFF -> {
                val gt = if (t == Inst.RHYTHM) e.rhythmGtr else e.riffGtr
                val n = MetalGuitar.WF
                val cw = w / n
                val mid = h / 2f
                p.color = Theme.alpha(col, 120)
                val pos = gt.wfPos
                for (i in 0 until n) {
                    val idx = (pos + i) % n
                    val top = mid - (gt.wfMax[idx] * 2f).coerceIn(-1f, 1f) * mid * 0.85f
                    val bot = mid - (gt.wfMin[idx] * 2f).coerceIn(-1f, 1f) * mid * 0.85f
                    c.drawRect(i * cw, top, i * cw + cw + 0.5f, max(bot, top + 1f), p)
                }
                drawSteps(c, w, h, col, { gt.art[it] == MetalGuitar.CHUG || gt.art[it] == MetalGuitar.OPEN },
                    { if (gt.art[it] == MetalGuitar.OPEN) 0.4f + gt.fret[it] / 24f else 0.25f })
                name += " · " + MetalGuitar.TUNINGS[gt.tuning.coerceIn(0, MetalGuitar.TUNINGS.size - 1)]
            }
            Inst.AMBIENT -> {
                val am = e.ambient
                val n = NewAmbient.WF
                val cw = w / n
                val mid = h / 2f
                p.color = col
                val pos = am.wfPos
                for (i in 0 until n) {
                    val idx = (pos + i) % n
                    val top = mid - (am.wfMax[idx] * 1.6f).coerceIn(-1f, 1f) * mid * 0.85f
                    val bot = mid - (am.wfMin[idx] * 1.6f).coerceIn(-1f, 1f) * mid * 0.85f
                    c.drawRect(i * cw, top, i * cw + cw + 0.5f, max(bot, top + 1f), p)
                }
                // its steps along the bottom
                for (s in 0 until Pat.len) {
                    if (am.steps[s]) c.drawRect(s * w / Pat.len.toFloat() + 2 * d, h - 4 * d, (s + 1) * w / Pat.len.toFloat() - 2 * d, h - 1.5f * d, p)
                }
                name += " · " + NewAmbient.NAMES[am.kind.coerceIn(0, NewAmbient.N_KIND - 1)] + (if (am.free) " · free" else "")
            }
            else -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = d
                p.color = Theme.LINE
                r.set(d, d, w - d, h - d)
                chamferRect(c, r, 8 * d, p)
                p.style = Paint.Style.FILL
                name = "Empty · tap the number to choose an instrument"
            }
        }
        if (muted && t != Inst.EMPTY) name += " · muted"
        // while a finger sets the volume: its value, at the right of the lane
        var room = w - 16 * d - (if (vol >= 0f) 70 * d else 0f)
        if (dragging && vol >= 0f) {
            val txt = "${(vol * 100f + 0.5f).toInt()} %"
            tp.textSize = 15f * d
            tp.typeface = Ui.BOLD
            val tw = tp.measureText(txt)
            p.color = Theme.alpha(Theme.BG, 200)
            r.set(w - tw - 16 * d, 3 * d, w - 4 * d, 23 * d)
            c.drawRoundRect(r, 6 * d, 6 * d, p)
            tp.color = Theme.TEXT
            c.drawText(txt, w - tw - 10 * d, 18.5f * d, tp)
            tp.textSize = 10f * d
            tp.typeface = HomeLook.orbitron(context, false)
            room -= tw + 16 * d
        }
        label(c, TextUtils.ellipsize(name, tp, max(0f, room), TextUtils.TruncateAt.END).toString(),
            if (t == Inst.EMPTY) Theme.FAINT else Theme.TEXT)
        // 4.05: the lane's level as 10 LEDs at the right of the name strip (drag along the lane to set it)
        if (vol >= 0f && !dragging) {
            val lit = (vol * 10f + 0.5f).toInt()
            p.style = Paint.Style.FILL
            for (i in 0 until 10) {
                val x = w - (10 - i) * 6.5f * d - 4f * d
                val base = if (i < 6) Theme.GREEN else if (i < 8) Theme.YELLOW else Theme.RED
                p.color = if (i < lit && !muted) base else Theme.alpha(base, 40)
                c.drawRect(x, 5f * d, x + 5f * d, 11f * d, p)
            }
        }
    }
}
