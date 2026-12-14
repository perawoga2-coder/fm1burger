package com.example.fm1burger

import android.app.AlertDialog
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView

/**
 * 3.85 VACUUM FM-1 for an FM-1 running the Burger Studio firmware (BurgerSong.kt has what it reads and the plan).
 * Vacuum.start() sends it here when the FM-1 said BURGER at HELLO; an FM-1 running STACK goes the way it always did.
 *
 * Only reading: nothing is written to the FM-1. The steps of its tracks 1 to 4 (when a step plays, and its first
 * note) go on Home's lanes 1 to 4 as Sampler tracks with no sound of their own: the sound of a Burger synth comes live
 * over USB audio (SOUND: MERGED), played with the steps and not recorded. Nothing is replaced without a yes.
 */
class BurgerVacuum(private val a: MainActivity) {

    private val ui = a.ui
    private val e = a.engine

    fun start() {
        val bar = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal)
        bar.max = 1000
        val what = ui.text("Asking the FM-1 for its steps…", 13f, Theme.DIM)
        val box = ui.col()
        box.setPadding(ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(4))
        box.addView(what)
        box.addView(bar, ui.fullWidth(8))
        val dlg = AlertDialog.Builder(a).setTitle("VACUUM FM-1").setView(box).setCancelable(false).show()
        Thread {
            var song: BurgerSong? = null
            var err: String? = null
            try {
                song = a.sampleLink().dumpBurger { f ->
                    a.runOnUiThread {
                        what.text = "The steps…"
                        bar.progress = (f * 1000).toInt()
                    }
                }
            } catch (ex: BurgerDump.NoAnswer) {
                err = "The FM-1 did not answer.\n\nVACUUM reads the Burger Studio firmware over the USB cable (Bluetooth carries no songs)."
            } catch (ex: Exception) {
                err = ex.message ?: "Something went wrong while reading the FM-1."
            }
            val sg = song
            a.runOnUiThread {
                dlg.dismiss()
                if (err != null || sg == null) {
                    AlertDialog.Builder(a).setTitle("VACUUM FM-1").setMessage(err ?: "No song came.")
                        .setPositiveButton("OK", null).show()
                } else ask(sg)
            }
        }.start()
    }

    /** Always asked: an empty Home first, or lanes 1-4 only. */
    private fun ask(sg: BurgerSong) {
        val plan = BurgerPlan.plan(sg, a.lanes.type, a.lanes.idx, Cfg.TRACKS, Inst.SAMPLE)
        val none = IntArray(a.lanes.type.size)        // (Inst.EMPTY everywhere)
        val planAll = BurgerPlan.plan(sg, none, none, Cfg.TRACKS, Inst.SAMPLE)
        val head = ui.text("The FM-1's steps (tracks 1 to 4) go on tracks 1 to 4 as Sampler tracks with no sound: " +
            "load one with L if you want one. The FM-1's own sound comes in live over USB audio (SOUND: MERGED) and " +
            "plays with them; it is not recorded.\n\n" +
            "CLEAR EVERYTHING: every track, pad, bassline, synth, guitar and the song list are cleared first, so only the " +
            "FM-1's steps play. The library's sounds and the recordings kept in Q1–Q6 stay.\n\n" +
            "TRACKS 1–4 ONLY: tracks 1 to 4 get the steps, the rest stays as it is.", 13f, Theme.TEXT)
        head.setPadding(ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(4))
        val sc = ScrollView(a)
        sc.addView(head)
        AlertDialog.Builder(a).setTitle("Where do the FM-1's steps go? (${sg.version})")
            .setView(sc)
            .setPositiveButton("Clear everything") { _, _ ->
                VacuumApply.clearAll(e, a.lanes)
                apply(sg, planAll, true)
            }
            .setNeutralButton("Tracks 1–4 only") { _, _ -> apply(sg, plan, false) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun apply(sg: BurgerSong, plan: BurgerPlan.Result, cleared: Boolean) {
        val notes = ArrayList(plan.notes)
        if (sg.bpm > 0) {
            if (!e.follow) e.bpm = sg.bpm.coerceIn(40, 240)
            else notes.add("TEMPO ${sg.bpm}: the app follows a clock now, so its tempo is the clock's.")
        } else notes.add("The FM-1 did not say its tempo: the app's tempo stays.")
        BurgerApply.put(e, a.lanes, plan, notes)
        // the pattern is as long as the longest track the FM-1 loops over (its own bars: 16 steps)
        val need = plan.acts.maxOfOrNull { it.src.len } ?: 0
        if (need > Pat.len) Pat.lengths().firstOrNull { it >= need }?.let { a.setPatternLength(it) }
        // the FM-1's sound plays with the steps: live over USB audio (SOUND: MERGED), the way it was if already on
        val live = a.audioBox.sound != AudioBox.SEPARATE
        if (!live) a.audioBox.setSound(AudioBox.MERGED)
        a.homeScreen.refresh()
        a.refreshCurrent()
        val lanes = plan.acts.joinToString(", ") { "lane ${it.lane + 1} (T${it.lane + 1})" }
        val msg = TextView(a)
        msg.text = (if (plan.acts.isEmpty()) "No track got steps." else "The FM-1's steps are on $lanes.") +
            (if (sg.bpm > 0 && !e.follow) " ${sg.bpm} BPM." else "") +
            (if (!live) "\n\nSOUND is MERGED now: the FM-1 plays through the app, live (Audio box)." else "") +
            "\n\nNot carried over: the sound of the synth, its notes after the first of a step, DIV, SWING, GATE, ratchet, " +
            "chance, nudge and parameter locks." +
            (if (notes.isEmpty()) "" else "\n\nTo know:\n• " + notes.joinToString("\n• "))
        msg.textSize = 13f
        msg.setTextColor(Theme.TEXT)
        msg.setPadding(ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(4))
        val sc = ScrollView(a)
        sc.addView(msg)
        AlertDialog.Builder(a).setTitle("VACUUM done").setView(sc).setPositiveButton("OK", null).show()
    }
}

/** The plan put on the engine's Sampler tracks and Home's lanes: the app's own model, as a hand makes it. */
object BurgerApply {
    fun put(e: Engine, lanes: LaneSetup, plan: BurgerPlan.Result, notes: MutableList<String>) {
        for (lane in plan.empty) {
            lanes.type[lane] = Inst.EMPTY
            lanes.idx[lane] = 0
        }
        for (act in plan.acts) {
            val t = e.tracks[act.sampler]
            val s = act.src
            t.freshSound()
            t.clearSteps()
            t.mute = false
            t.volume = BurgerPlan.volume(s.level)
            // the FM-1's steps go round over their own length: the pattern repeats them
            for (k in 0 until Cfg.STEPS) {
                val i = k % s.len
                val st = t.steps[k]
                st.on = s.on[i]
                st.pitch = BurgerPlan.pitch(s.note[i])
                st.level = 1f
            }
            if (t.data != null) notes.add("T${act.lane + 1}: Sampler track ${act.sampler + 1} keeps the sound it had " +
                "(\"${t.sampleName.removeSuffix(".wav")}\"); load another with L if you want.")
            lanes.type[act.lane] = Inst.SAMPLE
            lanes.idx[act.lane] = act.sampler
        }
    }
}
