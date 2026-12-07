package eud.app.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/**
 * Raw GPS from Android's LocationManager. Deliberately avoids Google Play Services so it
 * works on de-Googled phones and with no data connection at all.
 */
class LocationTracker(private val context: Context) {
    private val lm = context.getSystemService(LocationManager::class.java)

    @SuppressLint("MissingPermission") // caller checks ACCESS_FINE_LOCATION
    fun updates(minTimeMs: Long = 5_000, minDistanceM: Float = 0f): Flow<Location> = callbackFlow {
        val listener = LocationListener { trySend(it) }
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
        providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }?.let { trySend(it) }
        for (p in providers) {
            lm.requestLocationUpdates(p, minTimeMs, minDistanceM, listener, Looper.getMainLooper())
        }
        awaitClose { lm.removeUpdates(listener) }
    }
}
