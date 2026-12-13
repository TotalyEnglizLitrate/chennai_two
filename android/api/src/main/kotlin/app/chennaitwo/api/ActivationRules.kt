package app.chennaitwo.api

import java.time.Duration
import java.time.Instant

/**
 * Client-side validity for ticket activation, so invalid buses are never offered or sent.
 *
 * Activation is irreversible, and the backend only checks the vehicle against the leg's route and
 * service tier (400 VEHICLE_SERVICE_TIER_UNSERVICEABLE otherwise). The set of tiers it accepts for a
 * ticket isn't exposed anywhere we've captured, so [acceptedTiers] is seeded from observations only:
 * unknown combinations are treated as invalid. If that proves too strict, widen the table.
 */
object ActivationRules {
    /** Positions older than this are hidden: the bus is probably not where it says. */
    val MAX_POSITION_AGE: Duration = Duration.ofMinutes(5)

    /** "NON AC", "NON_AC" and "nonac" are the same tier. */
    private fun norm(tier: String?): String = tier.orEmpty().filter { it.isLetterOrDigit() }.uppercase()

    /**
     * Observed: a matching tier works; ORDINARY tickets also take NON AC buses; an EXECUTIVE bus on
     * an ORDINARY ticket is rejected.
     */
    private val acceptedTiers: Map<String, Set<String>> = mapOf(
        "ORDINARY" to setOf("ORDINARY", "NONAC"),
        "NONAC" to setOf("NONAC", "ORDINARY"),
        "EXECUTIVE" to setOf("EXECUTIVE"),
        "AC" to setOf("AC"),
    )

    /** Null [ticketTier] (not reported for this leg) can't be checked, so only the route is enforced. */
    fun acceptsTier(ticketTier: String?, vehicleTier: String?): Boolean {
        if (ticketTier.isNullOrBlank()) return true
        val accepted = acceptedTiers[norm(ticketTier)] ?: return norm(vehicleTier) == norm(ticketTier)
        return norm(vehicleTier) in accepted
    }

    data class Candidate(
        val vehicle: LiveRouteVehicle,
        /** True for vehicles that haven't started their trip yet ("starts later"). */
        val startsLater: Boolean,
        /** Seconds until it reaches the boarding stop, when the response includes that stop. */
        val etaSeconds: Long?,
        /** Age of the last position fix, or null when the timestamp is missing/unparseable. */
        val positionAge: Duration?,
    ) {
        val number: String get() = vehicle.number
    }

    /**
     * The viable buses for one leg, from a fresh routeServiceability response for that leg's route:
     * tier-compatible, position not stale, running buses first (nearest to the boarding stop first),
     * then "starts later" ones.
     */
    fun candidates(
        liveVehicles: List<LiveRouteVehicle>,
        ticketTier: String?,
        boardingStopCode: String?,
        now: Instant,
    ): List<Candidate> =
        liveVehicles
            .filter { acceptsTier(ticketTier, it.serviceTierType) }
            .map { v ->
                Candidate(
                    vehicle = v,
                    startsLater = v.isUpcomingTrip,
                    etaSeconds = boardingStopCode?.let { code -> v.eta.firstOrNull { it.stopId == code }?.etaSeconds },
                    positionAge = v.locationUTCTimestamp
                        ?.let { runCatching { Instant.parse(it) }.getOrNull() }
                        ?.let { Duration.between(it, now).coerceAtLeast(Duration.ZERO) },
                )
            }
            .filter { it.positionAge == null || it.positionAge <= MAX_POSITION_AGE }
            .distinctBy { it.number }
            .sortedWith(
                compareBy<Candidate> { it.startsLater }
                    .thenBy { it.etaSeconds == null }
                    .thenBy { it.etaSeconds ?: Long.MAX_VALUE }
                    .thenBy { it.number },
            )

    private fun key(s: String) = s.filter { it.isLetterOrDigit() }.uppercase()

    /** Narrows the viable list as the rider types: case, spaces and dashes are ignored ("j 1181", "1181"). */
    fun filter(candidates: List<Candidate>, query: String): List<Candidate> {
        val q = key(query)
        return if (q.isEmpty()) candidates else candidates.filter { key(it.number).contains(q) }
    }

    /** The only way to turn a rider's choice into a number to send: it must be one of [candidates]. */
    fun resolve(candidates: List<Candidate>, number: String): Candidate? =
        candidates.firstOrNull { key(it.number) == key(number) }
}
