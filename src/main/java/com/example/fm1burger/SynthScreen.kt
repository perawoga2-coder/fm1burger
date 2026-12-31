package com.example.fm1burger

import android.graphics.Color
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Synth page with two instruments:
 *  - Bassline: classic one-note-at-a-time bass with a 16 step pattern (note, accent, slide).
 *  - Analog synth: 6-voice keyboard synth with sine / saw / square / triangle waves, filter and ADSR.
 */
/**
 * [fixed] = 0: the Bassline page, 1: the Analog synth page (each on its own, with its own transport, P and mute).
 */
class SynthScreen(private val a: MainActivity, private val fixed: Int = -1) : Screen {

    private val ui = a.ui
    private val e = a.engine
    private val bs = e.bass
    private val an = e.analog
    private lateinit var seqPanel: AnalogSeqPanel
    private lateinit var bassRoll: PianoRollPanel
    private lateinit var synthRoll: PianoRollPanel
    override val root = LockableScrollView(a)
    private val content = ui.col()
    private val bassBox = ui.col()
    private val anaBox = ui.col()
    private lateinit var bassTab: Button
    private lateinit var anaTab: Button
    private val cells = ArrayList<Button>()
    private val barCells = BarCells(ui, cells, 56, 2, 2, false, 2)
    private val refreshers = ArrayList<() -> Unit>()
    private val bankBtns = ArrayList<Pair<String, android.widget.Button>>()     // 3.50: the Bass Bank
    private var mode = 0
    private val voiceBtns = ArrayList<Button>()
    private val lfoBtns = ArrayList<Button>()
    private lateinit var lfoSyncBtn: Button
    private lateinit var vcoOctText: TextView
    private val prep = PrepareBar(a, false) { if (mode == 0) Engine.PREP_BASS else Engine.PREP_SYNTH }
    private var selStep = 0
    private var playStep = -1
    private lateinit var editInfo: TextView
    private lateinit var accBtn: Button
    private lateinit var slideBtn: Button
    private lateinit var sawBtn: Button
    private lateinit var sqBtn: Button
    private lateinit var bMuteBtn: Button
    private lateinit var keyText: TextView
    private val waveBtns = ArrayList<Button>()
    private lateinit var aMuteBtn: Button
    private lateinit var octText: TextView
    private var kbOct = 3
    private var lastState = -1
    private lateinit var playBtn: Button
    private lateinit var pauseBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var tMuteBtn: Button
    private val noteNames = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

    init {
        content.setPadding(ui.dp(12), ui.dp(14), ui.dp(12), ui.dp(88))
        root.addView(content)
        content.addView(ui.title(when (fixed) { 0 -> "Bassline"; 1 -> "Analog synth"; else -> "Synth" }))
        val tabs = ui.row()
        bassTab = ui.button("Bassline") { showMode(0) }
        anaTab = ui.button("Analog synth") { showMode(1) }
        tabs.addView(bassTab, ui.w(1f, 3))
        tabs.addView(anaTab, ui.w(1f, 3))
        content.addView(tabs, ui.fullWidth(6))
        if (fixed >= 0) tabs.visibility = View.GONE
        val tr = ui.row()
        playBtn = ui.button("▶ Play") { doPlay() }
        pauseBtn = ui.button("|| Pause") { doPause() }
        stopBtn = ui.button("■ Stop") { e.stop() }
        tMuteBtn = ui.button("Mute") { toggleMute() }
        tr.addView(playBtn, ui.w(1f, 3))
        tr.addView(pauseBtn, ui.w(1f, 3))
        tr.addView(stopBtn, ui.w(1f, 3))
        tr.addView(tMuteBtn, ui.w(1.3f, 3))
        tr.addView(prep.pButton, 0, ui.w(0f, 3))
        content.addView(tr, ui.fullWidth(4))
        content.addView(prep.view, ui.fullWidth(0))
        buildBass()
        buildAnalog()
        content.addView(bassBox)
        content.addView(anaBox)
        showMode(if (fixed >= 0) fixed else 0)
        prep.onPage = {
            refreshBass()
            seqPanel.refresh()
            synthRoll.refresh()
        }
    }

    /** 0 = Bassline, 1 = Analog synth (the tab bar shows which one is open). */
    val currentMode: Int get() = mode

