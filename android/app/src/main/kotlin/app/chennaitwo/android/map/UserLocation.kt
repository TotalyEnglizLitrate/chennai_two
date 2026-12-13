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

    fun gpsEnabled(context: Context) =
        context.getSystemService(LocationManager::class.java)?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true

    /**
     * GPS fixes while collected, nothing otherwise: the receiver is registered on collect and removed on cancel,
     * so location is only used while the Locate button is on and the screen is visible.
     */
    @SuppressLint("MissingPermission") // callers check hasPrecise first
    fun fixes(context: Context): Flow<UserFix> = callbackFlow {
        val lm = context.getSystemService(LocationManager::class.java)
        if (lm == null || !hasPrecise(context)) { close(); return@callbackFlow }
        val listener = object : LocationListener {
            override fun onLocationChanged(l: Location) { trySend(l.toFix()) }
            @Deprecated("Needed below API 29") override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }
        runCatching { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull()?.let { trySend(it.toFix()) }
        lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2000L, 3f, listener, Looper.getMainLooper())
        awaitClose { lm.removeUpdates(listener) }
    }

    private fun Location.toFix() = UserFix(latitude, longitude, if (hasAccuracy()) accuracy else null)
}
