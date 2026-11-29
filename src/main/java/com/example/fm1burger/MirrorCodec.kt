package com.example.fm1burger

/**
 * 3.70 FM MONITOR, the wire format: the FM-1's screen over the USB cable, as fm1-base's screen mirror sends it
 * (device/mirror.c; STACK 4.19-beta or newer has it built in). Pure Kotlin, no Android classes, so a plain JVM can
 * check it (tools/vacuum_check/MirrorCheck.kt).
 *
 * Every message, both ways, is a SysEx whose body (between F0 and F7) is
 *     pack7( 00 59 cmd len24 body ~sum8(body) )
 * pack7 is a bit stream, 8-bit bytes cut into 7-bit pieces (not STACK's own 7-to-8 packing of its song messages).
 * The app sends only command 0x50 (REQ): body one byte, 0 off, 1 on (also the keep-alive: at least every 6 s or it
 * goes off), 2 refresh (on, and the whole screen again). The FM-1 sends:
 *   0x50 hello: version, on, width - 1, height - 1
 *   0x51 rect: x, y, w, h, seq, then the pixels of the w x h rectangle row by row, run-length coded RGB565
 *   0x52 fill: x, y, w, h, seq, colour (RGB565, high byte first)
 *   0x53 input: the panel's state (not used here)
 * seq counts rects and fills (mod 256): a gap means one went missing, the app asks for a refresh.
 * The pixel code (state per rect: the colour now 0, a 64-entry cache of colours all 0):
 *   0nnnnnnn          n + 1 more pixels of the colour now
 *   10iiiiii          the colour now = cache[i]; one pixel of it
 *   11nnnnnn hi lo    the colour now = hi << 8 | lo, put in cache[hash(colour)]; n + 1 pixels of it
 *   hash(c) = (c * 40503) >> 10 & 63 (32-bit unsigned)
 */
object MirrorCodec {
    const val REQ = 0x50
    const val RECT = 0x51
    const val FILL = 0x52
    const val INPUT = 0x53
    const val W = 240
    const val H = 240

    /** The REQ ops. */
    const val OFF = 0
    const val ON = 1
    const val REFRESH = 2

    /** 8-bit bytes into 7-bit ones (a bit stream, low bits first). */
    fun pack7(data: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(data.size * 8 / 7 + 2)
        var acc = 0
        var nb = 0
        for (v in data) {
            acc = acc or ((v.toInt() and 0xFF) shl nb)
            nb += 8
            while (nb >= 7) {
                out.write(acc and 0x7F)
                acc = acc ushr 7
                nb -= 7
            }
        }
        if (nb > 0) out.write(acc and 0x7F)
        return out.toByteArray()
    }

    /** 7-bit bytes back into 8-bit ones; what is left over (under 8 bits) is dropped. */
    fun unpack7(s: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(s.size * 7 / 8 + 1)
        var acc = 0
        var nb = 0
        for (v in s) {
            acc = acc or ((v.toInt() and 0x7F) shl nb)
            nb += 7
            while (nb >= 8) {
                out.write(acc and 0xFF)
                acc = acc ushr 8
                nb -= 8
            }
        }
        return out.toByteArray()
    }

    /** A message to the FM-1: its body for MidiLink (without F0 / F7). */
    fun message(cmd: Int, body: ByteArray): ByteArray {
        val n = body.size
        val m = ByteArray(n + 7)
        m[0] = 0x00
        m[1] = 0x59
        m[2] = cmd.toByte()
        m[3] = n.toByte()
        m[4] = (n shr 8).toByte()
        m[5] = 0
        System.arraycopy(body, 0, m, 6, n)
        var sum = 0
        for (b in body) sum += b.toInt() and 0xFF
        m[6 + n] = sum.inv().toByte()
        return pack7(m)
    }

    fun request(op: Int): ByteArray = message(REQ, byteArrayOf(op.toByte()))

    /** Command and body of one message from the FM-1, or null: not the mirror's, or damaged (bad: told apart by [check]). */
    class Frame(val cmd: Int, val body: ByteArray)

    /** 0: a frame, 1: not the mirror's (another SysEx), 2: damaged. */
    fun check(sx: ByteArray): Int {
        if (sx.isEmpty() || sx[0].toInt() != 0) return 1                    // (STACK's own messages start with 7D)
        val u = unpack7(sx)
        if (u.size < 7 || u[0].toInt() != 0 || u[1].toInt() != 0x59) return 1
        val n = (u[3].toInt() and 0xFF) or ((u[4].toInt() and 0xFF) shl 8) or ((u[5].toInt() and 0xFF) shl 16)
        if (n + 7 != u.size) return 2
        var sum = 0
        for (i in 6 until 6 + n) sum += u[i].toInt() and 0xFF
        return if ((sum.inv() and 0xFF) == (u[6 + n].toInt() and 0xFF)) 0 else 2
    }

    fun parse(sx: ByteArray): Frame? {
        if (check(sx) != 0) return null
        val u = unpack7(sx)
        val n = (u[3].toInt() and 0xFF) or ((u[4].toInt() and 0xFF) shl 8) or ((u[5].toInt() and 0xFF) shl 16)
        return Frame(u[2].toInt() and 0xFF, u.copyOfRange(6, 6 + n))
    }

    internal fun hash(c: Int): Int = ((c * 40503) ushr 10) and 63

