package com.example.opendash.dash.video
import org.junit.Assert.*
import org.junit.Test
class StableFramePacerTest {
    @Test fun idleHysteresis() {
        val p = StableFramePacer(FrameRateMode.ECO)
        assertEquals(8,p.target(1000,true,"OK"))
        assertEquals(8,p.target(4999,false,"OK"))
        assertEquals(2,p.target(5000,false,"OK"))
        assertEquals(8,p.target(5100,true,"OK"))
        assertEquals(4,p.target(5200,true,"Hot"))
    }
    @Test fun adjustableIdleDelayAndImmediateWake() {
        val p=StableFramePacer(FrameRateMode.ECO)
        assertEquals(8,p.target(1000,true,"OK",10))
        assertEquals(8,p.target(10999,false,"OK",10))
        assertEquals(2,p.target(11000,false,"OK",10))
        assertEquals(8,p.target(11001,true,"OK",0))
        assertEquals(2,p.target(11002,false,"OK",0))
    }
    @Test fun noCatchupBurst() {
        assertEquals(105L,StableFramePacer.nextDelay(100,120,8))
        assertEquals(2L,StableFramePacer.nextDelay(100,500,8))
    }
    @Test fun reducedViewportFitsFrame() {
        val v = ProjectionLayout.viewport(526,300,true)
        assertTrue(v.top > 0 && v.left > 0)
        assertTrue(v.top + 300*v.scale <= 300)
        assertEquals(1f,ProjectionLayout.viewport(526,300,false).scale,0f)
    }
}
