package app.chennaitwo.android.map

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** Where the rider is, as reported by the GPS. [accuracyM] is the radius of the 68% confidence circle. */
data class UserFix(val lat: Double, val lon: Double, val accuracyM: Float?)

object UserLocation {
    /** True once the user has granted *precise* location (approximate-only is not enough for finding a stop). */
    fun hasPrecise(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private val PROVIDERS = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)

    /** True when the device's location switch is on (GPS or network positioning). */
    fun enabled(context: Context) =
        context.getSystemService(LocationManager::class.java)?.let { lm -> PROVIDERS.any { lm.isProviderEnabled(it) } } == true

    /**
     * Fixes while collected, nothing otherwise: listeners are registered on collect and removed on cancel,
     * so location is only used while the Locate button is on and the screen is visible.
     * GPS gives the precise fix but can take a minute (or never arrive indoors), so network positioning gives a
     * first rough fix meanwhile; once GPS has reported, network fixes are ignored for a while.
     */
    @SuppressLint("MissingPermission") // callers check hasPrecise first
    fun fixes(context: Context): Flow<UserFix> = callbackFlow {
        val lm = context.getSystemService(LocationManager::class.java)
        if (lm == null || !hasPrecise(context)) { close(); return@callbackFlow }
        var lastGps = 0L
        fun listener(provider: String) = object : LocationListener {
            override fun onLocationChanged(l: Location) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (provider == LocationManager.GPS_PROVIDER) lastGps = now
                else if (now - lastGps < GPS_PREFERRED_MS) return
                trySend(l.toFix())
            }
            @Deprecated("Needed below API 29") override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }
        val active = PROVIDERS.filter { p -> runCatching { lm.isProviderEnabled(p) }.getOrDefault(false) }.map { it to listener(it) }
        for ((p, l) in active) {
            runCatching { lm.getLastKnownLocation(p) }.getOrNull()?.let { trySend(it.toFix()) }
            lm.requestLocationUpdates(p, 2000L, 3f, l, Looper.getMainLooper())
        }
        awaitClose { active.forEach { (_, l) -> lm.removeUpdates(l) } }
    }

    private const val GPS_PREFERRED_MS = 15_000L

    private fun Location.toFix() = UserFix(latitude, longitude, if (hasAccuracy()) accuracy else null)
}
