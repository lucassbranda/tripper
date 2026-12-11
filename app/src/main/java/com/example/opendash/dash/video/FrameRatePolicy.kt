package com.example.opendash.dash.video

/** User-selectable experimental stream caps; 4 fps preserves the original profile. */
enum class FrameRateMode(val maxFps: Int, val bitrate: Int) {
    COMPATIBILITY(4, 200_000),
    OFFICIAL_REFERENCE(5, 204_800),
    ECO(8, 320_000),
    SMOOTH(12, 400_000),
    BALANCED(15, 500_000),
    HIGH(20, 600_000),
    FLUID(30, 800_000);

    companion object {
        fun fromFps(fps: Int) = entries.firstOrNull { it.maxFps == fps } ?: COMPATIBILITY
    }
}

object FrameRatePolicy {
    fun lower(mode: FrameRateMode): FrameRateMode = FrameRateMode.entries.filter { it.maxFps < mode.maxFps }.maxByOrNull { it.maxFps } ?: FrameRateMode.COMPATIBILITY
    fun target(mode: FrameRateMode, movingOrInteracting: Boolean, thermal: String): Int {
        if (!movingOrInteracting) return 2
        val thermalCap = when (thermal) {
            "Warm" -> 8
            "Hot", "Throttling" -> 4
            else -> mode.maxFps
        }
        return minOf(mode.maxFps, thermalCap)
    }
}
