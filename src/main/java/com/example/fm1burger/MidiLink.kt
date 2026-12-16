package com.example.fm1burger

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiInputPort
import android.media.midi.MidiManager
import android.media.midi.MidiOutputPort
import android.media.midi.MidiReceiver
import android.os.Handler
import android.os.Looper
import android.os.Process
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.locks.LockSupport

/**
 * MIDI to the FM-1 and other gear, over USB (and Bluetooth MIDI devices Android has connected).
 *
 * Standard MIDI sync:
 *  - sends: Clock (24 per quarter note, timestamped), Start, Stop, Continue and Song Position Pointer,
 *    to every connected device; the clock can keep running while stopped so followers lock the tempo first
 *  - follows: Clock, Start, Stop, Continue and Song Position Pointer from one device (the first that sends clock)
 *  - incoming notes play the pads; MIDI Thru can pass everything on to the other devices
 */
class MidiLink(ctx: Context, private val engine: Engine) {

    private val mm = ctx.getSystemService(Context.MIDI_SERVICE) as MidiManager
    private val usbm = ctx.getSystemService(Context.USB_SERVICE) as UsbManager

    /**
     * 4.52: an FM-1 on USB (the same way STACK Module's ClockHub does it): its MIDI streaming interface is opened straight
     * from the kernel (bulk endpoints), not through Android's MIDI service. What comes in is turned back into plain MIDI
     * bytes and goes through the same [Rx] as before, so roles, notes, clock follow, SysEx and the FM-1 screen are unchanged;
     * what goes out is packed into USB-MIDI packets. Bluetooth and every other device keep Android's MIDI service.
     */
    private class UsbPort(
        val dev: UsbDevice, val conn: UsbDeviceConnection, val iface: UsbInterface,
        val outEp: UsbEndpoint?, val inEp: UsbEndpoint?
    ) {
        @Volatile var alive = true
        var reader: Thread? = null
        val wlock = Any()
        @Volatile var sent = 0L
        @Volatile var errs = 0L
    }

    /** Set by the activity: asks for the USB permission of a device (UsbAudio's queue: Android shows one dialog at a time)
     * and calls back when the answer is in. */
    @Volatile var permissionAsker: ((UsbDevice, () -> Unit) -> Unit)? = null

    private inner class Conn(
        val id: Int, val name: String, val dev: MidiDevice?, val inPort: MidiInputPort?, val outPort: MidiOutputPort?,
        val usb: UsbPort? = null
    ) {
        val rx = Rx(this)
        /** Something can be written to this device. */
        val canWrite: Boolean get() = if (usb != null) usb.outEp != null else inPort != null
        fun write(b: ByteArray, off: Int, cnt: Int) {
            val u = usb
            if (u != null) writeUsb(u, b, off, cnt) else inPort?.send(b, off, cnt)
        }
        /** 3.55: an FM-1 (STACK): its keys' notes do not play the app's drum pads (they sound on the FM-1 itself). */
        @Volatile var fm1 = isFm1Name(name)
        /** 3.80: inside a SysEx that [routeOn] is leaving out (a long one can come in pieces). */
        var routeSx = false
    }

    /** 3.55: a device's name says it is an FM-1 (STACK, or the Burger Studio / Felucca firmware). */
    private fun isFm1Name(n: String): Boolean =
        n.contains("STACK", true) || n.contains("FM-1", true) || n.contains("FM1", true) ||
            n.contains("Felucca", true) || n.contains("Burger", true)

    /** 3.55: this connected device turned out to be an FM-1 (it answered the sample protocol, or came over the
     * Bluetooth button): its notes stay off the pads. */
    fun markFm1(name: String) {
        for (c in conns) if (c.name == name) c.fm1 = true
    }

    /** 3.55: how many notes from an FM-1 were kept off the pads (the audio box shows that they arrive). */
    @Volatile var fm1Notes = 0L

