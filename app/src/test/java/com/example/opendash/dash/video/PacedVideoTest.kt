package com.example.opendash.dash.video

import org.junit.Assert.*
import org.junit.Test

class PacedVideoTest {
    private fun frame(key:Boolean,pts:Long=0)=EncodedAccessUnit(listOf(byteArrayOf(0x65)),pts,key,0)
    @Test fun queueWaitsForKeyAndResyncsOnOverflow() {
        val q=PacedVideoQueue(2)
        assertFalse(q.offer(frame(false)))
        assertNull(q.poll())
        assertFalse(q.offer(frame(true)))
        assertFalse(q.offer(frame(false)))
        assertTrue(q.offer(frame(false)))
        assertNull(q.poll())
        assertFalse(q.offer(frame(false)))
        assertFalse(q.offer(frame(true)))
        val first=q.poll()!!
        assertTrue(first.unit.key)
        q.reset()
        assertFalse(q.isCurrent(first))
    }
    @Test fun timestampsAndMarkerBelongToWholeAccessUnit() {
        val packets=mutableListOf<ByteArray>()
        val p=RtpPacketizer { packets.add(it) }
        val c=VideoRtpClock()
        val a=c.next(1_000_000,8)
        val b=c.next(1_125_000,8)
        assertEquals(11250L,b-a)
        p.packetize(ByteArray(2800).apply { this[0]=0x65 },false,b)
        p.packetize(byteArrayOf(0x41,0x33),true,b)
        assertTrue(packets.size>2)
        assertTrue(packets.all { it.copyOfRange(4,8).contentEquals(packets.first().copyOfRange(4,8)) })
        assertTrue(packets.dropLast(1).none { (it[1].toInt() and 0x80) != 0 })
        assertTrue((packets.last()[1].toInt() and 0x80) != 0)
        assertTrue(c.next(0,8)>b)
    }
    @Test fun aStallDoesNotAllowCatchupBurst() {
        assertEquals(123L,VideoSendCadence.delayMs(1000,1000,8))
        assertEquals(0L,VideoSendCadence.delayMs(1000,1500,8))
        assertEquals(121L,VideoSendCadence.delayMs(1500,1502,8))
    }
    @Test fun intervalWindowsMeasureWorstAndPreserveContinuity() {
        val w=FrameIntervalWindow()
        w.record(100);w.record(225);w.record(500)
        val s=w.snapshot()
        assertEquals(200f,s.mean,0f);assertEquals(275L,s.worst)
        w.record(625);assertEquals(125L,w.snapshot().worst)
    }
}
