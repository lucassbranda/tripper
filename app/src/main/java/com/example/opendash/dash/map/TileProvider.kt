package com.example.opendash.dash.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.LruCache
import com.example.opendash.dash.nav.GeoPoint
import com.example.opendash.util.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * OSM raster tile provider with memory + disk cache.
 *
 * Native-color raster bitmaps are cached. Only the active viewport requests tiles.
 * Cache misses use the available internet connection, separate from the dash Wi-Fi.
 * No regional download or proactive prefetch from the public OSM servers.
 */
class TileProvider(context: Context, private val scope: CoroutineScope) {
    companion object {
        private const val TAG = "TileProvider"
        // Standard public OSM raster tiles: interactive personal use only.
        private const val URL_TEMPLATE = "https://tile.openstreetmap.org/%d/%d/%d.png"
        private const val USER_AGENT = "HimalayanConnect450/0.19 (+https://github.com/lucassbranda/tripper)"
        private const val DEFAULT_CACHE_MS = 7L * 24 * 60 * 60 * 1000
        private const val MIN_FETCH_GAP_MS = 60L // be gentle on OSM + the radio
    }

    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    // Cache dir per tile source so a source switch doesn't serve stale tiles.
    private val diskDir = File(context.cacheDir, "tiles_osm_v1").apply { mkdirs() }
    // LRU byte budget: keep recently viewed zoom levels, without an unbounded bitmap cache.
    // 16–48 MiB according to the available process heap (original 120 tiles ≈ 30 MiB).
    private val cacheBudget = (Runtime.getRuntime().maxMemory()/8L).coerceIn(16L*1024*1024,48L*1024*1024).toInt()
    private val memory = object : LruCache<String, Bitmap>(cacheBudget) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }
    @Volatile private var wantedKeys: Set<String>? = null

    /** Only visible viewport candidates; never fetches anything itself. */
    fun updateViewport(z: Int, candidates: List<TileCoord>) {
        wantedKeys = candidates.mapTo(HashSet()) { TileGeometry.requestKey(z,it.x,it.y) }
    }

    fun clearViewport() { wantedKeys = emptySet() }
    private val inflight = ConcurrentHashMap.newKeySet<String>()
    private val tileVersion = java.util.concurrent.atomic.AtomicLong()
    val revision: Long get() = tileVersion.get()
    private val permits = kotlinx.coroutines.sync.Semaphore(3)
    private val retryAfter = ConcurrentHashMap<String, Long>()
    @Volatile private var lastFetchAt = 0L

    /** Non-blocking: returns the cached tile, else kicks off async load. */
    fun get(z: Int, x: Int, y: Int): Bitmap? {
        if (z > 19) { val shift = z - 19; get(19, x shr shift, y shr shift); return null }
        val max = 1 shl z
        if (y < 0 || y >= max) return null
        val xw = ((x % max) + max) % max
        val key = TileGeometry.key(z,xw,y)

        memory.get(key)?.let { return it }

        if ((retryAfter[key] ?: 0L) > android.os.SystemClock.elapsedRealtime()) return null
        if (inflight.size >= 32) return null
        if (inflight.add(key)) {
            scope.launch(Dispatchers.IO) {
                try {
                    // Standard map tiles (Google-Maps-like look). No per-tile filter — also the cheapest path.
                    permits.acquire()
                    try {
                        // A prior zoom may have queued work. Do not let obsolete requests
                        // consume the three live viewport download slots.
                        if (wantedKeys?.contains(key) == false) return@launch
                        val raw = loadDisk(key) ?: fetch(z, xw, y, key) ?: loadDisk(key, allowStale = true)
                        if (raw != null) {
                            memory.put(key, raw); retryAfter.remove(key); tileVersion.incrementAndGet()
                        } else {
                            if (retryAfter.size >= 256) retryAfter.clear()
                            retryAfter[key] = android.os.SystemClock.elapsedRealtime() + 4_000L
                        }
                    } finally { permits.release() }
                } finally {
                    inflight.remove(key)
                }
            }
        }
        return null
    }

    /** Cached parent tile for immediate lower-detail zoom fallback. Never queues downloads. */
    fun cached(z: Int, x: Int, y: Int): Bitmap? {
        val max = 1 shl z
        if (y !in 0 until max) return null
        val xw = ((x % max) + max) % max
        return memory.get(TileGeometry.key(z,xw,y))
    }

    // Foreground viewport requests always win. Route-wide bulk downloads were
    // contending with live tiles and route requests. Keep only a local warmup.
    // Public OSM policy prohibits proactive/bulk tile downloads. Only visible tiles.
    fun prefetch(lat: Double, lng: Double, fromLat: Double? = null, fromLng: Double? = null) { }
    fun prefetchRoute(route: List<GeoPoint>) { }

    // ── Internals ─────────────────────────────────────────────────────────

    private fun diskFile(key: String) = File(diskDir, key.replace('/', '_') + ".png")

    private fun expiryFile(key: String) = File(diskDir, key.replace('/', '_') + ".expiry")
    private fun loadDisk(key: String, allowStale: Boolean = false): Bitmap? {
        val f = diskFile(key)
        if (!f.exists()) return null
        val expiry = runCatching { expiryFile(key).readText().toLong() }.getOrDefault(f.lastModified() + DEFAULT_CACHE_MS)
        if (!allowStale && System.currentTimeMillis() >= expiry) return null
        return BitmapFactory.decodeFile(f.absolutePath)
    }

    private fun fetch(z: Int, x: Int, y: Int, key: String): Bitmap? = fetchKey(z, x, y, key)

    private fun fetchKey(z: Int, x: Int, y: Int, key: String): Bitmap? {
        val max = 1 shl z
        if (y < 0 || y >= max) return null
        // Rate-limit network fetches to avoid hot loops on the radio.
        val now = System.currentTimeMillis()
        val wait = MIN_FETCH_GAP_MS - (now - lastFetchAt)
        if (wait > 0) try { Thread.sleep(wait) } catch (_: InterruptedException) {}
        lastFetchAt = System.currentTimeMillis()

        val net = internetNetwork()
        return try {
            val url = URL(URL_TEMPLATE.format(z, x, ((y % max) + max) % max))
            val conn = (net?.openConnection(url) ?: url.openConnection()) as HttpURLConnection
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.connectTimeout = 4_000
            conn.readTimeout = 5_000
            try {
                val bytes = conn.inputStream.use { it.readBytes() }
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
                val control = conn.getHeaderField("Cache-Control").orEmpty()
                if (!control.contains("no-store", ignoreCase = true)) {
                    val maxAge = Regex("max-age=(\\d+)", RegexOption.IGNORE_CASE).find(control)?.groupValues?.get(1)?.toLongOrNull()
                    val nowMs = System.currentTimeMillis()
                    val expiry = maxAge?.let { nowMs + it * 1000L } ?: conn.getHeaderFieldDate("Expires", nowMs + DEFAULT_CACHE_MS)
                    diskFile(key).writeBytes(bytes)
                    expiryFile(key).writeText(expiry.toString())
                }
                bitmap
            } finally { conn.disconnect() }
        } catch (e: Exception) {
            DebugLog.w(TAG) { "Tile $key fetch failed: ${e.message}" }
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun internetNetwork(): Network? =
        cm.allNetworks.firstOrNull { n ->
            cm.getNetworkCapabilities(n)?.let {
                it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            } == true
        }
}
