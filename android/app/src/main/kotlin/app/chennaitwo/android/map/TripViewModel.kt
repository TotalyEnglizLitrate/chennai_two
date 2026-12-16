package app.chennaitwo.android.map

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.chennaitwo.api.ApiException
import app.chennaitwo.api.LatLon
import app.chennaitwo.api.StopMasterEntry
import app.chennaitwo.api.VehicleMode
import app.chennaitwo.data.NearbyBuses
import app.chennaitwo.data.Place
import app.chennaitwo.data.PlaceSearch
import app.chennaitwo.data.RouteSearch
import app.chennaitwo.data.SearchOutcome
import app.chennaitwo.data.StopIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TripUi(
    val mode: VehicleMode = VehicleMode.BUS,
    val originQuery: String = "",
    val destinationQuery: String = "",
    val originSuggestions: List<StopMasterEntry> = emptyList(),
    val destinationSuggestions: List<StopMasterEntry> = emptyList(),
    /** Results of an explicit OpenStreetMap place search for each box (empty until asked). */
    val originPlaces: List<Place> = emptyList(),
    val destinationPlaces: List<Place> = emptyList(),
    val placeBusy: Boolean = false,
    val placeNote: String? = null,
    val origin: StopMasterEntry? = null,
    val destination: StopMasterEntry? = null,
    val pinA: LatLon? = null,
    val pinB: LatLon? = null,
    val searching: Boolean = false,
    val outcome: SearchOutcome? = null,
    val status: String? = null,
) {
    val canFindStops get() = origin != null && destination != null && !searching
    val canFindPins get() = pinA != null && pinB != null && !searching
}