    fun showMode(m0: Int) {
        val m = if (fixed >= 0) fixed else m0
        mode = m
        a.onSynthModeChanged()
        bassBox.visibility = if (m == 0) View.VISIBLE else View.GONE
        anaBox.visibility = if (m == 1) View.VISIBLE else View.GONE
        ui.styleButton(bassTab, m == 0)
        ui.styleButton(anaTab, m == 1)
        refreshMute()
    }

    // ---------------- transport (Play / Pause / Stop / Mute) ----------------

    private fun doPlay() {
        prep.play()
    }

    private fun doPause() {
        if (e.playing && !e.paused) e.pause()
    }

    private fun toggleMute() {
        if (mode == 0) bs.mute = !bs.mute else an.mute = !an.mute
        refreshBass()
        refreshAnalog()
    }

    private fun refreshMute() {
        val m = if (mode == 0) bs.mute else an.mute
        tMuteBtn.text = if (mode == 0) (if (m) "Unmute bass" else "Mute bass") else (if (m) "Unmute synth" else "Mute synth")
        ui.styleButton(tMuteBtn, m, Theme.RED)
    }

    private fun refreshTransport() {
        val st = if (!e.playing) 0 else if (e.paused) 2 else 1
        if (st == lastState) return
        lastState = st
        ui.styleButton(playBtn, st == 1)
        ui.styleButton(pauseBtn, st == 2)
        ui.styleButton(stopBtn, false)
    }

    private fun slider(name: String, get: () -> Float, set: (Float) -> Unit): SliderRow {
        val row = ui.slider(name, 100, (get() * 100f).toInt(), { "$it%" }) { v -> set(v / 100f) }
        refreshers.add { row.set((get() * 100f).toInt()) }
        return row
    }

    private fun boostSlider(get: () -> Float, set: (Float) -> Unit): SliderRow {
        val row = ui.slider("Boost", 12, get().toInt(), { if (it == 0) "0 dB" else "+$it dB" }) { v -> set(v.toFloat()) }
        refreshers.add { row.set(get().toInt()) }
        return row
    }

    private fun sliderLine(vararg rows: SliderRow): LinearLayout {
        val r = ui.row()
        for (x in rows) r.addView(x.view, ui.w(1f, 4))
        return r
    }

    // ================= Bassline =================

    private fun noteName(n: Int): String {
        val midi = bs.rootMidi() + n
        return noteNames[midi % 12] + (midi / 12 - 1)
    }

