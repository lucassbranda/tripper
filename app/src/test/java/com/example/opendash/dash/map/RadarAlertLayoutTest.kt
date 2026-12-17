package com.example.opendash.dash.map

import org.junit.Assert.*
import org.junit.Test

class RadarAlertLayoutTest {
    @Test fun largeAlertFitsRoundDisplayAtAnyPosition() {
        for(size in listOf(60,100,160)) for(x in listOf(0,50,100)) for(y in listOf(0,50,100)) {
            val b=RadarAlertLayout.bounds(526f,300f,210f,25f,RadarAlertStyle(size,x,y))
            for(dx in listOf(-b.halfW,b.halfW)) for(dy in listOf(-b.halfH,b.halfH)) {
                val xx=b.cx+dx-263f; val yy=b.cy+dy-150f
                assertTrue(xx*xx+yy*yy<=141f*141f+0.1f)
            }
            assertTrue(b.cy+b.halfH<=276f+0.1f)
        }
    }
    @Test fun sizeAndPositionChangeWithoutChangingMap() {
        val a=RadarAlertLayout.bounds(526f,300f,180f,25f,RadarAlertStyle(60,0,50))
        val b=RadarAlertLayout.bounds(526f,300f,180f,25f,RadarAlertStyle(120,100,50))
        assertTrue(b.halfW>a.halfW)
        assertTrue(b.cx>a.cx)
    }
}
