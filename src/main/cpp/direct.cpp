// Burger Studio 4.50 (taken from STACK Module): read FM-1 isochronous USB audio straight from the kernel (usbfs), not through Android's audio, and mix it.
// Java opens the device (UsbDeviceConnection), claims the streaming interface and selects its alt setting; this file only
// gets the file descriptor and keeps a few isochronous IN URBs in flight. It never writes to the FM-1.
// 0.3: every stream also fills its own ring buffer; mix() (called by one Java thread) pulls all running streams, converts each
// to 48 kHz stereo with linear interpolation, follows each device's real clock by nudging the ratio from the buffer level,
// adds them together and hands back one stereo block at the engine's rate.
#include "masterfx.h"
#include <jni.h>
#include <linux/usbdevice_fs.h>
#include <sys/ioctl.h>
#include <poll.h>
#include <unistd.h>
#include <errno.h>
#include <string.h>
#include <stdlib.h>
#include <stdint.h>
#include <atomic>
#include <thread>
#include <chrono>

static const int NPKT = 8;      // packets (1 ms each) in one URB
static const int NURB = 8;      // URBs in flight
static const int MAXS = 4;      // up to 4 FM-1
static const int RCAP = 32768;  // ring size in frames (power of two): about 0.7 s at 44.1 kHz
static std::atomic<int> gOutRate{44100};   // the rate mix() hands back: the engine's (Burger: 44100), set by Direct.setOutRate
static const int MAXF = 4096;   // most frames mix() will produce in one call
static const int SC = 2048;     // samples kept per device (and for the whole mix) for the screens
static const float GAIN = 0.5f; // 4 full-scale streams must not clip; the sum is hard-limited as a last resort

struct Stream {
    std::atomic<bool> used{false};
    int fd = -1, ep = 0, pkt = 0, sub = 2, ch = 2;
    // the rate the device really streams: the descriptor may list several, so it is measured from the data (first second)
    std::atomic<int> rate{44100};
    std::atomic<bool> rateKnown{false};
    bool rateT0Set = false;
    std::chrono::steady_clock::time_point rateT0;
    long long rateFrames = 0;
    std::atomic<bool> run{false};
    std::thread th;
    std::atomic<long long> bytes{0}, packets{0}, errPk{0}, emptyPk{0}, urbErr{0};
    std::atomic<int> peak{0}, lastErr{0};
    usbdevfs_urb* urbs[NURB];
    // ring buffer (stereo int16). Producer: the USB thread (w). Consumer: mix() only (r, frac, primed).
    int16_t ring[RCAP * 2];
    std::atomic<uint64_t> w{0};
    std::atomic<bool> resetReq{false};
    uint64_t r = 0;
    double frac = 0;
    bool primed = false;
    std::atomic<long long> under{0}, over{0}, fill{0};
    std::atomic<int> primedPub{0};
    std::atomic<float> gain{1.0f};   // this device's volume in the mix (1.0 = 100 %)
    std::atomic<float> pan{0.0f};    // this device's PAN (balance) in the mix: -1 left .. +1 right
    // what the screens draw: peak since last read, and the last SC mono samples this device put into the mix
    std::atomic<int> pkOut{0};
    int16_t sc[SC];
    std::atomic<uint64_t> scW{0};
};
static Stream S[MAXS];
static std::atomic<int> mixPk{0};
static int16_t mixSc[SC];                       // last SC mono samples of the whole mix (what goes to the headphones)
static std::atomic<uint64_t> mixScW{0};
static std::atomic<float> masterGain{1.0f};   // volume of the whole mix
static std::atomic<float> masterPan{0.0f};      // PAN of the whole mix
static MasterFx gFx;                           // the effects on the whole mix (masterfx.h)

static usbdevfs_urb* makeUrb(Stream* s) {
    size_t sz = sizeof(usbdevfs_urb) + NPKT * sizeof(usbdevfs_iso_packet_desc);
    usbdevfs_urb* u = (usbdevfs_urb*)calloc(1, sz);
    u->type = USBDEVFS_URB_TYPE_ISO;
    u->endpoint = (unsigned char)s->ep;
    u->flags = USBDEVFS_URB_ISO_ASAP;
    u->buffer = calloc(1, (size_t)s->pkt * NPKT);
    u->buffer_length = s->pkt * NPKT;
    u->number_of_packets = NPKT;
    for (int k = 0; k < NPKT; k++) u->iso_frame_desc[k].length = s->pkt;
    return u;
}

