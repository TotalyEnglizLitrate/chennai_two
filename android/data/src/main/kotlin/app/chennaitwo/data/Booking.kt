package app.chennaitwo.data

import app.chennaitwo.api.ApiException
import app.chennaitwo.api.BusServiceTier
import app.chennaitwo.api.ChennaiOneClient
import app.chennaitwo.api.FrfsBooking
import app.chennaitwo.api.FrfsQuote
import app.chennaitwo.api.FrfsSearchRequest
import app.chennaitwo.api.InitiatedJourney
import app.chennaitwo.api.InitiatedLeg
import app.chennaitwo.api.JourneyConfirmResponse
import app.chennaitwo.api.JourneyInfo
import app.chennaitwo.api.MaxTickets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.roundToLong

/** One result of asking for a fare. */
sealed interface FareResult {
    /** [total] is price x quantity: the search returns the per-person fare whatever quantity was asked. */
    data class Quoted(val quote: FrfsQuote, val quantity: Int, val total: Double, val tierName: String, val categoryName: String) : FareResult
    /** The stop pair has no fare in the chosen tier; [offered] lists the tiers it does have. */
    data class NoFare(val tierName: String, val offered: List<String>) : FareResult
}

/** What a multi-leg journey can actually be booked as. */
data class JourneyPlan(
    val bookableLegs: List<InitiatedLeg>,
    /** A Subway/MRTS leg is present: it can't be booked from here and is skipped. */
    val hasSubway: Boolean,
    /** A Taxi/auto leg is present: ride-hailing is booked in the official app, so it is skipped too. */
    val hasRide: Boolean = false,
    /** The tightest cap among the bookable legs (bus 4, metro 5): every leg gets the same count. */
    val maxQuantity: Int,
) {
    val bookable: Boolean get() = bookableLegs.isNotEmpty()
    fun clamp(quantity: Int) = quantity.coerceIn(1, maxQuantity)
}

sealed interface BookingWatch {
    data object Waiting : BookingWatch
    data class Done(val booking: FrfsBooking) : BookingWatch
    data object TimedOut : BookingWatch
    data class Problem(val message: String, val retryInMs: Long) : BookingWatch
    data object AuthExpired : BookingWatch
}

sealed interface JourneyWatch {
    data object Waiting : JourneyWatch
    /** Tickets were issued (payment alone can stay PENDING while booking/info already shows them). */
    data class Ticketed(val info: JourneyInfo, val legs: String) : JourneyWatch
    /** The payment ended some other way (failed, cancelled...). */
    data class PaymentEnded(val paymentStatus: String, val info: JourneyInfo, val legs: String) : JourneyWatch
    data object TimedOut : JourneyWatch
    data class Problem(val message: String, val retryInMs: Long) : JourneyWatch
    data object AuthExpired : JourneyWatch
}

/**
 * Buying tickets. Real money: [buy] and [book] create payment orders that the rider pays on the hosted
 * page. Nothing here skips payment, and the backend's `isMockPayment` flag is deliberately not exposed.
 */
class BookingRepository(private val client: ChennaiOneClient) {
    companion object {
        /** Tickets per single-route booking. */
        const val MAX_TICKETS = MaxTickets.BUS
        const val POLL_MS = 5_000L
        const val WATCH_TIMEOUT_MS = 10 * 60_000L

        fun clampQuantity(q: Int) = q.coerceIn(1, MAX_TICKETS)

        private val RIDE = Regex("taxi|auto|cab|rickshaw", RegexOption.IGNORE_CASE)

        /** Taxi and auto legs are ride-hailing bookings only the official app can make. */
        fun isRide(travelMode: String) = RIDE.containsMatchIn(travelMode)

        fun plan(journey: InitiatedJourney): JourneyPlan {
            val bookable = journey.legs.filter {
                it.travelMode != "Subway" && !isRide(it.travelMode) && it.bookingAllowed && !it.legExtraInfo?.contents?.categories.isNullOrEmpty()
            }
            val cap = bookable.minOfOrNull { MaxTickets.forMode(it.travelMode) ?: MAX_TICKETS } ?: MAX_TICKETS
            return JourneyPlan(bookable, journey.legs.any { it.travelMode == "Subway" }, maxQuantity = cap, hasRide = journey.legs.any { isRide(it.travelMode) })
        }

        /** Tickets exist once a non-Walk, non-Taxi leg has left "Initial". */
        fun isTicketed(info: JourneyInfo): Boolean =
            info.legs.any { l -> l.travelMode != "Walk" && l.travelMode != "Taxi" && l.bookingStatus?.let { it.tag != "Initial" } == true }

        fun legStates(info: JourneyInfo): String =
            info.legs.filter { it.travelMode != "Walk" }.joinToString(", ") { l ->
                val c = (l.bookingStatus?.contents as? JsonPrimitive)?.takeIf { it.isString }?.content
                "${l.travelMode} ${c ?: l.bookingStatus?.tag.orEmpty()}"
            }

        /** The hosted payment page for a single-route booking. */
        fun paymentUrl(b: FrfsBooking): String? = b.payment?.paymentOrder?.paymentLinks?.web
        fun paymentUrl(c: JourneyConfirmResponse): String? = c.orderSdkPayload?.paymentLinks?.web
    }

