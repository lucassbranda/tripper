package com.example.opendash.dash
import org.junit.Assert.*
import org.junit.Test
class ReconnectPolicyTest {
    @Test fun confirmationIsDiagnosticOnly() {
        assertNull(ReconnectPolicy.confirmationAge(100000,-1))
        assertEquals(98000L,ReconnectPolicy.confirmationAge(100000,2000)!!)
        assertEquals(0L,ReconnectPolicy.confirmationAge(1000,2000)!!)
    }
    @Test fun retryBounded() {
        assertEquals(1200L,ReconnectPolicy.retryDelay(0))
        assertEquals(3000L,ReconnectPolicy.retryDelay(1))
        assertEquals(30000L,ReconnectPolicy.retryDelay(999))
    }
}
