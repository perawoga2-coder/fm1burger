package com.example.fm1burger

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build

/**
 * 4.50: the FM-1s' sound over USB, the way STACK Module does it (that one is proven with four FM-1s on a hub).
 *
 * Every FM-1 with a USB audio stream is opened here and read straight from the kernel (Direct, usbfs), not through
 * Android's audio. Direct sums the streams into one block per engine block; the engine plays that block in its own
 * mix, so the FM-1s sound out of the tablet like any other sound of the app, and the camera, the live stream and
 * the screen recording hear it too. Nothing is ever written to an FM-1 and it is never muted.
 *
 * Android shows one USB permission dialog at a time: one device is asked, its answer is waited for, then the next.
 */
class UsbAudio(private val a: MainActivity) {

    private class Dir(
        val dev: UsbDevice, val conn: UsbDeviceConnection, val slot: Int, val rate: Int
    ) {
        var seenBytes = -1L
        var changeMs = System.currentTimeMillis()
        var level = 0f
    }

    /** One running FM-1 for the panel. */
    class Row(val id: Int, val name: String, val slot: Int)

    private val usb = a.getSystemService(Context.USB_SERVICE) as UsbManager
    private val prefs = a.getSharedPreferences("usbaudio", Context.MODE_PRIVATE)
    private val dirs = LinkedHashMap<Int, Dir>()
    private val failed = HashMap<Int, String>()          // deviceId -> why it did not start (until it is plugged again)
    private val asked = HashSet<Int>()                    // devices already asked for permission
    private val permQueue = ArrayDeque<UsbDevice>()
    private var permAsking = false
    /** 4.52: others (MidiLink: the FM-1's USB MIDI) waiting for the answer to a device's permission: (device id, what to do). */
    private val waiters = ArrayList<Pair<Int, () -> Unit>>()
    private var ticks = 0
    private val restartMs = HashMap<Int, Long>()
    private var registered = false

    /** What the panel's status line says (short, like a hardware display). */
    @Volatile var note = ""
        private set

