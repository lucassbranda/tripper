package com.example.opendash.dash

/** Monotonic time, bounded retries. No changes to the on-wire handshake. */
object ReconnectPolicy {
    fun retryDelay(attempt: Int): Long = when (attempt.coerceAtLeast(0)) {
        0 -> 1200L
        1 -> 3000L
        2 -> 6000L
        3 -> 12000L
        else -> 30000L
    }
    fun silentVideo(now: Long, started: Long, lastDecoded: Long, openingRoute: Boolean): Boolean {
        if (started < 0L || openingRoute) return false
        return if (lastDecoded < started) now - started >= 20_000L
        else now - lastDecoded >= 12_000L
    }
}