    private fun buildBass() {
        bassBox.addView(
            ui.text(
                "Classic bassline. Tap a step: on / off (hold it to pick it without changing it). Change the picked step's note, " +
                    "Accent (louder, sharper) or Slide (glides into the note) below. It plays with the main ▶ button.",
                12f, Theme.DIM
            ), ui.fullWidth(4)
        )

        val kr = ui.row()
        kr.addView(ui.button("Key −") {
            bs.key = (bs.key + 11) % 12
            refreshBass()
        }, ui.w(1f, 3))
        keyText = ui.text("", 14f, Theme.TEXT, true)
        keyText.gravity = Gravity.CENTER
        kr.addView(keyText, LinearLayout.LayoutParams(ui.dp(64), LinearLayout.LayoutParams.WRAP_CONTENT))
        kr.addView(ui.button("Key +") {
            bs.key = (bs.key + 1) % 12
            refreshBass()
        }, ui.w(1f, 3))
        kr.addView(ui.button("Octave −") {
            bs.octave = (bs.octave - 1).coerceAtLeast(1)
            refreshBass()
        }, ui.w(1f, 3))
        kr.addView(ui.button("Octave +") {
            bs.octave = (bs.octave + 1).coerceAtMost(3)
            refreshBass()
        }, ui.w(1f, 3))
        bassBox.addView(kr, ui.fullWidth(6))

        // (3.28: as many steps as the meter's bar; BarCells puts them in rows)
        for (i in 0 until BarCells.MAX) {
            val b = Button(a)
            b.isAllCaps = false
            b.textSize = 14f
            b.minHeight = 0
            b.minWidth = 0
            b.setPadding(0, 0, 0, 0)
            b.setOnClickListener { tapStep(Pat.base() + i) }
            b.setOnLongClickListener { pickStep(Pat.base() + i); true }
            cells.add(b)
        }
        bassBox.addView(StepDock(a, prep, barCells.box).view, ui.fullWidth(4))      // 3.37

        editInfo = ui.text("", 13f, Theme.TEXT, true)
        bassBox.addView(editInfo, ui.fullWidth(8))
        val er = ui.row()
        er.addView(ui.button("−12") { nudge(-12) }, ui.w(1f, 3))
        er.addView(ui.button("−1") { nudge(-1) }, ui.w(1f, 3))
        er.addView(ui.button("+1") { nudge(1) }, ui.w(1f, 3))
        er.addView(ui.button("+12") { nudge(12) }, ui.w(1f, 3))
        accBtn = ui.button("Accent") {
            bs.accent[selStep] = !bs.accent[selStep]
            bs.on[selStep] = true
            bs.previewReq = bs.note[selStep]
            refreshBass()
        }
        slideBtn = ui.button("Slide") {
            bs.slide[selStep] = !bs.slide[selStep]
            bs.on[selStep] = true
            refreshBass()
        }
        er.addView(accBtn, ui.w(1.3f, 3))
        er.addView(slideBtn, ui.w(1.3f, 3))
        er.addView(ui.button("Clear step") {
            bs.on[selStep] = false
            bs.accent[selStep] = false
            bs.slide[selStep] = false
            bs.note[selStep] = 0
            refreshBass()
        }, ui.w(1.5f, 3))
        bassBox.addView(er, ui.fullWidth(4))

        bassBox.addView(ui.text("Ready-made lines", 13f, Theme.DIM), ui.fullWidth(10))
        val pr = ui.row()
        pr.addView(ui.button("Acid riff") { preset(0) }, ui.w(1f, 3))
        pr.addView(ui.button("Octave pump") { preset(1) }, ui.w(1f, 3))
        pr.addView(ui.button("Walking") { preset(2) }, ui.w(1f, 3))
        pr.addView(ui.button("Clear all") { preset(3) }, ui.w(1f, 3))
        bassBox.addView(pr, ui.fullWidth(4))

        val bassModel = object : RollModel {
            override fun lenAt(s: Int, n: Int) = if (bs.on[s] && bs.rootMidi() + bs.note[s] == n) 1 else 0
            override fun put(s: Int, n: Int) {
                bs.on[s] = true
                bs.note[s] = (n - bs.rootMidi()).coerceIn(0, 24)
            }
            override fun off(s: Int, n: Int) {
                bs.on[s] = false
                bs.accent[s] = false
                bs.slide[s] = false
            }
            override val canLength = false
            override fun setLength(s: Int, n: Int, l: Int) {}
            override fun flags(s: Int) = (if (bs.accent[s]) 1 else 0) or (if (bs.slide[s]) 2 else 0)
            override val hasFlags = true
            override fun cycleFlags(s: Int) {
                val f = (flags(s) + 1) % 4
                bs.accent[s] = f and 1 != 0
                bs.slide[s] = f and 2 != 0
            }
            override val lowest: Int get() = bs.rootMidi()
            override val highest: Int get() = bs.rootMidi() + 24
            override fun audition(n: Int) {
                bs.previewReq = (n - bs.rootMidi()).coerceIn(0, 24)
            }
            override fun changed() = refreshBass()
        }
        bassRoll = PianoRollPanel(a, "Piano roll", bassModel,
            "Tap a cell for a note, tap the note again to remove it. Hold a note: accent (yellow) → slide (teal line) → both → none. " +
                "It shows the bar picked with the bar buttons at the top.", false, prep) { bigKeys(true) }
        bassRoll.tint(Inst.color(Inst.BASS))
        bassRoll.roll.onSelect = { st -> selStep = st }
        bassBox.addView(bassRoll.view, ui.fullWidth(10))

        val panel = ui.panel()
        panel.addView(ui.text("Bass sound", 14f, Inst.color(Inst.BASS), true))
        // 3.50: the Bass Bank: pick a sound (you hear it), then shape it with the sliders below
        panel.addView(ui.text("Bass Bank · Synth", 12f, Theme.DIM), ui.fullWidth(4))
        val bb1 = ui.row()
        for (n in BassBank.SYNTH) { val b = ui.button(n) { pickBass(n) }; b.isAllCaps = false; bankBtns.add(Pair(n, b)); bb1.addView(b, ui.w(1f, 2)) }
        panel.addView(bb1)
        panel.addView(ui.text("Bass Bank · FM-1", 12f, Theme.DIM), ui.fullWidth(4))
        val bb2 = ui.row()
        for (n in BassBank.FM1) { val b = ui.button(n) { pickBass(n) }; b.isAllCaps = false; bankBtns.add(Pair(n, b)); bb2.addView(b, ui.w(1f, 2)) }
        panel.addView(bb2)
        val wr = ui.row()
        sawBtn = ui.button("Saw wave") {
            bs.saw = true
            refreshBass()
        }
        sqBtn = ui.button("Square wave") {
            bs.saw = false
            refreshBass()
        }
        bMuteBtn = ui.button("Mute") {
            bs.mute = !bs.mute
            refreshBass()
        }
        wr.addView(sawBtn, ui.w(1f, 3))
        wr.addView(sqBtn, ui.w(1f, 3))
        wr.addView(bMuteBtn, ui.w(1f, 3))
        panel.addView(wr)
        panel.addView(
            sliderLine(
                slider("Cutoff", { bs.cutoff }, { bs.cutoff = it }),
                slider("Resonance", { bs.res }, { bs.res = it }),
                slider("Env mod", { bs.envMod }, { bs.envMod = it })
            )
        )
        panel.addView(
            sliderLine(
                slider("Decay", { bs.decay }, { bs.decay = it }),
                slider("Accent", { bs.accentAmt }, { bs.accentAmt = it }),
                slider("Drive", { bs.drive }, { bs.drive = it }),
                slider("Volume", { bs.volume }, { bs.volume = it }),
                boostSlider({ bs.boostDb }, { bs.boostDb = it })
            )
        )
        bassBox.addView(panel, ui.fullWidth(8))
    }