static bool submit(Stream* s, usbdevfs_urb* u) {
    u->status = 0; u->actual_length = 0; u->error_count = 0;
    for (int k = 0; k < NPKT; k++) { u->iso_frame_desc[k].length = s->pkt; u->iso_frame_desc[k].actual_length = 0; u->iso_frame_desc[k].status = 0; }
    if (ioctl(s->fd, USBDEVFS_SUBMITURB, u) < 0) { s->lastErr = errno; s->urbErr++; return false; }
    return true;
}

// put the whole frames of one packet into the ring, as stereo int16 (a mono device is copied to both sides)
static void pushFrames(Stream* s, const unsigned char* p, int n) {
    int fb = s->ch * s->sub;
    if (fb <= 0) return;
    int frames = n / fb;
    uint64_t w = s->w.load(std::memory_order_relaxed);
    for (int f = 0; f < frames; f++) {
        const unsigned char* q = p + (size_t)f * fb;
        int16_t v[2];
        for (int c = 0; c < 2; c++) {
            const unsigned char* t = q + (c < s->ch ? c : 0) * s->sub;
            v[c] = s->sub >= 2 ? (int16_t)(t[s->sub - 2] | (t[s->sub - 1] << 8)) : (int16_t)((int8_t)t[0] * 256);
        }
        size_t i = (size_t)((w + f) & (RCAP - 1)) * 2;
        s->ring[i] = v[0]; s->ring[i + 1] = v[1];
    }
    s->w.store(w + frames, std::memory_order_release);
    if (!s->rateKnown.load(std::memory_order_relaxed)) {
        auto now = std::chrono::steady_clock::now();
        if (!s->rateT0Set) { s->rateT0 = now; s->rateT0Set = true; s->rateFrames = 0; return; }   // the first packet only starts the clock
        s->rateFrames += frames;
        double el = std::chrono::duration<double>(now - s->rateT0).count();
        if (el >= 1.0) {
            double measured = s->rateFrames / el;
            static const int std_rates[] = { 8000, 11025, 16000, 22050, 32000, 44100, 48000, 88200, 96000, 176400, 192000 };
            int best = 0; double bd = 1e9;
            for (int r : std_rates) { double d = measured > r ? measured / r : r / measured; if (d < bd) { bd = d; best = r; } }
            if (bd < 1.03) s->rate = best;   // otherwise keep what the descriptor said
            s->rateKnown = true;
        }
    }
}

static void process(Stream* s, usbdevfs_urb* u) {
    unsigned char* b = (unsigned char*)u->buffer;
    int pk = 0;
    for (int k = 0; k < NPKT; k++) {
        int n = u->iso_frame_desc[k].actual_length;
        if (u->iso_frame_desc[k].status != 0) { s->errPk++; s->lastErr = -u->iso_frame_desc[k].status; }
        if (n <= 0) { s->emptyPk++; continue; }
        unsigned char* p = b + (size_t)k * s->pkt;
        s->bytes += n; s->packets++;
        int step = s->sub < 2 ? 2 : s->sub;
        for (int o = 0; o + step <= n; o += step) {
            int v = (short)(p[o + step - 2] | (p[o + step - 1] << 8));   // the top 16 bits of the sample
            if (v < 0) v = -v;
            if (v > pk) pk = v;
        }
        pushFrames(s, p, n);
    }
    int cur = s->peak.load();
    while (pk > cur && !s->peak.compare_exchange_weak(cur, pk)) {}
}

static void loop(Stream* s) {
    int live = 0;
    for (int i = 0; i < NURB; i++) { s->urbs[i] = makeUrb(s); if (submit(s, s->urbs[i])) live++; }
    while (s->run) {
        pollfd p; p.fd = s->fd; p.events = POLLOUT; p.revents = 0;
        int r = poll(&p, 1, 100);
        if (r <= 0) continue;
        for (;;) {
            usbdevfs_urb* done = nullptr;
            if (ioctl(s->fd, USBDEVFS_REAPURBNDELAY, &done) < 0 || !done) break;
            process(s, done);
            if (s->run) submit(s, done);
        }
    }
    for (int i = 0; i < NURB; i++) ioctl(s->fd, USBDEVFS_DISCARDURB, s->urbs[i]);
    for (int t = 0; t < 20; t++) {
        usbdevfs_urb* done = nullptr;
        if (ioctl(s->fd, USBDEVFS_REAPURBNDELAY, &done) < 0 || !done) { usleep(5000); }
    }
    for (int i = 0; i < NURB; i++) { free(s->urbs[i]->buffer); free(s->urbs[i]); s->urbs[i] = nullptr; }
}

