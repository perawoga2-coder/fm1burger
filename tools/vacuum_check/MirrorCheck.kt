import com.example.fm1burger.MirrorCodec
import com.example.fm1burger.MonitorFrame
import com.example.fm1burger.MonitorGrid
import com.example.fm1burger.MirrorScreen
import java.io.File
import java.util.zip.CRC32

/**
 * 3.70 FM MONITOR's check, off the tablet (MirrorCodec.kt is pure Kotlin: no Android classes needed).
 *   kotlinc -d out src/main/java/com/example/fm1burger/MirrorCodec.kt tools/vacuum_check/MirrorCheck.kt
 *   java -cp out:kotlin-stdlib.jar MirrorCheckKt tools/vacuum_check/mirror
 * mirror/mirror_N.syx: what a STACK 4.19-beta simulator sent over the mirror (its app/tests/mirror.txt: the play page, the
 * player's hands, a slow link that drops frames and has the screen drawn again, the mushroom view closed). mirror_N.crc: the
 * CRC-32 of the screen the simulator had at the end, as 240 x 240 ARGB (4 bytes a pixel, A R G B). The decoded picture must
 * be the same, pixel by pixel. Also: the requests are byte for byte what fm1-base's own tool sends, a damaged frame is
 * counted and not drawn, a lost frame is noticed (the app asks for the screen again), and pack7 goes both ways.
 * 3.84 (several FM-1s on a hub): MonitorGrid.kt is compiled with it (add it to the kotlinc line); the cells of 1 to 4 screens
 * on displays of many sizes do not overlap and stay inside; and screens fed in turn, one stream each, do not mix.
 * 3.86: the MOTHER / SLAVE buttons on each screen (MonitorGrid.roleButtons / hitRole) stay in the strip and are found by a tap.
 * 3.90: the frame round one FM-1's screen (MonitorFrame.kt, add it to the kotlinc line): header, square slot, four panels and
 * the band are inside the display, do not overlap, and a tall display gets no side panels.
 */
private var fails = 0
private fun ok(what: String, good: Boolean) {
    println((if (good) "  ok " else "FAIL ") + what)
    if (!good) fails++
}

private fun split(b: ByteArray): List<ByteArray> {
    val out = ArrayList<ByteArray>()
    var start = -1
    for (i in b.indices) {
        val v = b[i].toInt() and 0xFF
        if (v == 0xF0) start = i
        else if (v == 0xF7 && start >= 0) {
            out.add(b.copyOfRange(start + 1, i))
            start = -1
        }
    }
    return out
}

private fun crcOf(s: MirrorScreen): String {
    val px = IntArray(240 * 240)
    s.snapshot(px)
    val c = CRC32()
    val b = ByteArray(4)
    for (v in px) {
        b[0] = (v ushr 24).toByte(); b[1] = (v ushr 16).toByte(); b[2] = (v ushr 8).toByte(); b[3] = v.toByte()
        c.update(b)
    }
    return "%08x".format(c.value)
}

private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