    /** 3.50: a Bass Bank sound: in place, its settings on the sliders, and you hear it */
    private fun pickBass(n: String) {
        BassBank.choose(a, n) {
            for (r in refreshers) r()
            refreshBass()
            bs.previewReq = 0
        }
    }

    /** A tap: on / off (and the step is picked for the note buttons). */
    private fun tapStep(i: Int) {
        selStep = i
        bs.on[i] = !bs.on[i]
        if (bs.on[i]) bs.previewReq = bs.note[i]
        refreshBass()
    }

    /** A long press: pick the step without turning it on or off. */
    private fun pickStep(i: Int) {
        selStep = i
        if (bs.on[i]) bs.previewReq = bs.note[i]
        refreshBass()
    }

    private fun nudge(d: Int) {
        bs.note[selStep] = (bs.note[selStep] + d).coerceIn(0, 24)
        bs.on[selStep] = true
        bs.previewReq = bs.note[selStep]
        refreshBass()
    }

    private fun st(s: Int, n: Int, ac: Boolean = false, sl: Boolean = false) {
        bs.on[s] = true
        bs.note[s] = n
        bs.accent[s] = ac
        bs.slide[s] = sl
    }

    /** 3.32: the full-screen keyboard on the Bassline (one note at a time, as its piano roll's keys) or the Analog synth */
    private fun bigKeys(bass: Boolean) {
        if (bass) {
            BigKeyboard(a, object : KeyLane("Bassline") {
                override fun on(note: Int, vel: Int) {
                    bs.previewReq = (note - bs.rootMidi()).coerceIn(0, 24)
                }
            }, (bs.rootMidi() / 12 - 1).coerceAtLeast(0)).show()
        } else {
            BigKeyboard(a, object : KeyLane("Analog synth") {
                override fun on(note: Int, vel: Int) = an.noteOn(note)
                override fun off(note: Int) = an.noteOff(note)
            }, kbOct).show()
        }
    }

    private fun preset(k: Int) {
        bs.clear()
        when (k) {
            0 -> {
                st(0, 0)
                st(2, 0)
                st(3, 12, true)
                st(5, 0)
                st(6, 3, false, true)
                st(8, 0)
                st(10, 7, true)
                st(11, 5, false, true)
                st(13, 0)
                st(14, 12, true)
            }
            1 -> {
                for (s in 0 until 16 step 2) st(s, if (s % 4 == 0) 0 else 12, s % 8 == 2)
            }
            2 -> {
                st(0, 0)
                st(4, 3)
                st(6, 5)
                st(8, 7)
                st(10, 5, false, true)
                st(12, 3)
                st(14, 0, true)
            }
        }
        for (i in Pat.BAR until Cfg.STEPS) {
            val j = i % Pat.BAR
            bs.on[i] = bs.on[j]
            bs.note[i] = bs.note[j]
            bs.accent[i] = bs.accent[j]
            bs.slide[i] = bs.slide[j]
        }
        refreshBass()
    }

