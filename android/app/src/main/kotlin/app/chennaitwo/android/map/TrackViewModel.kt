package app.chennaitwo.android.map

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.chennaitwo.api.ApiException
import app.chennaitwo.api.ChennaiOneClient
import app.chennaitwo.api.LiveRouteVehicle
import app.chennaitwo.api.RouteDetails
import app.chennaitwo.data.LiveBuses
import app.chennaitwo.data.LiveUpdate
import app.chennaitwo.data.RouteCatalog
import app.chennaitwo.data.RouteMasterRepository
import app.chennaitwo.data.RouteVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TrackUi(
    val query: String = "",
    val suggestions: List<String> = emptyList(),
    val busNumber: String? = null,
    /** Every direction/branch of [busNumber]; the rider picks when there is more than one. */
    val variants: List<RouteVariant> = emptyList(),
    val selectedCode: String? = null,
    val route: RouteDetails? = null,
    val vehicles: List<LiveRouteVehicle> = emptyList(),
    val status: String? = null,
    val masterReady: Boolean = false,
    /** The bus whose info card is open. */
    val selectedBus: String? = null,
    /** When set, only this bus is drawn (tracking one ticketed bus on its own). */
    val only: String? = null,
) {
    val shownVehicles: List<LiveRouteVehicle> get() = if (only == null) vehicles else vehicles.filter { it.number == only }
    val selectedVehicle: LiveRouteVehicle? get() = selectedBus?.let { n -> vehicles.firstOrNull { it.number == n } }
}

/** Bus-number lookup, route loading and live tracking of one route at a time. */
class TrackViewModel(
    private val client: ChennaiOneClient,
    private val catalog: RouteCatalog,
    private val routeMaster: RouteMasterRepository,
    private val onAuthExpired: suspend () -> Unit,
) : ViewModel() {
    private val _ui = MutableStateFlow(TrackUi())
    val ui: StateFlow<TrackUi> = _ui.asStateFlow()

    private var loadJob: Job? = null
    private var startJob: Job? = null

    /** Loads (and, when stale, refreshes) the route master. Called whenever the map screen appears. */
    fun start() {
        if (startJob?.isActive == true) return
        startJob = viewModelScope.launch {
            try {
                routeMaster.ensure()
                _ui.update { it.copy(masterReady = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isInvalidToken) onAuthExpired()
                else _ui.update { it.copy(status = "Couldn't load bus routes: ${e.message}") }
            } catch (e: Exception) {
                _ui.update { it.copy(status = "Couldn't load bus routes (no connection?)") }
            }
        }
    }

    fun setQuery(q: String) {
        val master = routeMaster.master.value
        _ui.update { it.copy(query = q, suggestions = master?.suggest(q).orEmpty()) }
    }

    /** A bus number was typed or picked: find its directions and show the first. */
    fun pickNumber(number: String) {
        val variants = routeMaster.master.value?.lookup(number).orEmpty()
        if (variants.isEmpty()) {
            _ui.update { it.copy(status = "No bus route \"${number.trim()}\"", suggestions = emptyList()) }
            return
        }
        _ui.update {
            it.copy(query = number.trim(), suggestions = emptyList(), busNumber = number.trim(), variants = variants, only = null, selectedBus = null,
                status = if (variants.size > 1) "\"${number.trim()}\" has ${variants.size} directions/branches. Pick one below." else null)
        }
        selectVariant(variants.first().code)
    }

    fun selectVariant(code: String) {
        loadJob?.cancel()
        // Drop the previous route's buses at once rather than waiting for the next poll.
        _ui.update { it.copy(selectedCode = code, vehicles = emptyList()) }
        loadJob = viewModelScope.launch {
            try {
                val route = catalog.route(code)
                _ui.update { it.copy(route = route, status = "${route.shortName}: ${route.stops.size} stops.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.isInvalidToken) onAuthExpired() else _ui.update { it.copy(status = "Couldn't load the route: ${e.message}") }
            } catch (e: Exception) {
                _ui.update { it.copy(status = "Couldn't load the route (no connection?)") }
            }
        }
    }

    fun clear() {
        loadJob?.cancel()
        _ui.update { TrackUi(masterReady = it.masterReady) }
    }

    /** Tapping a bus opens its info card; tapping it again closes it. */
    fun onVehicleTapped(number: String) = _ui.update { it.copy(selectedBus = if (it.selectedBus == number) null else number) }

    fun closeBus() = _ui.update { it.copy(selectedBus = null) }

    /** Show just [number] on [routeCode] (a ticketed bus); [clear] or a new search goes back to everything. */
    fun trackBus(routeCode: String, number: String) {
        _ui.update { it.copy(only = number, selectedBus = number, variants = emptyList()) }
        selectVariant(routeCode)
    }

    /** Switch between one bus and every bus on the route. */
    fun setOnly(number: String?) = _ui.update { it.copy(only = number) }

    /** Picking a direction by hand goes back to showing every bus. */
    fun chooseVariant(code: String) {
        _ui.update { it.copy(only = null, selectedBus = null) }
        selectVariant(code)
    }

    /** Collect only while the screen is visible. */
    fun live(code: String): Flow<LiveUpdate> = LiveBuses.poll(client, code)

    fun onLive(update: LiveUpdate) {
        when (update) {
            is LiveUpdate.Vehicles -> _ui.update {
                val name = it.route?.shortName ?: it.busNumber.orEmpty()
                it.copy(vehicles = update.vehicles, status = if (it.only != null) "${it.only}: " + (if (update.vehicles.any { v -> v.number == it.only }) "live on $name." else "not reporting a position right now.") else "$name: ${update.vehicles.size} live bus(es) on this route.")
            }
            is LiveUpdate.Problem -> _ui.update { it.copy(status = "${update.message}. Retrying in ${update.retryInMs / 1000}s.") }
            LiveUpdate.AuthExpired -> viewModelScope.launch { onAuthExpired() }
        }
    }

    companion object {
        fun factory(client: ChennaiOneClient, catalog: RouteCatalog, routeMaster: RouteMasterRepository, onAuthExpired: suspend () -> Unit) =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = TrackViewModel(client, catalog, routeMaster, onAuthExpired) as T
            }
    }
}
