package com.example.fm1burger;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLSocketFactory;

/**
 * 4.29: a small RTMP publisher (rtmp:// and rtmps://) for the LIVE button. No Android classes, so it can be tested on a
 * plain JVM against ffmpeg (tools/live_check). H.264 video (AVCC) + AAC audio, the way FLV carries them.
 *
 * Use: new RtmpClient(serverUrl, streamKey).connect(); sendMetadata(..); sendVideoConfig(sps, pps);
 * sendAudioConfig(asc); then sendVideo / sendAudio (timestamps in milliseconds); close().
 * Writing goes through a queue and its own thread, so a slow network never blocks the encoders. If the network falls
 * behind, video is dropped up to the next key frame (the sound keeps going).
 */
public final class RtmpClient {
    private static final int OUT_CHUNK = 4096;
    private static final int CS_CTRL = 2, CS_CMD = 3, CS_META = 5, CS_VIDEO = 6, CS_AUDIO = 7;

    private final String url;
    private final String key;
    private Socket sock;
    private InputStream in;
    private OutputStream out;
    private final LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<byte[]>();
    private Thread reader;
    private Thread writer;
    private volatile boolean open = false;
    private volatile String error = null;
    private volatile boolean dropToKey = false;

    // from the server
    private final Object mon = new Object();
    private boolean connectOk = false;
    private int streamId = -1;
    private boolean publishOk = false;
    private long windowAck = 2500000;
    private long received = 0;
    private long lastAcked = 0;
    private int inChunk = 128;

    private String host;
    private int port;
    private boolean tls;
    private String app;

    public RtmpClient(String serverUrl, String streamKey) {
        this.url = serverUrl.trim();
        this.key = streamKey.trim();
    }

    public boolean isOpen() { return open; }
    public String getError() { return error; }
    public int queued() { return queue.size(); }

    // ------------------------------------------------------------------ connect
    public void connect() throws IOException {
        parseUrl();
        if (tls) {
            sock = SSLSocketFactory.getDefault().createSocket();
        } else {
            sock = new Socket();
        }
        sock.setTcpNoDelay(true);
        sock.connect(new InetSocketAddress(host, port), 10000);
        if (tls) {
            ((javax.net.ssl.SSLSocket) sock).startHandshake();
        }
        sock.setSoTimeout(15000);
        in = sock.getInputStream();
        out = sock.getOutputStream();
        handshake();
        sock.setSoTimeout(0);
        open = true;
        reader = new Thread(new Runnable() { public void run() { readLoop(); } }, "rtmp-read");
        reader.setDaemon(true);
        reader.start();
        writer = new Thread(new Runnable() { public void run() { writeLoop(); } }, "rtmp-write");
        writer.setDaemon(true);
        writer.start();

        put(msg(CS_CTRL, 1, 0, 0, be32(OUT_CHUNK)));
        // connect
        AmfOut c = new AmfOut();
        c.string("connect").number(1);
        c.objStart();
        c.prop("app", app);
        c.prop("type", "nonprivate");
        c.prop("flashVer", "FMLE/3.0 (compatible; BurgerStudio)");
        c.prop("tcUrl", url);
        c.objEnd();
        put(msg(CS_CMD, 20, 0, 0, c.bytes()));
        waitFor(new Check() { public boolean ok() { return connectOk; } }, 12000, "connect");

        AmfOut r = new AmfOut();
        r.string("releaseStream").number(2).nul().string(key);
        put(msg(CS_CMD, 20, 0, 0, r.bytes()));
        AmfOut f = new AmfOut();
        f.string("FCPublish").number(3).nul().string(key);
        put(msg(CS_CMD, 20, 0, 0, f.bytes()));
        AmfOut cs = new AmfOut();
        cs.string("createStream").number(4).nul();
        put(msg(CS_CMD, 20, 0, 0, cs.bytes()));
        waitFor(new Check() { public boolean ok() { return streamId >= 0; } }, 12000, "createStream");

        AmfOut p = new AmfOut();
        p.string("publish").number(5).nul().string(key).string("live");
        put(msg(CS_CMD, 20, streamId, 0, p.bytes()));
        waitFor(new Check() { public boolean ok() { return publishOk; } }, 12000, "publish");
    }

    private interface Check { boolean ok(); }

    private void waitFor(Check c, long ms, String what) throws IOException {
        long end = System.currentTimeMillis() + ms;
        synchronized (mon) {
            while (!c.ok()) {
                if (error != null) throw new IOException(error);
                long left = end - System.currentTimeMillis();
                if (left <= 0) throw new IOException("The server did not answer (" + what + ")");
                try { mon.wait(left); } catch (InterruptedException e) { throw new IOException("stopped"); }
            }
        }
    }