    private fun paint(c: Int) {
        if (c !in 0 until Pat.spb()) return
        val b = cells[c]
        val i = Pat.base() + c
        val base = if (bs.on[i]) {
            Inst.color(Inst.BASS)
        } else if (Pat.beatOf(c) % 2 == 0) {
            Theme.PANEL2
        } else {
            Theme.PANEL
        }
        val stroke = if (i == playStep) Theme.TEXT else if (i == selStep) Theme.GREEN else 0
        b.background = ui.bg(base, 8, stroke, if (stroke != 0) 3 else 0)
        b.setTextColor(if (bs.on[i]) Color.BLACK else Theme.DIM)
        b.text = if (bs.on[i]) {
            noteName(bs.note[i]) + (if (bs.accent[i]) "▲" else "") + (if (bs.slide[i]) "~" else "")
        } else {
            "${i + 1}"
        }
    }

    private fun refreshBass() {
        keyText.text = "${noteNames[bs.key]}${bs.octave}"
        ui.styleButton(sawBtn, bs.saw)
        ui.styleButton(sqBtn, !bs.saw)
        // 3.50: the sound picked in the Bass Bank; Saw / Square only shape the synth (faint with an FM-1 bass)
        for ((n, b) in bankBtns) ui.styleButton(b, bs.sound == n)
        val syn = bs.smp == null
        sawBtn.alpha = if (syn) 1f else 0.35f
        sqBtn.alpha = if (syn) 1f else 0.35f
        ui.styleButton(bMuteBtn, bs.mute, Theme.RED)
        barCells.layout()
        for (i in 0 until Pat.spb()) paint(i)
        if (::bassRoll.isInitialized) {
            bassRoll.roll.low = bs.rootMidi()
            bassRoll.roll.selStep = selStep
            bassRoll.refresh()
        }
        val s = selStep
        editInfo.text = if (bs.on[s]) {
            "Step ${s + 1}: ${noteName(bs.note[s])} (${bs.note[s]} semitones above the key note)"
        } else {
            "Step ${s + 1}: off. Tap it to turn it on."
        }
        ui.styleButton(accBtn, bs.accent[s])
        ui.styleButton(slideBtn, bs.slide[s])
        refreshMute()
    }

    // ================= Analog synth =================

