package com.example.opendash.dash.nav

import com.example.opendash.data.SharedLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/** Personal-use Photon search; bounded requests and small, session-only cache. */
object DestinationSearch {
    private val gate = Mutex()
    private var lastRequest = 0L
    private val cache = object : LinkedHashMap<String, List<SharedLocation>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<SharedLocation>>?) = size > 40
    }
    private var blockedUntil = 0L

    suspend fun search(text: String, origin: GeoPoint? = null, country: String? = null, worldwide: Boolean = false): List<SharedLocation> = withContext(Dispatchers.IO) {
        val query = text.trim()
        if (query.length < 4) return@withContext emptyList()
        gate.withLock {
            val bias = if (worldwide) null else origin?.let { SearchRanking.approximate(it) }
            val region = if (worldwide) null else country?.takeIf { it.matches(Regex("[A-Za-z]{2}")) }
            val key = query.lowercase(Locale.ROOT) + "|$region|${bias?.lat}|${bias?.lng}|$worldwide"
            cache[key]?.let { return@withLock it }
            val now = android.os.SystemClock.elapsedRealtime()
            if (now < blockedUntil) return@withLock emptyList()
            delay((1200L - (now - lastRequest)).coerceAtLeast(0L))
            lastRequest = android.os.SystemClock.elapsedRealtime()
            val q = URLEncoder.encode(query, "UTF-8")
            val parameters = buildString {
                append("q=$q&limit=12")
                if (region != null) append("&countrycode=$region")
                if (bias != null) append("&lat=${bias.lat}&lon=${bias.lng}&zoom=12&location_bias_scale=0.1")
            }
            val conn = try {
                URL("https://photon.komoot.io/api/?$parameters").openConnection() as HttpURLConnection
            } catch (_: Exception) { return@withLock emptyList() }
            try {
                conn.connectTimeout = 4000
                conn.readTimeout = 4500
                conn.setRequestProperty("User-Agent", "HimalayanConnect450/0.14 (+https://github.com/lucassbranda/tripper)")
                conn.setRequestProperty("Accept-Language", "pt-BR,pt;q=0.9")
                if (conn.responseCode == 429 || conn.responseCode == 503) {
                    blockedUntil = android.os.SystemClock.elapsedRealtime() + 60_000L
                    return@withLock emptyList()
                }
                if (conn.responseCode != 200) return@withLock emptyList()
                val results = SearchRanking.prioritize(parse(conn.inputStream.bufferedReader().use { it.readText() }), bias, worldwide)
                if (results.isNotEmpty()) cache[key] = results
                results
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            } finally {
                conn.disconnect()
            }
        }
    }

    internal fun parse(json: String): List<SharedLocation> {
        val features = JSONObject(json).optJSONArray("features") ?: return emptyList()
        return (0 until minOf(features.length(), 12)).mapNotNull { index ->
            val f = features.optJSONObject(index) ?: return@mapNotNull null
            val p = f.optJSONObject("properties") ?: return@mapNotNull null
            val coords = f.optJSONObject("geometry")?.optJSONArray("coordinates") ?: return@mapNotNull null
            val lng = coords.optDouble(0); val lat = coords.optDouble(1)
            if (!lat.isFinite() || !lng.isFinite() || lat !in -90.0..90.0 || lng !in -180.0..180.0) return@mapNotNull null
            val street = listOf(p.optString("street"), p.optString("housenumber")).filter { it.isNotBlank() }.joinToString(" ")
            val label = listOf(p.optString("name"), street, p.optString("district"), p.optString("city"), p.optString("state"), p.optString("country"))
                .filter { it.isNotBlank() && it != "null" }.distinct().joinToString(", ")
            if (label.isBlank()) null else SharedLocation(name = label, lat = lat, lng = lng)
        }.distinctBy { it.lat to it.lng }
    }
}
