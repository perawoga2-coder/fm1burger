import com.example.fm1burger.RtmpClient;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/** 4.29: pushes a test H.264 + AAC file to an RTMP server with RtmpClient (see README.md). */
public class LiveCheck {
    static List<byte[]> nals(byte[] d) {
        List<byte[]> r = new ArrayList<>();
        int i = 0, start = -1;
        while (i + 3 <= d.length) {
            boolean sc3 = d[i] == 0 && d[i + 1] == 0 && d[i + 2] == 1;
            boolean sc4 = i + 4 <= d.length && d[i] == 0 && d[i + 1] == 0 && d[i + 2] == 0 && d[i + 3] == 1;
            if (sc3 || sc4) {
                if (start >= 0) r.add(java.util.Arrays.copyOfRange(d, start, i));
                i += sc4 ? 4 : 3;
                start = i;
            } else i++;
        }
        if (start >= 0) r.add(java.util.Arrays.copyOfRange(d, start, d.length));
        return r;
    }

    public static void main(String[] a) throws Exception {
        String url = a[0], key = a[1];
        byte[] vd = Files.readAllBytes(Paths.get(a[2]));
        byte[] ad = Files.readAllBytes(Paths.get(a[3]));
        List<byte[]> nl = nals(vd);
        byte[] sps = null, pps = null;
        List<byte[]> frames = new ArrayList<>();
        List<Boolean> keys = new ArrayList<>();
        for (byte[] n : nl) {
            int t = n[0] & 31;
            if (t == 7 && sps == null) sps = n;
            else if (t == 8 && pps == null) pps = n;
            else if (t == 1 || t == 5) {
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                o.write(n.length >> 24); o.write(n.length >> 16); o.write(n.length >> 8); o.write(n.length);
                o.write(n, 0, n.length);
                frames.add(o.toByteArray());
                keys.add(t == 5);
            }
        }
        // ADTS frames
        List<byte[]> aac = new ArrayList<>();
        int p = 0;
        byte[] asc = null;
        while (p + 7 < ad.length) {
            int len = ((ad[p + 3] & 3) << 11) | ((ad[p + 4] & 255) << 3) | ((ad[p + 5] & 255) >> 5);
            if (asc == null) {
                int obj = ((ad[p + 2] >> 6) & 3) + 1, sf = (ad[p + 2] >> 2) & 15, ch = ((ad[p + 2] & 1) << 2) | ((ad[p + 3] >> 6) & 3);
                int v = (obj << 11) | (sf << 7) | (ch << 3);
                asc = new byte[]{(byte) (v >> 8), (byte) v};
            }
            aac.add(java.util.Arrays.copyOfRange(ad, p + 7, p + len));
            p += len;
        }
        System.out.println("frames " + frames.size() + " audio " + aac.size());
        RtmpClient c = new RtmpClient(url, key);
        c.connect();
        System.out.println("connected, publishing");
        c.sendMetadata(640, 360, 30, 800, 44100);
        c.sendVideoConfig(sps, pps);
        c.sendAudioConfig(asc);
        long t0 = System.currentTimeMillis();
        int vi = 0, ai = 0;
        while (vi < frames.size() || ai < aac.size()) {
            long vt = vi < frames.size() ? vi * 1000L / 30 : Long.MAX_VALUE;
            long at = ai < aac.size() ? ai * 1024L * 1000 / 44100 : Long.MAX_VALUE;
            long t = Math.min(vt, at);
            long wait = t0 + t - System.currentTimeMillis();
            if (wait > 0) Thread.sleep(wait);
            if (vt <= at) { byte[] f = frames.get(vi); c.sendVideo(f, 0, f.length, keys.get(vi), vt); vi++; }
            else { byte[] f = aac.get(ai); c.sendAudio(f, 0, f.length, at); ai++; }
            if (!c.isOpen()) { System.out.println("closed: " + c.getError()); System.exit(2); }
        }
        Thread.sleep(500);
        c.close();
        System.out.println("done");
    }
}
