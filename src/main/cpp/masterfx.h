// STACK Module: the effects on the whole mix (after MASTER, before the 16-bit output): EQ (3 bands), DELAY, LIMITER.
// Plain C++ with no JNI so it can be tested off the tablet (see tools/fxtest/fxtest.cpp). Stereo, 48 kHz, floats on the
// 16-bit scale (full scale = 32768). With the EQ flat, the delay mix at 0 and the limiter off, process() leaves the samples
// exactly as they were.
#pragma once
#include <atomic>
#include <cmath>
#include <cstring>

// balance for PAN: -1 = all left, 0 = centre (both sides untouched), +1 = all right. The side you move away from fades out.
inline void panGains(float pan, float& gl, float& gr) {
    if (pan > 1.f) pan = 1.f; else if (pan < -1.f) pan = -1.f;
    gl = pan > 0.f ? 1.f - pan : 1.f;
    gr = pan < 0.f ? 1.f + pan : 1.f;
}

class MasterFx {
public:
    static constexpr int   RATE = 48000;
    static constexpr int   DMAX = RATE;          // longest delay: 1 s
    static constexpr int   LA = 48;              // limiter look-ahead: 1 ms
    static constexpr float FULL = 32768.f;

    // ---- parameters, set from the UI thread, read by process() once per block ----
    void setEq(float loDb, float midDb, float hiDb) { eqLo = clampDb(loDb); eqMid = clampDb(midDb); eqHi = clampDb(hiDb); }
    void setDelay(float ms, float fb, float mix) {
        dlyMs = clampf(ms, 20.f, 1000.f); dlyFb = clampf(fb, 0.f, 0.9f); dlyMix = clampf(mix, 0.f, 1.f);
    }
    void setLimiter(bool on, float ceilDb) { limOn = on; limCeil = clampf(ceilDb, -12.f, 0.f); }

    // processes `frames` stereo frames (interleaved L R) in place
    void process(float* x, int frames) {
        updateEq();
        for (int i = 0; i < 3; i++) if (act[i]) for (int f = 0; f < frames; f++) {
            x[f * 2]     = (float)bq[i][0].run(x[f * 2]);
            x[f * 2 + 1] = (float)bq[i][1].run(x[f * 2 + 1]);
        }
        delayBlock(x, frames);
        limiterBlock(x, frames);
    }

private:
    static float clampf(float v, float a, float b) { return v < a ? a : (v > b ? b : v); }
    static float clampDb(float v) { return clampf(v, -12.f, 12.f); }

    // ---- EQ: low shelf 120 Hz, peak 1 kHz, high shelf 6 kHz ----
    struct Biquad {
        double b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0, z1 = 0, z2 = 0;
        double run(double in) {   // transposed direct form II
            double out = b0 * in + z1;
            z1 = b1 * in - a1 * out + z2;
            z2 = b2 * in - a2 * out;
            return out;
        }
    };
    Biquad bq[3][2];
    bool act[3] = {false, false, false};
    float doneDb[3] = {1000.f, 1000.f, 1000.f};
    std::atomic<float> eqLo{0.f}, eqMid{0.f}, eqHi{0.f};

    static void coeffs(Biquad& q, int kind, double f0, double db) {
        const double A = std::pow(10.0, db / 40.0), w = 2.0 * M_PI * f0 / RATE, cw = std::cos(w), sw = std::sin(w);
        double b0, b1, b2, a0, a1, a2;
        if (kind == 1) {                                  // peak, Q 0.9
            const double al = sw / (2.0 * 0.9);
            b0 = 1 + al * A; b1 = -2 * cw; b2 = 1 - al * A; a0 = 1 + al / A; a1 = -2 * cw; a2 = 1 - al / A;
        } else {
            const double al = sw / 2.0 * std::sqrt(2.0), t = 2.0 * std::sqrt(A) * al;   // shelf slope 1
            if (kind == 0) {                              // low shelf
                b0 = A * ((A + 1) - (A - 1) * cw + t); b1 = 2 * A * ((A - 1) - (A + 1) * cw); b2 = A * ((A + 1) - (A - 1) * cw - t);
                a0 = (A + 1) + (A - 1) * cw + t;       a1 = -2 * ((A - 1) + (A + 1) * cw);  a2 = (A + 1) + (A - 1) * cw - t;
            } else {                                      // high shelf
                b0 = A * ((A + 1) + (A - 1) * cw + t); b1 = -2 * A * ((A - 1) + (A + 1) * cw); b2 = A * ((A + 1) + (A - 1) * cw - t);
                a0 = (A + 1) - (A - 1) * cw + t;       a1 = 2 * ((A - 1) - (A + 1) * cw);   a2 = (A + 1) - (A - 1) * cw - t;
            }
        }
        q.b0 = b0 / a0; q.b1 = b1 / a0; q.b2 = b2 / a0; q.a1 = a1 / a0; q.a2 = a2 / a0;
    }
    void updateEq() {
        const float want[3] = {eqLo.load(std::memory_order_relaxed), eqMid.load(std::memory_order_relaxed), eqHi.load(std::memory_order_relaxed)};
        static const double hz[3] = {120.0, 1000.0, 6000.0};
        for (int i = 0; i < 3; i++) {
            if (want[i] == doneDb[i]) continue;
            doneDb[i] = want[i];
            const bool on = std::fabs(want[i]) >= 0.05f;
            if (on && !act[i]) { for (int c = 0; c < 2; c++) bq[i][c].z1 = bq[i][c].z2 = 0; }
            act[i] = on;
            if (on) for (int c = 0; c < 2; c++) coeffs(bq[i][c], i, hz[i], want[i]);
        }
    }

