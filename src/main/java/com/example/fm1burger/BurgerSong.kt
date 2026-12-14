package com.example.fm1burger

/**
 * 3.85 VACUUM for the Burger Studio firmware (Felucca's editor protocol, web/EDITOR_PROTOCOL.md of the firmware repo).
 * This file needs no screen and no Android: what the FM-1 says (read-only commands only: INFO 1, GET 2, DESC 5,
 * TRACK 27, TRACK_PARAM 31, TRACK_STEP 30 as a get), the song it makes of it, and the plan for Home's lanes 1 to 4.
 * BurgerVacuum.kt asks the FM-1 and puts the plan on the lanes.
 *
 * Only the steps come across (when a step plays, and its first note); the sound of a Burger synth does not: it comes
 * live over USB audio (SOUND: MERGED in the Audio box) and is not recorded.
 */

/** One of the FM-1's four tracks: how many steps it loops over, which of them play, and their first note. */
class BurgerTrack(
    val engine: Int,
    val engineName: String,
    val level: Int,                 // the track's level on the FM-1, 0..127
    val mute: Boolean,
    val len: Int,                   // 1..NSTEP: the steps it goes round over
    val on: BooleanArray,           // [len]: this step plays something (a note or a drum hit)
    val note: IntArray              // [len]: its first note (60 when it only has drum hits)
) {
    val used: Boolean get() = on.any { it }
}

class BurgerSong(val bpm: Int, val version: String, val tracks: List<BurgerTrack>)

/** One request and its answer (the answer's bytes after the command), or an IllegalStateException when none comes. */
fun interface BurgerWire {
    fun ask(cmd: Int, args: ByteArray, timeoutMs: Long): ByteArray
}

object BurgerDump {
    /** No Burger Studio firmware there: INFO was not answered. */
    class NoAnswer : Exception("no answer")

    const val TRACKS = 4

    fun v14(r: ByteArray, o: Int): Int = ((r[o].toInt() and 0x7F) or ((r[o + 1].toInt() and 0x7F) shl 7)) - 8192

    private fun str(d: ByteArray, from: Int): Pair<String, Int> {
        var j = from
        while (j < d.size && d[j].toInt() != 0) j++
        return Pair(String(d, from, j - from, Charsets.US_ASCII), j + 1)
    }

    /** DESC's label of parameter [id] in [scope] (the string after the 9 bytes: scope, id, fmt, min, max, default), or null. */
    private fun label(w: BurgerWire, scope: Int, id: Int): String? = try {
        val r = w.ask(5, byteArrayOf(scope.toByte(), id.toByte()), 700)
        if (r.size > 9) str(r, 9).first else null
    } catch (ex: IllegalStateException) {
        null
    }

    /**
     * What a TRACK_STEP answer says: (the step plays something, its first note), or null when the answer is not for
     * [track] / [index] or too short. A TIE or REST step plays nothing; a NOTE step plays its notes, then its drum hits.
     */
    fun parseStep(r: ByteArray, track: Int, index: Int): Pair<Boolean, Int>? {
        if (r.size < 10 || (r[0].toInt() and 0x7F) != track || (r[1].toInt() and 0x7F) != index) return null
        val n = (r[2].toInt() and 0x7F).coerceAtMost(4)
        val time = r[7].toInt() and 0x7F
        var hit = if (r.size > 10) r[10].toInt() and 0x7F else 0
        if (r.size > 12) hit = hit or ((r[12].toInt() and 1) shl 7)
        val plays = time == 0 && (n > 0 || hit != 0)
        val note = if (n > 0) (r[3].toInt() and 0x7F) else 60
        return Pair(plays, note)
    }

    private fun askStep(w: BurgerWire, track: Int, index: Int): Pair<Boolean, Int> {
        for (n in 0 until 3) {
            try {
                val r = w.ask(30, byteArrayOf(track.toByte(), index.toByte()), 700)
                parseStep(r, track, index)?.let { return it }
            } catch (ex: IllegalStateException) {
            }
        }
        throw IllegalStateException("The FM-1 stopped answering while its steps were read (track ${track + 1}, step ${index + 1}). Try again.")
    }

