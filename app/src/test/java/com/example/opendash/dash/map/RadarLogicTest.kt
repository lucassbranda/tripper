package com.example.opendash.dash.map

import com.example.opendash.dash.nav.GeoPoint
import org.junit.Assert.*
import org.junit.Test

class RadarLogicTest {
    @Test fun coverageAndExpiry() {
        val a=RadarRegion.at(-8.05,-34.9)
        val b=RadarRegion.at(-8.06,-34.91)
        assertEquals(a,b)
        assertTrue(GeoPoint.distMeters(GeoPoint(-8.05,-34.9),GeoPoint(a.lat,a.lng))<50_000)
        assertFalse(RadarLogic.stale(1000,1000+RadarLogic.DAY_MS-1,RadarLogic.DAY_MS))
        assertTrue(RadarLogic.stale(1000,1000+RadarLogic.DAY_MS,RadarLogic.DAY_MS))
    }

    @Test fun onlyNumericKnownSpeedLimits() {
        assertEquals(60,RadarLogic.limit("60 km/h"))
        assertNull(RadarLogic.limit("60/80"))
        assertNull(RadarLogic.limit("none"))
        assertNull(RadarLogic.limit("0"))
    }

    @Test fun radarApproachNeedsFreshForwardFix() {
        val ahead=RadarPoint("1",0.002,0.0,60,"OSM")
        val behind=RadarPoint("2",-0.001,0.0,40,"OSM")
        val side=RadarPoint("3",0.001,0.001,40,"OSM")
        val all=listOf(ahead,behind,side)
        val rider=GeoPoint(0.0,0.0)
        val near=RadarLogic.nearby(all,rider,0.0,true)
        assertEquals(3,near.points.size)
        assertEquals(ahead,near.alert?.radar)
        assertNull(RadarLogic.nearby(all,rider,0.0,false).alert)
        assertNull(RadarLogic.nearby(all,rider,null,true).alert)
    }
    @Test fun officialDuplicateOnlyWhenCoincident() {
        val c=RadarPoint("c",0.0,0.0,60,"CTTU")
        val same=RadarPoint("o",0.00001,0.0,60,"OSM")
        val separate=RadarPoint("p",0.0003,0.0,60,"OSM")
        assertEquals(listOf(c,separate),RadarLogic.merge(listOf(same,separate),listOf(c)))
    }
}