extern "C" JNIEXPORT jint JNICALL Java_com_example_fm1burger_Direct_start(JNIEnv*, jclass, jint fd, jint ep, jint pkt, jint sub, jint ch, jint rate) {
    for (int i = 0; i < MAXS; i++) {
        if (S[i].used) continue;
        Stream* s = &S[i];
        s->used = true; s->fd = fd; s->ep = ep; s->pkt = pkt;
        s->sub = sub >= 1 ? sub : 2; s->ch = ch >= 1 ? ch : 2; s->rate = rate > 0 ? rate : gOutRate.load();
        s->rateKnown = false; s->rateT0Set = false; s->rateFrames = 0;
        s->bytes = 0; s->packets = 0; s->errPk = 0; s->emptyPk = 0; s->urbErr = 0; s->peak = 0; s->lastErr = 0;
        s->under = 0; s->over = 0; s->fill = 0; s->primedPub = 0;
        s->resetReq = true;   // the mixer thread restarts its own read position
        s->run = true;
        s->th = std::thread(loop, s);
        return i;
    }
    return -1;
}

extern "C" JNIEXPORT void JNICALL Java_com_example_fm1burger_Direct_stop(JNIEnv*, jclass, jint slot) {
    if (slot < 0 || slot >= MAXS || !S[slot].used) return;
    S[slot].run = false;
    if (S[slot].th.joinable()) S[slot].th.join();
    S[slot].used = false;
}

// [bytes, packets, errPackets, emptyPackets, urbErrors, peak (16-bit, reset on read), lastErrno]
extern "C" JNIEXPORT jlongArray JNICALL Java_com_example_fm1burger_Direct_stats(JNIEnv* env, jclass, jint slot) {
    jlongArray a = env->NewLongArray(7);
    if (slot < 0 || slot >= MAXS) return a;
    Stream* s = &S[slot];
    jlong v[7] = { s->bytes.load(), s->packets.load(), s->errPk.load(), s->emptyPk.load(), s->urbErr.load(), (jlong)s->peak.exchange(0), (jlong)s->lastErr.load() };
    env->SetLongArrayRegion(a, 0, 7, v);
    return a;
}

// ---- the mixer -----------------------------------------------------------------------------------------------------

// add `frames` output frames (48 kHz) of one stream into acc
static void mixOne(Stream* s, float* acc, int frames) {
    if (s->resetReq.exchange(false)) { s->r = s->w.load(std::memory_order_acquire); s->frac = 0; s->primed = false; }
    if (!s->rateKnown.load(std::memory_order_acquire)) {   // the real rate is measured in the first second: stay quiet until then
        s->r = s->w.load(std::memory_order_acquire); s->frac = 0; s->primed = false; s->fill = 0; s->primedPub = 0;
        return;
    }
    const int srate = s->rate.load();
    const double base = (double)srate / (double)gOutRate.load();
    const long long target = (long long)(srate * 0.05);   // keep about 50 ms in the ring
    uint64_t w = s->w.load(std::memory_order_acquire);
    long long avail = (long long)(w - s->r);
    if (avail > RCAP * 3 / 4) { s->r = w - (uint64_t)target; avail = target; s->over++; }   // far behind: skip ahead
    if (!s->primed) {
        if (avail >= target) s->primed = true;
        else { s->fill = avail; s->primedPub = 0; return; }
    }
    // follow the device clock: a fuller ring reads a little faster, an emptier one a little slower (at most 0.5 %)
    double adj = (double)(avail - target) / (double)target;
    if (adj > 1) adj = 1; else if (adj < -1) adj = -1;
    const double ratio = base * (1.0 + 0.005 * adj);
    const float g = s->gain.load(std::memory_order_relaxed);
    float pgl, pgr; panGains(s->pan.load(std::memory_order_relaxed), pgl, pgr);
    uint64_t sw = s->scW.load(std::memory_order_relaxed);
    float pkv = 0.f;
    for (int i = 0; i < frames; i++) {
        if ((long long)(w - s->r) < 2) {   // ran dry: go quiet until the ring is refilled
            s->primed = false; s->under++;
            break;
        }
        size_t i0 = (size_t)(s->r & (RCAP - 1)) * 2, i1 = (size_t)((s->r + 1) & (RCAP - 1)) * 2;
        float a = (float)s->frac;
        float l = (s->ring[i0]     + (s->ring[i1]     - s->ring[i0])     * a) * g * pgl;
        float rr = (s->ring[i0 + 1] + (s->ring[i1 + 1] - s->ring[i0 + 1]) * a) * g * pgr;
        acc[i * 2]     += l;
        acc[i * 2 + 1] += rr;
        float m = (l + rr) * 0.5f * GAIN;
        if (m > 32767.f) m = 32767.f; else if (m < -32768.f) m = -32768.f;
        s->sc[(sw++) & (SC - 1)] = (int16_t)m;
        float al = (l < 0 ? -l : l), ar = (rr < 0 ? -rr : rr);
        if (al > pkv) pkv = al;
        if (ar > pkv) pkv = ar;
        s->frac += ratio;
        while (s->frac >= 1.0) { s->frac -= 1.0; s->r++; }
    }
    s->scW.store(sw, std::memory_order_release);
    int pk = (int)(pkv * GAIN); if (pk > 32767) pk = 32767;
    int cur = s->pkOut.load();
    while (pk > cur && !s->pkOut.compare_exchange_weak(cur, pk)) {}
    s->fill = (long long)(s->w.load(std::memory_order_acquire) - s->r);
    s->primedPub = s->primed ? 1 : 0;
}

