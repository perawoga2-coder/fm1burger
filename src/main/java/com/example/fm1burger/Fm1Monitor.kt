package com.example.fm1burger

import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 3.54 MERGED IN BURGER: the FM-1's sound, taken from its USB audio, played in the app's own mix.
 *
 * A thread reads the USB input into a ring; the audio thread takes it out one frame at a time (render), at the
 * input's rate against the engine's 44.1 kHz. The FM-1 and the tablet each have their own clock, so the ring would
 * slowly fill or run dry: the reading speed follows how full it is (half a percent at most, not heard), and the ring
 * is kept about 20 ms full. A gap in the input (the cable out) fades to silence and starts again by itself.
 */
class Fm1Monitor {

    companion object {
        private const val RING = 16384          // frames
        private const val MASK = RING - 1
        const val WAVE_N = 256

        /** A level 0..1 on a dB scale for the screen: 0 at -60 dB, 1 at 0 dB. */
        fun dbFrac(x: Float): Float {
            if (x <= 0.001f) return 0f
            return ((20f * log10(x) + 60f) / 60f).coerceIn(0f, 1f)
        }

        fun toDb(x: Float): Float = if (x <= 0.00001f) -99f else 20f * log10(x)
    }

    /** One biquad filter (RBJ's cookbook), direct form II transposed. */
    private class Biq {
        var b0 = 1f; var b1 = 0f; var b2 = 0f; var a1 = 0f; var a2 = 0f
        var z1 = 0f; var z2 = 0f

        fun proc(x: Float): Float {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }

        fun reset() {
            z1 = 0f
            z2 = 0f
        }

        fun set(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) {
            this.b0 = (b0 / a0).toFloat(); this.b1 = (b1 / a0).toFloat(); this.b2 = (b2 / a0).toFloat()
            this.a1 = (a1 / a0).toFloat(); this.a2 = (a2 / a0).toFloat()
        }

        fun lowShelf(f: Double, db: Double) {
            val a = 10.0.pow(db / 40.0)
            val w = 2.0 * PI * f / Cfg.SR
            val c = cos(w)
            val al = sin(w) / 2.0 * sqrt(2.0)
            val s = 2.0 * sqrt(a) * al
            set(a * ((a + 1) - (a - 1) * c + s), 2 * a * ((a - 1) - (a + 1) * c), a * ((a + 1) - (a - 1) * c - s),
                (a + 1) + (a - 1) * c + s, -2 * ((a - 1) + (a + 1) * c), (a + 1) + (a - 1) * c - s)
        }

        fun highShelf(f: Double, db: Double) {
            val a = 10.0.pow(db / 40.0)
            val w = 2.0 * PI * f / Cfg.SR
            val c = cos(w)
            val al = sin(w) / 2.0 * sqrt(2.0)
            val s = 2.0 * sqrt(a) * al
            set(a * ((a + 1) + (a - 1) * c + s), -2 * a * ((a - 1) + (a + 1) * c), a * ((a + 1) + (a - 1) * c - s),
                (a + 1) - (a - 1) * c + s, 2 * ((a - 1) - (a + 1) * c), (a + 1) - (a - 1) * c - s)
        }

        fun peak(f: Double, q: Double, db: Double) {
            val a = 10.0.pow(db / 40.0)
            val w = 2.0 * PI * f / Cfg.SR
            val c = cos(w)
            val al = sin(w) / (2.0 * q)
            set(1 + al * a, -2 * c, 1 - al * a, 1 + al / a, -2 * c, 1 - al / a)
        }
    }

    @Volatile var on = false
        private set
    /** The input's level now, 0..1 (the louder side), for the meter. */
    @Volatile var level = 0f
        private set
    /** System.nanoTime() of the last frames that came in (0: none yet). */
    @Volatile var lastDataNs = 0L
        private set
    /** Why it is not running, for the box's status line ("" when fine). */
    @Volatile var error = ""
        private set
    @Volatile var outL = 0f
    @Volatile var outR = 0f

    /**
     * 3.71 FM MONITOR: false = only looked at (the input is read for the picture and the meters, nothing of it reaches
     * the app's mix, the FM-1 keeps its own sound). True (as ever) = played in the app's mix.
     */
    @Volatile var audible = true

