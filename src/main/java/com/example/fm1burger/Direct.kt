package com.example.fm1burger

/**
 * 4.50: straight USB isochronous reading of the FM-1's audio (native, usbfs) and the mixer of every running stream.
 * Taken from STACK Module (src/main/cpp/direct.cpp). The engine pulls [mix] once per block, at its own sample rate.
 */
object Direct {
    @Volatile var loaded = false
        private set

    init {
        try {
            System.loadLibrary("direct")
            loaded = true
        } catch (e: Throwable) {
        }
    }

    @JvmStatic external fun start(fd: Int, ep: Int, pkt: Int, sub: Int, ch: Int, rate: Int): Int
    @JvmStatic external fun stop(slot: Int)
    /** [bytes, packets, errPackets, emptyPackets, urbErrors, peak (16-bit, reset on read), lastErrno] */
    @JvmStatic external fun stats(slot: Int): LongArray
    /** Fills out (stereo 16-bit, at the rate of [setOutRate]) with the mix of every running stream; returns how many run. */
    @JvmStatic external fun mix(out: ShortArray, frames: Int): Int
    /** [ring fill in frames, underruns, overruns, primed, device rate] */
    @JvmStatic external fun mixStats(slot: Int): LongArray
    @JvmStatic external fun mixPeak(): Int
    /** Volume of one device / of the whole mix; 1.0 = 100 % (the mix is at half level at 1.0: 2.0 is unity for one device). */
    @JvmStatic external fun setGain(slot: Int, gain: Float)
    @JvmStatic external fun setMaster(gain: Float)
    /** PAN (balance) of one device / of the whole mix: -1 = left, 0 = centre, +1 = right. */
    @JvmStatic external fun setPan(slot: Int, pan: Float)
    @JvmStatic external fun setMasterPan(pan: Float)
    @JvmStatic external fun setEq(lo: Float, mid: Float, hi: Float)
    @JvmStatic external fun setDelay(ms: Float, fb: Float, mix: Float)
    @JvmStatic external fun setLimiter(on: Boolean, ceilDb: Float)
    /** Peak (16-bit) one device put into the mix since the last call. */
    @JvmStatic external fun streamPeak(slot: Int): Int
    @JvmStatic external fun scope(slot: Int, out: ShortArray): Int
    @JvmStatic external fun setOutRate(rate: Int)
}
