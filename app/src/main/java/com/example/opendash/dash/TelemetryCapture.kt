package com.example.opendash.dash

/** Explicit, time-limited, in-memory diagnostic. No networking or file logging. */
class TelemetryCapture {
    private val samples = ArrayList<String>()
    private val last = HashMap<String, Long>()
    private var startedAt = 0L
    private var deadline = 0L
    val count: Int get() = synchronized(this) { samples.size }
    val active: Boolean get() = synchronized(this) { android.os.SystemClock.elapsedRealtime() < deadline && samples.size < 240 }
    @Synchronized fun start() {
        samples.clear(); last.clear()
        startedAt = android.os.SystemClock.elapsedRealtime()
        deadline = startedAt + 30_000L
    }
    @Synchronized fun stop() { deadline = 0L }
    @Synchronized fun record(type: Int, sub: Int, data: ByteArray) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now >= deadline || samples.size >= 240 || data.size > 512) return
        val key = "%02X/%02X".format(type, sub)
        if (now - (last[key] ?: -1000L) < 200L) return
        last[key] = now
        samples.add("${now-startedAt}ms $key " + data.joinToString("") { "%02X".format(it.toInt() and 255) })
    }
    @Synchronized fun finish(): String {
        stop()
        return "Himalayan telemetry (raw; RPM not decoded)\n" + samples.joinToString("\n")
    }
}