    // ---- 3.71: what the picture shows (written by the reading thread, read by the screen) ----
    /** Peak of each side now, 0..1, falling slowly (the VU meter). */
    @Volatile var vuL = 0f
        private set
    @Volatile var vuR = 0f
        private set
    /** Loudness (RMS) of each side now, 0..1, smoothed. */
    @Volatile var rmsL = 0f
        private set
    @Volatile var rmsR = 0f
        private set
    /** The three bands (LOW up to 200 Hz, MID to 2.5 kHz, HIGH above): RMS, 0..1, falling slowly. */
    @Volatile var bandLow = 0f
        private set
    @Volatile var bandMid = 0f
        private set
    @Volatile var bandHigh = 0f
        private set
    /** System.nanoTime() of the last beat (a jump in the LOW band); 0: none yet. */
    @Volatile var beatNs = 0L
        private set
    /** The waveform: one value (the biggest swing) for each 2-3 ms block, round and round; [waveW] counts them. */
    val wave = FloatArray(WAVE_N)
    @Volatile var waveW = 0
        private set

    // ---- 3.73: what was opened and what came in, for the box's status line and the monitor (to see why it is silent) ----
    /** The device, the source, the rate and the channels of the open input ("" when none). */
    @Volatile var info = ""
        private set
    @Volatile var framesTotal = 0L
        private set
    /** The biggest sample seen since the input was opened, 0..1 (0.000 for all of it: the input gives only silence). */
    @Volatile var peakTotal = 0f
        private set

    /** One line about the open input, for the screen. */
    fun diag(): String = info + " · " + (framesTotal / 1000) + "k frames · peak " + String.format("%.3f", peakTotal)

    // ---- 3.71 EQ AUDIO: three bands on the FM-1's sound while it plays through the app (dB, -12..+12) ----
    @Volatile var eqOn = false
    @Volatile var eqLowDb = 0f
    @Volatile var eqMidDb = 0f
    @Volatile var eqHighDb = 0f
    private val eqLo = arrayOf(Biq(), Biq())
    private val eqMd = arrayOf(Biq(), Biq())
    private val eqHi = arrayOf(Biq(), Biq())
    private var eqSeenOn = false
    private var eqSeenLow = Float.NaN
    private var eqSeenMid = Float.NaN
    private var eqSeenHigh = Float.NaN

    // reading thread only
    private var lpA = 0f
    private var lpB = 0f
    private var beatAvg = 0f
    private var vuLs = 0f
    private var vuRs = 0f

    private val ringL = FloatArray(RING)
    private val ringR = FloatArray(RING)
    @Volatile private var wr = 0L
    @Volatile private var inRate = 44100
    @Volatile private var resetReq = false
    private var thread: Thread? = null

    // audio thread only
    private var rd = 0L
    private var frac = 0.0
    private var primed = false
    private var fillAvg = 0.0
    private var gain = 0f
    private var audGain = 0f

    /** True while frames came in during the last 300 ms: only then is the FM-1's own output muted. */
    fun alive(): Boolean = on && lastDataNs != 0L && System.nanoTime() - lastDataNs < 300_000_000L

