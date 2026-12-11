package com.example.opendash.dash.map

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class MotionInterpolatorTest {
    @Test fun correctionDoesNotJumpAtNewFix() {
        val m = MotionInterpolator()
        m.accept(0.0,0.0,10.0,0.0,5.0,1000,0)
        val before = m.position(2000)!!
        m.accept(0.00014,0.0,10.0,0.0,5.0,2000,0)
        assertEquals(before.lat,m.position(2000)!!.lat,1e-9)
        assertTrue(m.position(2400)!!.lat > before.lat)
    }
    @Test fun extrapolationStopsAfterHorizon() {
        val m = MotionInterpolator()
        m.accept(0.0,0.0,10.0,90.0,5.0,1000,0)
        assertEquals(m.position(2250),m.position(6000))
    }
    @Test fun adaptiveBridgesSlowFixesButStopsPrediction() {
        val m = MotionInterpolator()
        m.adaptiveMotion = true
        m.accept(0.0,0.0,10.0,90.0,5.0,1000,0)
        m.accept(0.0,0.000126,10.0,90.0,5.0,2400,0)
        assertTrue(m.position(3800)!!.lng > m.position(3650)!!.lng)
        assertEquals(m.position(4000),m.position(9000))
    }
    @Test fun originalHorizonRemainsAvailable() {
        val m = MotionInterpolator()
        m.adaptiveMotion = false
        m.accept(0.0,0.0,10.0,90.0,5.0,1000,0)
        m.accept(0.0,0.000126,10.0,90.0,5.0,2400,0)
        assertEquals(m.position(3650),m.position(8000))
    }
    @Test fun stationaryNoiseDoesNotMoveMap() {
        val m = MotionInterpolator()
        m.accept(0.0,0.0,0.0,null,5.0,1000,0)
        m.accept(0.000025,0.0,0.0,null,5.0,2000,0)
        assertTrue(abs(m.position(3000)!!.lat) < 1e-8)
    }
}
