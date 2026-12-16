package com.example.opendash.dash.map

import kotlin.math.*

/** Visual-only interpolation. Raw GNSS continues to drive route calculations. */
class MotionInterpolator {
    // Optional experiment; the original V0.16 behavior is the default.
    var adaptiveMotion = false
        set(value) {
            if (field != value) {
                field = value
                previousFixMs = null
                typicalFixSeconds = 1.0
                predictionHorizon = 1.25
            }
        }
    data class Point(val lat: Double, val lng: Double)
    private var origin: Point? = null
    private var anchorMs = 0L
    private var eastMps = 0.0
    private var northMps = 0.0
    private var correctionNorth = 0.0
    private var correctionEast = 0.0
    private var initialAge = 0.0
    private var previousFixMs: Long? = null
    private var typicalFixSeconds = 1.0
    private var predictionHorizon = 1.25
    private var correctionSeconds = 0.65
    private val metersPerDegree = 111_195.0

    fun reset() {
        origin = null
        correctionNorth = 0.0; correctionEast = 0.0
        eastMps = 0.0; northMps = 0.0
        previousFixMs = null; typicalFixSeconds = 1.0; predictionHorizon = 1.25; correctionSeconds = 0.65
    }

    fun accept(lat: Double, lng: Double, speed: Double, bearing: Double?,
               accuracy: Double, nowMs: Long, ageMs: Long) {
        val raw = Point(lat, lng)
        val old = position(nowMs)
        val previous = origin
        val gap = nowMs - anchorMs
        val lonScale = metersPerDegree * cos(Math.toRadians(lat)).coerceAtLeast(0.01)
        val still = speed < 0.8
        val parked = still && old != null && hypot((lat-old.lat)*metersPerDegree,
            lonDelta(lng,old.lng)*lonScale) <= min(8.0, max(2.0,accuracy))
        origin = if (parked) old else raw
        val chosen = origin!!
        val heading = bearing?.takeIf { it.isFinite() }?.let { Math.toRadians(it) }
        val usableSpeed = if (accuracy <= 35 && !still && ageMs <= 2000) speed.coerceIn(0.0,65.0) else 0.0
        if (heading != null) {
            eastMps = usableSpeed * sin(heading)
            northMps = usableSpeed * cos(heading)
        } else if (previous != null && gap in 200L..2500L && usableSpeed > 0.0) {
            val n = (lat-previous.lat)*metersPerDegree
            val e = lonDelta(lng,previous.lng)*lonScale
            val length = hypot(n,e)
            eastMps = if (length > 2.0) usableSpeed*e/length else 0.0
            northMps = if (length > 2.0) usableSpeed*n/length else 0.0
        } else {
            eastMps = 0.0; northMps = 0.0
        }
        // Adapt only the visual prediction to real, recent and accurate GNSS fixes.
        val fixMs = nowMs - ageMs.coerceAtLeast(0L)
        val intervalMs = previousFixMs?.let { fixMs - it }
        if (adaptiveMotion && accuracy <= 25.0 && ageMs in 0L..750L) {
            if (intervalMs != null && intervalMs in 500L..1800L) {
                typicalFixSeconds += (intervalMs / 1000.0 - typicalFixSeconds) * 0.5
            } else if (intervalMs != null && intervalMs > 1800L) {
                typicalFixSeconds = 1.0
            }
            previousFixMs = fixMs
            predictionHorizon = (typicalFixSeconds + 0.25).coerceIn(1.25,1.6)
        } else {
            previousFixMs = null
            predictionHorizon = 1.25
        }
        if (usableSpeed <= 0.0) predictionHorizon = 1.25
        anchorMs = nowMs
        initialAge = ageMs.coerceIn(0L,1250L)/1000.0
        val estimatedLat = chosen.lat + northMps*initialAge/metersPerDegree
        val estimatedLng = chosen.lng + eastMps*initialAge/lonScale
        correctionNorth = if (old != null) (old.lat-estimatedLat)*metersPerDegree else 0.0
        correctionEast = if (old != null) lonDelta(old.lng,estimatedLng)*lonScale else 0.0
        // Shorter bounded correction for normal GNSS errors: reduce the lag on high zoom.
        // If the old prediction is ahead of the new fix, allow enough settling time
        // to avoid pulling the rider backwards at constant speed.
        val ahead = if (usableSpeed > 0.0) (correctionNorth*northMps+correctionEast*eastMps)/usableSpeed else 0.0
        val base = if (adaptiveMotion) (typicalFixSeconds*0.55).coerceIn(0.48,0.8) else 0.65
        correctionSeconds = if (usableSpeed > 0.0) max(base, (1.5*ahead/usableSpeed).coerceIn(0.0,1.15)) else 0.50
        // Do not animate a false road after a genuine relocation or loss of fix.
        if (gap > 4000L || hypot(correctionNorth,correctionEast) > max(35.0, accuracy*2)) {
            correctionNorth = 0.0; correctionEast = 0.0
        }
    }

    fun position(nowMs: Long): Point? {
        val p = origin ?: return null
        val elapsed = (nowMs-anchorMs).coerceAtLeast(0L)/1000.0
        val prediction = (initialAge+elapsed).coerceAtMost(predictionHorizon)
        val t = (elapsed/correctionSeconds).coerceIn(0.0,1.0)
        val remaining = 1.0 - t*t*(3.0-2.0*t)
        val lonScale = metersPerDegree * cos(Math.toRadians(p.lat)).coerceAtLeast(0.01)
        return Point(p.lat + (northMps*prediction+correctionNorth*remaining)/metersPerDegree,
            wrap(p.lng+(eastMps*prediction+correctionEast*remaining)/lonScale))
    }
    private fun wrap(lng: Double) = ((lng+180.0)%360.0+360.0)%360.0-180.0
    private fun lonDelta(a: Double,b: Double) = wrap(a-b)
}
