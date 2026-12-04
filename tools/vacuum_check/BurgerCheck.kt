// 3.83: VACUUM for the Burger Studio firmware, checked off the tablet (no Android needed).
// It plays the part of the FM-1 (the editor protocol's answers for INFO, DESC, GET, TRACK, TRACK_PARAM, TRACK_STEP)
// and checks what BurgerDump reads and what BurgerPlan makes of it.
//
//   kotlinc -d out src/main/java/com/example/fm1burger/BurgerSong.kt tools/vacuum_check/BurgerCheck.kt
//   java -cp out:kotlin-stdlib-1.9.24.jar com.example.fm1burger.BurgerCheckKt

package com.example.fm1burger

private var failed = 0
private fun check(ok: Boolean, what: String) {
    if (!ok) {
        failed++
        println("FAILED: $what")
    }
}

private fun v14(v: Int): ByteArray {
    val x = v + 8192
    return byteArrayOf((x and 0x7F).toByte(), ((x shr 7) and 0x7F).toByte())
}

private fun z(s: String): ByteArray = s.toByteArray(Charsets.US_ASCII) + byteArrayOf(0)

/** A step of the fake FM-1: notes (first up to 4), time (0 NOTE, 1 TIE, 2 REST), the drum lane mask. */
private class FStep(val notes: List<Int> = emptyList(), val time: Int = 2, val hit: Int = 0)

private class FakeFm1(val lens: IntArray, val steps: Array<Array<FStep>>, val bpm: Int = 133) : BurgerWire {
    var asked = 0
    var dropNext = 0            // answers that are lost (no answer) before one comes
    var staleStep = false       // the first TRACK_STEP answer is one for another step (a late answer)
    var noLen = false           // firmware where LEN is not found
    var lastCmd = -1
    val cmds = HashSet<Int>()

    override fun ask(cmd: Int, args: ByteArray, timeoutMs: Long): ByteArray {
        asked++
        cmds.add(cmd)
        if (dropNext > 0) {
            dropNext--
            throw IllegalStateException("no answer from the FM-1 (command $cmd)")
        }
        return when (cmd) {
            1 -> z("1.8.2-bs24") + byteArrayOf(14, 114, 27, 64, 106) +
                (0 until 14).map { z("ENG$it") }.reduce { a, b -> a + b } + byteArrayOf(4)
            27 -> byteArrayOf(0, 4) + (0 until 4).map { t ->
                byteArrayOf(if (t == 3) 10 else t.toByte(), 1) + v14(100 + t) + byteArrayOf(if (t == 2) 1 else 0, 0)
            }.reduce { a, b -> a + b }
            5 -> {
                val scope = args[0].toInt()
                val id = args[1].toInt()
                val name = if (scope == 1) (when (id) { 0 -> "BPM"; 1 -> "SWG"; 2 -> "CLK"; else -> "G$id" })
                else (if (id == 19 && !noLen) "LEN" else if (id == 18) "SCL" else "P$id")
                byteArrayOf(args[0], args[1], 0) + v14(0) + v14(100) + v14(0) + z(name) + z("")
            }
            2 -> byteArrayOf(args[0], args[1]) + v14(bpm)
            31 -> byteArrayOf(args[0], args[1]) + v14(lens[args[0].toInt()])
            30 -> {
                val t = args[0].toInt()
                val s = args[1].toInt()
                if (staleStep) {
                    staleStep = false
                    return byteArrayOf(t.toByte(), ((s + 1) and 0x7F).toByte(), 0, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0)
                }
                val st = steps[t][s]
                val n = st.notes.size
                byteArrayOf(t.toByte(), s.toByte(), n.toByte()) +
                    (0 until 4).map { (st.notes.getOrNull(it) ?: 0).toByte() } +
                    byteArrayOf(st.time.toByte(), 0, 96, (st.hit and 127).toByte(), 0, ((st.hit shr 7) and 1).toByte(), 100, 1, 8, 0)
            }
            else -> throw IllegalStateException("no answer from the FM-1 (command $cmd)")
        }
    }
}

