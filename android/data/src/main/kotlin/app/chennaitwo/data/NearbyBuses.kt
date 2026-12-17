package app.chennaitwo.data

import app.chennaitwo.api.ApiException
import app.chennaitwo.api.ChennaiOneClient
import app.chennaitwo.api.PassingRoute
import app.chennaitwo.api.StopMasterEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** A bus stop near the rider, with how far away it is. */
data class NearbyStop(val stop: StopMasterEntry, val distanceM: Double)

/** A stop being watched: found near the rider, or picked by them ([distanceM] is null when their location is unknown). */
data class WatchedStop(val stop: StopMasterEntry, val distanceM: Double?, val picked: Boolean = false)

/** One bus still to reach a stop. */
data class Arrival(
    val routeCode: String,
    val shortName: String,
    /** Where the route ends (from its long name); null when unknown. */
    val destination: String?,
    val vehicleNumber: String,
    val tier: String?,
    val etaSeconds: Long,
)

/** A timetabled bus for a stop that isn't running yet; [atMs] is when the timetable says it arrives. */
data class Scheduled(val routeCode: String, val shortName: String, val destination: String?, val tier: String?, val atMs: Long)

/**
 * A watched stop and its incoming buses; [arrivals] is null when that stop's call failed. [scheduled] are
 * timetabled buses that aren't already among the live ones.
 */
data class StopArrivals(val near: WatchedStop, val arrivals: List<Arrival>?, val scheduled: List<Scheduled> = emptyList())

object NearbyBuses {
    const val RADIUS_M = 500.0

    /**
     * Each stop is one backend call per refresh, so only the closest few are queried
     * (a fan-out is what tripped the rate limit before; see STACK.md).
     */
    const val MAX_STOPS = 8
    const val REFRESH_MS = 30_000L

