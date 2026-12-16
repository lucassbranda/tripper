package com.example.opendash.dash.map

import com.example.opendash.dash.nav.GeoPoint
import kotlin.math.*

data class RadarPoint(val id: String, val lat: Double, val lng: Double, val limit: Int?, val source: String)
data class RadarAlert(val radar: RadarPoint, val distanceM: Int)
data class RadarDisplay(val points: List<RadarPoint> = emptyList(), val alert: RadarAlert? = null)

data class RadarRegion(val y: Int, val x: Int) {
    val key: String get() = "osm:$y:$x"
    val lat: Double get() = (y + 0.5) * 0.25 - 90.0
    val lng: Double get() = (x + 0.5) * 0.25 - 180.0
    companion object {
        fun at(lat: Double, lng: Double): RadarRegion {
            val normalized = ((lng + 180.0) % 360.0 + 360.0) % 360.0
            return RadarRegion(floor((lat.coerceIn(-89.999,89.999)+90.0)*4).toInt(), floor(normalized*4).toInt())
        }
    }
}

object RadarLogic {
    const val DAY_MS = 86_400_000L
    const val WEEK_MS = DAY_MS * 7
    fun stale(updated: Long, now: Long, ttl: Long) = updated <= 0L || now < updated || now - updated >= ttl
    fun limit(value: String?): Int? = value?.trim()?.let {
        Regex("^([0-9]{1,3})(?:\\s*km/h)?$", RegexOption.IGNORE_CASE).matchEntire(it)
            ?.groupValues?.get(1)?.toIntOrNull()?.takeIf { n -> n in 10..150 }
    }
    fun valid(lat: Double, lng: Double) = lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0
    fun angle(a: Double, b: Double) = abs(((a-b+540.0)%360.0)-180.0)
    fun nearby(points: List<RadarPoint>, rider: GeoPoint, bearing: Double?, fresh: Boolean): RadarDisplay {
        // At most 120 markers, computed on GPS cadence, not during video rendering.
        val nearby = points.asSequence().filter { abs(it.lat-rider.lat) <= 0.12 }
            .map { it to GeoPoint.distMeters(rider, GeoPoint(it.lat,it.lng)) }
            .filter { it.second <= 10_000.0 }.sortedBy { it.second }.take(120).toList()
        // Do not assert the equipment is on the same road: approximate approach only.
        val alert = if (!fresh || bearing == null) null else nearby.firstOrNull { (p,d) ->
            if (d !in 25.0..500.0) false else {
                val delta = angle(bearing, GeoPoint.bearing(rider,GeoPoint(p.lat,p.lng)))
                delta <= 32.0 && d*sin(Math.toRadians(delta)) <= 55.0
            }
        }?.let { RadarAlert(it.first, (it.second/10).roundToInt()*10) }
        return RadarDisplay(nearby.map { it.first },alert)
    }
    /** Source priority for coincident points only; retain distinct opposite-side equipment. */
    fun merge(osm: List<RadarPoint>, cttu: List<RadarPoint>): List<RadarPoint> {
        val official = cttu.distinctBy { it.id }
        val open = osm.distinctBy { it.id }.filterNot { o ->
            official.any { c -> (c.limit == o.limit || c.limit == null || o.limit == null) &&
                abs(c.lat-o.lat)<0.0002 && GeoPoint.distMeters(GeoPoint(c.lat,c.lng),GeoPoint(o.lat,o.lng))<15.0 }
        }
        return official + open
    }
}
