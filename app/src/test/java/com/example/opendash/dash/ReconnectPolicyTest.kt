package com.example.opendash.dash
import org.junit.Assert.*
import org.junit.Test
class ReconnectPolicyTest {
    @Test fun startupGrace() {
        assertFalse(ReconnectPolicy.silentVideo(19_999,0,-1,false))
        assertTrue(ReconnectPolicy.silentVideo(20_000,0,-1,false))
    }
    @Test fun videoSilence() {
        assertFalse(ReconnectPolicy.silentVideo(13_999,0,2000,false))
        assertTrue(ReconnectPolicy.silentVideo(14_000,0,2000,false))
        assertFalse(ReconnectPolicy.silentVideo(14_000,0,2000,true))
        assertFalse(ReconnectPolicy.silentVideo(14_000,-1,-1,false))
    }
    @Test fun retryBounded() {
        assertEquals(1200L,ReconnectPolicy.retryDelay(0))
        assertEquals(3000L,ReconnectPolicy.retryDelay(1))
        assertEquals(30000L,ReconnectPolicy.retryDelay(999))
    }
}
