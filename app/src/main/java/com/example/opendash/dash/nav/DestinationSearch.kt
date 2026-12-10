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

    suspend fun search(text: String): List<SharedLocation> = withContext(Dispatchers.IO) {
        val query = text.trim()
        if (query.length < 4) return@withContext emptyList()
        gate.withLock {
            val key = query.lowercase(Locale.ROOT)
            cache[key]?.let { return@withLock it }
            val now = android.os.SystemClock.elapsedRealtime()
            if (now < blockedUntil) return@withLock emptyList()
            delay((1200L - (now - lastRequest)).coerceAtLeast(0L))
            lastRequest = android.os.SystemClock.elapsedRealtime()
            val q = URLEncoder.encode(query, "UTF-8")
            val conn = URL("https://photon.komoot.io/api/?q=$q&limit=6").openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 4000
                conn.readTimeout = 4500
                conn.setRequestProperty("User-Agent", "HimalayanConnect450/0.12 (+https://github.com/lucassbranda/tripper)")
                conn.setRequestProperty("Accept-Language", "pt-BR,pt;q=0.9")
                if (conn.responseCode == 429 || conn.responseCode == 503) {
                    blockedUntil = android.os.SystemClock.elapsedRealtime() + 60_000L
                    return@withLock emptyList()
                }
                if (conn.responseCode != 200) return@withLock emptyList()
                val results = parse(conn.inputStream.bufferedReader().use { it.readText() })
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
        return (0 until minOf(features.length(), 6)).mapNotNull { index ->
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
