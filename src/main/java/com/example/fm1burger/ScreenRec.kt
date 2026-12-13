package com.example.fm1burger

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.util.DisplayMetrics
import android.view.WindowManager
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 4.20: SCREEN RECORDING for the special mode. Android 10+ asks the user each time (cannot be skipped) and wants a
 * foreground service while the screen is recorded: this is that service. It only hosts [ScreenRecorder].
 */
class ScreenRecService : Service() {
    companion object {
        var code = 0
        var data: Intent? = null
        @Volatile var rec: ScreenRecorder? = null
        var micOnAtStart = false
        /** 4.29: LIVE: the server address and the stream key for the next start (cleared when used; the key is never saved) */
        var liveUrl: String? = null
        var liveKey: String? = null
        /** called on the main thread: the saved place (text), or null when it failed */
        var onFinished: ((String?) -> Unit)? = null
        const val CH = "screenrec"
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = notification()
        if (Build.VERSION.SDK_INT >= 29) startForeground(77, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(77, n)
        val d = data
        if (d == null || rec != null) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val proj = mpm.getMediaProjection(code, d)!!
            data = null
            val lu = liveUrl
            val lk = liveKey
            liveUrl = null
            liveKey = null
            val r = ScreenRecorder(this, proj, newFile(this), if (lu != null && lk != null) LiveSpec(lu, lk) else null)
            r.micOn = micOnAtStart
            r.start()
            rec = r
        } catch (e: Exception) {
            rec = null
            Handler(Looper.getMainLooper()).post { onFinished?.invoke(null) }
            stopSelf()
        }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun notification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val b: Notification.Builder
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CH, "Screen recording", NotificationManager.IMPORTANCE_LOW))
            b = Notification.Builder(this, CH)
        } else {
            b = Notification.Builder(this)
        }
        return b.setContentTitle("Burger Studio").setContentText("Recording the screen")
            .setSmallIcon(android.R.drawable.ic_menu_camera).setOngoing(true).build()
    }

    private fun newFile(c: Context): File {
        val dir = c.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: c.filesDir
        dir.mkdirs()
        return File(dir, "burger_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4")
    }
}

class LiveSpec(val url: String, val key: String)

