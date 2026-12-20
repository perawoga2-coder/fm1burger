package com.example.fm1burger

import android.app.AlertDialog
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout

/** 4.82 CHOP: the cut points of each Sam Track (kept while its sound stays the same) */
object ChopMem {
    val cuts = Array(Cfg.TRACKS) { ArrayList<Float>() }
    private val names = arrayOfNulls<String>(Cfg.TRACKS)
    @Volatile var on = false

    /** the cuts of track [t]; a different sound starts without cuts */
    fun of(t: Int, sampleName: String): ArrayList<Float> {
        if (names[t] != sampleName) {
            cuts[t].clear()
            names[t] = sampleName
        }
        return cuts[t]
    }
}

/**
 * CHOP on the SAMPLE page and the MPC page: [CHOP] turns it on; a tap on the waveform adds a cut, a tap on a cut takes it
 * out, a drag moves it (in or out); AUTO 4 / 8 / 16 cuts the kept part in equal pieces; HOLD a piece: it plays, and
 * COPY AND SEND makes it a new sound and puts it on the pad you pick (bank A or B).
 */
class ChopBar(private val a: MainActivity, private val wave: WaveformView, private val track: () -> Int) {

    private val ui = a.ui
    val view = ui.row()
    private val chopBtn: Button
    private val others = ArrayList<Button>()

    init {
        chopBtn = ui.button("CHOP") { ChopMem.on = !ChopMem.on; refresh() }
        view.addView(chopBtn, LinearLayout.LayoutParams(0, ui.dp(36), 1.3f).also { it.setMargins(ui.dp(2), ui.dp(4), ui.dp(2), 0) })
        for (n in intArrayOf(4, 8, 16)) {
            val b = ui.button("÷$n") { auto(n) }
            others.add(b)
            view.addView(b, LinearLayout.LayoutParams(0, ui.dp(36), 1f).also { it.setMargins(ui.dp(2), ui.dp(4), ui.dp(2), 0) })
        }
        val c = ui.button("CLEAR") { cuts().clear(); wave.invalidate(); refresh() }
        others.add(c)
        view.addView(c, LinearLayout.LayoutParams(0, ui.dp(36), 1.2f).also { it.setMargins(ui.dp(2), ui.dp(4), ui.dp(2), 0) })
        for (b in listOf(chopBtn) + others) {
            b.textSize = 12f
            b.minHeight = 0
            b.minimumHeight = 0
            b.minWidth = 0
            b.minimumWidth = 0
            b.setPadding(0, 0, 0, 0)
        }
        wave.onChopHold = { from, to -> hold(from, to) }
    }

    private fun t() = a.engine.tracks[track().coerceIn(0, Cfg.TRACKS - 1)]

    private fun cuts(): ArrayList<Float> = ChopMem.of(track().coerceIn(0, Cfg.TRACKS - 1), t().sampleName)

    /** call when the page refreshes (the track or its sound may have changed) */
    fun refresh() {
        wave.chopCuts = cuts()
        wave.chopOn = ChopMem.on
        ui.styleButton(chopBtn, ChopMem.on, Color.parseColor("#FF3D8B"))
        for (b in others) b.alpha = if (ChopMem.on) 1f else 0.45f
        wave.invalidate()
    }

    private fun auto(n: Int) {
        val tt = t()
        if (tt.data == null) return ui.toast("No sound on this track")
        ChopMem.on = true
        val c = cuts()
        c.clear()
        for (k in 1 until n) c.add(tt.start + (tt.end - tt.start) * k / n)
        refresh()
    }

    /** a piece was held: it plays; COPY AND SEND */
    private fun hold(from: Float, to: Float) {
        val d = t().data ?: return
        val i0 = (from * d.size).toInt().coerceIn(0, d.size)
        val i1 = (to * d.size).toInt().coerceIn(0, d.size)
        if (i1 - i0 < 64) return
        val piece = d.copyOfRange(i0, i1)
        val fade = minOf(96, piece.size / 4)
        for (k in 0 until fade) {                       // a short fade at both ends: no click on the pad
            val g = k / fade.toFloat()
            piece[k] *= g
            piece[piece.size - 1 - k] *= g
        }
        a.engine.previewPlay(piece)
        val secs = String.format(java.util.Locale.US, "%.2f S", piece.size / Cfg.SR.toDouble())
        AlertDialog.Builder(a)
            .setTitle("PIECE · $secs")
            .setPositiveButton("COPY AND SEND") { _, _ -> pickPad(piece) }
            .setNeutralButton("HEAR") { _, _ -> a.engine.previewPlay(piece) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pickPad(piece: FloatArray) {
        var bank = 0
        val box = ui.col()
        box.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
        val bankRow = ui.row()
        val bBtns = ArrayList<Button>()
        val grid = ui.col()
        lateinit var dlg: AlertDialog
        fun draw() {
            for ((k, b) in bBtns.withIndex()) ui.styleButton(b, k == bank, Theme.NEON)
            grid.removeAllViews()
            for (r in 0 until 4) {
                val row = ui.row()
                for (cc in 0 until 4) {
                    val q = bank * Cfg.PAD_BANK + r * 4 + cc
                    val has = a.engine.pads[q].data != null
                    val b = ui.button(Cfg.padName(q) + if (has) " ●" else "") {
                        if (has) {
                            AlertDialog.Builder(a)
                                .setTitle("Pad ${Cfg.padName(q)} has a sound")
                                .setMessage("Replace it with this piece?")
                                .setPositiveButton("REPLACE") { _, _ -> dlg.dismiss(); send(piece, q) }
                                .setNegativeButton("Cancel", null)
                                .show()
                        } else {
                            dlg.dismiss()
                            send(piece, q)
                        }
                    }
                    b.textSize = 15f
                    row.addView(b, LinearLayout.LayoutParams(0, ui.dp(54), 1f).also { it.setMargins(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(3)) })
                }
                grid.addView(row, ui.fullWidth(0))
            }
        }
        for ((k, n) in listOf("A", "B").withIndex()) {
            val b = ui.button(n) { bank = k; draw() }
            bBtns.add(b)
            bankRow.addView(b, LinearLayout.LayoutParams(0, ui.dp(40), 1f).also { it.setMargins(ui.dp(3), 0, ui.dp(3), ui.dp(6)) })
        }
        box.addView(bankRow, ui.fullWidth(0))
        box.addView(grid, ui.fullWidth(0))
        draw()
        dlg = AlertDialog.Builder(a)
            .setTitle("SEND TO PAD")
            .setView(box)
            .setNegativeButton("Cancel", null)
            .create()
        dlg.show()
    }

    private fun send(piece: FloatArray, q: Int) {
        val base = t().sampleName.removeSuffix(".wav").ifEmpty { "Sound" }
        Thread {
            val f = try { a.store.saveNew("$base edit", piece, Cfg.SR) } catch (ex: Exception) { null }
            a.runOnUiThread {
                if (f == null) ui.toast("Could not make the sound")
                else {
                    a.assignPad(q, f)
                    a.libraryScreen.refresh()
                    ui.toast("PAD ${Cfg.padName(q)}: ${f.nameWithoutExtension}")
                }
            }
        }.start()
    }
}