    // ---- DELAY: stereo, the time slides (tape style) so a change does not click; the repeats are darkened a little ----
    float dbuf[2][DMAX + 2];
    int   dw = 0;
    float dcur = 0.f;                 // the time now, in samples (slides towards the wanted one)
    float dlp[2] = {0.f, 0.f};
    bool  dActive = false;
    std::atomic<float> dlyMs{300.f}, dlyFb{0.35f}, dlyMix{0.f};
    void delayBlock(float* x, int frames) {
        const float mix = dlyMix.load(std::memory_order_relaxed);
        if (mix <= 0.f) {
            if (dActive) { std::memset(dbuf, 0, sizeof(dbuf)); dlp[0] = dlp[1] = 0.f; dActive = false; }
            return;
        }
        if (!dActive) { std::memset(dbuf, 0, sizeof(dbuf)); dlp[0] = dlp[1] = 0.f; dcur = dlyMs.load(std::memory_order_relaxed) * RATE / 1000.f; dActive = true; }
        const float fb = dlyFb.load(std::memory_order_relaxed);
        const float want = dlyMs.load(std::memory_order_relaxed) * RATE / 1000.f;
        const int N = DMAX + 2;
        for (int f = 0; f < frames; f++) {
            dcur += (want - dcur) * 0.0004f;
            float rp = (float)dw - dcur;
            while (rp < 0.f) rp += N;
            const int i0 = (int)rp, i1 = (i0 + 1) % N;
            const float fr = rp - (float)i0;
            for (int c = 0; c < 2; c++) {
                const float wet = dbuf[c][i0] + (dbuf[c][i1] - dbuf[c][i0]) * fr;
                dlp[c] += (wet - dlp[c]) * 0.45f;
                const float in = x[f * 2 + c];
                dbuf[c][dw] = in + dlp[c] * fb;
                x[f * 2 + c] = in + wet * mix;
            }
            if (++dw >= N) dw = 0;
        }
    }

    // ---- LIMITER: look-ahead 1 ms, the gain is the average of the lowest wanted gain over that time, recovers in ~80 ms ----
    float lx[LA + 1][2];
    float lneed[LA + 1];
    float lmin[LA + 1];
    double lsum = 0.0;
    int   lp = 0;
    float lrel = 1.f;
    bool  lActive = false;
    std::atomic<bool> limOn{true};
    std::atomic<float> limCeil{-1.f};
    void limiterBlock(float* x, int frames) {
        if (!limOn.load(std::memory_order_relaxed)) { lActive = false; return; }
        if (!lActive) {
            std::memset(lx, 0, sizeof(lx));
            for (int i = 0; i <= LA; i++) { lneed[i] = 1.f; lmin[i] = 1.f; }
            lsum = LA + 1; lp = 0; lrel = 1.f; lActive = true;
        }
        const float thr = FULL * std::pow(10.f, limCeil.load(std::memory_order_relaxed) / 20.f) - 1.f;
        const float relK = 1.f - std::exp(-1.f / (0.08f * RATE));
        for (int f = 0; f < frames; f++) {
            const float l = x[f * 2], r = x[f * 2 + 1];
            const float pk = std::fmax(std::fabs(l), std::fabs(r));
            const float need = pk > thr ? thr / pk : 1.f;
            lneed[lp] = need;
            float m = 1.f;
            for (int i = 0; i <= LA; i++) if (lneed[i] < m) m = lneed[i];
            lsum += (double)m - (double)lmin[lp];
            lmin[lp] = m;
            float g = (float)(lsum / (LA + 1));
            lrel += (1.f - lrel) * relK;
            if (g < lrel) lrel = g;
            const int op = (lp + 1) % (LA + 1);                 // the oldest frame in the ring = the input of LA frames ago
            const float ol = lx[op][0], orr = lx[op][1];
            lx[lp][0] = l; lx[lp][1] = r;
            x[f * 2] = ol * lrel; x[f * 2 + 1] = orr * lrel;
            lp = op;
        }
    }
};
