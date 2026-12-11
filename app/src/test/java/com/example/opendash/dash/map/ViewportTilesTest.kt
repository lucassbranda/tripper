package com.example.opendash.dash.map
import org.junit.Assert.*
import org.junit.Test
class ViewportTilesTest {
    @Test fun nearestFirstAndValidY() {
        val r=TileRange(3,-1,-1,2,2,1,1).ordered()
        assertEquals(TileCoord(1,1),r.first())
        assertEquals(12,r.size)
        assertTrue(r.all{it.y in 0..7})
    }
    @Test fun childAndOverzoomKeys() {
        assertEquals(TileCoord(11,14),TileGeometry.child(5,7,1,0,1))
        assertEquals(TileCoord(-1,1),TileGeometry.child(-1,0,1,1,1))
        assertEquals("19/5/7",TileGeometry.requestKey(20,11,14))
        assertEquals("3/7/2",TileGeometry.key(3,-1,2))
    }
}
