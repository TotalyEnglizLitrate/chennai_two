package app.chennaitwo.android.nearby

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.chennaitwo.android.map.MapSettings
import app.chennaitwo.api.StopMasterEntry
import app.chennaitwo.data.NearbyBuses
import app.chennaitwo.data.NearbyRepository
import app.chennaitwo.data.NearbyResult
import app.chennaitwo.data.RouteMaster
import app.chennaitwo.data.StopArrivals
import app.chennaitwo.data.StopIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Set from a route search: Nearby shows only this route's buses. */
data class RouteFilter(val code: String, val label: String)

data class NearbyUi(
    val stops: List<StopArrivals> = emptyList(),
    val loading: Boolean = false,
    /** Set once a refresh has finished, so an empty list can say "no stops" rather than "not loaded yet". */
    val loaded: Boolean = false,
    val message: String? = null,
    val updatedAtMs: Long = 0,
    /** The stops the rider chose to watch, in the order picked. */
    val picked: List<StopMasterEntry> = emptyList(),
    /** The "Going to" choice: only buses ending their route here are shown; null shows all. */
    val destination: String? = null,
    val route: RouteFilter? = null,
    val query: String = "",
    val suggestions: List<StopMasterEntry> = emptyList(),
)

/** Buses heading to the bus stops within 500 m of the rider and to the stops they picked. The panel feeds it GPS fixes and a refresh timer. */
class NearbyViewModel(
    private val repo: NearbyRepository,
    private val index: StateFlow<StopIndex?>,
    private val routeMaster: StateFlow<RouteMaster?>,
    private val settings: MapSettings,
    private val onAuthExpired: suspend () -> Unit,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val _ui = MutableStateFlow(NearbyUi())
    val ui: StateFlow<NearbyUi> = _ui.asStateFlow()

    private var at: Pair<Double, Double>? = null
    private var backoffUntilMs = 0L

    init {
        viewModelScope.launch {
            val idx = index.filterNotNull().first()
            val picked = settings.pickedStopCodes.first().mapNotNull { idx.byCode[it] }.take(NearbyBuses.MAX_PICKED)
            _ui.update { it.copy(picked = picked) }
            if (picked.isNotEmpty()) refresh()
        }
    }

    /**
     * From a route search: show only [route]'s buses. When the search began at a known stop, that stop is
     * watched too (if there's room), so its buses show even when the rider isn't beside it.
     */
    fun showRoute(route: RouteFilter, from: StopMasterEntry?) {
        val now = _ui.value.picked
        val add = from != null && from.vt == "BUS" && now.none { it.cd == from.cd }
        val room = now.size < NearbyBuses.MAX_PICKED
        val picked = if (add && room) now + from!! else now
        _ui.update {
            it.copy(
                route = route, destination = null, picked = picked,
                message = if (add && !room) "Not watching ${from!!.nm}: you already watch ${NearbyBuses.MAX_PICKED} stops." else null,
            )
        }
        if (picked !== now) viewModelScope.launch { settings.setPickedStopCodes(picked.map { it.cd }) }
        backoffUntilMs = 0
        refresh()
    }

    fun clearRoute() = _ui.update { it.copy(route = null) }

    fun setDestination(dest: String?) = _ui.update { it.copy(destination = dest) }

    fun onQuery(q: String) {
        val picked = _ui.value.picked.mapTo(HashSet()) { it.cd }
        val hits = index.value?.search(q, setOf("BUS"))?.filter { it.cd !in picked }.orEmpty()
        _ui.update { it.copy(query = q, suggestions = hits) }
    }

    fun pick(stop: StopMasterEntry) {
        val now = _ui.value.picked
        if (now.any { it.cd == stop.cd } || now.size >= NearbyBuses.MAX_PICKED) return
        setPicked(now + stop)
    }

    fun unpick(stop: StopMasterEntry) = setPicked(_ui.value.picked.filter { it.cd != stop.cd })

    private fun setPicked(picked: List<StopMasterEntry>) {
        _ui.update { it.copy(picked = picked, query = "", suggestions = emptyList()) }
        viewModelScope.launch { settings.setPickedStopCodes(picked.map { it.cd }) }
        backoffUntilMs = 0 // an explicit action; don't make it wait out an earlier 429
        refresh()
    }

    /** The first fix loads straight away; later ones just move the point the next refresh uses. */
    fun onFix(lat: Double, lon: Double) {
        val first = at == null
        at = lat to lon
        if (first) refresh()
    }

    fun refresh() {
        val stops = index.value?.stops ?: return
        if (_ui.value.loading || nowMs() < backoffUntilMs) return
        _ui.update { it.copy(loading = true) }
        viewModelScope.launch {
            try {
                when (val r = repo.load(stops, at?.first, at?.second, _ui.value.picked) { code -> NearbyBuses.destinationOf(routeMaster.value?.nameOf(code)) }) {
                    NearbyResult.AuthExpired -> onAuthExpired()
                    is NearbyResult.Loaded -> {
                        r.rateLimitedForMs?.let { backoffUntilMs = nowMs() + it }
                        _ui.value = _ui.value.copy(
                            stops = r.stops,
                            loading = false,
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
        fun factory(repo: NearbyRepository, index: StateFlow<StopIndex?>, routeMaster: StateFlow<RouteMaster?>, settings: MapSettings, onAuthExpired: suspend () -> Unit) =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = NearbyViewModel(repo, index, routeMaster, settings, onAuthExpired) as T
            }
    }
}