    /** Starts reading [dev] (the FM-1's USB audio input). Returns an error text, or null when it runs. */
    fun start(dev: AudioDeviceInfo): String? {
        if (on) return null
        val rates = dev.sampleRates
        // 3.72: as the S button's recording (Recorder.start) opens this input, which is known to give the FM-1's sound:
        // 48 kHz first for a USB device, the plain MIC source first
        val rate = when {
            rates.isEmpty() || 48000 in rates -> 48000
            44100 in rates -> 44100
            else -> rates.maxOrNull() ?: 48000
        }
        val chs = dev.channelCounts
        val stereo = chs.isEmpty() || chs.any { it >= 2 }
        val mask = if (stereo) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val minBuf = AudioRecord.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) {
            error = "USB input: $rate Hz not supported"
            return error
        }
        var ar: AudioRecord? = null
        // 3.72: the plain microphone source first (as the S button's recording does, and that gives the FM-1's sound on the
        // owner's tablet); 3.54-3.71 tried UNPROCESSED first, which may open and then give only silence over USB
        val sources = if (Build.VERSION.SDK_INT >= 24)
            intArrayOf(MediaRecorder.AudioSource.MIC, MediaRecorder.AudioSource.UNPROCESSED)
        else intArrayOf(MediaRecorder.AudioSource.MIC)
        for (src in sources) {
            try {
                val r = AudioRecord.Builder()
                    .setAudioSource(src)
                    .setAudioFormat(
                        AudioFormat.Builder().setSampleRate(rate).setChannelMask(mask)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
                    )
                    .setBufferSizeInBytes(max(minBuf, 256 * (if (stereo) 4 else 2)) * 2)
                    .build()
                if (r.state == AudioRecord.STATE_INITIALIZED) {
                    ar = r
                    info = "" + dev.productName + " · " + (if (src == MediaRecorder.AudioSource.MIC) "MIC" else "UNPROCESSED") +
                        " · " + rate + " Hz · " + (if (stereo) 2 else 1) + "ch"
                    break
                }
                r.release()
            } catch (e: SecurityException) {
                error = "No microphone permission (Android asks it for USB audio too)"
                return error
            } catch (e: Exception) {
            }
        }
        if (ar == null) {
            error = "Could not open the USB audio input"
            return error
        }
        try {
            ar.setPreferredDevice(dev)
            ar.startRecording()
        } catch (e: Exception) {
            try {
                ar.release()
            } catch (e2: Exception) {
            }
            error = "Could not start the USB audio input"
            return error
        }
        inRate = rate
        framesTotal = 0L
        peakTotal = 0f
        lastDataNs = 0L
        level = 0f
        error = ""
        resetReq = true
        on = true
        val th = Thread { loop(ar, stereo) }
        th.isDaemon = true
        th.name = "burger-fm1-in"
        th.start()
        thread = th
        return null
    }

    fun stop() {
        if (!on && thread == null) return
        on = false
        try {
            thread?.join(600)
        } catch (e: Exception) {
        }
        thread = null
        level = 0f
    }

    private fun loop(ar: AudioRecord, stereo: Boolean) {
        val nch = if (stereo) 2 else 1
        val buf = ShortArray(128 * nch)
        var bad = 0
        while (on) {
            val n = try {
                ar.read(buf, 0, buf.size)
            } catch (e: Exception) {
                -1
            }
            if (n < 0) {
                error = "The USB audio input stopped"
                break
            }
            if (n == 0) {
                if (++bad > 200) {
                    error = "The USB audio input gives nothing"
                    break
                }
                try {
                    Thread.sleep(5)
                } catch (e: Exception) {
                }
                continue
            }
            bad = 0
            val fr = n / nch
            val w = wr
            var pk = 0f
            var pkL = 0f
            var pkR = 0f
            var sqL = 0f
            var sqR = 0f
            var sqLo = 0f
            var sqMd = 0f
            var sqHi = 0f
            var swing = 0f
            val aA = 1f - exp(-2.0 * PI * 200.0 / inRate).toFloat()
            val aB = 1f - exp(-2.0 * PI * 2500.0 / inRate).toFloat()
            for (i in 0 until fr) {
                val l = buf[i * nch] / 32768f
                val r = if (stereo) buf[i * nch + 1] / 32768f else l
                val k = ((w + i) and MASK.toLong()).toInt()
                ringL[k] = l
                ringR[k] = r
                val al = abs(l)
                val ar2 = abs(r)
                val a = max(al, ar2)
                if (a > pk) pk = a
                if (al > pkL) pkL = al
                if (ar2 > pkR) pkR = ar2
                sqL += l * l
                sqR += r * r
                // 3.71: three bands of the mono sum (two one-pole filters: the LOW, the MID between, the HIGH above)
                val m = (l + r) * 0.5f
                lpA += aA * (m - lpA)
                lpB += aB * (m - lpB)
                val lo = lpA
                val md = lpB - lpA
                val hi = m - lpB
                sqLo += lo * lo
                sqMd += md * md
                sqHi += hi * hi
                if (abs(m) > abs(swing)) swing = m
            }
            wr = w + fr
            framesTotal += fr
            if (pk > peakTotal) peakTotal = pk
            val nowNs = System.nanoTime()
            lastDataNs = nowNs
            val lv = level * 0.93f
            level = if (pk > lv) pk else lv
            // the screen's values (all small, cheap: once for each block of about 3 ms)
            vuLs = max(pkL, vuLs * 0.985f)
            vuRs = max(pkR, vuRs * 0.985f)
            vuL = vuLs
            vuR = vuRs
            val inv = 1f / fr
            rmsL += (sqrt(sqL * inv) - rmsL) * 0.05f
            rmsR += (sqrt(sqR * inv) - rmsR) * 0.05f
            val rLo = sqrt(sqLo * inv)
            bandLow = max(rLo, bandLow * 0.97f)
            bandMid = max(sqrt(sqMd * inv), bandMid * 0.97f)
            bandHigh = max(sqrt(sqHi * inv), bandHigh * 0.97f)
            // a beat: the LOW band jumps over its own slow average (not twice in 150 ms)
            beatAvg += (rLo - beatAvg) * 0.02f
            if (rLo > 0.02f && rLo > beatAvg * 1.6f && nowNs - beatNs > 150_000_000L) beatNs = nowNs
            wave[waveW and (WAVE_N - 1)] = swing
            waveW += 1
        }
        try {
            ar.stop()
        } catch (e: Exception) {
        }
        try {
            ar.release()
        } catch (e: Exception) {
        }
        on = false
        level = 0f
        clearView()
    }

    /** 3.71: the screen's values back to nothing (the input stopped). */
    private fun clearView() {
        vuL = 0f; vuR = 0f; rmsL = 0f; rmsR = 0f
        bandLow = 0f; bandMid = 0f; bandHigh = 0f
        vuLs = 0f; vuRs = 0f; beatAvg = 0f; lpA = 0f; lpB = 0f
        for (i in 0 until WAVE_N) wave[i] = 0f
    }

    /** Audio thread: the three EQ bands on one frame (set up again when a value or the switch changed). */
    private fun eqApply() {
        val lo = eqLowDb
        val md = eqMidDb
        val hi = eqHighDb
        if (!eqSeenOn) {
            for (b in eqLo) b.reset()
            for (b in eqMd) b.reset()
            for (b in eqHi) b.reset()
            eqSeenOn = true
            eqSeenLow = Float.NaN
        }
        if (lo != eqSeenLow || md != eqSeenMid || hi != eqSeenHigh) {
            eqSeenLow = lo; eqSeenMid = md; eqSeenHigh = hi
            for (c in 0..1) {
                eqLo[c].lowShelf(110.0, lo.toDouble())
                eqMd[c].peak(1000.0, 0.8, md.toDouble())
                eqHi[c].highShelf(6500.0, hi.toDouble())
            }
        }
        outL = eqHi[0].proc(eqMd[0].proc(eqLo[0].proc(outL)))
        outR = eqHi[1].proc(eqMd[1].proc(eqLo[1].proc(outR)))
    }

    /** Audio thread: one frame of the engine's output (44.1 kHz) into outL / outR. */
    fun render() {
        if (!on) {
            if (gain > 0f || outL != 0f || outR != 0f) {
                gain = 0f
                outL = 0f
                outR = 0f
            }
            primed = false
            return
        }
        if (resetReq) {
            resetReq = false
            primed = false
        }
        val target = inRate / 50                        // about 20 ms in the ring
        val w = wr
        if (!primed) {
            if (w < target) {
                outL = 0f
                outR = 0f
                return
            }
            rd = w - target
            frac = 0.0
            fillAvg = target.toDouble()
            gain = 0f
            primed = true
        }
        val fill = (w - rd).toInt()
        if (fill < 2 || fill > RING - 64) {             // ran dry (the cable out), or far behind: start again
            primed = false
            outL *= 0.5f
            outR *= 0.5f
            return
        }
        fillAvg += (fill - fillAvg) * 0.0005
        val steer = ((fillAvg - target) / target * 0.02).coerceIn(-0.005, 0.005)
        val k0 = (rd and MASK.toLong()).toInt()
        val k1 = ((rd + 1) and MASK.toLong()).toInt()
        val f = frac.toFloat()
        if (gain < 1f) gain = (gain + 0.002f).coerceAtMost(1f)
        outL = (ringL[k0] + (ringL[k1] - ringL[k0]) * f) * gain
        outR = (ringR[k0] + (ringR[k1] - ringR[k0]) * f) * gain
        frac += inRate / Cfg.SR.toDouble() * (1.0 + steer)
        while (frac >= 1.0) {
            frac -= 1.0
            rd++
        }
        // 3.71: only looked at (audible false): nothing of it into the mix. Faded in and out over about 11 ms, so that
        // switching EQ AUDIO on or off does not click.
        audGain += ((if (audible) 1f else 0f) - audGain).coerceIn(-0.002f, 0.002f)
        if (audGain <= 0f) {
            outL = 0f
            outR = 0f
        } else {
            if (eqOn) eqApply() else eqSeenOn = false
            outL *= audGain
            outR *= audGain
        }
    }
}
