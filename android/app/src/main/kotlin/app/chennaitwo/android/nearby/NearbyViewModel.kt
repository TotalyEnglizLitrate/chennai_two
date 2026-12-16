package app.chennaitwo.android.nearby

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.chennaitwo.data.NearbyBuses
import app.chennaitwo.data.NearbyRepository
import app.chennaitwo.data.NearbyResult
import app.chennaitwo.data.StopArrivals
import app.chennaitwo.data.StopIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class NearbyUi(
    val stops: List<StopArrivals> = emptyList(),
    val loading: Boolean = false,
    /** Set once a refresh has finished, so an empty list can say "no stops" rather than "not loaded yet". */
    val loaded: Boolean = false,
    val message: String? = null,
    val updatedAtMs: Long = 0,
)

/** Buses heading to the bus stops within 500 m of the rider. The panel feeds it GPS fixes and a refresh timer. */
class NearbyViewModel(
    private val repo: NearbyRepository,
    private val index: StateFlow<StopIndex?>,
    private val onAuthExpired: suspend () -> Unit,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val _ui = MutableStateFlow(NearbyUi())
    val ui: StateFlow<NearbyUi> = _ui.asStateFlow()

    private var at: Pair<Double, Double>? = null
    private var backoffUntilMs = 0L

    /** The first fix loads straight away; later ones just move the point the next refresh uses. */
    fun onFix(lat: Double, lon: Double) {
        val first = at == null
        at = lat to lon
        if (first) refresh()
    }

    fun refresh() {
        val (lat, lon) = at ?: return
        val stops = index.value?.stops ?: return
        if (_ui.value.loading || nowMs() < backoffUntilMs) return
        _ui.update { it.copy(loading = true) }
        viewModelScope.launch {
            try {
                when (val r = repo.load(stops, lat, lon)) {
                    NearbyResult.AuthExpired -> onAuthExpired()
                    is NearbyResult.Loaded -> {
                        r.rateLimitedForMs?.let { backoffUntilMs = nowMs() + it }
                        _ui.value = NearbyUi(
                            stops = r.stops,
                            loaded = true,
                            updatedAtMs = nowMs(),
                            message = if (r.rateLimitedForMs != null) "Rate limited by the server; some stops are missing. Retrying shortly." else null,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(loading = false, message = "Couldn't load nearby buses (no connection?)") }
            }
        }
    }

    companion object {
        fun factory(repo: NearbyRepository, index: StateFlow<StopIndex?>, onAuthExpired: suspend () -> Unit) =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = NearbyViewModel(repo, index, onAuthExpired) as T
            }
    }
}
