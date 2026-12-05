// 3.88: Drumx stem's own effects (FX 10..15) in VACUUM, checked off the tablet (needs only kotlinc, no Android).
//
//   kotlinc -d out src/main/java/com/example/fm1burger/StackSong.kt tools/vacuum_check/StemFxCheck.kt
//   java -cp out:kotlin-stdlib.jar com.example.fm1burger.StemFxCheckKt

package com.example.fm1burger

private var failed = 0
private fun check(ok: Boolean, what: String) {
    if (!ok) {
        failed++
        println("FAILED: $what")
    }
}

private fun track(name: String, vararg sets: Pair<Int, Int>): StackTrack {
    val set = IntArray(25)
    set[StackTrack.ENV_R] = -1; set[StackTrack.ENV_S] = 100; set[StackTrack.ENV_V] = 75; set[StackTrack.ED_LEN] = 100
    set[StackTrack.LEVEL] = 80
    for ((i, x) in sets) set[i] = x
    return StackTrack(1, 4, 0, false, 0L, name, "LEAD", set, BooleanArray(64).also { it[0] = true }, IntArray(64) { 60 })
}

private fun empty() = StackTrack(0, 255, 0, false, 0L, "", "", IntArray(25), BooleanArray(64), IntArray(64))

private fun notesFor(vararg t: StackTrack): List<String> {
    val tr = ArrayList<StackTrack>()
    for (x in t) tr.add(x)
    while (tr.size < 8) tr.add(empty())
    val song = StackSong(120, 2, 16, 50, 1, false, "4.20-stem", tr)
    return VacuumPlan.plan(song, IntArray(8), IntArray(8), 8, 8, { true }, { null }, null).notes
}

fun main() {
    // DJ FILTER: the middle is off; left a Low-pass, right a High-pass; further out, tighter
    check(VacuumPlan.djFilter(0, 0f) == null && VacuumPlan.djFilter(3, 0f) == null && VacuumPlan.djFilter(-3, 0f) == null, "the middle is off")
    val l0 = VacuumPlan.djFilter(-4, VacuumPlan.knobAmount(-4))!!
    val l1 = VacuumPlan.djFilter(-53, VacuumPlan.knobAmount(-53))!!
    val r0 = VacuumPlan.djFilter(4, VacuumPlan.knobAmount(4))!!
    val r1 = VacuumPlan.djFilter(53, VacuumPlan.knobAmount(53))!!
    check(l0.first == 0 && l1.first == 0, "left is the Low-pass")
    check(r0.first == 1 && r1.first == 1, "right is the High-pass")
    check(l1.second < l0.second, "the Low-pass closes (cutoff ${l0.second} -> ${l1.second})")
    check(r1.second > r0.second, "the High-pass opens (cutoff ${r0.second} -> ${r1.second})")
    check(l0.second > 0.85f && l1.second in 0.2f..0.45f, "the Low-pass runs from nearly open to about 400 Hz (${l0.second}, ${l1.second})")
    check(r0.second < 0.2f && r1.second in 0.6f..0.9f, "the High-pass runs from about 30 Hz to about 4 kHz (${r0.second}, ${r1.second})")

    // a conflict with the track's own FILTER knob: the same slot -> blocked; the other slot -> not
    val lp = IntArray(25).also { it[StackTrack.FILTER] = -20; it[StackTrack.FX_A] = 10; it[StackTrack.FX_AK] = -30 }
    check(VacuumPlan.djFilterBlocked(lp, 0), "FILTER Low-pass + DJ FILTER Low-pass: blocked")
    val hp = IntArray(25).also { it[StackTrack.FILTER] = 20; it[StackTrack.FX_A] = 10; it[StackTrack.FX_AK] = -30 }
    check(!VacuumPlan.djFilterBlocked(hp, 0), "FILTER High-pass + DJ FILTER Low-pass: not blocked")
    check(!VacuumPlan.djFilterBlocked(IntArray(25).also { it[StackTrack.FX_A] = 10; it[StackTrack.FX_AK] = -30 }, 0), "no FILTER: not blocked")

    // what the plan says: SQUASH, PUNCH, SUB BOOST, RING MOD by name; PHASER and DJ FILTER nothing
    val n1 = notesFor(
        track("SPACE FX", StackTrack.FX_A to 11, StackTrack.FX_AK to 20, StackTrack.FX_B to 12, StackTrack.FX_BK to -20),
        track("SPACE FX", StackTrack.FX_A to 14, StackTrack.FX_AK to 20, StackTrack.FX_B to 15, StackTrack.FX_BK to 20),
        track("SPACE FX", StackTrack.FX_A to 10, StackTrack.FX_AK to -30, StackTrack.FX_B to 13, StackTrack.FX_BK to 30)
    ).joinToString("\n")
    check(n1.contains("SQUASH") && n1.contains("PUNCH"), "T1 says SQUASH and PUNCH")
    check(n1.contains("SUB BOOST") && n1.contains("RING MOD"), "T2 says SUB BOOST and RING MOD")
    check(!n1.contains("LO-FI"), "nothing is called LO-FI by mistake")
    check(!n1.contains("T3 ") || !n1.lines().first { it.contains("T3 ") }.contains("not carried"), "T3 (DJ FILTER + PHASER) says nothing was lost")
    // a knob in the middle carries nothing, says nothing
    val n2 = notesFor(track("SPACE FX", StackTrack.FX_A to 11, StackTrack.FX_AK to 0)).joinToString("\n")
    check(!n2.contains("SQUASH"), "a knob at the middle says nothing")
    // DJ FILTER blocked by the track's FILTER: said
    val n3 = notesFor(track("SPACE FX", StackTrack.FILTER to -20, StackTrack.FX_A to 10, StackTrack.FX_AK to -30)).joinToString("\n")
    check(n3.contains("DJ FILTER"), "DJ FILTER on top of the same filter is said, not dropped")
    // the old effects are not changed by this
    val n4 = notesFor(track("SPACE FX", StackTrack.FX_A to 4, StackTrack.FX_AK to 20)).joinToString("\n")
    check(n4.contains("TAPE SPEED"), "TAPE SPEED is still said")
    check(StackSounds.FX_NAME.size == 16 && StackSounds.FX_NAME[9] == "LO-FI" && StackSounds.FX_NAME[13] == "PHASER", "the names are in the firmware's order")

    if (failed == 0) println("ALL OK") else println("$failed FAILED")
    System.exit(if (failed == 0) 0 else 1)
}
