package app.chennaitwo.android.booking

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.chennaitwo.api.ApiException
import app.chennaitwo.api.BusServiceTier
import app.chennaitwo.api.InitiatedJourney
import app.chennaitwo.api.RouteDetails
import app.chennaitwo.api.RouteStop
import app.chennaitwo.data.BookingRepository
import app.chennaitwo.data.BookingWatch
import app.chennaitwo.data.FareResult
import app.chennaitwo.data.JourneyPlan
import app.chennaitwo.data.JourneyWatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The form for one single-route ticket. Changing anything drops the quoted fare: it must be asked for again. */
data class TicketSheet(
    val route: RouteDetails,
    val fromCode: String,
    val toCode: String,
    val quantity: Int = 1,
    val tier: BusServiceTier = BusServiceTier.ORDINARY,
    val fare: FareResult.Quoted? = null,
    val message: String? = null,
    val busy: Boolean = false,
    val confirming: Boolean = false,
) {
    val stops: List<RouteStop> get() = route.stops.sortedBy { it.sequenceNum }
}

/** The review of one multi-leg journey before it is booked. */
data class JourneySheet(
    val journeyId: String,
    val journey: InitiatedJourney? = null,
    val plan: JourneyPlan? = null,
    val quantity: Int = 1,
    val message: String? = null,
    val busy: Boolean = true,
    val confirming: Boolean = false,
)

/** A payment the rider is completing in the browser; its status is polled while the app is visible. */
sealed interface PendingPayment {
    val startedAtMs: Long
    data class Ticket(val bookingId: String, override val startedAtMs: Long) : PendingPayment
    data class Journey(val journeyId: String, override val startedAtMs: Long) : PendingPayment
}

data class PaymentBanner(val message: String, val finished: Boolean)