// Fill `out` (stereo int16, 48 kHz, `frames` frames) with the sum of every running stream. Returns how many streams are running.
extern "C" JNIEXPORT jint JNICALL Java_com_example_fm1burger_Direct_mix(JNIEnv* env, jclass, jshortArray out, jint frames) {
    if (frames <= 0 || frames > MAXF) return 0;
    static float acc[MAXF * 2];
    static int16_t o[MAXF * 2];
    memset(acc, 0, sizeof(float) * frames * 2);
    int active = 0;
    for (int i = 0; i < MAXS; i++) {
        Stream* s = &S[i];
        if (!s->used || !s->run.load(std::memory_order_acquire)) continue;
        active++;
        mixOne(s, acc, frames);
    }
    int pk = 0;
    const float master = masterGain.load(std::memory_order_relaxed);
    uint64_t mw = mixScW.load(std::memory_order_relaxed);
    for (int k = 0; k < frames * 2; k++) acc[k] *= GAIN * master;
    float mgl, mgr; panGains(masterPan.load(std::memory_order_relaxed), mgl, mgr);   // PAN of the whole mix
    if (mgl != 1.f || mgr != 1.f) for (int f = 0; f < frames; f++) { acc[f * 2] *= mgl; acc[f * 2 + 1] *= mgr; }
    gFx.process(acc, frames);   // EQ, DELAY, LIMITER on the whole mix (flat / off = the samples stay as they are)
    for (int k = 0; k < frames * 2; k++) {
        float v = acc[k];
        if (v > 32767.f) v = 32767.f; else if (v < -32768.f) v = -32768.f;
        o[k] = (int16_t)v;
        int a = o[k] < 0 ? -o[k] : o[k];
        if (a > pk) pk = a;
    }
    for (int f = 0; f < frames; f++) mixSc[(mw++) & (SC - 1)] = (int16_t)(((int)o[f * 2] + (int)o[f * 2 + 1]) / 2);
    mixScW.store(mw, std::memory_order_release);
    int cur = mixPk.load();
    while (pk > cur && !mixPk.compare_exchange_weak(cur, pk)) {}
    env->SetShortArrayRegion(out, 0, frames * 2, o);
    return active;
}

// [ring fill (frames), underruns, overruns, primed (1 = playing, 0 = refilling), device rate]
extern "C" JNIEXPORT jlongArray JNICALL Java_com_example_fm1burger_Direct_mixStats(JNIEnv* env, jclass, jint slot) {
    jlongArray a = env->NewLongArray(5);
    if (slot < 0 || slot >= MAXS) return a;
    Stream* s = &S[slot];
    jlong v[5] = { s->fill.load(), s->under.load(), s->over.load(), (jlong)s->primedPub.load(), (jlong)s->rate };
    env->SetLongArrayRegion(a, 0, 5, v);
    return a;
}