    private void parseUrl() throws IOException {
        String u = url;
        if (u.startsWith("rtmps://")) { tls = true; u = u.substring(8); }
        else if (u.startsWith("rtmp://")) { tls = false; u = u.substring(7); }
        else throw new IOException("The server address must start with rtmp:// or rtmps://");
        int slash = u.indexOf('/');
        if (slash < 0) throw new IOException("The server address needs an app, like rtmp://host/live2");
        String hp = u.substring(0, slash);
        app = u.substring(slash + 1);
        while (app.endsWith("/")) app = app.substring(0, app.length() - 1);
        int colon = hp.lastIndexOf(':');
        if (colon >= 0) {
            host = hp.substring(0, colon);
            try { port = Integer.parseInt(hp.substring(colon + 1)); } catch (NumberFormatException e) { throw new IOException("Bad port"); }
        } else {
            host = hp;
            port = tls ? 443 : 1935;
        }
        if (key.length() == 0) throw new IOException("The stream key is empty");
    }

    private void handshake() throws IOException {
        byte[] c1 = new byte[1536];
        new Random().nextBytes(c1);
        for (int i = 0; i < 8; i++) c1[i] = 0;          // time 0, zero
        out.write(3);
        out.write(c1);
        out.flush();
        int s0 = in.read();
        if (s0 != 3) throw new IOException("The server is not RTMP");
        byte[] s1 = readFully(1536);
        out.write(s1);                                  // C2 = the server's S1 back
        out.flush();
        readFully(1536);                                // S2
    }

    private byte[] readFully(int n) throws IOException {
        byte[] b = new byte[n];
        int o = 0;
        while (o < n) {
            int k = in.read(b, o, n - o);
            if (k < 0) throw new IOException("The server closed the connection");
            o += k;
        }
        return b;
    }

    // ------------------------------------------------------------------ sending media
    public void sendMetadata(int width, int height, int fps, int videoKbps, int sampleRate) {
        AmfOut m = new AmfOut();
        m.string("@setDataFrame").string("onMetaData");
        m.ecmaStart(9);
        m.prop("width", width);
        m.prop("height", height);
        m.prop("framerate", fps);
        m.prop("videocodecid", 7);
        m.prop("videodatarate", videoKbps);
        m.prop("audiocodecid", 10);
        m.prop("audiodatarate", 128);
        m.prop("audiosamplerate", sampleRate);
        m.prop("stereo", true);
        m.objEnd();
        put(msg(CS_META, 18, streamId, 0, m.bytes()));
    }

