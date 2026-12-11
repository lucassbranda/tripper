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
    /** ACK age is telemetry only. Never use it to disconnect an authenticated session. */
    fun confirmationAge(now: Long, lastDecoded: Long): Long? =
        if (lastDecoded < 0L) null else (now-lastDecoded).coerceAtLeast(0L)
}