fun main(args: Array<String>) {
    val dir = File(if (args.isNotEmpty()) args[0] else "tools/vacuum_check/mirror")
    // the requests, as fm1-base's tools/fm1_backup.py frame(0x50, op) makes them (between F0 and F7)
    ok("REQ off", hex(MirrorCodec.request(MirrorCodec.OFF)) == "0032410a000000007f01")
    ok("REQ on", hex(MirrorCodec.request(MirrorCodec.ON)) == "0032410a000040007e01")
    ok("REQ refresh", hex(MirrorCodec.request(MirrorCodec.REFRESH)) == "0032410a000000017d01")
    // pack7 both ways, every length
    var rt = true
    for (n in 0..40) {
        val d = ByteArray(n) { (it * 37 + n * 11).toByte() }
        val u = MirrorCodec.unpack7(MirrorCodec.pack7(d))
        rt = rt && u.size >= n && u.copyOf(n).contentEquals(d) && MirrorCodec.pack7(d).all { it.toInt() in 0..0x7F }
    }
    ok("pack7 round trip", rt)
    for (k in 1..4) {
        val syx = File(dir, "mirror_$k.syx")
        val want = File(dir, "mirror_$k.crc").readText().trim()
        val s = MirrorScreen()
        var asked = 0
        s.onGap = { asked++ }
        val msgs = split(syx.readBytes())
        for (m in msgs) s.feed(m)
        val got = crcOf(s)
        ok("mirror_$k: ${msgs.size} messages, ${s.rects} rects, the screen is the same, pixel by pixel", got == want && s.bad == 0)
        if (got != want) println("     decoded $got, simulator $want, bad ${s.bad}, gaps ${s.gaps}")
        if (k == 1) ok("mirror_1: the hello came (version ${s.helloVersion})", s.helloVersion >= 5 && s.helloOn)
    }
    // a lost frame: the stream with one picture frame left out is noticed, once, and asks for the screen again
    run {
        val msgs = split(File(dir, "mirror_2.syx").readBytes())
        val s = MirrorScreen()
        var asked = 0
        s.onGap = { asked++ }
        var dropped = false
        var picture = 0
        for (m in msgs) {
            val f = MirrorCodec.parse(m)
            if (!dropped && f != null && f.cmd == MirrorCodec.RECT) {
                picture++
                if (picture == 10) { dropped = true; continue }
            }
            s.feed(m)
        }
        ok("a lost frame is noticed (gaps ${s.gaps}, asked $asked)", s.gaps == 1 && asked >= 1)
        s.resync()
    }
    // a damaged frame: a byte changed inside a picture frame; counted, the viewer asks again, nothing thrown
    run {
        val msgs = split(File(dir, "mirror_2.syx").readBytes())
        val s = MirrorScreen()
        var asked = 0
        s.onGap = { asked++ }
        var hit = false
        for (m in msgs) {
            val f = MirrorCodec.parse(m)
            if (!hit && f != null && f.cmd == MirrorCodec.RECT && m.size > 30) {
                hit = true
                val d = m.copyOf()
                d[20] = (d[20].toInt() xor 0x15).toByte()
                s.feed(d)
            } else s.feed(m)
        }
        ok("a damaged frame is counted (bad ${s.bad}) and asked for again ($asked)", s.bad >= 1 && asked >= 1)
    }
    // other SysEx is not the mirror's: not taken
    run {
        val s = MirrorScreen()
        ok("STACK's own SysEx is passed over", !s.feed(byteArrayOf(0x7D, 0x46, 0x4C, 0x1E, 0, 0)) && s.frames == 0)
    }
    // 3.84: several FM-1s. Streams of different FM-1s, fed in turn message by message, each into its own screen: no mixing
    run {
        val ms = (1..4).map { k -> split(File(dir, "mirror_$k.syx").readBytes()) }
        val screens = (1..4).map { MirrorScreen() }
        var more = true
        var i = 0
        while (more) {
            more = false
            for (k in 0..3) if (i < ms[k].size) { screens[k].feed(ms[k][i]); more = true }
            i++
        }
        var same = true
        for (k in 0..3) {
            val want = File(dir, "mirror_${k + 1}.crc").readText().trim()
            if (crcOf(screens[k]) != want || screens[k].bad != 0) same = false
        }
        ok("four FM-1s fed in turn: every screen is its own, pixel by pixel", same)
        ok("a frame of one FM-1 does not count as the other's gap", screens.all { it.gaps == 0 })
    }
    // 3.84: the cells
    run {
        val sizes = listOf(1280 to 800, 800 to 1280, 1281 to 801, 801 to 1281, 600 to 600, 2000 to 1200)
        var allOk = true
        var why = ""
        for ((w, h) in sizes) for (n in 1..4) {
            val bar = if (n >= 2) 120 else 0
            val c = MonitorGrid.cells(n, w, h, bar)
            if (c.size != n) { allOk = false; why = "$n on ${w}x$h gives ${c.size}"; continue }
            for (x in c) if (x.l < 0 || x.t < bar && n >= 2 || x.r > w || x.b > h || x.w <= 0 || x.h <= 0) { allOk = false; why = "$n on ${w}x$h out of bounds" }
            for (p in c.indices) for (q in p + 1 until c.size) {
                val a = c[p]; val b = c[q]
                if (a.l < b.r && b.l < a.r && a.t < b.b && b.t < a.b) { allOk = false; why = "$n on ${w}x$h overlap $p/$q" }
            }
            var area = 0L
            for (x in c) area += x.w.toLong() * x.h
            val whole = w.toLong() * (h - bar)
            if (n != 3 && area != whole) { allOk = false; why = "$n on ${w}x$h leaves a gap ($area of $whole)" }
            for (x in c) {
                val pic = MonitorGrid.picture(x, if (n >= 2) 24 else 0)
                val strip = if (n >= 2) 24 else 0
                if (pic[2] > x.w || pic[2] > x.h - strip || pic[0] < x.l || pic[0] + pic[2] > x.r || pic[1] < x.t + strip || pic[1] + pic[2] > x.b) {
                    allOk = false; why = "$n on ${w}x$h: the picture leaves its cell"
                }
            }
        }
        ok("cells for 1 to 4 screens on 6 display sizes: inside, no overlap, no gap" + (if (why.isEmpty()) "" else " ($why)"), allOk)
        val one = MonitorGrid.cells(1, 1280, 800, 120)
        ok("one FM-1 has the whole display, bar or not (as before 3.84)", one.size == 1 && one[0].l == 0 && one[0].t == 0 && one[0].r == 1280 && one[0].b == 800)
        val two = MonitorGrid.cells(2, 1280, 800, 120)
        ok("two on a wide display sit side by side", two[0].r == two[1].l && two[0].t == two[1].t)
        val twoTall = MonitorGrid.cells(2, 800, 1280, 120)
        ok("two on a tall display sit one above the other", twoTall[0].b == twoTall[1].t && twoTall[0].l == twoTall[1].l)
        val four = MonitorGrid.cells(4, 1280, 800, 120)
        ok("four make a 2 x 2, row by row", four[0].r == four[1].l && four[2].r == four[3].l && four[0].b == four[2].t && four[1].l == four[3].l)
        ok("three use the first three cells of the 2 x 2", MonitorGrid.cells(3, 1280, 800, 120).size == 3)
        ok("none for none, and never more than four", MonitorGrid.cells(0, 1280, 800, 120).isEmpty() && MonitorGrid.cells(9, 1280, 800, 120).size == 4)
        ok("a tap finds its cell (and none on the bar)",
            MonitorGrid.hit(four, 10, 130) == 0 && MonitorGrid.hit(four, 1270, 130) == 1 && MonitorGrid.hit(four, 10, 790) == 2 &&
                MonitorGrid.hit(four, 1270, 790) == 3 && MonitorGrid.hit(four, 600, 50) == -1)
    }
        // 3.86: the MOTHER / SLAVE buttons in each cell's name strip
        run {
            var good = true
            var why = ""
            val sizes = listOf(1280 to 800, 800 to 1280, 1281 to 801, 600 to 600, 2000 to 1200)
            for ((w, h) in sizes) for (n in 2..4) {
                val cs = MonitorGrid.cells(n, w, h, 120)
                for (i in cs.indices) {
                    val b = MonitorGrid.roleButtons(cs[i], 40, 4, 84)
                    val m = b[0]; val s2 = b[1]
                    if (m.w <= 0 || s2.w <= 0 || m.h <= 0) { good = false; why = "$n on ${w}x$h: empty button" }
                    for (r in b) if (r.l < cs[i].l || r.r > cs[i].r || r.t < cs[i].t || r.b > cs[i].t + 40) { good = false; why = "$n on ${w}x$h: button leaves the strip" }
                    if (m.r > s2.l) { good = false; why = "$n on ${w}x$h: buttons overlap" }
                    val cx = { r: MonitorGrid.Cell -> (r.l + r.r) / 2 }
                    val cy = { r: MonitorGrid.Cell -> (r.t + r.b) / 2 }
                    if (MonitorGrid.hitRole(cs, 40, 4, 84, cx(m), cy(m)) != i * 2) { good = false; why = "$n on ${w}x$h: MOTHER not found in $i" }
                    if (MonitorGrid.hitRole(cs, 40, 4, 84, cx(s2), cy(s2)) != i * 2 + 1) { good = false; why = "$n on ${w}x$h: SLAVE not found in $i" }
                    if (MonitorGrid.hitRole(cs, 40, 4, 84, cs[i].l + 6, cs[i].t + 20) != -1) { good = false; why = "$n on ${w}x$h: the name opened a button" }
                    if (MonitorGrid.hitRole(cs, 40, 4, 84, cs[i].l + cs[i].w / 2, cs[i].t + 40 + (cs[i].h - 40) / 2) != -1) { good = false; why = "$n on ${w}x$h: the picture hit a button" }
                }
            }
            ok("role buttons: inside the strip, apart, found by a tap; name and picture do not hit them" + (if (why.isEmpty()) "" else " ($why)"), good)
        }
    // 3.90: the frame round one FM-1's screen
    run {
        var good = true
        var why = ""
        val sizes = listOf(1280 to 800, 2000 to 1200, 2560 to 1600, 1000 to 700, 800 to 1280, 1200 to 1920, 600 to 600, 400 to 300, 100 to 100)
        for ((w, h) in sizes) {
            val ly = MonitorFrame.layout(w, h, 72, 10, 10, 170)
            val all = ArrayList<MonitorGrid.Cell>()
            all.add(ly.head); all.add(ly.foot); all.add(ly.slot); all.addAll(ly.panels)
            for (c in all) if (c.l < 0 || c.t < 0 || c.r > w || c.b > h || c.w < 0 || c.h < 0) { good = false; why = "${w}x$h: a part leaves the display" }
            if (ly.slot.w != ly.slot.h) { good = false; why = "${w}x$h: the slot is not square" }
            if (ly.slot.w > 0 && (ly.slot.t < ly.head.b || ly.slot.b > ly.foot.t)) { good = false; why = "${w}x$h: the slot is over the header or the band" }
            if (ly.head.h > 0 && ly.foot.h > 0 && ly.head.b > ly.foot.t) { good = false; why = "${w}x$h: header and band overlap" }
            if (ly.panels.isNotEmpty() && ly.panels.size != 4) { good = false; why = "${w}x$h: ${ly.panels.size} panels" }
            val body = ArrayList<MonitorGrid.Cell>(); body.add(ly.slot); body.addAll(ly.panels)
            for (i in body.indices) for (j in i + 1 until body.size) {
                val x = body[i]; val y = body[j]
                if (x.w > 0 && x.h > 0 && y.w > 0 && y.h > 0 && x.l < y.r && y.l < x.r && x.t < y.b && y.t < x.b) { good = false; why = "${w}x$h: parts $i and $j overlap" }
            }
            for (p in ly.panels) if (p.w < 170) { good = false; why = "${w}x$h: a panel is narrower than 170" }
            if (h >= 300 && w >= 400 && ly.slot.w > 0 && Math.abs((ly.slot.l + ly.slot.r) - w) > 1) { good = false; why = "${w}x$h: the slot is not in the middle" }
        }
        ok("frame: parts inside the display, apart, the slot square and between the header and the band" + (if (why.isEmpty()) "" else " ($why)"), good)
        val wide = MonitorFrame.layout(1280, 800, 72, 10, 10, 170)
        val tall = MonitorFrame.layout(800, 1280, 72, 10, 10, 170)
        ok("frame: a wide display has 4 panels at the sides, a tall one none", wide.panels.size == 4 && tall.panels.isEmpty())
        ok("frame: panel 1 and 3 on the left, 2 and 4 on the right, 1 and 2 above 3 and 4",
            wide.panels[0].r <= wide.slot.l && wide.panels[2].r <= wide.slot.l && wide.panels[1].l >= wide.slot.r && wide.panels[3].l >= wide.slot.r &&
                wide.panels[0].b <= wide.panels[2].t && wide.panels[1].b <= wide.panels[3].t)
        ok("frame: the header is 72 high (the EXIT button is 12 + 48)", wide.head.h == 72 && wide.foot.h == 10)
    }
    println(if (fails == 0) "ALL OK" else "$fails FAILED")
    if (fails != 0) System.exit(1)
}
