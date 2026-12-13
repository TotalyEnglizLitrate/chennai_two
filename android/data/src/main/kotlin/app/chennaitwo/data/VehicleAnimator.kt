package app.chennaitwo.data

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt

data class VehiclePose(val number: String, val lat: Double, val lon: Double, val bearing: Double)

/**
 * Glides buses from where they are drawn now to each new fix instead of jumping.
 *
 * Feed it each poll with [setTargets]; ask [poseAt] for a point in time (0..1 across the poll interval).
 * Buses seen for the first time appear at their target, buses gone from the response are dropped, and a
 * move longer than [SNAP_METRES] (a GPS glitch, or a bus that switched trips) snaps rather than sweeping
 * across the map. Bearings take the short way round (359° to 1° is a 2° turn).
 */
class VehicleAnimator {
    private var from: Map<String, VehiclePose> = emptyMap()
    private var to: Map<String, VehiclePose> = emptyMap()
    private var shown: Map<String, VehiclePose> = emptyMap()

    /** Starts a new glide from whatever is currently drawn. */
    fun setTargets(targets: List<VehiclePose>) {
        from = shown
        to = targets.associateBy { it.number }
        shown = to.mapValues { (n, target) -> from[n]?.takeUnless { snaps(it, target) } ?: target }
        from = from.filterKeys { it in to }
    }

    /** The poses at [fraction] of the way (clamped to 0..1) from the old positions to the targets. */
    fun poseAt(fraction: Double): List<VehiclePose> {
        val f = fraction.coerceIn(0.0, 1.0)
        shown = to.mapValues { (n, target) ->
            val start = from[n]
            if (start == null || snaps(start, target)) target
            else VehiclePose(
                n,
                start.lat + (target.lat - start.lat) * f,
                start.lon + (target.lon - start.lon) * f,
                lerpBearing(start.bearing, target.bearing, f),
            )
        }
        return shown.values.toList()
    }

    private fun snaps(a: VehiclePose, b: VehiclePose) = metresBetween(a, b) > SNAP_METRES

    companion object {
        const val SNAP_METRES = 500.0

        /** Flat-earth distance: plenty accurate over the few hundred metres that matter here. */
        fun metresBetween(a: VehiclePose, b: VehiclePose): Double {
            val dLat = (b.lat - a.lat) * 111_320.0
            val dLon = (b.lon - a.lon) * 111_320.0 * cos((a.lat + b.lat) / 2 * PI / 180)
            return sqrt(dLat * dLat + dLon * dLon)
        }

        fun lerpBearing(from: Double, to: Double, f: Double): Double {
            val diff = ((to - from + 540) % 360 + 360) % 360 - 180
            return ((from + diff * f) % 360 + 360) % 360
        }
    }
}