    /** sps / pps without start codes */
    public void sendVideoConfig(byte[] sps, byte[] pps) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(0x17); b.write(0); b.write(0); b.write(0); b.write(0);
        b.write(1); b.write(sps[1]); b.write(sps[2]); b.write(sps[3]);
        b.write(0xFF);
        b.write(0xE1);
        b.write(sps.length >> 8); b.write(sps.length);
        b.write(sps, 0, sps.length);
        b.write(1);
        b.write(pps.length >> 8); b.write(pps.length);
        b.write(pps, 0, pps.length);
        put(msg(CS_VIDEO, 9, streamId, 0, b.toByteArray()));
    }

    /** one frame, already in length-prefixed (AVCC) form: each NAL has a 4 byte length in front */
    public void sendVideo(byte[] avcc, int off, int len, boolean keyFrame, long tsMs) {
        if (!open) return;
        if (keyFrame) dropToKey = false;
        else if (dropToKey) return;
        if (queue.size() > 250) {                       // the network is behind: skip to the next key frame
            if (!keyFrame) { dropToKey = true; return; }
        }
        byte[] p = new byte[5 + len];
        p[0] = (byte) (keyFrame ? 0x17 : 0x27);
        p[1] = 1;
        System.arraycopy(avcc, off, p, 5, len);
        put(msg(CS_VIDEO, 9, streamId, tsMs, p));
    }

    public void sendAudioConfig(byte[] asc) {
        byte[] p = new byte[2 + asc.length];
        p[0] = (byte) 0xAF; p[1] = 0;
        System.arraycopy(asc, 0, p, 2, asc.length);
        put(msg(CS_AUDIO, 8, streamId, 0, p));
    }

    public void sendAudio(byte[] aac, int off, int len, long tsMs) {
        if (!open) return;
        if (queue.size() > 900) { fail("The network is too slow for the live"); return; }
        byte[] p = new byte[2 + len];
        p[0] = (byte) 0xAF; p[1] = 1;
        System.arraycopy(aac, off, p, 2, len);
        put(msg(CS_AUDIO, 8, streamId, tsMs, p));
    }

    public void close() {
        open = false;
        queue.clear();
        try { if (sock != null) sock.close(); } catch (IOException e) { }
        if (writer != null) writer.interrupt();
    }

    // ------------------------------------------------------------------ chunks out
    private void put(byte[] chunks) {
        if (chunks != null) queue.offer(chunks);
    }

    private void writeLoop() {
        try {
            while (open || !queue.isEmpty()) {
                byte[] b = queue.poll(500, TimeUnit.MILLISECONDS);
                if (b == null) { if (!open) break; else continue; }
                out.write(b);
                if (queue.isEmpty()) out.flush();
            }
        } catch (Exception e) {
            if (open) fail("The live connection broke: " + e.getMessage());
        }
    }

    private void fail(String why) {
        synchronized (mon) {
            if (error == null) error = why;
            mon.notifyAll();
        }
        open = false;
        try { if (sock != null) sock.close(); } catch (IOException e) { }
    }

    private static byte[] be32(int v) {
        return new byte[]{(byte) (v >> 24), (byte) (v >> 16), (byte) (v >> 8), (byte) v};
    }

    /** one message cut into chunks (fmt 0 first, fmt 3 after) */
    private static byte[] msg(int csid, int type, int streamId, long ts, byte[] payload) {
        boolean ext = ts >= 0xFFFFFFL;
        int n = payload.length;
        ByteArrayOutputStream o = new ByteArrayOutputStream(n + n / OUT_CHUNK * 5 + 20);
        o.write(csid);                                  // fmt 0
        long t = ts & 0xFFFFFFFFL;
        int t24 = ext ? 0xFFFFFF : (int) t;
        o.write(t24 >> 16); o.write(t24 >> 8); o.write(t24);
        o.write(n >> 16); o.write(n >> 8); o.write(n);
        o.write(type);
        o.write(streamId); o.write(streamId >> 8); o.write(streamId >> 16); o.write(streamId >> 24);   // little endian
        if (ext) { o.write((int) (t >> 24)); o.write((int) (t >> 16)); o.write((int) (t >> 8)); o.write((int) t); }
        int pos = 0;
        while (true) {
            int k = Math.min(OUT_CHUNK, n - pos);
            o.write(payload, pos, k);
            pos += k;
            if (pos >= n) break;
            o.write(0xC0 | csid);                       // fmt 3
            if (ext) { o.write((int) (t >> 24)); o.write((int) (t >> 16)); o.write((int) (t >> 8)); o.write((int) t); }
        }
        return o.toByteArray();
    }

    // ------------------------------------------------------------------ chunks in
    private static final class Cs {
        long ts; int len; int type; int sid; int remain; boolean ext;
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
    }

    private final Map<Integer, Cs> streams = new HashMap<Integer, Cs>();

    private int rb() throws IOException {
        int b = in.read();
        if (b < 0) throw new IOException("The server closed the connection");
        received++;
        return b;
    }

    private void readLoop() {
        try {
            byte[] tmp = new byte[65536];
            while (open) {
                int b0 = rb();
                int fmt = b0 >> 6;
                int csid = b0 & 63;
                if (csid == 0) csid = 64 + rb();
                else if (csid == 1) csid = 64 + rb() + rb() * 256;
                Cs c = streams.get(csid);
                if (c == null) { c = new Cs(); streams.put(csid, c); }
                if (fmt <= 2) {
                    long ts = (rb() << 16) | (rb() << 8) | rb();
                    if (fmt <= 1) {
                        c.len = (rb() << 16) | (rb() << 8) | rb();
                        c.type = rb();
                        if (fmt == 0) c.sid = rb() | (rb() << 8) | (rb() << 16) | (rb() << 24);
                    }
                    c.ext = ts == 0xFFFFFF;
                    if (c.ext) { ts = ((long) rb() << 24) | (rb() << 16) | (rb() << 8) | rb(); }
                    c.ts = ts;
                } else if (c.ext) {
                    rb(); rb(); rb(); rb();
                }
                if (c.remain == 0) { c.remain = c.len; c.buf.reset(); }
                int want = Math.min(c.remain, inChunk);
                int got = 0;
                while (got < want) {
                    int k = in.read(tmp, 0, Math.min(tmp.length, want - got));
                    if (k < 0) throw new IOException("The server closed the connection");
                    c.buf.write(tmp, 0, k);
                    got += k;
                    received += k;
                }
                c.remain -= want;
                if (c.remain == 0) handle(c.type, c.buf.toByteArray());
                if (windowAck > 0 && received - lastAcked >= windowAck) {
                    lastAcked = received;
                    put(msg(CS_CTRL, 3, 0, 0, be32((int) (received & 0xFFFFFFFFL))));
                }
            }
        } catch (Exception e) {
            if (open) fail("The live connection closed: " + e.getMessage());
        }
    }

    private void handle(int type, byte[] p) {
        if (type == 1 && p.length >= 4) {
            inChunk = ((p[0] & 127) << 24) | ((p[1] & 255) << 16) | ((p[2] & 255) << 8) | (p[3] & 255);
        } else if (type == 5 && p.length >= 4) {
            windowAck = ((long) (p[0] & 255) << 24) | ((p[1] & 255) << 16) | ((p[2] & 255) << 8) | (p[3] & 255);
        } else if (type == 4 && p.length >= 6 && p[0] == 0 && p[1] == 6) {
            byte[] pong = new byte[6];                  // ping request -> ping response
            pong[1] = 7;
            System.arraycopy(p, 2, pong, 2, 4);
            put(msg(CS_CTRL, 4, 0, 0, pong));
        } else if (type == 20) {
            command(p);
        }
    }

    private void command(byte[] p) {
        AmfIn a = new AmfIn(p);
        String name = a.string();
        double txn = a.number();
        String all = new String(p, StandardCharsets.ISO_8859_1);
        synchronized (mon) {
            if ("_result".equals(name)) {
                if (txn == 1) connectOk = true;
                else if (txn == 4) {
                    a.skip();
                    streamId = (int) a.number();
                }
            } else if ("_error".equals(name)) {
                error = "The server said no (" + (txn == 1 ? "connect" : "stream") + ")";
            } else if ("onStatus".equals(name)) {
                if (all.contains("NetStream.Publish.Start")) publishOk = true;
                else if (all.contains("Failed") || all.contains("BadName") || all.contains("Rejected")
                        || all.contains("Unauthorized") || all.contains("Denied")) {
                    error = "The server refused the stream (check the key)";
                }
            }
            mon.notifyAll();
        }
    }

    // ------------------------------------------------------------------ AMF0
    private static final class AmfOut {
        private final ByteArrayOutputStream b = new ByteArrayOutputStream();
        private final DataOutputStream d = new DataOutputStream(b);

        AmfOut string(String s) {
            try { byte[] x = s.getBytes(StandardCharsets.UTF_8); d.writeByte(2); d.writeShort(x.length); d.write(x); } catch (IOException e) { }
            return this;
        }
        AmfOut number(double v) {
            try { d.writeByte(0); d.writeDouble(v); } catch (IOException e) { }
            return this;
        }
        AmfOut nul() {
            b.write(5);
            return this;
        }
        AmfOut objStart() { b.write(3); return this; }
        AmfOut ecmaStart(int count) {
            try { d.writeByte(8); d.writeInt(count); } catch (IOException e) { }
            return this;
        }
        AmfOut objEnd() { b.write(0); b.write(0); b.write(9); return this; }
        private void name(String k) {
            try { byte[] x = k.getBytes(StandardCharsets.UTF_8); d.writeShort(x.length); d.write(x); } catch (IOException e) { }
        }
        AmfOut prop(String k, String v) { name(k); return string(v); }
        AmfOut prop(String k, double v) { name(k); return number(v); }
        AmfOut prop(String k, boolean v) { name(k); b.write(1); b.write(v ? 1 : 0); return this; }
        byte[] bytes() { return b.toByteArray(); }
    }

    private static final class AmfIn {
        private final byte[] p;
        private int i = 0;
        AmfIn(byte[] p) { this.p = p; }
        String string() {
            if (i >= p.length || p[i] != 2) return "";
            int n = ((p[i + 1] & 255) << 8) | (p[i + 2] & 255);
            String s = new String(p, i + 3, Math.min(n, p.length - i - 3), StandardCharsets.UTF_8);
            i += 3 + n;
            return s;
        }
        double number() {
            if (i + 9 > p.length || p[i] != 0) return -1;
            long v = 0;
            for (int k = 1; k <= 8; k++) v = (v << 8) | (p[i + k] & 255);
            i += 9;
            return Double.longBitsToDouble(v);
        }
        void skip() {
            if (i >= p.length) return;
            int t = p[i] & 255;
            if (t == 5 || t == 6) { i++; return; }
            if (t == 0) { i += 9; return; }
            if (t == 1) { i += 2; return; }
            if (t == 2) { int n = ((p[i + 1] & 255) << 8) | (p[i + 2] & 255); i += 3 + n; return; }
            if (t == 3) {
                i++;
                while (i + 2 < p.length) {
                    int n = ((p[i] & 255) << 8) | (p[i + 1] & 255);
                    i += 2 + n;
                    if (n == 0 && i < p.length && p[i] == 9) { i++; return; }
                    skip();
                }
                return;
            }
            i = p.length;
        }
    }
}