// peak of the mixed output (16-bit, reset on read)
extern "C" JNIEXPORT jint JNICALL Java_com_example_fm1burger_Direct_mixPeak(JNIEnv*, jclass) {
    return mixPk.exchange(0);
}

// volume of one device in the mix and of the whole mix (1.0 = 100 %, up to 4.0)
static float clampGain(jfloat g) { return g < 0.f ? 0.f : (g > 4.f ? 4.f : g); }
extern "C" JNIEXPORT void JNICALL Java_com_example_fm1burger_Direct_setGain(JNIEnv*, jclass, jint slot, jfloat g) {
    if (slot >= 0 && slot < MAXS) S[slot].gain = clampGain(g);
}
extern "C" JNIEXPORT void JNICALL Java_com_example_fm1burger_Direct_setMaster(JNIEnv*, jclass, jfloat g) {
    masterGain = clampGain(g);
}

// peak (16-bit) one device put into the mix since the last read (reset on read)
extern "C" JNIEXPORT jint JNICALL Java_com_example_fm1burger_Direct_streamPeak(JNIEnv*, jclass, jint slot) {
    if (slot < 0 || slot >= MAXS) return 0;
    return S[slot].pkOut.exchange(0);
}

// the newest samples (mono, 16-bit) of one device's part of the mix, or of the whole mix when slot < 0; fills out, returns how many
extern "C" JNIEXPORT jint JNICALL Java_com_example_fm1burger_Direct_scope(JNIEnv* env, jclass, jint slot, jshortArray out) {
    jsize n = env->GetArrayLength(out);
    if (n > SC / 2) n = SC / 2;
    static int16_t tmp[SC];
    const int16_t* src; uint64_t w;
    if (slot < 0) { src = mixSc; w = mixScW.load(std::memory_order_acquire); }
    else if (slot < MAXS) { src = S[slot].sc; w = S[slot].scW.load(std::memory_order_acquire); }
    else return 0;
    if (w < (uint64_t)n) { memset(tmp, 0, sizeof(int16_t) * n); }
    else for (jsize i = 0; i < n; i++) tmp[i] = src[(w - n + i) & (SC - 1)];
    env->SetShortArrayRegion(out, 0, n, tmp);
    return n;
}

// the effects on the whole mix: EQ low / mid / high in dB (+-12), DELAY time in ms (20..1000), feedback 0..0.9, mix 0..1,
// LIMITER on / off and its ceiling in dBFS (-12..0)
extern "C" JNIEXPORT void JNICALL Java_com_example_fm1burger_Direct_setEq(JNIEnv*, jclass, jfloat lo, jfloat mid, jfloat hi) {
    gFx.setEq(lo, mid, hi);
}
extern "C" JNIEXPORT void JNICALL Java_com_example_fm1burger_Direct_setDelay(JNIEnv*, jclass, jfloat ms, jfloat fb, jfloat mix) {
    gFx.setDelay(ms, fb, mix);
}
extern "C" JNIEXPORT void JNICALL Java_com_example_fm1burger_Direct_setLimiter(JNIEnv*, jclass, jboolean on, jfloat ceilDb) {
    gFx.setLimiter(on != JNI_FALSE, ceilDb);
}

// PAN (balance) of one device and of the whole mix: -1 = left .. 0 = centre .. +1 = right
extern "C" JNIEXPORT void JNICALL Java_com_example_fm1burger_Direct_setPan(JNIEnv*, jclass, jint slot, jfloat p) {
    if (slot >= 0 && slot < MAXS) S[slot].pan = p < -1.f ? -1.f : (p > 1.f ? 1.f : p);
}
extern "C" JNIEXPORT void JNICALL Java_com_example_fm1burger_Direct_setMasterPan(JNIEnv*, jclass, jfloat p) {
    masterPan = p < -1.f ? -1.f : (p > 1.f ? 1.f : p);
}

// the rate of the blocks mix() hands back (the engine's sample rate)
extern "C" JNIEXPORT void JNICALL Java_com_example_fm1burger_Direct_setOutRate(JNIEnv*, jclass, jint r) {
    if (r >= 8000 && r <= 192000) gOutRate = r;
}