    /**
     * 3.55: takes a MIDI device that is already open (Bluetooth: MidiManager.openBluetoothDevice gives the device,
     * not its info first). Returns its id, or -1 when its ports could not be opened.
     */
    fun adopt(dev: MidiDevice, shownName: String, fm1: Boolean): Int {
        val info = dev.info
        val old = conns.firstOrNull { it.id == info.id }
        if (old != null) {
            old.fm1 = old.fm1 || fm1
            return info.id
        }
        return try {
            val ip = if (info.inputPortCount > 0) dev.openInputPort(0) else null
            val op = if (info.outputPortCount > 0) dev.openOutputPort(0) else null
            val n = info.properties.getString(MidiDeviceInfo.PROPERTY_NAME) ?: shownName
            val c = Conn(info.id, n, dev, ip, op)
            c.fm1 = c.fm1 || fm1
            op?.connect(c.rx)
            conns.add(c)
            info.id
        } catch (ex: Exception) {
            try {
                dev.close()
            } catch (e2: Exception) {
            }
            -1
        }
    }

    private val conns = CopyOnWriteArrayList<Conn>()

    val connected: Boolean get() = conns.isNotEmpty()
    val deviceName: String get() = conns.joinToString(" + ") { it.name }
    val count: Int get() = conns.size

    /** A whole SysEx message arrived (without F0 / F7): the FM-1 firmware's replies (Fm1SampleLink). */
    @Volatile var sysexListener: ((ByteArray) -> Unit)? = null

    /** Sends one SysEx message (body without F0 / F7) to the FM-1 running Burger Studio / Felucca firmware
     * (its port is named "Felucca"), or to every device when none has that name. Returns false with no device. */
    fun sendSysex(body: ByteArray): Boolean {
        val msg = ByteArray(body.size + 2)
        msg[0] = 0xF0.toByte()
        System.arraycopy(body, 0, msg, 1, body.size)
        msg[msg.size - 1] = 0xF7.toByte()
        val fw = conns.filter { it.name.contains("Felucca", true) || it.name.contains("Burger", true) }
        val to = if (fw.isNotEmpty()) fw else conns.toList()
        for (c in to) {
            try {
                c.write(msg, 0, msg.size)
            } catch (e: Exception) {
            }
        }
        return to.isNotEmpty()
    }

    /** 3.70 FM MONITOR: a SysEx of the FM-1's screen (fm1-base's framing: the body starts with 00) arrived, without F0 / F7.
     * While it is set, such messages go only to it. 3.84: with the id of the device it came from (several FM-1s on a hub). */
    @Volatile var mirrorListener: ((Int, ByteArray) -> Unit)? = null

    /** 3.70: one SysEx (body without F0 / F7) to the FM-1s only (a device taken for an FM-1: [markFm1], its name). Other
     * gear never gets it. Returns false when no FM-1 is connected. */
    fun sendSysexFm1(body: ByteArray): Boolean {
        val msg = ByteArray(body.size + 2)
        msg[0] = 0xF0.toByte()
        System.arraycopy(body, 0, msg, 1, body.size)
        msg[msg.size - 1] = 0xF7.toByte()
        val to = conns.filter { it.fm1 }
        for (c in to) {
            try {
                c.write(msg, 0, msg.size)
            } catch (e: Exception) {
            }
        }
        return to.isNotEmpty()
    }

    /** 3.84: the same SysEx to one FM-1 only (by id, as [fm1Devices] gives it). False: that device is not there any more. */
    fun sendSysexFm1To(id: Int, body: ByteArray): Boolean {
        val c = conns.firstOrNull { it.id == id && it.fm1 } ?: return false
        val msg = ByteArray(body.size + 2)
        msg[0] = 0xF0.toByte()
        System.arraycopy(body, 0, msg, 1, body.size)
        msg[msg.size - 1] = 0xF7.toByte()
        return try {
            c.write(msg, 0, msg.size)
            c.canWrite
        } catch (e: Exception) {
            false
        }
    }

    /** 3.84: the connected FM-1s in the order they were connected: (id, shown name). Two FM-1s have the same name, so it
     * gets " #1", " #2" when it repeats (counted among all connected devices, as [routeChoices] does). */
    fun fm1Devices(): List<Pair<Int, String>> {
        val list = conns.toList()
        return list.filter { it.fm1 }.map { c ->
            val same = list.filter { it.name == c.name }
            c.id to (if (same.size > 1) c.name + " #" + (same.indexOf(c) + 1) else c.name)
        }
    }

