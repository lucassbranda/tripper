package com.example.opendash.dash.nav

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import java.util.Locale

/** A coarse, recent anchor only; never starts continuous location tracking. */
object SearchLocation {
    private val gate = Mutex()
    private var lastAttempt = -60_000L
    private var lastAnchor: GeoPoint? = null
    fun permitted(context: Context): Boolean =
        listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION).any {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }

    fun country(context: Context): String {
        val network = runCatching {
            (context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager)?.networkCountryIso
        }.getOrNull().orEmpty()
        return (network.takeIf { it.matches(Regex("[A-Za-z]{2}")) }
            ?: Locale.getDefault().country.takeIf { it.matches(Regex("[A-Za-z]{2}")) }
            ?: "BR").uppercase(Locale.ROOT)
    }

    @SuppressLint("MissingPermission")
    suspend fun resolve(context: Context): GeoPoint? {
        if (!permitted(context)) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val now = SystemClock.elapsedRealtime()
        val best = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { provider -> runCatching { lm.getLastKnownLocation(provider) }.getOrNull() }
            .filter { loc -> (now - loc.elapsedRealtimeNanos / 1_000_000L) in 0L..1_800_000L && loc.accuracy <= 50_000f }
            .maxByOrNull { it.elapsedRealtimeNanos }
        if (best != null) return SearchRanking.approximate(GeoPoint(best.latitude,best.longitude))
        return gate.withLock {
            if (SystemClock.elapsedRealtime() - lastAttempt < 60_000L) return@withLock lastAnchor
            lastAttempt = SystemClock.elapsedRealtime()
            lastAnchor = null
            if (Build.VERSION.SDK_INT >= 30) {
                val provider = listOf(LocationManager.NETWORK_PROVIDER,LocationManager.GPS_PROVIDER)
                    .firstOrNull { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
                if (provider != null) {
                    val loc = withTimeoutOrNull(2500L) {
                        suspendCancellableCoroutine<Location?> { cont ->
                            val signal = CancellationSignal()
                            cont.invokeOnCancellation { signal.cancel() }
                            try {
                                lm.getCurrentLocation(provider,signal,context.mainExecutor) { value ->
                                    if (cont.isActive) cont.resume(value)
                                }
                            } catch (_: Exception) { if (cont.isActive) cont.resume(null) }
                        }
                    }
                    lastAnchor = loc?.takeIf { it.accuracy <= 50_000f }?.let { SearchRanking.approximate(GeoPoint(it.latitude,it.longitude)) }
                }
            }
            lastAnchor
        }
    }
}