    // --- single route ---

    /** Read-only apart from a server-side search record. */
    suspend fun fare(
        routeCode: String,
        fromStopCode: String,
        toStopCode: String,
        quantity: Int,
        tier: BusServiceTier,
        deviceId: String,
    ): FareResult {
        val q = clampQuantity(quantity)
        val res = client.frfsSearch(FrfsSearchRequest(fromStopCode, toStopCode, routeCode, q, tier.api, imeiNumber = deviceId))
        // The search may ignore the tier (only Ordinary was ever seen): quote exactly the chosen one.
        val quote = res.quotes.firstOrNull { it.serviceTierType == tier.api }
            ?: return FareResult.NoFare(tier.label, res.quotes.mapNotNull { it.serviceTierName }.distinct())
        val total = (quote.price * q * 100).roundToLong() / 100.0
        return FareResult.Quoted(quote, q, total, quote.serviceTierName ?: tier.label, quote.categories.firstOrNull()?.categoryName ?: "ticket")
    }

    /** Creates the booking (PAYMENT_PENDING) and its payment order. The rider pays on [paymentUrl]. */
    suspend fun buy(quote: FareResult.Quoted): FrfsBooking = client.confirmQuote(quote.quote, quote.quantity)

    /** Polls until the booking leaves PAYMENT_PENDING (10 min cap, 5 s cadence, backs off when limited or offline). */
    fun watchBooking(bookingId: String, startedAtMs: Long, nowMs: () -> Long = System::currentTimeMillis): Flow<BookingWatch> = flow {
        var failures = 0
        while (true) {
            var wait = POLL_MS
            try {
                val b = client.frfsBookingStatus(bookingId)
                failures = 0
                if (b.status != "PAYMENT_PENDING") {
                    emit(BookingWatch.Done(b))
                    return@flow
                }
                emit(BookingWatch.Waiting)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isInvalidToken) { emit(BookingWatch.AuthExpired); return@flow }
                wait = if (e.isRateLimited) Polling.rateLimitWait(e) else Polling.backoff(POLL_MS, ++failures)
                emit(BookingWatch.Problem(if (e.isRateLimited) "Rate limited" else e.message ?: "Request failed", wait))
            } catch (e: Exception) {
                wait = Polling.backoff(POLL_MS, ++failures)
                emit(BookingWatch.Problem("No connection", wait))
            }
            if (nowMs() - startedAtMs > WATCH_TIMEOUT_MS) {
                emit(BookingWatch.TimedOut)
                return@flow
            }
            delay(wait)
        }
    }

    // --- multi-leg journeys ---

    /** Prices a journey; books nothing. */
    suspend fun price(journeyId: String): InitiatedJourney = client.initiateJourney(journeyId)

    /** Books every bookable leg with [quantity] tickets each (clamped to the plan's cap) and creates one payment order. */
    suspend fun book(journey: InitiatedJourney, quantity: Int): JourneyConfirmResponse =
        client.confirmJourney(journey, quantity = plan(journey).clamp(quantity))

    /**
     * Each tick checks `paymentStatus` (explicit failure) and then `booking/info` (ticketing), because
     * paymentStatus can stay PENDING after the tickets already exist.
     */
    fun watchJourney(journeyId: String, startedAtMs: Long, nowMs: () -> Long = System::currentTimeMillis): Flow<JourneyWatch> = flow {
        var failures = 0
        while (true) {
            var wait = POLL_MS
            try {
                val status = client.journeyPaymentStatus(journeyId)
                val info = client.bookingInfo(journeyId)
                failures = 0
                val paymentStatus = status.paymentOrder?.status.orEmpty()
                if (isTicketed(info)) {
                    emit(JourneyWatch.Ticketed(info, legStates(info)))
                    return@flow
                }
                if (paymentStatus != "PENDING") {
                    emit(JourneyWatch.PaymentEnded(paymentStatus, info, legStates(info)))
                    return@flow
                }
                emit(JourneyWatch.Waiting)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isInvalidToken) { emit(JourneyWatch.AuthExpired); return@flow }
                wait = if (e.isRateLimited) Polling.rateLimitWait(e) else Polling.backoff(POLL_MS, ++failures)
                emit(JourneyWatch.Problem(if (e.isRateLimited) "Rate limited" else e.message ?: "Request failed", wait))
            } catch (e: Exception) {
                wait = Polling.backoff(POLL_MS, ++failures)
                emit(JourneyWatch.Problem("No connection", wait))
            }
            if (nowMs() - startedAtMs > WATCH_TIMEOUT_MS) {
                emit(JourneyWatch.TimedOut)
                return@flow
            }
            delay(wait)
        }
    }
}