    /** Pass everything that comes in on to the other devices. */
    @Volatile var thru = false

    /** 3.81 HUB: a role per connected device (by id). 0 OFF, 1 MOTHER (leads: only one), 2 THRU, 3 SLAVE.
     * What the MOTHER sends goes on to every THRU and SLAVE; what a THRU sends goes on to every SLAVE (no way back, so no loop).
     * Notes, Clock, Start, Stop and the rest of the short messages; SysEx (the FM-1's screen, its sample protocol) never. */
    private val roles = java.util.concurrent.ConcurrentHashMap<Int, Int>()

    fun roleOf(id: Int): Int = roles[id] ?: 0

    /** Sets a role; a new MOTHER takes the place of the old one (which goes OFF). */
    fun setRole(id: Int, role: Int) {
        if (role == 1) for (k in roles.keys.toList()) if (roles[k] == 1) roles.remove(k)
        if (role == 0) roles.remove(id) else roles[id] = role
    }

    fun roleName(r: Int): String = when (r) { 1 -> "MOTHER"; 2 -> "THRU"; 3 -> "SLAVE"; else -> "OFF" }

    /** The connected devices in the order they were connected. Two FM-1s have the same name, so the name gets " #1", " #2"
     * when it repeats. Pairs of (id, shown name). */
    fun routeChoices(): List<Pair<Int, String>> {
        val list = conns.toList()
        return list.map { c ->
            val same = list.filter { it.name == c.name }
            c.id to (if (same.size > 1) c.name + " #" + (same.indexOf(c) + 1) else c.name)
        }
    }

    fun routeText(): String {
        val on = routeChoices().filter { roleOf(it.first) != 0 }
        return if (on.isEmpty()) "OFF" else on.joinToString(", ") { it.second + " " + roleName(roleOf(it.first)) }
    }

    fun clearRoute() {
        roles.clear()
    }

    companion object {
        /** True when a device with role [to] gets what a device of role [from] sends (1 MOTHER, 2 THRU, 3 SLAVE). */
        fun routeGoes(from: Int, to: Int): Boolean = (from == 1 && (to == 2 || to == 3)) || (from == 2 && to == 3)
    }

    /** Passes the messages of [msg] on to the route's target, leaving out every SysEx. */
    private fun routeOn(c: Conn, msg: ByteArray, offset: Int, count: Int) {
        val mine = roleOf(c.id)
        val targets = conns.filter { it.id != c.id && routeGoes(mine, roleOf(it.id)) }
        if (targets.isEmpty()) return
        val out = ByteArray(count)
        var n = 0
        var sx = c.routeSx
        for (i in offset until offset + count) {
            val b = msg[i].toInt() and 0xFF
            if (b >= 0xF8) {
                out[n++] = msg[i]               // realtime: also inside a SysEx
                continue
            }
            if (b == 0xF0) {
                sx = true
                continue
            }
            if (b == 0xF7) {
                sx = false
                continue
            }
            if (sx) {
                if (b < 0x80) continue            // SysEx data
                sx = false                        // a new status: the SysEx is over
            }
            out[n++] = msg[i]
        }
        c.routeSx = sx
        if (n == 0) return
        for (to in targets) {
            try {
                to.write(out, 0, n)
            } catch (e: Exception) {
            }
        }
    }

    @Volatile var lastClockNs = 0L
    @Volatile var clockCount = 0L
    /** The device the clock is followed from (the first that sends one), or -1. */
    @Volatile private var clockSource = -1

    // messages to send at a time: [length, b0, b1, b2, time in ns]
    private val q = ConcurrentLinkedQueue<LongArray>()
    @Volatile private var alive = true

    // BPM estimate from incoming clock
    private val intervals = LongArray(48)
    private var ii = 0
    private var filled = 0
    private var lastTick = 0L