/** Screen + the sound of the app + (when the mic is on) the voice, into one MP4 (H.264 + AAC). */
class ScreenRecorder(private val ctx: Context, private val proj: MediaProjection, private val outFile: File,
                     private val live: LiveSpec? = null) {
    companion object {
        const val RATE = 44100
        const val FR = 1024
    }

    @Volatile var micOn = false
    @Volatile var running = false
    /** 4.29: LIVE: 0 = not live, 1 = connecting, 2 = on air, 3 = failed (the file keeps recording) */
    @Volatile var liveState = 0
    @Volatile var liveError: String? = null
    @Volatile private var rtmp: RtmpClient? = null
    private val liveLock = Object()
    private var spsB: ByteArray? = null
    private var ppsB: ByteArray? = null
    private var ascB: ByteArray? = null
    private var sentV = false
    private var sentA = false
    @Volatile private var needKey = true
    private var liveBase = -1L
    private var liveW = 0
    private var liveH = 0
    @Volatile private var stopped = false
    var startedAt = 0L

    private val lock = Object()
    private var venc: MediaCodec? = null
    private var aenc: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var vd: VirtualDisplay? = null
    private var pb: AudioRecord? = null
    private var mic: AudioRecord? = null
    private var hasAudio = false
    private var vTrack = -1
    private var aTrack = -1
    private var muxStarted = false
    private var firstV = -1L
    private var vThread: Thread? = null
    private var aThread: Thread? = null
    private var mThread: Thread? = null
    private val main = Handler(Looper.getMainLooper())

    private class Pend(val track: Int, val bytes: ByteArray, val pts: Long, val flags: Int)
    private val pending = ArrayList<Pend>()

    // the voice, from its own thread, into a small ring (the mixer takes it at the pace of the app's sound)
    private val ring = ShortArray(RATE)
    private var rHead = 0
    private var rCount = 0
    private fun ringPut(src: ShortArray, n: Int) = synchronized(ring) {
        for (k in 0 until n) {
            if (rCount == ring.size) { rHead = (rHead + 1) % ring.size; rCount-- }
            ring[(rHead + rCount) % ring.size] = src[k]
            rCount++
        }
    }
    private fun ringTake(dst: ShortArray, n: Int): Int = synchronized(ring) {
        if (rCount > n * 4) {                       // too far behind: skip the old part
            val drop = rCount - n * 2
            rHead = (rHead + drop) % ring.size
            rCount -= drop
        }
        val k = minOf(n, rCount)
        for (i in 0 until k) dst[i] = ring[(rHead + i) % ring.size]
        rHead = (rHead + k) % ring.size
        rCount -= k
        k
    }

    @Suppress("DEPRECATION")
    fun start() {
        val rm = DisplayMetrics()
        (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(rm)
        val big = maxOf(rm.widthPixels, rm.heightPixels).toFloat()
        val cap = if (live != null) 1280f else 1920f             // 4.29: a live is 1280 wide at most (steady on a phone network)
        val sc = if (big > cap) cap / big else 1f
        val ew = maxOf(16, (rm.widthPixels * sc).toInt() / 16 * 16)
        val eh = maxOf(16, (rm.heightPixels * sc).toInt() / 16 * 16)

        val vf = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, ew, eh)
        vf.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        vf.setInteger(MediaFormat.KEY_BIT_RATE, if (live != null) 4_500_000 else 8_000_000)
        vf.setInteger(MediaFormat.KEY_FRAME_RATE, 30)
        if (live != null) {
            // a steady 30 pictures a second even when the screen does not change, and a steady data rate
            vf.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
            vf.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 33_000L)
        }
        liveW = ew
        liveH = eh
        vf.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        val ve = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        ve.configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surf = ve.createInputSurface()
        ve.start()
        venc = ve

        // Android 14+: a callback must be registered before the screen is mirrored
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                main.post { if (running) stopAndSave() }
            }
        }, main)
        vd = proj.createVirtualDisplay("burger-rec", ew, eh, rm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surf, null, null)

        val permOk = ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (permOk) {
            if (Build.VERSION.SDK_INT >= 29) pb = makePlaybackCapture()
            mic = makeMic()
        }
        hasAudio = pb != null || mic != null || live != null      // a live always carries sound (silence when nothing plays)
        if (hasAudio) {
            val af = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 2)
            af.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            af.setInteger(MediaFormat.KEY_BIT_RATE, 128000)
            af.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            val ae = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            ae.configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            ae.start()
            aenc = ae
        }
        muxer = MediaMuxer(outFile.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        running = true
        if (live != null) startLive()
        startedAt = android.os.SystemClock.elapsedRealtime()
        vThread = Thread({ videoLoop() }, "scr-video").also { it.start() }
        if (hasAudio) {
            if (mic != null) mThread = Thread({ micLoop() }, "scr-mic").also { it.start() }
            aThread = Thread({ audioLoop() }, "scr-audio").also { it.start() }
        }
    }

    private fun makePlaybackCapture(): AudioRecord? = try {
        val cfg = AudioPlaybackCaptureConfiguration.Builder(proj)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val fmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
        @Suppress("MissingPermission")
        val r = AudioRecord.Builder().setAudioFormat(fmt).setBufferSizeInBytes(FR * 4 * 8)
            .setAudioPlaybackCaptureConfig(cfg).build()
        if (r.state == AudioRecord.STATE_INITIALIZED) r else { r.release(); null }
    } catch (e: Exception) {
        null
    }

    @Suppress("MissingPermission")
    private fun makeMic(): AudioRecord? = try {
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(min, FR * 2 * 4))
        if (r.state == AudioRecord.STATE_INITIALIZED) r else { r.release(); null }
    } catch (e: Exception) {
        null
    }

    // ---------------- LIVE (4.29) ----------------
    private fun startLive() {
        val l = live ?: return
        liveState = 1
        Thread({
            try {
                val r = RtmpClient(l.url, l.key)
                r.connect()
                r.sendMetadata(liveW, liveH, 30, 4500, RATE)
                rtmp = r
                synchronized(liveLock) { pushConfigs() }
                needKey = true
                try {
                    val b = android.os.Bundle()
                    b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
                    venc?.setParameters(b)               // a key frame now, so the picture starts at once
                } catch (e: Exception) { }
                liveState = 2
            } catch (e: Exception) {
                liveError = e.message ?: "The live did not start"
                liveState = 3
            }
        }, "scr-live").start()
    }

    /** 0 not live, 1 connecting, 2 on air, 3 failed */
    fun liveStatus(): Int {
        if (live == null) return 0
        val r = rtmp
        if (liveState == 2 && r != null && !r.isOpen) {
            liveError = r.error ?: "The live connection closed"
            liveState = 3
        }
        return liveState
    }

    private fun pushConfigs() {
        val r = rtmp ?: return
        if (!sentV) {
            val s1 = spsB
            val p1 = ppsB
            if (s1 != null && p1 != null) { r.sendVideoConfig(s1, p1); sentV = true }
        }
        if (!sentA) {
            val a1 = ascB
            if (a1 != null) { r.sendAudioConfig(a1); sentA = true }
        }
    }

    private fun stripStart(b: ByteBuffer?): ByteArray? {
        if (b == null) return null
        val d = ByteArray(b.remaining())
        b.duplicate().get(d)
        var k = 0
        if (d.size > 4 && d[0].toInt() == 0 && d[1].toInt() == 0 && d[2].toInt() == 0 && d[3].toInt() == 1) k = 4
        else if (d.size > 3 && d[0].toInt() == 0 && d[1].toInt() == 0 && d[2].toInt() == 1) k = 3
        return d.copyOfRange(k, d.size)
    }

    /** Annex B (start codes) to length-prefixed NAL units, without SPS / PPS / AUD (those went in the config) */
    private fun toAvcc(d: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(d.size + 16)
        var i = 0
        var start = -1
        fun flush(end: Int) {
            if (start in 0 until end) {
                val t = d[start].toInt() and 31
                if (t != 7 && t != 8 && t != 9) {
                    val n = end - start
                    out.write(n shr 24); out.write(n shr 16); out.write(n shr 8); out.write(n)
                    out.write(d, start, n)
                }
            }
        }
        while (i + 3 <= d.size) {
            val sc3 = d[i].toInt() == 0 && d[i + 1].toInt() == 0 && d[i + 2].toInt() == 1
            val sc4 = i + 4 <= d.size && d[i].toInt() == 0 && d[i + 1].toInt() == 0 && d[i + 2].toInt() == 0 && d[i + 3].toInt() == 1
            if (sc3 || sc4) {
                flush(i)
                i += if (sc4) 4 else 3
                start = i
            } else i++
        }
        flush(d.size)
        return out.toByteArray()
    }

    private fun liveVideo(buf: ByteBuffer, info: MediaCodec.BufferInfo, ptsUs: Long) {
        val r = rtmp ?: return
        if (!sentV) return
        val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
        if (needKey) { if (!key) return; needKey = false }
        val d = buf.duplicate()
        d.position(info.offset)
        d.limit(info.offset + info.size)
        val bytes = ByteArray(info.size)
        d.get(bytes)
        val avcc = toAvcc(bytes)
        if (avcc.isEmpty()) return
        val ms = ptsUs / 1000
        if (liveBase < 0) liveBase = ms
        r.sendVideo(avcc, 0, avcc.size, key, maxOf(0L, ms - liveBase))
    }

    private fun liveAudio(buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        val r = rtmp ?: return
        if (!sentA || liveBase < 0) return                // the sound starts with the first picture
        val d = buf.duplicate()
        d.position(info.offset)
        d.limit(info.offset + info.size)
        val bytes = ByteArray(info.size)
        d.get(bytes)
        val ms = info.presentationTimeUs / 1000
        r.sendAudio(bytes, 0, bytes.size, maxOf(0L, ms - liveBase))
    }

    // ---- writing to the file (both encoders come here) ----
    private fun tryStartMux() {
        if (muxStarted || vTrack < 0 || (hasAudio && aTrack < 0)) return
        muxer?.start()
        muxStarted = true
        for (p in pending) writeNow(p.track, ByteBuffer.wrap(p.bytes), p.pts, p.flags, p.bytes.size)
        pending.clear()
    }

    private fun writeNow(track: Int, buf: ByteBuffer, pts: Long, flags: Int, size: Int) {
        val bi = MediaCodec.BufferInfo()
        bi.set(0, size, pts, flags)
        try { muxer?.writeSampleData(track, buf, bi) } catch (e: Exception) { }
    }

    private fun write(track: Int, buf: ByteBuffer, info: MediaCodec.BufferInfo, pts: Long) {
        synchronized(lock) {
            buf.position(info.offset)
            buf.limit(info.offset + info.size)
            if (muxStarted) {
                writeNow(track, buf, pts, info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv(), info.size)
            } else {
                val bytes = ByteArray(info.size)
                buf.get(bytes)
                pending.add(Pend(track, bytes, pts, info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv()))
            }
        }
    }

    private fun videoLoop() {
        val ve = venc ?: return
        val info = MediaCodec.BufferInfo()
        try {
            while (true) {
                val i = ve.dequeueOutputBuffer(info, 10000)
                if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    synchronized(lock) {
                        vTrack = muxer!!.addTrack(ve.outputFormat)
                        tryStartMux()
                    }
                    if (live != null) synchronized(liveLock) {
                        spsB = stripStart(ve.outputFormat.getByteBuffer("csd-0"))
                        ppsB = stripStart(ve.outputFormat.getByteBuffer("csd-1"))
                        pushConfigs()
                    }
                } else if (i >= 0) {
                    val buf = ve.getOutputBuffer(i)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && buf != null) {
                        if (firstV < 0) firstV = info.presentationTimeUs
                        if (live != null) liveVideo(buf, info, info.presentationTimeUs - firstV)
                        write(vTrack, buf, info, info.presentationTimeUs - firstV)
                    }
                    ve.releaseOutputBuffer(i, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } catch (e: Exception) { }
    }

    private fun micLoop() {
        val m = mic ?: return
        val tmp = ShortArray(FR)
        try {
            m.startRecording()
            while (running) {
                val n = m.read(tmp, 0, FR)
                if (n > 0) ringPut(tmp, n) else if (n < 0) break
            }
        } catch (e: Exception) { }
    }

    private fun audioLoop() {
        val ae = aenc ?: return
        val pbBuf = ShortArray(FR * 2)
        val micTmp = ShortArray(FR)
        val mix = ShortArray(FR * 2)
        val t0 = System.nanoTime()
        var frames = 0L
        try {
            pb?.startRecording()
            while (running) {
                if (pb != null) {
                    var got = 0
                    while (got < FR * 2 && running) {
                        val n = pb!!.read(pbBuf, got, FR * 2 - got)
                        if (n <= 0) break
                        got += n
                    }
                    for (k in got until FR * 2) pbBuf[k] = 0
                } else {
                    val due = t0 + frames * 1_000_000_000L / RATE
                    val wait = (due - System.nanoTime()) / 1_000_000L
                    if (wait > 0) Thread.sleep(wait)
                    java.util.Arrays.fill(pbBuf, 0.toShort())
                }
                val got = if (mic != null) ringTake(micTmp, FR) else 0
                val on = micOn
                for (k in 0 until FR) {
                    val m = if (on && k < got) micTmp[k].toInt() else 0
                    mix[2 * k] = (pbBuf[2 * k] + m).coerceIn(-32768, 32767).toShort()
                    mix[2 * k + 1] = (pbBuf[2 * k + 1] + m).coerceIn(-32768, 32767).toShort()
                }
                val idx = ae.dequeueInputBuffer(100000)
                if (idx >= 0) {
                    val ib = ae.getInputBuffer(idx)!!
                    ib.clear()
                    ib.order(ByteOrder.LITTLE_ENDIAN)
                    ib.asShortBuffer().put(mix)
                    ae.queueInputBuffer(idx, 0, FR * 4, frames * 1_000_000L / RATE, 0)
                }
                frames += FR
                drainAudio(ae, false)
            }
            val idx = ae.dequeueInputBuffer(200000)
            if (idx >= 0) ae.queueInputBuffer(idx, 0, 0, frames * 1_000_000L / RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drainAudio(ae, true)
        } catch (e: Exception) { }
    }

    private fun drainAudio(ae: MediaCodec, untilEnd: Boolean) {
        val info = MediaCodec.BufferInfo()
        var spins = 0
        while (true) {
            val i = ae.dequeueOutputBuffer(info, if (untilEnd) 20000 else 0)
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized(lock) {
                    aTrack = muxer!!.addTrack(ae.outputFormat)
                    tryStartMux()
                }
                if (live != null) synchronized(liveLock) {
                    val b = ae.outputFormat.getByteBuffer("csd-0")
                    if (b != null) {
                        val d = ByteArray(b.remaining())
                        b.duplicate().get(d)
                        ascB = d
                    }
                    pushConfigs()
                }
            } else if (i >= 0) {
                val buf = ae.getOutputBuffer(i)
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                if (info.size > 0 && buf != null) {
                    if (live != null) liveAudio(buf, info)
                    write(aTrack, buf, info, info.presentationTimeUs)
                }
                ae.releaseOutputBuffer(i, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            } else if (i == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!untilEnd || ++spins > 100) return
            }
        }
    }

    /** Stops, closes the file, moves it to Movies/BurgerStudio (Android 10+), and tells the app. Runs on its own thread. */
    fun stopAndSave() {
        if (stopped) return
        stopped = true
        running = false
        try { rtmp?.close() } catch (e: Exception) { }
        Thread {
            try { venc?.signalEndOfInputStream() } catch (e: Exception) { }
            vThread?.join(4000)
            aThread?.join(4000)
            mThread?.join(1000)
            try { pb?.stop() } catch (e: Exception) { }
            try { mic?.stop() } catch (e: Exception) { }
            try { pb?.release() } catch (e: Exception) { }
            try { mic?.release() } catch (e: Exception) { }
            var ok = true
            try { synchronized(lock) { if (muxStarted) muxer?.stop() else ok = false } } catch (e: Exception) { ok = false }
            try { muxer?.release() } catch (e: Exception) { }
            try { vd?.release() } catch (e: Exception) { }
            try { venc?.stop(); venc?.release() } catch (e: Exception) { }
            try { aenc?.stop(); aenc?.release() } catch (e: Exception) { }
            try { proj.stop() } catch (e: Exception) { }
            var place: String? = null
            if (ok && outFile.length() > 0) place = publish()
            main.post {
                ScreenRecService.rec = null
                ctx.stopService(Intent(ctx, ScreenRecService::class.java))
                ScreenRecService.onFinished?.invoke(place)
            }
        }.start()
    }

    private fun publish(): String {
        if (Build.VERSION.SDK_INT < 29) return outFile.path
        return try {
            val v = ContentValues()
            v.put(MediaStore.Video.Media.DISPLAY_NAME, outFile.name)
            v.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            v.put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/BurgerStudio")
            v.put(MediaStore.Video.Media.IS_PENDING, 1)
            val uri = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v)!!
            ctx.contentResolver.openOutputStream(uri)!!.use { out -> outFile.inputStream().use { it.copyTo(out) } }
            v.clear()
            v.put(MediaStore.Video.Media.IS_PENDING, 0)
            ctx.contentResolver.update(uri, v, null, null)
            outFile.delete()
            "Movies/BurgerStudio/" + outFile.name
        } catch (e: Exception) {
            outFile.path
        }
    }
}
