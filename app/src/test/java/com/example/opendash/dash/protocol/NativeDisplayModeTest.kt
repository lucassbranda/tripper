package com.example.opendash.dash.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NativeDisplayModeTest {
    @Test fun recognizesExactOfficialEvents() {
        assertEquals(NativeDisplayMode.ANALOG, NativeDisplayMode.fromEvent(9,7,byteArrayOf(0x55)))
        assertEquals(NativeDisplayMode.DIGITAL, NativeDisplayMode.fromEvent(9,7,byteArrayOf(0xAA.toByte())))
    }
    @Test fun ignoresOtherEventsAndInvalidData() {
        assertNull(NativeDisplayMode.fromEvent(9,6,byteArrayOf(0x55)))
        assertNull(NativeDisplayMode.fromEvent(9,7,byteArrayOf()))
        assertNull(NativeDisplayMode.fromEvent(9,7,byteArrayOf(1)))
        assertNull(NativeDisplayMode.fromEvent(9,7,byteArrayOf(0x55,0)))
        assertNull(NativeDisplayMode.fromEvent(0x0C,7,byteArrayOf(0x55)))
    }
}