    /** RGB565 into ARGB, as a viewer shows it (the top bits spread over the low ones). */
    private val R5 = IntArray(32) { (it * 255 + 15) / 31 }
    private val G6 = IntArray(64) { (it * 255 + 31) / 63 }
    fun argb(c: Int): Int = (0xFF shl 24) or (R5[(c ushr 11) and 31] shl 16) or (G6[(c ushr 5) and 63] shl 8) or R5[c and 31]
}

/**
 * The FM-1's screen as the frames give it, 240 x 240, ARGB. [feed] takes one message from the FM-1 (the bytes between F0
 * and F7) on any thread; [snapshot] copies the picture for the screen's thread.
 */
class MirrorScreen {
    private val px = IntArray(MirrorCodec.W * MirrorCodec.H)
    private var seq = -1
    private val cache = IntArray(64)

    @Volatile var frames = 0
        private set
    @Volatile var rects = 0
        private set
    @Volatile var bad = 0
        private set
    @Volatile var gaps = 0
        private set
    /** The time (ms, System.currentTimeMillis) the last frame of any kind came, or 0. */
    @Volatile var lastFrameMs = 0L
        private set
    /** The time the last picture frame (a rect or a fill) came, or 0: the screen has been given at least once. */
    @Volatile var lastPictureMs = 0L
        private set
    /** The FM-1's hello: its mirror version, and whether it is on. 0 / false: not heard. */
    @Volatile var helloVersion = 0
        private set
    @Volatile var helloOn = false
        private set

    /** A rect or a fill landed (any thread). */
    @Volatile var onPicture: (() -> Unit)? = null
    /** A frame went missing or was damaged: the screen should be asked for again (any thread). */
    @Volatile var onGap: (() -> Unit)? = null
    @Volatile var onHello: (() -> Unit)? = null

    /** A new link (a new request, or another cable): the next frame's seq is whatever it is. */
    fun resync() {
        synchronized(this) { seq = -1 }
    }

    /** One message; true when it was the mirror's. */
    fun feed(sx: ByteArray): Boolean {
        val k = MirrorCodec.check(sx)
        if (k == 1) return false
        if (k == 2) {
            bad++
            onGap?.invoke()
            return true
        }
        val f = MirrorCodec.parse(sx) ?: return false
        val b = f.body
        frames++
        lastFrameMs = System.currentTimeMillis()
        var gap = false
        var picture = false
        when (f.cmd) {
            MirrorCodec.RECT, MirrorCodec.FILL -> {
                if (b.size < 5) {
                    bad++
                    gap = true
                } else synchronized(this) {
                    val s = b[4].toInt() and 0xFF
                    if (seq >= 0 && s != seq) {
                        gaps++
                        gap = true
                    }
                    seq = (s + 1) and 255
                    if (f.cmd == MirrorCodec.RECT) {
                        if (rect(b)) {
                            rects++
                            picture = true
                        } else {
                            bad++
                            gap = true
                        }
                    } else if (b.size >= 7) {
                        fill(b)
                        picture = true
                    } else {
                        bad++
                        gap = true
                    }
                }
            }
            MirrorCodec.REQ -> if (b.size >= 4) {
                helloVersion = b[0].toInt() and 0xFF
                helloOn = b[1].toInt() != 0
                onHello?.invoke()
            }
        }
        if (picture) {
            lastPictureMs = System.currentTimeMillis()
            onPicture?.invoke()
        }
        if (gap) onGap?.invoke()
        return true
    }

    private fun fill(b: ByteArray) {
        val c = MirrorCodec.argb(((b[5].toInt() and 0xFF) shl 8) or (b[6].toInt() and 0xFF))
        val x = b[0].toInt() and 0xFF
        val y = b[1].toInt() and 0xFF
        val w = b[2].toInt() and 0xFF
        val h = b[3].toInt() and 0xFF
        val x1 = minOf(MirrorCodec.W, x + w)
        for (j in y until minOf(MirrorCodec.H, y + h)) java.util.Arrays.fill(px, j * MirrorCodec.W + x, j * MirrorCodec.W + x1, c)
    }

    /** One rect's pixel code (the lock is held). False: it does not fit its rectangle or is cut short. */
    private fun rect(b: ByteArray): Boolean {
        val x = b[0].toInt() and 0xFF
        val y = b[1].toInt() and 0xFF
        val w = b[2].toInt() and 0xFF
        val h = b[3].toInt() and 0xFF
        val total = w * h
        if (w == 0 || h == 0 || x + w > MirrorCodec.W || y + h > MirrorCodec.H) return false
        java.util.Arrays.fill(cache, 0)
        var i = 5
        var p = 0
        var cur = 0
        fun put(c: Int, n: Int): Boolean {
            if (p + n > total) return false
            val a = MirrorCodec.argb(c)
            for (k in 0 until n) {
                px[(y + p / w) * MirrorCodec.W + x + p % w] = a
                p++
            }
            return true
        }
        while (i < b.size) {
            val op = b[i++].toInt() and 0xFF
            if (op < 0x80) {
                if (!put(cur, op + 1)) return false
            } else if (op < 0xC0) {
                cur = cache[op and 63]
                if (!put(cur, 1)) return false
            } else {
                if (i + 2 > b.size) return false
                cur = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
                i += 2
                cache[MirrorCodec.hash(cur)] = cur
                if (!put(cur, (op and 63) + 1)) return false
            }
        }
        return p == total
    }

    /** The picture now, into [out] (240 x 240 ARGB). */
    fun snapshot(out: IntArray) {
        synchronized(this) { System.arraycopy(px, 0, out, 0, px.size) }
    }
}