    private fun buildAnalog() {
        anaBox.addView(
            ui.text(
                "Analog synth. Play the keys (you can press several at once for chords). " +
                    "Choose the wave, then shape the sound with the sliders.",
                12f, Theme.DIM
            ), ui.fullWidth(4)
        )

        val octRow = ui.row()
        octRow.addView(ui.button("Octave −") {
            kbOct = (kbOct - 1).coerceAtLeast(1)
            refreshAnalog()
        }, ui.w(1f, 3))
        octText = ui.text("", 14f, Theme.TEXT, true)
        octText.gravity = Gravity.CENTER
        octRow.addView(octText, LinearLayout.LayoutParams(ui.dp(90), LinearLayout.LayoutParams.WRAP_CONTENT))
        octRow.addView(ui.button("Octave +") {
            kbOct = (kbOct + 1).coerceAtMost(6)
            refreshAnalog()
        }, ui.w(1f, 3))
        aMuteBtn = ui.button("Mute") {
            an.mute = !an.mute
            refreshAnalog()
        }
        octRow.addView(aMuteBtn, ui.w(1f, 3))
        octRow.addView(ui.button("⤢") { bigKeys(false) }, ui.w(0.6f, 3))       // 3.32: the keys full-screen
        anaBox.addView(octRow, ui.fullWidth(6))

        val kb = ui.row()
        val down = IntArray(13) { -1 }
        for (k in 0..12) {
            val name = noteNames[k % 12]
            val sharp = name.contains('#')
            val b = Button(a)
            b.isAllCaps = false
            b.text = name
            b.textSize = 12f
            b.minHeight = 0
            b.minWidth = 0
            b.setPadding(0, 0, 0, 0)
            b.background = ui.bg(if (sharp) Color.parseColor("#3A3A44") else Color.parseColor("#D8D8DC"), 6)
            b.setTextColor(if (sharp) Theme.TEXT else Color.BLACK)
            b.setOnTouchListener { v, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.parent.requestDisallowInterceptTouchEvent(true)
                        val n = 12 * (kbOct + 1) + k
                        down[k] = n
                        an.noteOn(n)
                        v.alpha = 0.55f
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (down[k] >= 0) an.noteOff(down[k])
                        down[k] = -1
                        v.alpha = 1f
                    }
                }
                true
            }
            val lp = LinearLayout.LayoutParams(0, ui.dp(110), 1f)
            lp.setMargins(ui.dp(2), ui.dp(2), ui.dp(2), ui.dp(2))
            kb.addView(b, lp)
        }
        anaBox.addView(kb, ui.fullWidth(4))
        // 4.86: on the Analog synth page the length / bar row sits with the step squares, not at the top
        seqPanel = AnalogSeqPanel(a, e.analogSeq, prep, if (fixed == 1) prep.barRow else null)
        seqPanel.onCleared = { if (::synthRoll.isInitialized) synthRoll.refresh() }
        anaBox.addView(seqPanel.view, ui.fullWidth(8))
        val sq = e.analogSeq
        val synthModel = object : RollModel {
            override fun lenAt(s: Int, n: Int) = sq.lenAt(s, n)
            override fun put(s: Int, n: Int) = sq.set(s, n.coerceIn(24, 96), 1)
            override fun off(s: Int, n: Int) = sq.set(s, n, 0)
            override val canLength = true
            override fun setLength(s: Int, n: Int, l: Int) = sq.set(s, n, l.coerceIn(1, AnalogSeq.MAX_LEN))
            override fun flags(s: Int) = 0
            override val hasFlags = false
            override fun cycleFlags(s: Int) {}
            override val lowest = 24
            override val highest = 96
            override fun audition(n: Int) {
                an.noteOn(n)
                root.postDelayed({ an.noteOff(n) }, 250)
            }
            override fun changed() {
                seqPanel.changedOutside()
                synthRoll.refresh()
            }
        }
        synthRoll = PianoRollPanel(a, "Piano roll", synthModel,
            "Tap cells for notes: several on one step make a chord. Tap a note again to remove it. Drag a note sideways to make it longer. " +
                "The chord type above is added to every note (use Single for your own chords). It shows the bar picked with the bar buttons at the top.",
            true, prep) { bigKeys(false) }
        synthRoll.tint(Inst.color(Inst.SYNTH))
        synthRoll.roll.onSelect = { st -> seqPanel.selected = st }
        synthRoll.fitTo(48)
        anaBox.addView(synthRoll.view, ui.fullWidth(8))

        val panel = ui.panel()
        panel.addView(ui.text("Synth sound", 14f, Inst.color(Inst.SYNTH), true))
        val wr = ui.row()
        val wn = listOf("Sine", "Saw", "Square", "Triangle")
        for (i in wn.indices) {
            val b = ui.button(wn[i]) {
                an.wave = i
                refreshAnalog()
            }
            waveBtns.add(b)
            wr.addView(b, ui.w(1f, 3))
        }
        panel.addView(wr)
        panel.addView(
            sliderLine(
                slider("Volume", { an.volume }, { an.volume = it }),
                slider("Thickness (detune)", { an.detune }, { an.detune = it })
            )
        )
        panel.addView(
            sliderLine(
                slider("Attack", { an.attack }, { an.attack = it }),
                slider("Decay", { an.decay }, { an.decay = it }),
                slider("Sustain", { an.sustain }, { an.sustain = it }),
                slider("Release", { an.release }, { an.release = it })
            )
        )
        panel.addView(
            sliderLine(
                slider("Cutoff", { an.cutoff }, { an.cutoff = it }),
                slider("Resonance", { an.res }, { an.res = it }),
                slider("Filter env", { an.filtEnv }, { an.filtEnv = it })
            )
        )
        val fx = an.fx
        val rev = ui.slider("Reverb", 100, 0, { "$it%" }) { v ->
            fx.a[2] = v / 100f
            fx.on[2] = v > 0
        }
        val dly = ui.slider("Delay", 100, 0, { "$it%" }) { v ->
            fx.a[3] = v / 100f
            fx.on[3] = v > 0
        }
        refreshers.add { rev.set(if (fx.on[2]) (fx.a[2] * 100).toInt() else 0) }
        refreshers.add { dly.set(if (fx.on[3]) (fx.a[3] * 100).toInt() else 0) }
        panel.addView(sliderLine(rev, dly))
        panel.addView(sliderLine(boostSlider({ an.boostDb }, { an.boostDb = it })))
        anaBox.addView(panel, ui.fullWidth(8))

        // ---- the analog keyboard synth section: VCO, voicing, VCF, LFO, delay ----
        val vp = ui.panel()
        vp.addView(ui.text("VCO · voicing", 14f, Inst.color(Inst.SYNTH), true))
        val vr = ui.row()
        for (i in AnalogSynth.VOICINGS.indices) {
            val b = ui.button(AnalogSynth.VOICINGS[i]) {
                an.allOff()
                an.voicing = i
                refreshAnalog()
            }
            b.textSize = 11f
            voiceBtns.add(b)
            vr.addView(b, ui.w(1f, 2))
        }
        vp.addView(vr)
        val orow = ui.row()
        orow.addView(ui.button("VCO octave −") {
            an.octave = (an.octave - 1).coerceAtLeast(-2)
            refreshAnalog()
        }, ui.w(1f, 3))
        vcoOctText = ui.text("", 14f, Theme.TEXT, true)
        vcoOctText.gravity = Gravity.CENTER
        orow.addView(vcoOctText, LinearLayout.LayoutParams(ui.dp(70), LinearLayout.LayoutParams.WRAP_CONTENT))
        orow.addView(ui.button("VCO octave +") {
            an.octave = (an.octave + 1).coerceAtMost(2)
            refreshAnalog()
        }, ui.w(1f, 3))
        vp.addView(orow, ui.fullWidth(4))
        vp.addView(
            sliderLine(
                slider("Portamento", { an.portamento }, { an.portamento = it }),
                slider("VCF drive", { an.drive }, { an.drive = it })
            )
        )
        anaBox.addView(vp, ui.fullWidth(8))

        val lp = ui.panel()
        lp.addView(ui.text("LFO", 14f, Inst.color(Inst.SYNTH), true))
        val lr = ui.row()
        for (i in AnalogSynth.LFO_WAVES.indices) {
            val b = ui.button(AnalogSynth.LFO_WAVES[i]) {
                an.lfoWave = i
                refreshAnalog()
            }
            lfoBtns.add(b)
            lr.addView(b, ui.w(1f, 3))
        }
        lfoSyncBtn = ui.button("Tempo sync") {
            an.lfoSync = !an.lfoSync
            refreshAnalog()
        }
        lr.addView(lfoSyncBtn, ui.w(1.3f, 3))
        lp.addView(lr)
        lp.addView(
            sliderLine(
                slider("Rate", { an.lfoRate }, { an.lfoRate = it }),
                slider("Pitch int", { an.lfoPitch }, { an.lfoPitch = it }),
                slider("Cutoff int", { an.lfoCutoff }, { an.lfoCutoff = it })
            )
        )
        anaBox.addView(lp, ui.fullWidth(8))

        val dp = ui.panel()
        dp.addView(ui.text("Delay (its own)", 14f, Inst.color(Inst.SYNTH), true))
        dp.addView(
            sliderLine(
                slider("Time", { an.delayTime }, { an.delayTime = it }),
                slider("Feedback", { an.delayFb }, { an.delayFb = it })
            )
        )
        anaBox.addView(dp, ui.fullWidth(8))
    }

    private fun refreshAnalog() {
        octText.text = "Octave $kbOct"
        for (i in voiceBtns.indices) ui.styleButton(voiceBtns[i], an.voicing == i)
        for (i in lfoBtns.indices) ui.styleButton(lfoBtns[i], an.lfoWave == i)
        ui.styleButton(lfoSyncBtn, an.lfoSync, Theme.GREEN)
        vcoOctText.text = if (an.octave > 0) "+${an.octave}" else "${an.octave}"
        for (i in waveBtns.indices) ui.styleButton(waveBtns[i], an.wave == i)
        ui.styleButton(aMuteBtn, an.mute, Theme.RED)
        refreshMute()
    }

    // ================= Screen =================

    override fun onShow() {
        for (r in refreshers) r()
        refreshBass()
        refreshAnalog()
        seqPanel.refresh()
        synthRoll.refresh()
        lastState = -1
        refreshTransport()
        showMode(mode)
    }

    override fun onTick() {
        prep.refresh()
        refreshTransport()
        seqPanel.tick()
        val s = if (e.playing) e.curStep else -1
        if (s != playStep) {
            val old = playStep
            playStep = s
            if (old >= 0) paint(old - Pat.base())
            if (s >= 0) paint(s - Pat.base())
            bassRoll.roll.playStep = s
            synthRoll.roll.playStep = s
        }
    }
}