class BookingViewModel(
    private val repo: BookingRepository,
    private val deviceId: suspend () -> String,
    private val onAuthExpired: suspend () -> Unit,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val _ticket = MutableStateFlow<TicketSheet?>(null)
    val ticket: StateFlow<TicketSheet?> = _ticket.asStateFlow()
    private val _journey = MutableStateFlow<JourneySheet?>(null)
    val journey: StateFlow<JourneySheet?> = _journey.asStateFlow()
    private val _pending = MutableStateFlow<PendingPayment?>(null)
    val pending: StateFlow<PendingPayment?> = _pending.asStateFlow()
    private val _banner = MutableStateFlow<PaymentBanner?>(null)
    val banner: StateFlow<PaymentBanner?> = _banner.asStateFlow()

    private val _openUrl = Channel<String>(Channel.BUFFERED)
    /** Payment pages to open in a browser tab; each is delivered once. */
    val openUrl: Flow<String> = _openUrl.receiveAsFlow()

    // --- single route ---

    /** [from]/[to] preset the stops (a trip search names them); otherwise the route's ends. */
    fun openTicket(route: RouteDetails, from: RouteStop? = null, to: RouteStop? = null) {
        val stops = route.stops.sortedBy { it.sequenceNum }
        if (stops.size < 2) return
        _journey.value = null
        _ticket.value = TicketSheet(route, (from ?: stops.first()).code, (to ?: stops.last()).code)
    }

    fun closeTicket() { _ticket.value = null }

    private fun edit(f: (TicketSheet) -> TicketSheet) = _ticket.update { it?.let(f)?.copy(fare = null, message = null, confirming = false) }
    fun setFrom(code: String) = edit { it.copy(fromCode = code) }
    fun setTo(code: String) = edit { it.copy(toCode = code) }
    fun setTier(tier: BusServiceTier) = edit { it.copy(tier = tier) }
    fun setQuantity(q: Int) = edit { it.copy(quantity = BookingRepository.clampQuantity(q)) }

    fun getFare() {
        val s = _ticket.value ?: return
        if (s.busy) return
        if (s.fromCode == s.toCode) {
            _ticket.update { it?.copy(message = "Pick different boarding and destination stops.") }
            return
        }
        _ticket.update { it?.copy(busy = true, message = "Getting fare…") }
        viewModelScope.launch {
            val msg = guard("Couldn't check the fare") {
                when (val r = repo.fare(s.route.code, s.fromCode, s.toCode, s.quantity, s.tier, deviceId())) {
                    is FareResult.Quoted -> _ticket.update { it?.copy(fare = r, message = null) }
                    is FareResult.NoFare -> _ticket.update {
                        it?.copy(message = if (r.offered.isEmpty()) "No ${r.tierName} fare for that stop pair on this route."
                        else "No ${r.tierName} fare for that stop pair. Offered instead: ${r.offered.joinToString(", ")}.")
                    }
                }
                null
            }
            _ticket.update { it?.copy(busy = false, message = msg ?: it.message?.takeIf { m -> m != "Getting fare…" }) }
        }
    }

    fun askToBuy() = _ticket.update { if (it?.fare != null) it.copy(confirming = true) else it }
    fun backFromConfirm() = _ticket.update { it?.copy(confirming = false) }

    /** Creates the booking and opens the payment page. Only reachable after the rider confirmed the fare. */
    fun confirmBuy() {
        val s = _ticket.value ?: return
        val fare = s.fare ?: return
        if (s.busy) return
        _ticket.update { it?.copy(busy = true, confirming = false) }
        viewModelScope.launch {
            val msg = guard("Purchase failed") {
                val booking = repo.buy(fare)
                val url = BookingRepository.paymentUrl(booking)
                if (url == null) {
                    "Booking ${booking.bookingId} was created but no payment link came back (status ${booking.status}). Check the Chennai One app."
                } else {
                    _ticket.value = null
                    _pending.value = PendingPayment.Ticket(booking.bookingId, nowMs())
                    _banner.value = PaymentBanner("Payment page opened. Waiting for payment…", false)
                    _openUrl.send(url)
                    null
                }
            }
            if (msg != null) _ticket.update { it?.copy(busy = false, message = msg) }
        }
    }

    // --- journeys ---

    fun openJourney(journeyId: String) {
        _ticket.value = null
        _journey.value = JourneySheet(journeyId)
        viewModelScope.launch {
            val msg = guard("Couldn't price the journey") {
                val j = repo.price(journeyId)
                val plan = BookingRepository.plan(j)
                _journey.update {
                    it?.copy(journey = j, plan = plan, busy = false,
                        message = when {
                            !plan.bookable && plan.hasSubway -> "This journey's only ticket is a train (MRTS/suburban) leg, which can't be booked here. Buy it in the Chennai One app."
                            !plan.bookable && plan.hasRide -> "This journey's only bookable leg is a taxi or auto ride, which can't be booked here. Use the Chennai One app."
                            !plan.bookable -> "Nothing in that journey can be booked as a ticket."
                            plan.hasSubway && plan.hasRide -> "The train and taxi/auto legs can't be booked here and are left out. Use the Chennai One app for them."
                            plan.hasSubway -> "The train (MRTS/suburban) leg can't be booked here and is left out. Buy it in the Chennai One app."
                            plan.hasRide -> "The taxi/auto leg can't be booked here and is left out. Book it in the Chennai One app."
                            else -> null
                        })
                }
                null
            }
            if (msg != null) _journey.update { it?.copy(busy = false, message = msg) }
        }
    }

    fun closeJourney() { _journey.value = null }
    fun setJourneyQuantity(q: Int) = _journey.update { s -> s?.plan?.let { s.copy(quantity = it.clamp(q), confirming = false) } ?: s }
    fun askToBookJourney() = _journey.update { if (it?.plan?.bookable == true) it.copy(confirming = true) else it }
    fun backFromJourneyConfirm() = _journey.update { it?.copy(confirming = false) }

    fun confirmBookJourney() {
        val s = _journey.value ?: return
        val j = s.journey ?: return
        if (s.busy) return
        _journey.update { it?.copy(busy = true, confirming = false) }
        viewModelScope.launch {
            val msg = guard("Booking failed") {
                val confirmed = repo.book(j, s.quantity)
                val url = BookingRepository.paymentUrl(confirmed)
                if (url == null) {
                    "Booked, but no payment link came back. Check the Chennai One app."
                } else {
                    _journey.value = null
                    _pending.value = PendingPayment.Journey(s.journeyId, nowMs())
                    _banner.value = PaymentBanner("Payment page opened. Waiting for payment…", false)
                    _openUrl.send(url)
                    null
                }
            }
            if (msg != null) _journey.update { it?.copy(busy = false, message = msg) }
        }
    }

    // --- payment status: collected only while the app is visible, so it resumes on return from the browser ---

    fun watch(p: PendingPayment): Flow<Any> = when (p) {
        is PendingPayment.Ticket -> repo.watchBooking(p.bookingId, p.startedAtMs, nowMs).map { it }
        is PendingPayment.Journey -> repo.watchJourney(p.journeyId, p.startedAtMs, nowMs).map { it }
    }

    fun onWatch(update: Any) {
        when (update) {
            BookingWatch.Waiting, JourneyWatch.Waiting -> _banner.value = PaymentBanner("Waiting for payment…", false)
            is BookingWatch.Done -> finish("Booking ${update.booking.bookingId}: ${update.booking.status} (${update.booking.tickets.size} ticket(s)). Find it under My tickets.")
            is JourneyWatch.Ticketed -> finish("Booked and paid. ${update.legs}. Find it under My tickets.")
            is JourneyWatch.PaymentEnded -> finish("Payment ${update.paymentStatus}; ${update.legs}.")
            BookingWatch.TimedOut, JourneyWatch.TimedOut -> finish("Still awaiting payment, so I stopped checking. If you paid, it will be under My tickets.")
            is BookingWatch.Problem -> _banner.value = PaymentBanner("Status check failed: ${update.message}. Retrying in ${update.retryInMs / 1000}s.", false)
            is JourneyWatch.Problem -> _banner.value = PaymentBanner("Status check failed: ${update.message}. Retrying in ${update.retryInMs / 1000}s.", false)
            BookingWatch.AuthExpired, JourneyWatch.AuthExpired -> viewModelScope.launch { onAuthExpired() }
        }
    }

    private fun finish(message: String) {
        _pending.value = null
        _banner.value = PaymentBanner(message, true)
    }

    fun dismissBanner() { _banner.value = null }

    /** Runs [block]; returns a message to show if it failed (null on success or when the session expired). */
    private suspend fun guard(what: String, block: suspend () -> String?): String? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        if (e.isInvalidToken) { onAuthExpired(); null } else "$what: ${e.message}"
    } catch (e: Exception) {
        "$what (no connection?)"
    }

    companion object {
        fun factory(repo: BookingRepository, deviceId: suspend () -> String, onAuthExpired: suspend () -> Unit) =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = BookingViewModel(repo, deviceId, onAuthExpired) as T
            }
    }
}