/** "How do I get from A to B": two stops (any mode) or two map pins (the server snaps them to stops). */
class TripViewModel(
    private val search: RouteSearch,
    private val places: PlaceSearch,
    private val index: StateFlow<StopIndex?>,
    private val onAuthExpired: suspend () -> Unit,
) : ViewModel() {
    private val _ui = MutableStateFlow(TripUi())
    val ui: StateFlow<TripUi> = _ui.asStateFlow()
    private var job: Job? = null

    fun setMode(mode: VehicleMode) {
        if (mode == _ui.value.mode) return
        // Stops of another mode can't be searched together: start over for the new mode.
        clear()
        _ui.update { it.copy(mode = mode) }
    }

    private fun suggest(q: String, mode: VehicleMode) = index.value?.search(q, setOf(mode.api)).orEmpty()

    fun setOriginQuery(q: String) = _ui.update { it.copy(originQuery = q, origin = null, originSuggestions = suggest(q, it.mode), originPlaces = emptyList(), placeNote = null) }
    fun setDestinationQuery(q: String) = _ui.update { it.copy(destinationQuery = q, destination = null, destinationSuggestions = suggest(q, it.mode), destinationPlaces = emptyList(), placeNote = null) }

    private var placeJob: Job? = null

    /** One explicit OpenStreetMap lookup for what is typed in a box; only results that have a stop close by are kept. */
    fun searchPlaces(asOrigin: Boolean) {
        val s = _ui.value
        val q = if (asOrigin) s.originQuery else s.destinationQuery
        val stops = index.value?.stops ?: return
        placeJob?.cancel()
        _ui.update { it.copy(placeBusy = true, placeNote = null) }
        placeJob = viewModelScope.launch {
            try {
                val snapped = places.search(q).filter { PlaceSearch.nearestStop(stops, it, s.mode) != null }
                _ui.update {
                    // Typing again or switching mode while this ran makes the answer stale.
                    if ((if (asOrigin) it.originQuery else it.destinationQuery) != q || it.mode != s.mode) it.copy(placeBusy = false)
                    else it.copy(
                        placeBusy = false,
                        originPlaces = if (asOrigin) snapped else it.originPlaces,
                        destinationPlaces = if (asOrigin) it.destinationPlaces else snapped,
                        placeNote = if (snapped.isEmpty()) "No places with a nearby stop of this type found in the Chennai area." else null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(placeBusy = false, placeNote = "Place search failed (no connection?)") }
            }
        }
    }

    /** A place picked from the results: the nearest stop of the current mode becomes the start or destination. */
    fun pickPlace(place: Place, asOrigin: Boolean) {
        val stops = index.value?.stops ?: return
        val near = PlaceSearch.nearestStop(stops, place, _ui.value.mode) ?: return
        if (asOrigin) pickOrigin(near.stop) else pickDestination(near.stop)
        _ui.update {
            it.copy(
                originPlaces = emptyList(), destinationPlaces = emptyList(),
                placeNote = "Using the stop \"${near.stop.nm}\", ${NearbyBuses.formatDistance(near.distanceM)} from ${place.name.substringBefore(',')}.",
            )
        }
    }

    fun pickOrigin(stop: StopMasterEntry) = _ui.update {
        it.copy(origin = stop, originQuery = stop.nm, originSuggestions = emptyList(), outcome = null, status = null)
    }

    fun pickDestination(stop: StopMasterEntry) = _ui.update {
        it.copy(destination = stop, destinationQuery = stop.nm, destinationSuggestions = emptyList(), outcome = null, status = null)
    }

    /** A stop chosen on the map: it becomes the start (switching mode to the stop's own) or the destination. */
    fun fromMapStop(stop: StopMasterEntry, asOrigin: Boolean) {
        val mode = VehicleMode.entries.firstOrNull { it.api == stop.vt } ?: VehicleMode.BUS
        if (asOrigin && mode != _ui.value.mode) {
            clear()
            _ui.update { it.copy(mode = mode) }
        }
        if (asOrigin) pickOrigin(stop) else pickDestination(stop)
    }

    fun onPins(a: LatLon?, b: LatLon?) = _ui.update { it.copy(pinA = a, pinB = b, outcome = null, status = null) }

    fun findStops() {
        val s = _ui.value
        val from = s.origin ?: return
        val to = s.destination ?: return
        run(if (s.mode == VehicleMode.BUS) "Looking for buses…" else "Looking for trains…") {
            val out = search.stops(from, to, s.mode)
            out to when {
                out.kind == SearchOutcome.Kind.NONE && s.mode != VehicleMode.BUS ->
                    "No direct route between those two stations. For a trip across modes, drop two pins on the map."
                out.kind == SearchOutcome.Kind.NONE -> "No route found, even with transfers (${out.journeys.size} journey(s) returned)."
                out.kind == SearchOutcome.Kind.VIA_JOURNEYS ->
                    "No direct route. ${summary(out)} These come from a journey search, so reaching the destination may need a transfer or a walk."
                else -> summary(out)
            }
        }
    }

    fun findPins() {
        val s = _ui.value
        val a = s.pinA ?: return
        val b = s.pinB ?: return
        run("Looking for buses between your two points…") {
            val out = search.pins(a, b)
            out to if (out.kind == SearchOutcome.Kind.NONE) "No bus routes found between those pins (${out.journeys.size} journey(s) returned, none using a bus)." else summary(out)
        }
    }

    private fun summary(out: SearchOutcome): String {
        val shown = out.routes.size
        return if (out.totalCandidates > shown) "Showing $shown of ${out.totalCandidates} routes." else "$shown route(s) found."
    }

    private fun run(progress: String, block: suspend () -> Pair<SearchOutcome, String>) {
        job?.cancel() // a newer search supersedes an older one still in flight
        _ui.update { it.copy(searching = true, status = progress, outcome = null) }
        job = viewModelScope.launch {
            try {
                val (out, status) = block()
                _ui.update { it.copy(searching = false, outcome = out, status = status) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _ui.update { it.copy(searching = false, status = if (e.isInvalidToken) null else "Search failed: ${e.message}") }
                if (e.isInvalidToken) onAuthExpired()
            } catch (e: Exception) {
                _ui.update { it.copy(searching = false, status = "Search failed (no connection?)") }
            }
        }
    }

    fun clear() {
        job?.cancel()
        placeJob?.cancel()
        _ui.value = TripUi(mode = _ui.value.mode)
    }

    companion object {
        fun factory(search: RouteSearch, places: PlaceSearch, index: StateFlow<StopIndex?>, onAuthExpired: suspend () -> Unit) =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = TripViewModel(search, places, index, onAuthExpired) as T
            }
    }
}
