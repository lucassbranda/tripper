package com.example.opendash.dash.video

import org.junit.Assert.assertEquals
import org.junit.Test

class FrameRatePolicyTest {
    @Test fun selectedCapsAreUsedWhileMoving() {
        for (mode in FrameRateMode.entries) {
            assertEquals(mode.maxFps, FrameRatePolicy.target(mode, true, "OK"))
            assertEquals(2, FrameRatePolicy.target(mode, false, "OK"))
        }
    }
    @Test fun thermalCapsDoNotRaiseSelectedLimit() {
        assertEquals(8, FrameRatePolicy.target(FrameRateMode.FLUID, true, "Warm"))
        assertEquals(4, FrameRatePolicy.target(FrameRateMode.FLUID, true, "Hot"))
        assertEquals(4, FrameRatePolicy.target(FrameRateMode.COMPATIBILITY, true, "Warm"))
        assertEquals(2, FrameRatePolicy.target(FrameRateMode.FLUID, false, "Throttling"))
    }
    @Test fun intermediateProfiles() {
        assertEquals(FrameRateMode.SMOOTH, FrameRateMode.fromFps(12))
        assertEquals(FrameRateMode.HIGH, FrameRateMode.fromFps(20))
        assertEquals(FrameRateMode.ECO, FrameRatePolicy.lower(FrameRateMode.SMOOTH))
        assertEquals(FrameRateMode.SMOOTH, FrameRatePolicy.lower(FrameRateMode.BALANCED))
        assertEquals(8, FrameRatePolicy.target(FrameRateMode.HIGH, true, "Warm"))
    }
    @Test fun unsupportedPreferenceUsesCompatibility() {
        assertEquals(FrameRateMode.COMPATIBILITY, FrameRateMode.fromFps(999))
        assertEquals(FrameRateMode.BALANCED, FrameRateMode.fromFps(15))
        assertEquals(FrameRateMode.OFFICIAL_REFERENCE, FrameRateMode.fromFps(5))
    }
}
