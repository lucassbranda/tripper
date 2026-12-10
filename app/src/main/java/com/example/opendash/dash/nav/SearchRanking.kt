package com.example.opendash.dash.nav

import com.example.opendash.data.SharedLocation
import kotlin.math.round

object SearchRanking {
    private const val NEAR_M = 80_000.0
    fun approximate(p: GeoPoint) = GeoPoint(round(p.lat*100)/100,round(p.lng*100)/100)
    fun distance(origin: GeoPoint?, item: SharedLocation): Double? {
        val lat = item.lat ?: return null
        val lng = item.lng ?: return null
        return origin?.let { GeoPoint.distMeters(it,GeoPoint(lat,lng)) }
    }
    fun prioritize(items: List<SharedLocation>, origin: GeoPoint?, worldwide: Boolean = false): List<SharedLocation> {
        if (origin == null || worldwide) return items.take(6)
        val ranked = items.map { it to (distance(origin,it) ?: Double.MAX_VALUE) }
        val nearby = ranked.filter { it.second <= NEAR_M }
        val selected = if (nearby.isNotEmpty()) nearby else ranked
        return selected.sortedBy { (_,d) -> when {
            d <= 5_000 -> 0
            d <= 20_000 -> 1
            d <= NEAR_M -> 2
            else -> 3
        } }.take(6).map { it.first }
    }
}