    /** The song, whole: tempo, and the four tracks' steps. NoAnswer: the FM-1 does not answer INFO. */
    fun readSong(w: BurgerWire, progress: (Float) -> Unit): BurgerSong {
        var info: ByteArray? = null
        for (k in 0 until 3) {                       // (the first frame after opening a port can be lost)
            try {
                info = w.ask(1, ByteArray(0), 1500)
                break
            } catch (ex: IllegalStateException) {
            }
        }
        val d = info ?: throw NoAnswer()
        val (version, i0) = str(d, 0)
        if (d.size < i0 + 5) throw IllegalStateException("The FM-1's answer was damaged on the way. Try again.")
        val nEng = d[i0].toInt() and 0x7F
        val gCount = d[i0 + 2].toInt() and 0x7F
        val nStep = (d[i0 + 3].toInt() and 0x7F).coerceAtLeast(1)
        val pE0 = d[i0 + 4].toInt() and 0x7F
        var i = i0 + 5
        val engines = ArrayList<String>()
        for (k in 0 until nEng) {
            if (i >= d.size) break
            val (n, j) = str(d, i)
            engines.add(n)
            i = j
        }
        progress(0.04f)
        // TRACK without a track: the query: selected track, NTRK, then per track engine, preset, level (v14), mute, armed
        val tr = w.ask(27, ByteArray(0), 1500)
        val nTrk = if (tr.size >= 2) (tr[1].toInt() and 0x7F).coerceIn(0, TRACKS) else 0
        if (nTrk == 0 || tr.size < 2 + 6 * nTrk) throw IllegalStateException("The FM-1's answer was damaged on the way. Try again.")
        progress(0.06f)
        // the tempo: global "BPM" (ids 0..2 are BPM, SWG, CLK; the label is checked, so a moved id is found)
        var bpm = 0
        val gIds = (0 until gCount.coerceAtMost(8))
        for (id in gIds) {
            if (label(w, 1, id) == "BPM") {
                try {
                    val g = w.ask(2, byteArrayOf(1, id.toByte()), 700)
                    if (g.size >= 4) bpm = v14(g, 2)
                } catch (ex: IllegalStateException) {
                }
                break
            }
        }
        // LEN: a track parameter (where it is differs between firmware versions: found by its label)
        var lenId = -1
        for (id in 0 until pE0.coerceAtMost(48)) {
            if (label(w, 0, id) == "LEN") {
                lenId = id
                break
            }
        }
        progress(0.1f)
        // each track: its LEN, then its steps 0 until LEN
        val lens = IntArray(nTrk) { 16 }
        if (lenId >= 0) for (t in 0 until nTrk) {
            try {
                val p = w.ask(31, byteArrayOf(t.toByte(), lenId.toByte()), 700)
                if (p.size >= 4) lens[t] = v14(p, 2)
            } catch (ex: IllegalStateException) {
            }
        }
        for (t in 0 until nTrk) lens[t] = lens[t].coerceIn(1, nStep)
        val total = lens.sum().coerceAtLeast(1)
        var done = 0
        val tracks = ArrayList<BurgerTrack>()
        for (t in 0 until nTrk) {
            val o = 2 + 6 * t
            val eng = tr[o].toInt() and 0x7F
            val on = BooleanArray(lens[t])
            val note = IntArray(lens[t]) { 60 }
            for (s in 0 until lens[t]) {
                val (p, n) = askStep(w, t, s)
                on[s] = p
                note[s] = n
                done++
                progress(0.1f + 0.9f * done / total)
            }
            tracks.add(BurgerTrack(eng, engines.getOrNull(eng) ?: "", v14(tr, o + 2).coerceIn(0, 127), tr[o + 4].toInt() != 0, lens[t], on, note))
        }
        return BurgerSong(bpm, version, tracks)
    }
}

/** What each of Home's lanes 1 to 4 becomes: a Sampler track with the steps of FM-1 track 1 to 4. */
object BurgerPlan {
    /** The FM-1's tracks 1..4 go on lanes 1..4. */
    const val LANES = 4

    class Act(val lane: Int, val sampler: Int, val src: BurgerTrack)
    class Result(val acts: List<Act>, val empty: List<Int>, val notes: List<String>)

    /**
     * laneType / laneIdx: Home's lanes as they are; [sample]: the lane type of a Sampler track (Inst.SAMPLE). A Sampler
     * track that a lane after the fourth shows is theirs and is not taken. A track with no step playing leaves its lane empty.
     */
    fun plan(song: BurgerSong, laneType: IntArray, laneIdx: IntArray, tracks: Int, sample: Int): Result {
        val notes = ArrayList<String>()
        val free = ArrayList<Int>()
        for (k in 0 until tracks) if ((LANES until laneType.size).none { laneType[it] == sample && laneIdx[it] == k }) free.add(k)
        val acts = ArrayList<Act>()
        val empty = ArrayList<Int>()
        for (t in 0 until minOf(LANES, song.tracks.size)) {
            val s = song.tracks[t]
            val what = if (s.engineName.isNotEmpty()) "T${t + 1} ${s.engineName}" else "T${t + 1}"
            if (!s.used) {
                empty.add(t)
                notes.add("$what: no step plays. Track ${t + 1} is left empty.")
            } else if (free.isEmpty()) {
                empty.add(t)
                notes.add("$what: no Sampler track is free. Track ${t + 1} is left empty.")
            } else acts.add(Act(t, free.removeAt(0), s))
        }
        return Result(acts, empty, notes)
    }

    /** The FM-1 track's level (0..127) as the Sampler track's volume. */
    fun volume(level: Int): Float = (level / 127f).coerceIn(0f, 1f)

    /** The note of a step as the Sampler step's pitch: middle C (60) is the sound's own pitch. */
    fun pitch(note: Int): Int = (note - 60).coerceIn(-24, 24)
}
