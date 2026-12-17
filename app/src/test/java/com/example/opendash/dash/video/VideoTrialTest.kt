package com.example.opendash.dash.video

import org.junit.Assert.*
import org.junit.Test

class VideoTrialTest {
    @Test fun trajectoryAndIndependentSimulation() {
        val c=TrialDrive(false,false)
        val d=TrialDrive(true,true)
        // The interpolator normalizes longitude modulo 360; allow only sub-millimetre rounding.
        val a=c.sample(0)
        val b=d.sample(0)
        assertEquals(a.lat,b.lat,1e-10)
        assertEquals(a.lng,b.lng,1e-10)
        assertEquals(a.heading,b.heading,0f)
        assertEquals(45f,c.sample(15000).heading,0.01f)
        assertEquals(90f,c.sample(30000).heading,0.01f)
        assertEquals(150.0,(c.sample(10000).lat-c.sample(0).lat)*111195,0.01)
        for(ms in 200L..30000L step 200L) {
            val p=d.sample(ms)
            assertTrue(p.lat.isFinite() && p.lng.isFinite())
            assertTrue(kotlin.math.abs(p.lat-c.exact(ms).lat)<0.00015)
        }
    }
    @Test fun capturesEarlyStallAndAbsentAcknowledgements() {
        val t=TrialLog(3,1000L,5,18,false)
        t.render(1000,2,false,5)
        t.render(1600,2,true,5)
        for(i in 1..140) t.render(1600L+200*i,2,false,5)
        val r=t.report(31000,"fim",0,0)
        assertTrue(r.contains("máx 600 ms"))
        assertTrue(r.contains("ACK: sem intervalos"))
        assertTrue(r.contains("1/142"))
    }
}