    init {
        engine.midiOut = { bytes, t ->
            if (conns.isNotEmpty()) {
                val e = LongArray(5)
                e[0] = bytes.size.toLong()
                for (k in 0 until minOf(3, bytes.size)) e[1 + k] = (bytes[k].toInt() and 0xFF).toLong()
                e[4] = t
                q.add(e)
            }
        }
        val th = Thread { senderLoop() }
        th.isDaemon = true
        th.name = "burger-midi-out"
        th.start()
    }

    @Suppress("DEPRECATION")
    fun devices(): List<MidiDeviceInfo> = try {
        mm.devices.toList()
    } catch (e: Exception) {
        emptyList()
    }

    /** Devices that are not connected yet. */
    fun freeDevices(): List<MidiDeviceInfo> = devices().filter { d -> conns.none { it.id == d.id } }

    fun nameOf(i: MidiDeviceInfo): String =
        i.properties.getString(MidiDeviceInfo.PROPERTY_NAME) ?: "MIDI device"

    /** Connects one more device (already connected: nothing to do). 4.52: an FM-1 on USB goes straight over USB (see [UsbPort]). */
    fun open(info: MidiDeviceInfo, done: (Boolean) -> Unit) {
        if (conns.any { it.id == info.id }) {
            done(true)
            return
        }
        val ud = usbDeviceOf(info)
        if (ud != null && isFm1Name(nameOf(info)) && midiInterfaceOf(ud) != null) {
            openUsb(info, ud, done)
            return
        }
        openAndroid(info, done)
    }

    @Suppress("DEPRECATION")
    private fun usbDeviceOf(info: MidiDeviceInfo): UsbDevice? = try {
        if (info.type == MidiDeviceInfo.TYPE_USB) info.properties.getParcelable<UsbDevice>(MidiDeviceInfo.PROPERTY_USB_DEVICE) else null
    } catch (e: Exception) {
        null
    }

    /** The USB-MIDI streaming interface of a device (audio class, subclass 3) with a bulk endpoint, or null. */
    private fun midiInterfaceOf(d: UsbDevice): UsbInterface? {
        for (k in 0 until d.interfaceCount) {
            val f = d.getInterface(k)
            if (f.interfaceClass != UsbConstants.USB_CLASS_AUDIO || f.interfaceSubclass != 3) continue
            for (e in 0 until f.endpointCount) if (f.getEndpoint(e).type == UsbConstants.USB_ENDPOINT_XFER_BULK) return f
        }
        return null
    }

    private fun openUsb(info: MidiDeviceInfo, ud: UsbDevice, done: (Boolean) -> Unit) {
        if (!usbm.hasPermission(ud)) {
            val ask = permissionAsker
            if (ask == null) {
                openAndroid(info, done)
                return
            }
            ask(ud) {
                // permission given: straight over USB; refused: the way it was before (Android's MIDI service)
                if (usbm.hasPermission(ud)) openUsb(info, ud, done) else openAndroid(info, done)
            }
            return
        }
        val port = openUsbPort(ud)
        if (port == null) {
            openAndroid(info, done)
            return
        }
        val c = Conn(info.id, nameOf(info), null, null, null, port)
        c.fm1 = true
        conns.add(c)
        startReader(c, port)
        done(true)
    }