    /** Most stops the rider can pick; they're queried on top of the nearby ones, so the cap keeps the fan-out small. */
    const val MAX_PICKED = 5

    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val h = sin(dLat / 2).let { it * it } + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).let { it * it }
        return 2 * r * asin(min(1.0, sqrt(h)))
    }

    /** Bus stops within [radiusM] of the point, nearest first, at most [limit]. */
    fun stopsWithin(
        stops: List<StopMasterEntry>,
        lat: Double,
        lon: Double,
        radiusM: Double = RADIUS_M,
        limit: Int = MAX_STOPS,
    ): List<NearbyStop> =
        stops.asSequence()
            .filter { it.vt == "BUS" }
            .map { NearbyStop(it, distanceM(lat, lon, it.lt, it.ln)) }
            .filter { it.distanceM <= radiusM }
            .sortedBy { it.distanceM }
            .take(limit)
            .toList()

    /**
     * What to query: the picked stops first (in the order picked), then the bus stops within the radius of
     * the point (when known) that aren't already picked.
     */
    fun stopsToQuery(stops: List<StopMasterEntry>, lat: Double?, lon: Double?, picked: List<StopMasterEntry>): List<WatchedStop> {
        val located = lat != null && lon != null
        val pinned = picked.map { WatchedStop(it, if (located) distanceM(lat!!, lon!!, it.lt, it.ln) else null, picked = true) }
        if (!located) return pinned
        val have = picked.mapTo(HashSet()) { it.cd }
        return pinned + stopsWithin(stops, lat!!, lon!!).filter { it.stop.cd !in have }.map { WatchedStop(it.stop, it.distanceM) }
    }

    /** Live buses still to reach the stop, soonest first. Routes that end at the stop, and vehicles without an ETA, are left out. */
    fun arrivalsFrom(routes: List<PassingRoute>, destOf: (String) -> String? = { null }): List<Arrival> =
        routes.asSequence()
            .filter { !it.isLastStop }
            .flatMap { r ->
                r.liveVehicles.orEmpty().asSequence().mapNotNull { v ->
                    val eta = v.eta?.etaSeconds?.takeIf { it >= 0 } ?: return@mapNotNull null
                    Arrival(r.routeCode, r.routeShortName, destOf(r.routeCode), v.vehicleNumber, v.serviceTierName ?: v.serviceTierType, eta)
                }
            }
            .sortedBy { it.etaSeconds }
            .toList()

    /** Scheduled times can arrive in seconds or milliseconds; tell them apart by size. */
    private fun unixToMs(t: Long) = if (t > 1_000_000_000_000L) t else t * 1000

    /**
     * Timetabled buses for the stop that aren't already running (no live vehicle with the same number),
     * soonest first. A time more than a minute past is dropped. Routes that end at the stop are left out.
     * The time comes from `arrival_time_unix`; a missing `eta_seconds` decodes as 0, so it is only a
     * fallback when positive.
     */
    fun scheduledFrom(routes: List<PassingRoute>, nowMs: Long, destOf: (String) -> String? = { null }): List<Scheduled> =
        routes.asSequence()
            .filter { !it.isLastStop }
            .flatMap { r ->
                val live = r.liveVehicles.orEmpty().map { it.vehicleNumber }.filter { it.isNotBlank() }.toSet()
                r.schedules.orEmpty().asSequence().mapNotNull { v ->
                    if (v.vehicleNumber.isNotBlank() && v.vehicleNumber in live) return@mapNotNull null
                    val unix = v.eta?.arrivalTimeUnix?.takeIf { it > 0 }
                    val atMs = unix?.let(::unixToMs) ?: v.eta?.etaSeconds?.takeIf { it > 0 }?.let { nowMs + it * 1000 } ?: return@mapNotNull null
                    if (atMs < nowMs - 60_000) null else Scheduled(r.routeCode, r.routeShortName, destOf(r.routeCode), v.serviceTierName ?: v.serviceTierType, atMs)
                }
            }
            .sortedBy { it.atMs }
            .toList()

    private val TO = Regex("\\s+to\\s+", RegexOption.IGNORE_CASE)

    /** Where a route ends, from its long name ("A To B" gives "B"); null when the name doesn't say. */
    fun destinationOf(longName: String?): String? =
        longName?.split(TO)?.takeIf { it.size > 1 }?.last()?.trim()?.takeIf { it.isNotEmpty() }

    /** The destinations present in the loaded buses, sorted, for the "Going to" choices. */
    fun destinations(stops: List<StopArrivals>): List<String> =
        stops.flatMap { s -> s.arrivals.orEmpty().mapNotNull { it.destination } + s.scheduled.mapNotNull { it.destination } }
            .distinct().sortedBy { it.lowercase() }

    /**
     * Keeps only the buses on [routeCode] and/or heading to [dest] (null means no restriction on that).
     * Stops stay listed, with fewer or no buses.
     */
    fun filter(stops: List<StopArrivals>, dest: String?, routeCode: String? = null): List<StopArrivals> {
        if (dest == null && routeCode == null) return stops
        fun keep(d: String?, code: String) = (dest == null || d == dest) && (routeCode == null || code == routeCode)
        return stops.map { s ->
            s.copy(arrivals = s.arrivals?.filter { keep(it.destination, it.routeCode) }, scheduled = s.scheduled.filter { keep(it.destination, it.routeCode) })
        }
    }

    /** "Due" under a minute, "7 min", "1 h 5 min". */
    fun formatEta(seconds: Long): String {
        if (seconds < 60) return "Due"
        val mins = (seconds / 60.0).roundToInt()
        return if (mins < 60) "$mins min" else "${mins / 60} h ${mins % 60} min"
    }

    fun formatDistance(m: Double): String = "${(m / 10).roundToInt() * 10} m"
}

/** What one refresh produced. */
sealed interface NearbyResult {
    data class Loaded(val stops: List<StopArrivals>, val rateLimitedForMs: Long? = null) : NearbyResult
    data object AuthExpired : NearbyResult
}

class NearbyRepository(private val client: ChennaiOneClient) {
    /**
     * Incoming buses at the [picked] stops and the bus stops within [NearbyBuses.RADIUS_M] of the point (if there is one). A stop whose call failed
     * comes back with null arrivals instead of failing the lot; a 429 anywhere reports how long to wait.
     * Only an invalid token aborts, so the caller can sign the rider out.
     */
    suspend fun load(
        stops: List<StopMasterEntry>,
        lat: Double?,
        lon: Double?,
        picked: List<StopMasterEntry> = emptyList(),
        destOf: (String) -> String? = { null },
    ): NearbyResult {
        val near = NearbyBuses.stopsToQuery(stops, lat, lon, picked)
        var expired = false
        var limitedMs: Long? = null
        val out = coroutineScope {
            near.map { n ->
                async {
                    try {
                        val routes = client.stopRoutes(n.stop.cd)
                        StopArrivals(n, NearbyBuses.arrivalsFrom(routes, destOf), NearbyBuses.scheduledFrom(routes, System.currentTimeMillis(), destOf))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: ApiException) {
                        if (e.isInvalidToken) expired = true
                        else if (e.isRateLimited) limitedMs = Polling.rateLimitWait(e)
                        StopArrivals(n, null)
                    } catch (e: Exception) {
                        StopArrivals(n, null)
                    }
                }
            }.awaitAll()
        }
        return if (expired) NearbyResult.AuthExpired else NearbyResult.Loaded(out, limitedMs)
    }
}
