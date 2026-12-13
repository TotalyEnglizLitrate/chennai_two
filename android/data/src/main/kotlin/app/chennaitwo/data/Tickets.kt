package app.chennaitwo.data

import app.chennaitwo.api.ActivationRules
import app.chennaitwo.api.ApiException
import app.chennaitwo.api.BookedJourney
import app.chennaitwo.api.BookedLeg
import app.chennaitwo.api.ChennaiOneClient
import app.chennaitwo.api.JourneyInfo
import app.chennaitwo.api.LiveRouteVehicle
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId

/** Where a bus leg's ticket is in its life. */
enum class LegPhase(val label: String) {
    NOT_ACTIVATED("Not activated yet"),
    ACTIVATED("Activated"),
    EXPIRED("Expired"),
    OTHER(""),
}

data class TicketsView(val active: List<BookedJourney>, val past: List<BookedJourney>)

/** The rules for sorting booked journeys into active and past, and for what each leg can still do. */
object TicketRules {
    /** Times without a zone are the city's own. */
    private val CHENNAI = ZoneId.of("Asia/Kolkata")

    /** Epoch millis of an API timestamp; 0 when missing or unreadable (so it counts as long expired). */
    fun parseMs(s: String?): Long {
        if (s.isNullOrBlank()) return 0
        return runCatching { Instant.parse(s).toEpochMilli() }
            .recoverCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }
            .recoverCatching { LocalDateTime.parse(s).atZone(CHENNAI).toInstant().toEpochMilli() }
            .getOrDefault(0)
    }

    fun isBusLeg(l: BookedLeg) = l.travelMode == "Bus" && !l.legExtraInfo?.contents?.routeCode.isNullOrEmpty()
    fun validUntil(l: BookedLeg) = parseMs(l.validTill)

    private fun state(l: BookedLeg) = (l.bookingStatus?.contents as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()

    /** [journeyExpired] marks every leg expired (past journeys); otherwise each leg has its own validity window. */
    fun phase(l: BookedLeg, nowMs: Long, journeyExpired: Boolean = false): LegPhase {
        val expired = journeyExpired || validUntil(l) <= nowMs
        val tag = l.bookingStatus?.tag
        return when {
            tag == "FRFSTicket" && state(l) == "ACTIVE" && !expired -> LegPhase.NOT_ACTIVATED
            expired -> LegPhase.EXPIRED
            tag == "Feedback" -> LegPhase.ACTIVATED
            else -> LegPhase.OTHER
        }
    }

    /** The label for a leg whose [phase] is OTHER: the backend's own state, lower-cased. */
    fun otherLabel(l: BookedLeg) = state(l).lowercase().replace("_", " ")

    fun hasBusTicket(j: BookedJourney) = j.legs.any(::isBusLeg)

    /** Live = not expired, with a bus leg still in its validity window (activated or not). */
    fun isLive(j: BookedJourney, nowMs: Long): Boolean {
        if (j.journeyStatus == "EXPIRED") return false
        return j.legs.any { l -> isBusLeg(l) && validUntil(l) > nowMs && (l.bookingStatus?.tag == "FRFSTicket" || l.bookingStatus?.tag == "Feedback") }
    }

    fun needsActivation(j: BookedJourney, nowMs: Long) =
        j.legs.any { isBusLeg(it) && phase(it, nowMs) == LegPhase.NOT_ACTIVATED }

    /** When the soonest still-open leg lapses (Long.MAX_VALUE if none are open). */
    fun nextExpiry(j: BookedJourney, nowMs: Long): Long =
        j.legs.filter { isBusLeg(it) && validUntil(it) > nowMs }.minOfOrNull(::validUntil) ?: Long.MAX_VALUE

    fun lastExpiry(j: BookedJourney): Long = j.legs.filter(::isBusLeg).maxOfOrNull(::validUntil) ?: 0

    /** Active: needing activation first, then soonest expiry. Past: most recent first. */
    fun split(journeys: List<BookedJourney>, nowMs: Long): TicketsView {
        val withBus = journeys.filter(::hasBusTicket)
        val (active, past) = withBus.partition { isLive(it, nowMs) }
        return TicketsView(
            active.sortedWith(compareByDescending<BookedJourney> { needsActivation(it, nowMs) }.thenBy { nextExpiry(it, nowMs) }),
            past.sortedByDescending(::lastExpiry),
        )
    }
}

