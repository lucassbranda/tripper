package com.example.opendash.dash.nav
import com.example.opendash.data.SharedLocation
import org.junit.Assert.*
import org.junit.Test
class SearchRankingTest {
    private val origin = GeoPoint(-8.05,-34.90)
    private val local = SharedLocation(name="Local",lat=-8.06,lng=-34.91)
    private val regional = SharedLocation(name="Regional",lat=-8.25,lng=-35.0)
    private val remote = SharedLocation(name="Remoto",lat=-23.55,lng=-46.63)
    @Test fun nearbyBeforeDistantHomonyms() {
        assertEquals(listOf(local,regional),SearchRanking.prioritize(listOf(remote,regional,local),origin))
    }
    @Test fun distantWhenNoLocalMatch() {
        assertEquals(listOf(remote),SearchRanking.prioritize(listOf(remote),origin))
    }
    @Test fun worldwideIgnoresBias() {
        assertEquals(listOf(remote,local),SearchRanking.prioritize(listOf(remote,local),origin,true))
    }
    @Test fun approximateAnchor() {
        assertEquals(GeoPoint(-8.05,-34.90),SearchRanking.approximate(GeoPoint(-8.0521,-34.9012)))
    }
}
