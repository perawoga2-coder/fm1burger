package com.example.fm1burger

import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 4.09-pro: the SAMPLE sheet. The SAMPLE button on Home slides it down over the top third of the page; the lanes stay
 * where they are, under it. One row of buttons, as on gear: TRK 1..5 (the track the sound goes to), REC, PLAY, PAUSE,
 * and the waveform of that track. It only uses what the app has already: RecordFlow (the mic), Engine.audition and
 * Engine.pause. Nothing in the sound or the Engine changes.
 */
class SampleSheet(private val a: MainActivity) {

    private val ui = a.ui
    private val e = a.engine
    private val color = Inst.color(Inst.SAMPLE)

    val view: LinearLayout = ui.col()
    private val wave = WaveformView(a)
    private val status: TextView
    private val trkBtns = ArrayList<Button>()
    private val recBtn: Button
    private val playBtn: Button
    private val pauseBtn: Button
    private var trk = 0
    private var shownData: FloatArray? = null
    private var shownTrk = -1
    private var recWas = false

    /** set by Home: close the sheet */
    var onClose: () -> Unit = {}

    val isOpen: Boolean get() = view.visibility == View.VISIBLE

    init {
        view.background = ui.chamfer(Theme.PANEL, 12, color, 2)
        view.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(10))
        view.visibility = View.GONE
        view.isClickable = true            // the sheet takes its own touches; they do not fall through to the lanes

        // top row: SAMPLE, the status, the track buttons, OPEN, X
        val top = ui.row()
        top.gravity = Gravity.CENTER_VERTICAL
        val title = ui.text("SAMPLE", 14f, color, true)
        top.addView(title)
        status = ui.text("", 11f, Theme.DIM)
        status.maxLines = 1
        status.ellipsize = android.text.TextUtils.TruncateAt.END
        top.addView(status, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).also {
            it.marginStart = ui.dp(10)
        })
        top.addView(ui.text("TRK", 11f, Theme.DIM), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).also { it.marginEnd = ui.dp(4) })
        for (k in 0 until Cfg.TRACKS) {
            val b = ui.button("${k + 1}") { pick(k) }
            b.textSize = 13f
            b.minWidth = 0; b.minimumWidth = 0
            b.minHeight = 0; b.minimumHeight = 0
            b.setPadding(ui.dp(10), 0, ui.dp(10), 0)
            trkBtns.add(b)
            top.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, ui.dp(34)).also {
                it.marginEnd = ui.dp(4)
            })
        }
        val open = ui.button("OPEN") { onClose(); a.openSection(1) }
        open.textSize = 12f
        open.minWidth = 0; open.minimumWidth = 0
        open.minHeight = 0; open.minimumHeight = 0
        top.addView(open, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, ui.dp(34)).also {
            it.marginStart = ui.dp(8)
        })
        val close = ui.button("✕") { onClose() }
        close.textSize = 14f
        close.minWidth = 0; close.minimumWidth = 0
        close.minHeight = 0; close.minimumHeight = 0
        top.addView(close, LinearLayout.LayoutParams(ui.dp(40), ui.dp(34)).also { it.marginStart = ui.dp(6) })
        view.addView(top, ui.fullWidth(0))

        // the waveform takes the room that is left
        wave.color = color
        view.addView(wave, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).also {
            it.topMargin = ui.dp(6); it.bottomMargin = ui.dp(8)
        })

        // bottom row: REC, PLAY, PAUSE
        val bot = ui.row()
        bot.gravity = Gravity.CENTER_VERTICAL
        recBtn = ui.button("REC") { rec() }
        playBtn = ui.button("PLAY") { play() }
        pauseBtn = ui.button("PAUSE") { pause() }
        for (b in listOf(recBtn, playBtn, pauseBtn)) {
            b.textSize = 15f
            b.minHeight = 0; b.minimumHeight = 0
            bot.addView(b, LinearLayout.LayoutParams(0, ui.dp(46), 1f).also { it.marginEnd = ui.dp(8) })
        }
        view.addView(bot, ui.fullWidth(0))
        paint()
    }

    private fun pick(k: Int) {
        if (a.recorder.running) { ui.toast("Stop the recording first"); return }
        trk = k
        paint()
    }

    private fun rec() {
        // RecordFlow does the rest (permission, the mic, the clean-up, the sound lands in the picked track)
        a.flow.onRecordButton(trk)
        paint()
    }

    private fun play() {
        val t = e.tracks[trk]
        if (t.data == null) { ui.toast("Sam Track ${trk + 1} is empty. REC to record one."); return }
        e.audition(trk)
    }

    private fun pause() {
        // the same pause as the transport's: freezes the sequencer where it is, or resumes
        if (e.playing) e.pause() else ui.toast("Nothing is playing")
    }

    /** the buttons and the waveform, as they are now */
    fun paint() {
        val recNow = a.recorder.running
        for (k in trkBtns.indices) ui.styleButton(trkBtns[k], k == trk, color)
        ui.styleOutline(recBtn, Theme.RED)
        recBtn.text = if (recNow) "■ STOP" else "● REC"
        ui.styleOutline(playBtn, Theme.NEON)
        ui.styleOutline(pauseBtn, Theme.YELLOW)
        pauseBtn.text = if (e.playing && e.paused) "RESUME" else "PAUSE"
        val t = e.tracks[trk]
        val d = t.data
        if (d !== shownData || trk != shownTrk) {
            shownData = d
            shownTrk = trk
            wave.setData(d)
        }
        status.text = when {
            recNow -> "REC → TRK ${trk + 1}  ${"%.1f".format(a.recorder.seconds)} s"
            d == null -> "TRK ${trk + 1}  empty"
            else -> "TRK ${trk + 1}  ${t.sampleName}"
        }
    }

    /** called by Home's tick while the sheet is open */
    fun tick() {
        if (!isOpen) return
        val recNow = a.recorder.running
        if (recNow || recWas || e.tracks[trk].data !== shownData) paint()
        recWas = recNow
    }
}