    private fun openUsbPort(d: UsbDevice): UsbPort? {
        val f = midiInterfaceOf(d) ?: return null
        var outEp: UsbEndpoint? = null
        var inEp: UsbEndpoint? = null
        for (e in 0 until f.endpointCount) {
            val x = f.getEndpoint(e)
            if (x.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
            if (x.direction == UsbConstants.USB_DIR_OUT) { if (outEp == null) outEp = x } else if (inEp == null) inEp = x
        }
        if (outEp == null && inEp == null) return null
        val conn = usbm.openDevice(d) ?: return null
        if (!conn.claimInterface(f, true)) {
            conn.close()
            return null
        }
        return UsbPort(d, conn, f, outEp, inEp)
    }

    /** One thread per FM-1 input: USB-MIDI packets back into plain MIDI bytes for the same receiver the Android path uses. */
    private fun startReader(c: Conn, p: UsbPort) {
        val ie = p.inEp ?: return
        val t = Thread {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val buf = ByteArray(maxOf(512, ie.maxPacketSize))
            val out = ByteArray(buf.size)
            while (p.alive) {
                val t0 = System.nanoTime()
                val n = p.conn.bulkTransfer(ie, buf, buf.size, 100)
                if (n <= 0) {
                    if (System.nanoTime() - t0 < 5_000_000L) {
                        try { Thread.sleep(20) } catch (e: Exception) {}
                    }
                    continue
                }
                var o = 0
                var i = 0
                while (i + 4 <= n) {
                    val cin = buf[i].toInt() and 15
                    val len = when (cin) {
                        2, 6, 0xC, 0xD -> 2
                        3, 4, 7, 8, 9, 0xA, 0xB, 0xE -> 3
                        5, 0xF -> 1
                        else -> 0
                    }
                    for (j in 1..len) out[o++] = buf[i + j]
                    i += 4
                }
                if (o > 0) try { c.rx.onSend(out, 0, o, 0L) } catch (e: Exception) {}
            }
        }
        t.isDaemon = true
        t.name = "midi-in-" + c.name
        p.reader = t
        t.start()
    }

    private fun closeUsb(p: UsbPort) {
        p.alive = false
        try { p.reader?.join(300) } catch (e: Exception) {}
        try { p.conn.releaseInterface(p.iface) } catch (e: Exception) {}
        try { p.conn.close() } catch (e: Exception) {}
    }

    /** Plain MIDI bytes (as [Rx] sends them) into USB-MIDI event packets: realtime, channel messages and SysEx. */
    private fun usbPackets(m: ByteArray, off: Int, cnt: Int): ByteArray {
        val o = java.io.ByteArrayOutputStream()
        fun ev(cin: Int, a: Int, b: Int, c: Int) { o.write(cin); o.write(a); o.write(b); o.write(c) }
        var i = off
        val end = off + cnt
        while (i < end) {
            val b = m[i].toInt() and 0xFF
            when {
                b >= 0xF8 -> { ev(0x0F, b, 0, 0); i++ }
                b == 0xF0 -> {
                    var j = i
                    while (j < end && (m[j].toInt() and 0xFF) != 0xF7) j++
                    val closed = j < end
                    val segEnd = if (closed) j + 1 else end
                    var p = i
                    while (p < segEnd) {
                        val left = segEnd - p
                        if (!closed && left < 3) break              // the rest of a SysEx that goes on in the next piece: dropped
                        val cin = if (left > 3) 4 else if (left == 3) 7 else if (left == 2) 6 else 5
                        val x = m[p].toInt() and 0xFF
                        val y = if (left > 1) m[p + 1].toInt() and 0xFF else 0
                        val z = if (left > 2) m[p + 2].toInt() and 0xFF else 0
                        ev(cin, x, y, z)
                        p += 3
                    }
                    i = segEnd
                }
                b in 0x80..0xEF -> {
                    val len = if ((b and 0xF0) == 0xC0 || (b and 0xF0) == 0xD0) 2 else 3
                    if (i + len > end) break
                    ev(b shr 4, b, m[i + 1].toInt() and 0xFF, if (len == 3) m[i + 2].toInt() and 0xFF else 0)
                    i += len
                }
                b == 0xF2 -> { if (i + 3 > end) break; ev(3, b, m[i + 1].toInt() and 0xFF, m[i + 2].toInt() and 0xFF); i += 3 }
                b == 0xF1 || b == 0xF3 -> { if (i + 2 > end) break; ev(2, b, m[i + 1].toInt() and 0xFF, 0); i += 2 }
                b == 0xF6 -> { ev(5, b, 0, 0); i++ }
                else -> i++                                          // data without a status, F4 / F5 / a stray F7
            }
        }
        return o.toByteArray()
    }

    private fun writeUsb(p: UsbPort, b: ByteArray, off: Int, cnt: Int) {
        val ep = p.outEp ?: return
        val pk = usbPackets(b, off, cnt)
        if (pk.isEmpty()) return
        synchronized(p.wlock) {
            var o = 0
            while (o < pk.size) {
                val n = minOf(pk.size - o, 4096)
                val chunk = if (o == 0 && n == pk.size) pk else pk.copyOfRange(o, o + n)
                val r = p.conn.bulkTransfer(ep, chunk, chunk.size, 200)
                if (r < 0) { p.errs++; return } else p.sent++
                o += n
            }
        }
    }

    private fun openAndroid(info: MidiDeviceInfo, done: (Boolean) -> Unit) {
        try {
            mm.openDevice(info, { dev ->
                if (dev == null) {
                    done(false)
                } else {
                    try {
                        val ip = if (info.inputPortCount > 0) dev.openInputPort(0) else null
                        val op = if (info.outputPortCount > 0) dev.openOutputPort(0) else null
                        val c = Conn(info.id, nameOf(info), dev, ip, op)
                        op?.connect(c.rx)
                        conns.add(c)
                        done(true)
                    } catch (ex: Exception) {
                        try {
                            dev.close()
                        } catch (e2: Exception) {
                        }
                        done(false)
                    }
                }
            }, Handler(Looper.getMainLooper()))
        } catch (ex: Exception) {
            done(false)
        }
    }

    fun isOpen(id: Int): Boolean = conns.any { it.id == id }

    /** The device went away (unplugged): drop it. */
    fun closeId(id: Int) {
        val c = conns.firstOrNull { it.id == id } ?: return
        conns.remove(c)
        if (clockSource == id) clockSource = -1
        roles.remove(id)
        closeConn(c)
    }

    private fun closeConn(c: Conn) {
        try {
            c.outPort?.disconnect(c.rx)
        } catch (e: Exception) {
        }
        try {
            c.outPort?.close()
        } catch (e: Exception) {
        }
        try {
            c.inPort?.close()
        } catch (e: Exception) {
        }
        try {
            c.dev?.close()
        } catch (e: Exception) {
        }
        c.usb?.let { closeUsb(it) }
    }

    /** Disconnects every device. */
    fun close() {
        q.clear()
        val all = conns.toList()
        conns.clear()
        clockSource = -1
        clearRoute()
        for (c in all) closeConn(c)
    }

    fun shutdown() {
        alive = false
        close()
    }

    /** True when MIDI clock ticks arrived during the last half second. */
    fun clockActive(): Boolean =
        lastClockNs != 0L && System.nanoTime() - lastClockNs < 500_000_000L

    /** Sends to every connected device (except one, for MIDI Thru). */
    private fun sendAll(bytes: ByteArray, offset: Int = 0, count: Int = bytes.size, except: Conn? = null) {
        for (c in conns) {
            if (c === except) continue
            try {
                c.write(bytes, offset, count)
            } catch (e: Exception) {
            }
        }
    }

    fun send(bytes: ByteArray) = sendAll(bytes)

    fun noteOn(note: Int, vel: Int) {
        send(byteArrayOf(0x90.toByte(), note.toByte(), vel.toByte()))
    }

    fun noteOff(note: Int) {
        send(byteArrayOf(0x80.toByte(), note.toByte(), 0))
    }

    private fun senderLoop() {
        val one = ByteArray(1)
        val three = ByteArray(3)
        while (alive) {
            val it = q.peek()
            if (it == null) {
                LockSupport.parkNanos(500_000L)
                continue
            }
            val d = it[4] - System.nanoTime()
            if (d > 1_500_000L) {
                LockSupport.parkNanos(d - 1_000_000L)
                continue
            }
            if (d > 0L) {
                while (System.nanoTime() < it[4]) {
                    Thread.yield()
                }
            }
            q.poll()
            val n = it[0].toInt()
            if (n == 1) {
                one[0] = it[1].toInt().toByte()
                sendAll(one)
            } else {
                for (k in 0 until 3) three[k] = it[1 + k].toInt().toByte()
                sendAll(three, 0, minOf(3, n))
            }
        }
    }

    // ---------------- receiving ----------------

    /** One receiver per device, with its own running status. */
    private inner class Rx(private val c: Conn) : MidiReceiver() {
        private var status = 0
        private var d1 = -1
        private val sx = java.io.ByteArrayOutputStream()
        private var inSx = false

        override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) {
            val now = System.nanoTime()
            if (thru) sendAll(msg, offset, count, c)
            if (roleOf(c.id) in 1..2) routeOn(c, msg, offset, count)
            var i = offset
            val end = offset + count
            while (i < end) {
                val b = msg[i].toInt() and 0xFF
                i++
                if (b >= 0xF8) {
                    realtime(c, b, now)
                    continue
                }
                if (b == 0xF0) {
                    inSx = true
                    sx.reset()
                    status = 0
                    continue
                }
                if (inSx) {
                    if (b == 0xF7 || b >= 0x80) {
                        inSx = false
                        if (b == 0xF7) {
                            val ml = mirrorListener
                            if (ml != null && sx.size() > 0 && sx.toByteArray()[0].toInt() == 0) {
                                // 3.70: the FM-1's screen (FM MONITOR): fm1-base's own framing, which starts 00 (STACK's own
                                // messages start 7D). Only the monitor takes it
                                try { ml(c.id, sx.toByteArray()) } catch (e: Exception) {}
                                continue
                            }
                            val l = sysexListener
                            if (l != null) try { l(sx.toByteArray()) } catch (e: Exception) {}
                            continue
                        }
                    } else {
                        if (sx.size() < 65536) sx.write(b)
                        continue
                    }
                }
                if (b >= 0x80) {
                    status = b
                    d1 = -1
                    continue
                }
                when {
                    status in 0x80..0xEF -> {
                        val kind = status and 0xF0
                        val need = if (kind == 0xC0 || kind == 0xD0) 1 else 2
                        if (need == 1) {
                            d1 = -1
                        } else if (d1 < 0) {
                            d1 = b
                        } else {
                            channelMsg(c, kind, d1, b)
                            d1 = -1
                        }
                    }
                    status == 0xF2 -> {
                        // Song Position Pointer: 14 bits, in 16th notes
                        if (d1 < 0) {
                            d1 = b
                        } else {
                            if (isClockSource(c)) engine.songPosition(d1 or (b shl 7))
                            d1 = -1
                            status = 0
                        }
                    }
                }
            }
        }
    }