private fun rest(n: Int) = Array(n) { FStep() }

fun main() {
    // T1: a synth line of 16 steps (notes on 0, 4, 8, 12; a TIE at 5; a REST elsewhere); T2: 8 steps, a bass on every 2nd;
    // T3: drum hits only (hit mask), muted on the FM-1; T4 (a DRUM engine): nothing plays.
    val t1 = rest(64)
    for (i in intArrayOf(0, 4, 8, 12)) t1[i] = FStep(listOf(64 + i / 4), 0)
    t1[5] = FStep(listOf(70), 1)             // TIE: plays nothing of its own
    val t2 = rest(64)
    for (i in intArrayOf(0, 2, 4, 6)) t2[i] = FStep(listOf(36), 0)
    t2[7] = FStep(listOf(99), 0)             // past LEN? no: LEN 8 means steps 0..7
    val t3 = rest(64)
    t3[0] = FStep(emptyList(), 0, 1)         // a kick (lane 0)
    t3[2] = FStep(emptyList(), 0, 128)       // a hit in the top bit (bit 7 comes in the third byte)
    val t4 = rest(64)
    t4[3] = FStep(listOf(60), 2)             // a REST with a note: plays nothing
    val fm = FakeFm1(intArrayOf(16, 8, 16, 16), arrayOf(t1, t2, t3, t4))
    var last = 0f
    val song = BurgerDump.readSong(fm) { f -> check(f >= last - 1e-6f, "progress goes forward ($last -> $f)"); last = f }
    check(song.bpm == 133, "tempo 133, got ${song.bpm}")
    check(song.version == "1.8.2-bs24", "version, got ${song.version}")
    check(song.tracks.size == 4, "four tracks")
    check(song.tracks[0].len == 16 && song.tracks[1].len == 8, "LENs 16 / 8")
    check(song.tracks[0].on.indices.filter { song.tracks[0].on[it] } == listOf(0, 4, 8, 12), "T1 steps 0 4 8 12 (the TIE at 5 plays nothing), got ${song.tracks[0].on.indices.filter { song.tracks[0].on[it] }}")
    check(song.tracks[0].note[4] == 65 && song.tracks[0].note[12] == 67, "T1 first notes 65 / 67")
    check(song.tracks[1].on.indices.filter { song.tracks[1].on[it] } == listOf(0, 2, 4, 6, 7), "T2 steps 0 2 4 6 7")
    check(song.tracks[2].on.indices.filter { song.tracks[2].on[it] } == listOf(0, 2), "T3 hit-only steps 0 and 2 (hit bit 7 counts)")
    check(song.tracks[2].note[0] == 60, "a hit-only step is note 60")
    check(!song.tracks[3].used, "T4: a REST plays nothing")
    check(song.tracks[0].level == 100 && song.tracks[2].level == 102, "levels from TRACK")
    check(song.tracks[2].mute && !song.tracks[0].mute, "mute from TRACK")
    check(song.tracks[3].engine == 10, "engine byte of T4 is 10")
    check(song.tracks[0].engineName == "ENG0", "engine name from INFO")
    check(fm.cmds == setOf(1, 27, 5, 2, 31, 30), "read-only commands only, asked: ${fm.cmds}")

    // a lost answer is asked again; a late answer for another step is passed over
    val fm2 = FakeFm1(intArrayOf(16, 8, 16, 16), arrayOf(t1, t2, t3, t4))
    fm2.dropNext = 2                          // INFO: the first two tries are lost
    val s2 = BurgerDump.readSong(fm2) { }
    check(s2.tracks[0].on[0] && s2.tracks[1].on[2], "after lost answers the same song")
    val fm3 = FakeFm1(intArrayOf(16, 8, 16, 16), arrayOf(t1, t2, t3, t4))
    fm3.staleStep = true
    val s3 = BurgerDump.readSong(fm3) { }
    check(s3.tracks[0].on[0], "a late answer for another step is passed over")

    // firmware where LEN is not found: 16 steps
    val fm4 = FakeFm1(intArrayOf(16, 8, 16, 16), arrayOf(t1, t2, t3, t4))
    fm4.noLen = true
    val s4 = BurgerDump.readSong(fm4) { }
    check(s4.tracks.all { it.len == 16 }, "no LEN: 16 steps each")

    // nothing answers: NoAnswer, quickly
    val dead = object : BurgerWire {
        override fun ask(cmd: Int, args: ByteArray, timeoutMs: Long): ByteArray = throw IllegalStateException("no answer")
    }
    check(try { BurgerDump.readSong(dead) { }; false } catch (ex: BurgerDump.NoAnswer) { true }, "NoAnswer when INFO is not answered")

    // the FM-1 stops after INFO: a clear message, not a crash
    var n = 0
    val half = object : BurgerWire {
        override fun ask(cmd: Int, args: ByteArray, timeoutMs: Long): ByteArray =
            if (cmd == 30) throw IllegalStateException("no answer") else fm.ask(cmd, args, timeoutMs).also { n++ }
    }
    val msg = try { BurgerDump.readSong(half) { }; "" } catch (ex: IllegalStateException) { ex.message ?: "" }
    check(msg.contains("stopped answering"), "a clear message when the steps stop coming: $msg")

    // the plan: lanes 1..4, Sampler tracks 0..4 free unless a lane after the fourth shows them
    val SAMPLE = 1
    val lt = IntArray(19)
    val li = IntArray(19)
    for (i in 0 until 4) { lt[i] = SAMPLE; li[i] = i }
    lt[4] = 2; li[4] = 0            // a drum lane
    val plan = BurgerPlan.plan(song, lt, li, 5, SAMPLE)
    check(plan.acts.map { it.lane } == listOf(0, 1, 2), "lanes 1-3 get a track, got ${plan.acts.map { it.lane }}")
    check(plan.acts.map { it.sampler } == listOf(0, 1, 2), "Sampler tracks 0 1 2")
    check(plan.empty == listOf(3), "lane 4 is left empty (T4 plays nothing)")
    check(plan.notes.any { it.startsWith("T4") && it.contains("no step plays") }, "T4 is said: ${plan.notes}")
    // a Sampler track shown by a lane after the fourth is theirs
    lt[6] = SAMPLE; li[6] = 0
    val plan2 = BurgerPlan.plan(song, lt, li, 5, SAMPLE)
    check(plan2.acts.map { it.sampler } == listOf(1, 2, 3), "track 0 is lane 7's: not taken, got ${plan2.acts.map { it.sampler }}")
    // no Sampler track free
    val full = IntArray(19) { SAMPLE }
    val fullIdx = IntArray(19) { it % 5 }
    val plan3 = BurgerPlan.plan(song, full, fullIdx, 5, SAMPLE)
    check(plan3.acts.isEmpty() && plan3.empty.size == 4, "none free: no lane takes a track")
    check(plan3.notes.any { it.contains("no Sampler track is free") }, "said: ${plan3.notes}")
    check(BurgerPlan.volume(127) == 1f && BurgerPlan.volume(0) == 0f && BurgerPlan.volume(64) in 0.49f..0.51f, "volume")
    check(BurgerPlan.pitch(60) == 0 && BurgerPlan.pitch(72) == 12 && BurgerPlan.pitch(120) == 24 && BurgerPlan.pitch(0) == -24, "pitch")

    // parseStep refuses an answer for another step or a short one
    check(BurgerDump.parseStep(byteArrayOf(0, 3, 0), 0, 3) == null, "a short answer is refused")
    check(BurgerDump.parseStep(ByteArray(13).also { it[1] = 4 }, 0, 3) == null, "another step is refused")

    println(if (failed == 0) "ALL OK" else "$failed FAILED")
    if (failed != 0) System.exit(1)
}
