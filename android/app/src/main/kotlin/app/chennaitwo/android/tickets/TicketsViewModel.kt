package app.chennaitwo.android.tickets

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.chennaitwo.api.ActivationRules
import app.chennaitwo.api.ApiException
import app.chennaitwo.api.BookedJourney
import app.chennaitwo.api.BookedLeg
import app.chennaitwo.data.ActivationOptions
import app.chennaitwo.data.ActivationOutcome
import app.chennaitwo.data.ActivationRepository
import app.chennaitwo.data.TicketsRepository
import app.chennaitwo.data.TicketsView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TicketsUi(
    val view: TicketsView? = null,
    val loading: Boolean = false,
    val error: String? = null,
    /** Last successful load, to skip reloading when switching tabs back and forth. */
    val loadedAtMs: Long = 0,
)

/** The activation sheet for one leg: pick a viable bus (list + text filter), confirm, send. */
data class ActivationUi(
    val journeyId: String,
    val leg: BookedLeg,
    val options: ActivationOptions? = null,
    val query: String = "",
    val selected: String? = null,
    val loading: Boolean = true,
    val confirming: Boolean = false,
    val busy: Boolean = false,
    val message: String? = null,
    val done: Boolean = false,
) {
    val shown: List<ActivationRules.Candidate>
        get() = options?.let { ActivationRules.filter(it.candidates, query) }.orEmpty()
}

class TicketsViewModel(
    private val tickets: TicketsRepository,
    private val activation: ActivationRepository,
    private val onAuthExpired: suspend () -> Unit,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val _ui = MutableStateFlow(TicketsUi())
    val ui: StateFlow<TicketsUi> = _ui.asStateFlow()
    private val _act = MutableStateFlow<ActivationUi?>(null)
    val act: StateFlow<ActivationUi?> = _act.asStateFlow()

    /** Loads unless the list is under 30 s old (or [force]). */
    fun refresh(force: Boolean = false) {
        val s = _ui.value
        if (s.loading || (!force && nowMs() - s.loadedAtMs < 30_000)) return
        _ui.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            try {
                val v = tickets.load()
                _ui.value = TicketsUi(view = v, loadedAtMs = nowMs())
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isInvalidToken) onAuthExpired()
                else _ui.update { it.copy(loading = false, error = "Couldn't load your tickets: ${e.message}") }
            } catch (e: Exception) {
                _ui.update { it.copy(loading = false, error = "Couldn't load your tickets (no connection?)") }
            }
        }
    }

    // --- activation ---

    fun startActivation(journeyId: String, leg: BookedLeg) {
        _act.value = ActivationUi(journeyId, leg)
        loadOptions()
    }

    fun reloadOptions() {
        _act.update { it?.copy(loading = true, message = null, selected = null) }
        loadOptions()
    }

    private fun loadOptions() {
        val s = _act.value ?: return
        viewModelScope.launch {
            try {
                val o = activation.options(s.leg)
                _act.update { it?.copy(options = o, loading = false, message = if (o.candidates.isEmpty()) "No running bus on this route is eligible for your ticket right now." else null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isInvalidToken) onAuthExpired()
                else _act.update { it?.copy(loading = false, message = "Couldn't load buses: ${e.message}") }
            } catch (e: Exception) {
                _act.update { it?.copy(loading = false, message = "Couldn't load buses (no connection?)") }
            }
        }
    }

    fun setQuery(q: String) = _act.update { it?.copy(query = q, message = null) }
    fun select(number: String) = _act.update { it?.copy(selected = number, message = null) }
    fun askConfirm() = _act.update { if (it?.selected != null) it.copy(confirming = true) else it }
    fun backFromConfirm() = _act.update { it?.copy(confirming = false) }

    fun closeActivation() {
        val done = _act.value?.done == true
        _act.value = null
        if (done) refresh(force = true)
    }

    /** The one irreversible step: only reachable after the rider confirmed a viable bus. */
    fun confirmActivate() {
        val s = _act.value ?: return
        val options = s.options ?: return
        val number = s.selected ?: return
        if (s.busy) return
        _act.update { it?.copy(busy = true, confirming = false) }
        viewModelScope.launch {
            when (val r = activation.activate(s.journeyId, s.leg, options, number)) {
                is ActivationOutcome.Activated -> _act.update {
                    it?.copy(busy = false, done = true, message = "Activated on ${r.number}." +
                        if (r.info == null) " Reload your tickets to see the updated QR." else "")
                }
                is ActivationOutcome.NotViable -> _act.update {
                    it?.copy(busy = false, options = r.options, selected = null,
                        message = "${r.number} isn't an eligible bus right now. Pick one from the refreshed list.")
                }
                is ActivationOutcome.TierRejected -> _act.update {
                    it?.copy(busy = false, options = r.options, selected = null,
                        message = "${r.number} can't be used for this ticket's tier. It was removed from the list.")
                }
                is ActivationOutcome.Failed -> _act.update { it?.copy(busy = false, message = r.message) }
                ActivationOutcome.AuthExpired -> onAuthExpired()
            }
        }
    }

    companion object {
        fun factory(tickets: TicketsRepository, activation: ActivationRepository, onAuthExpired: suspend () -> Unit) =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = TicketsViewModel(tickets, activation, onAuthExpired) as T
            }
    }
}

internal fun BookedJourney.title(): String = legs.firstNotNullOfOrNull { it.legExtraInfo?.contents?.routeName } ?: "Journey"