    private fun isClockSource(c: Conn): Boolean {
        if (clockSource < 0 || conns.none { it.id == clockSource }) clockSource = c.id
        return clockSource == c.id
    }

    private fun channelMsg(c: Conn, kind: Int, note: Int, vel: Int) {
        if (kind == 0x90 && vel > 0) {
            if (c.fm1) {
                // 3.55: the FM-1's own keys (STACK sends them over Bluetooth): they play on the FM-1. Hitting the
                // app's pads with them too was the echo of old: drums on some of its keys. Counted, not played
                fm1Notes++
                return
            }
            engine.padHit(note % Cfg.PADS, vel / 127f)
        }
    }

    private fun realtime(c: Conn, b: Int, now: Long) {
        if (!isClockSource(c)) return
        when (b) {
            0xF8 -> {
                lastClockNs = now
                clockCount++
                if (lastTick != 0L) {
                    val iv = now - lastTick
                    // ignore a gap (the other side was stopped): start a fresh estimate
                    if (iv > 250_000_000L) {
                        filled = 0
                        ii = 0
                    } else if (iv < 4_000_000L) {
                        // 3.54: no tempo has ticks 4 ms apart: the short gap a device leaves at its Start (STACK
                        // starts the bar at once). Left out of the average
                    } else {
                        intervals[ii] = iv
                        ii = (ii + 1) % intervals.size
                        if (filled < intervals.size) filled++
                    }
                    if (filled >= 12 && engine.follow) {
                        var sum = 0L
                        for (j in 0 until filled) sum += intervals[j]
                        val avg = sum.toDouble() / filled
                        engine.bpmF = (60_000_000_000.0 / (avg * 24.0)).coerceIn(30.0, 300.0)
                    }
                }
                lastTick = now
                if (engine.follow) engine.followTick(now)
            }
            0xFA -> if (engine.follow) engine.startReq = true
            0xFB -> if (engine.follow) engine.continueReq = true
            0xFC -> if (engine.follow) engine.stopReq = true
        }
    }
}
