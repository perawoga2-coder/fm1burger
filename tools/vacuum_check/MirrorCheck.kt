import com.example.fm1burger.MirrorCodec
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
    println(if (fails == 0) "ALL OK" else "$fails FAILED")
    if (fails != 0) System.exit(1)
}