class TicketsRepository(private val client: ChennaiOneClient, private val nowMs: () -> Long = System::currentTimeMillis) {
    /** The newest [limit] booked journeys (first page only: paging parameters weren't captured). */
    suspend fun load(limit: Int = 15): TicketsView =
        TicketRules.split(client.listJourneys(limit).list.map { it.contents }, nowMs())
}

/** The buses a ticket can be activated on right now, from one `routeServiceability` call. */
data class ActivationOptions(
    val routeCode: String,
    val ticketTier: String?,
    val fetchedAtMs: Long,
    val candidates: List<ActivationRules.Candidate>,
)

sealed interface ActivationOutcome {
    /** [info] is fresh from `booking/info`, so its QR is the post-activation one; null if that follow-up call failed (reload the tickets). */
    data class Activated(val number: String, val info: JourneyInfo?) : ActivationOutcome
    /** The chosen bus isn't (or is no longer) a viable one: nothing was sent. [options] is what to show now. */
    data class NotViable(val number: String, val options: ActivationOptions) : ActivationOutcome
    /** The backend refused the bus for this ticket's tier: it is removed from [options]. */
    data class TierRejected(val number: String, val options: ActivationOptions) : ActivationOutcome
    data class Failed(val message: String) : ActivationOutcome
    data object AuthExpired : ActivationOutcome
}

/**
 * Activating a ticket on a bus. IRREVERSIBLE: the ticket becomes USED. So the bus must be one of the
 * viable candidates from a fresh lookup, and the request is only sent after re-checking that.
 */
class ActivationRepository(private val client: ChennaiOneClient, private val nowMs: () -> Long = System::currentTimeMillis) {
    companion object {
        /** A lookup older than this is repeated before activating. */
        const val MAX_LOOKUP_AGE_MS = 30_000L
    }

    suspend fun options(leg: BookedLeg): ActivationOptions {
        val c = leg.legExtraInfo?.contents ?: error("Not a bus leg")
        val routeCode = c.routeCode ?: error("Not a bus leg")
        return build(routeCode, c.selectedServiceTier?.serviceTierType, c.originStop?.code, client.routeServiceability(routeCode).liveVehicles)
    }

    private fun build(routeCode: String, tier: String?, boarding: String?, live: List<LiveRouteVehicle>): ActivationOptions {
        val now = nowMs()
        return ActivationOptions(routeCode, tier, now, ActivationRules.candidates(live, tier, boarding, Instant.ofEpochMilli(now)))
    }

    suspend fun activate(journeyId: String, leg: BookedLeg, current: ActivationOptions, number: String): ActivationOutcome {
        var options = current
        var sent = false
        try {
            if (nowMs() - options.fetchedAtMs > MAX_LOOKUP_AGE_MS) options = options(leg)
            val chosen = ActivationRules.resolve(options.candidates, number) ?: return ActivationOutcome.NotViable(number, options)
            sent = true
            client.activateLeg(journeyId, leg.order, chosen.number)
            // The activation is done; a failure from here on must not be reported as one.
            val info = try {
                client.bookingInfo(journeyId)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            return ActivationOutcome.Activated(chosen.number, info)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: ApiException) {
            return when {
                e.isInvalidToken -> ActivationOutcome.AuthExpired
                e.isTierUnserviceable -> ActivationOutcome.TierRejected(number, options.copy(candidates = options.candidates.filterNot { it.number.equals(number, true) }))
                else -> ActivationOutcome.Failed(e.message ?: "Activation failed")
            }
        } catch (e: Exception) {
            // Once the request left, a dropped connection leaves the result unknown: don't invite a blind retry.
            return ActivationOutcome.Failed(
                if (sent) "No answer from the server, so I can't tell whether it was activated. Reload your tickets before trying again."
                else "No connection",
            )
        }
    }
}
