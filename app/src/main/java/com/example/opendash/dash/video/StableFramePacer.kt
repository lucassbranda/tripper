package com.example.opendash.dash.video

/** Steady moving rate, delayed idle transition, no catch-up bursts. */
class StableFramePacer(private val mode: FrameRateMode) {
    private var lastMotion = Long.MIN_VALUE
    fun target(nowMs: Long, moving: Boolean, thermal: String, idleSeconds: Int = 4): Int {
        if (moving || lastMotion == Long.MIN_VALUE) lastMotion = nowMs
        return FrameRatePolicy.target(mode, moving || nowMs - lastMotion < idleSeconds.coerceIn(0,120)*1000L, thermal)
    }
    companion object {
        fun nextDelay(frameStartMs: Long, nowMs: Long, fps: Int): Long {
            val period = 1000L / fps.coerceAtLeast(1)
            return (period - (nowMs-frameStartMs).coerceAtLeast(0L)).coerceAtLeast(2L)
        }
    }
}