    private val action = a.packageName + ".USB_AUDIO_PERMISSION"

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                action -> {
                    permAsking = false
                    val d = device(i)
                    if (d != null) {
                        val ready = waiters.filter { it.first == d.deviceId }
                        waiters.removeAll(ready)
                        for (w in ready) try { w.second() } catch (e: Exception) {}
                    }
                    askNext()
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val d = device(i)
                    if (d != null) {
                        asked.remove(d.deviceId)
                        failed.remove(d.deviceId)
                        stopOne(d.deviceId)
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    val d = device(i)
                    if (d != null) {
                        asked.remove(d.deviceId)
                        failed.remove(d.deviceId)
                    }
                }
            }
        }
    }

    private fun device(i: Intent): UsbDevice? =
        if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        else @Suppress("DEPRECATION") i.getParcelableExtra(UsbManager.EXTRA_DEVICE)

    // ---------------- life ----------------

    fun start() {
        if (registered) return
        try {
            val f = IntentFilter(action)
            f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            f.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            if (Build.VERSION.SDK_INT >= 33) a.registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED)
            else a.registerReceiver(receiver, f)
            registered = true
        } catch (e: Exception) {
        }
        if (Direct.loaded) Direct.setOutRate(Cfg.SR)
        if (Direct.loaded) Direct.setMaster(masterPct() * 0.02f)
    }

    fun stop() {
        stopAll()
        if (registered) {
            try {
                a.unregisterReceiver(receiver)
            } catch (e: Exception) {
            }
            registered = false
        }
    }

    // ---------------- volume and pan (remembered by the FM-1's name) ----------------

    /** MIX volume of all FM-1s, 0..100 % (100 % = each FM-1 at its own level). */
    fun masterPct(): Int = prefs.getInt("master", 100)

    fun setMasterPct(p: Int) {
        prefs.edit().putInt("master", p).apply()
        if (Direct.loaded) Direct.setMaster(p * 0.02f)
    }

    private fun key(d: UsbDevice) = d.productName ?: ("id" + d.deviceId)
    fun gainPct(r: Row): Int = prefs.getInt("g_" + keyOf(r.id), 100)
    fun panPct(r: Row): Int = prefs.getInt("p_" + keyOf(r.id), 0)
    private fun keyOf(id: Int): String = dirs[id]?.dev?.let { key(it) } ?: ("id$id")

    fun setGainPct(r: Row, p: Int) {
        prefs.edit().putInt("g_" + keyOf(r.id), p).apply()
        if (Direct.loaded) Direct.setGain(r.slot, p / 100f)
    }

    fun setPanPct(r: Row, p: Int) {
        prefs.edit().putInt("p_" + keyOf(r.id), p).apply()
        if (Direct.loaded) Direct.setPan(r.slot, p / 100f)
    }

    // ---------------- what runs ----------------

    fun rows(): List<Row> = dirs.values.map { Row(it.dev.deviceId, it.dev.productName ?: "FM-1", it.slot) }

    fun count(): Int = dirs.size

    /** The loudest FM-1 level now, 0..1 (for the meter). */
    fun level(): Float {
        var v = 0f
        for (d in dirs.values) {
            val p = Direct.streamPeak(d.slot) / 32767f
            d.level = if (p > d.level * 0.93f) p else d.level * 0.93f
            if (d.level > v) v = d.level
        }
        return v
    }

    // ---------------- every 50 ms, from the activity's ticker ----------------

    /** [wanted]: SOUND is MERGED, the app is on screen and no recording or live voice has the USB input. */
    fun tick(wanted: Boolean) {
        ticks++
        if (!Direct.loaded) {
            note = "NO NATIVE LIB"
            return
        }
        if (!wanted) {
            if (dirs.isNotEmpty()) stopAll()
            note = ""
            return
        }
        if (ticks % 20 != 0) return
        val now = System.currentTimeMillis()
        val list = try {
            usb.deviceList.values.toList()
        } catch (e: Exception) {
            emptyList()
        }
        // a device that went without a detach broadcast
        for (id in dirs.keys.toList()) if (list.none { it.deviceId == id }) stopOne(id)
        var found = 0
        for (d in list) {
            if (!hasAudioIn(d)) continue
            found++
            val id = d.deviceId
            val r = dirs[id]
            if (r != null) {
                // a stream that stopped delivering is closed and opened again (at most every 5 s)
                val st = Direct.stats(r.slot)
                if (st[0] != r.seenBytes) {
                    r.seenBytes = st[0]
                    r.changeMs = now
                } else if (now - r.changeMs > 3000L && now - (restartMs[id] ?: 0L) > 5000L) {
                    restartMs[id] = now
                    stopOne(id)
                }
                continue
            }
            if (failed.containsKey(id)) continue
            if (usb.hasPermission(d)) {
                startOne(d)
            } else if (asked.add(id)) {
                permQueue.addLast(d)
                askNext()
            }
        }
        note = when {
            found == 0 -> "NO USB AUDIO"
            dirs.isEmpty() && permAsking -> "USB PERMISSION…"
            dirs.isEmpty() && failed.isNotEmpty() -> failed.values.first()
            dirs.isEmpty() -> "OPENING…"
            else -> "USB " + dirs.size + " / " + found
        }
    }

    /** 4.52: the same permission queue for the FM-1's USB MIDI (MidiLink): [done] runs when the answer is in (at once if it is given). */
    fun askPermission(d: UsbDevice, done: () -> Unit) {
        if (usb.hasPermission(d)) {
            done()
            return
        }
        waiters.add(d.deviceId to done)
        asked.add(d.deviceId)                       // (tick() does not queue it a second time)
        if (permQueue.none { it.deviceId == d.deviceId }) permQueue.addLast(d)
        askNext()
    }

    private fun askNext() {
        if (permAsking) return
        while (permQueue.isNotEmpty()) {
            val d = permQueue.removeFirst()
            if (usb.hasPermission(d)) continue
            val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            permAsking = true
            try {
                usb.requestPermission(d, PendingIntent.getBroadcast(a, d.deviceId, Intent(action).setPackage(a.packageName), flags))
            } catch (e: Exception) {
                permAsking = false
                continue
            }
            return
        }
    }

    // ---------------- one FM-1 ----------------

    /** An FM-1 (or its like): USB audio with an isochronous IN stream, and USB MIDI on the same plug. */
    private fun hasAudioIn(d: UsbDevice): Boolean {
        var midi = false
        for (k in 0 until d.interfaceCount) {
            val f = d.getInterface(k)
            if (f.interfaceClass == UsbConstants.USB_CLASS_AUDIO && f.interfaceSubclass == 3) midi = true
        }
        if (!midi) return false
        for (k in 0 until d.interfaceCount) {
            val f = d.getInterface(k)
            if (f.interfaceClass != UsbConstants.USB_CLASS_AUDIO || f.interfaceSubclass != 2) continue
            for (e in 0 until f.endpointCount) {
                val x = f.getEndpoint(e)
                if (x.type == UsbConstants.USB_ENDPOINT_XFER_ISOC && x.direction == UsbConstants.USB_DIR_IN) return true
            }
        }
        return false
    }

    private fun startOne(d: UsbDevice) {
        var iface: UsbInterface? = null
        var ep: UsbEndpoint? = null
        for (k in 0 until d.interfaceCount) {
            val f = d.getInterface(k)
            if (f.interfaceClass != UsbConstants.USB_CLASS_AUDIO || f.interfaceSubclass != 2) continue
            for (e in 0 until f.endpointCount) {
                val x = f.getEndpoint(e)
                if (x.type == UsbConstants.USB_ENDPOINT_XFER_ISOC && x.direction == UsbConstants.USB_DIR_IN) {
                    iface = f
                    ep = x
                }
            }
        }
        if (iface == null || ep == null) {
            failed[d.deviceId] = "NO ISO IN"
            return
        }
        val conn = usb.openDevice(d)
        if (conn == null) {
            failed[d.deviceId] = "CANNOT OPEN"
            return
        }
        if (!conn.claimInterface(iface, true)) {
            failed[d.deviceId] = "CLAIM FAILED"
            conn.close()
            return
        }
        conn.setInterface(iface)
        val fmt = formatOf(d, iface.id, iface.alternateSetting)
        val slot = Direct.start(conn.fileDescriptor, ep.address, ep.maxPacketSize, fmt[1], fmt[0], fmt[2])
        if (slot < 0) {
            failed[d.deviceId] = "NO SLOT"
            conn.close()
            return
        }
        dirs[d.deviceId] = Dir(d, conn, slot, fmt[2])
        Direct.setGain(slot, prefs.getInt("g_" + key(d), 100) / 100f)
        Direct.setPan(slot, prefs.getInt("p_" + key(d), 0) / 100f)
        a.engine.usbIn = true
    }

    private fun stopOne(id: Int) {
        val r = dirs.remove(id) ?: return
        Direct.stop(r.slot)
        try {
            r.conn.close()
        } catch (e: Exception) {
        }
        if (dirs.isEmpty()) a.engine.usbIn = false
    }

    /** Every FM-1 is let go (recording or the live voice needs the input, SOUND left MERGED, or the app went away). */
    fun stopAll() {
        for (id in dirs.keys.toList()) stopOne(id)
        a.engine.usbIn = false
    }

    /** [channels, bytes per sample, sample rate] the FM-1 declares for the streaming interface and alt setting (UAC1 Format Type I). */
    private fun formatOf(d: UsbDevice, ifaceId: Int, altSetting: Int): IntArray {
        var out = intArrayOf(2, 2, 48000)
        val c = usb.openDevice(d) ?: return out
        val raw = c.rawDescriptors
        c.close()
        if (raw == null) return out
        var p = 0
        var ifn = -1
        var alt = -1
        var streaming = false
        while (p + 2 <= raw.size) {
            val len = raw[p].toInt() and 255
            if (len < 2 || p + len > raw.size) break
            val ty = raw[p + 1].toInt() and 255
            if (ty == 4 && len >= 9) {
                ifn = raw[p + 2].toInt() and 255
                alt = raw[p + 3].toInt() and 255
                streaming = (raw[p + 5].toInt() and 255) == 1 && (raw[p + 6].toInt() and 255) == 2
            }
            if (streaming && ifn == ifaceId && alt == altSetting && ty == 0x24 && len >= 8 &&
                (raw[p + 2].toInt() and 255) == 2 && (raw[p + 3].toInt() and 255) == 1
            ) {
                val ch = raw[p + 4].toInt() and 255
                val sf = raw[p + 5].toInt() and 255
                val nf = raw[p + 7].toInt() and 255
                fun rateAt(o: Int) = (raw[o].toInt() and 255) or ((raw[o + 1].toInt() and 255) shl 8) or ((raw[o + 2].toInt() and 255) shl 16)
                var rate = 0
                if (nf == 0 && len >= 14) {
                    val lo = rateAt(p + 8)
                    val hi = rateAt(p + 11)
                    rate = if (48000 in lo..hi) 48000 else lo
                } else if (nf > 0 && p + 8 + 3 <= p + len) {
                    rate = rateAt(p + 8)             // the first listed rate
                }
                if (ch >= 1 && sf in 1..4 && rate > 0) out = intArrayOf(ch, sf, rate)
            }
            p += len
        }
        return out
    }
}
