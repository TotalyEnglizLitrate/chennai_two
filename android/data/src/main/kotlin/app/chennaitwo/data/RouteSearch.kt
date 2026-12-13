package app.chennaitwo.data

import app.chennaitwo.api.ApiException
import app.chennaitwo.api.ChennaiOneClient
import app.chennaitwo.api.Journey
import app.chennaitwo.api.LatLon
import app.chennaitwo.api.PinSearchBusLeg
import app.chennaitwo.api.PinSearchResult
import app.chennaitwo.api.RouteDetails
import app.chennaitwo.api.StopMasterEntry
import app.chennaitwo.api.VehicleMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.util.concurrent.ConcurrentHashMap

/** Route shapes by code, kept for the session: every search and every bus-number lookup shares them. */
class RouteCatalog(private val client: ChennaiOneClient) {
    private val cache = ConcurrentHashMap<String, RouteDetails>()

    suspend fun route(code: String, mode: VehicleMode = VehicleMode.BUS): RouteDetails {
        val key = "${mode.api}:$code"
        cache[key]?.let { return it }
        return client.frfsRoute(code, "Chennai", mode).also { cache[key] = it }
    }
}

/** The stops a search asked about, per route: what a ticket for that route would be bought between. */
data class StopPair(val from: String, val to: String)

data class SearchOutcome(
    /** The routes to draw, in the order found (at most [RouteSearch.MAX_OVERLAY_ROUTES]). */
    val routes: List<RouteDetails>,
    val legPairs: Map<String, StopPair>,
    val journeys: List<Journey>,
    val kind: Kind,
    /** How many candidate routes the backend returned before the cap. */
    val totalCandidates: Int,
    val mode: VehicleMode = VehicleMode.BUS,
) {
    enum class Kind {
        /** The backend knows routes connecting the two stops. */
        DIRECT,
        /** No direct route: these came from a journey search, so a transfer or a walk may be needed. */
        VIA_JOURNEYS,
        NONE,
    }
}

/**
 * The three ways to ask "how do I get from A to B": two stops, two map pins, or two stations of a rail
 * mode. All three end in the same shape, so the screen draws them the same way.
 */
class RouteSearch(private val client: ChennaiOneClient, private val catalog: RouteCatalog) {
    companion object {
        /** Cap on routes drawn per search: each costs a `frfsRoute` call and the palette is this long. */
        const val MAX_OVERLAY_ROUTES = 10
    }

    /** Stop to stop. Buses try the backend's direct routes first and fall back to a journey search for transfers. */
    suspend fun stops(from: StopMasterEntry, to: StopMasterEntry, mode: VehicleMode): SearchOutcome {
        if (mode != VehicleMode.BUS) {
            // The stop-pair call fails for rail: the app uses its journey search instead.
            val rail = client.railJourneysBetweenStops(
                mode,
                ChennaiOneClient.StopPoint(from.cd, from.nm, from.lt, from.ln),
                ChennaiOneClient.StopPoint(to.cd, to.nm, to.lt, to.ln),
            )
            return outcome(rail, mode, SearchOutcome.Kind.DIRECT)
        }
        val direct = client.routesBetweenStops(from.cd, to.cd).alternateRouteCodes.orEmpty()
        if (direct.isNotEmpty()) {
            val pair = StopPair(from.cd, to.cd)
            return load(direct, direct.associateWith { pair }, emptyList(), SearchOutcome.Kind.DIRECT, mode)
        }
        // No direct route: ask the journey search at the stops' coordinates, which finds transfers and walks.
        val viaPins = client.routesBetweenPins(LatLon(from.lt, from.ln), LatLon(to.lt, to.ln))
        return outcome(viaPins, mode, SearchOutcome.Kind.VIA_JOURNEYS)
    }

    /** Pin to pin: the server snaps both pins to stops itself. */
    suspend fun pins(start: LatLon, end: LatLon): SearchOutcome =
        outcome(client.routesBetweenPins(start, end), VehicleMode.BUS, SearchOutcome.Kind.DIRECT)

    private suspend fun outcome(r: PinSearchResult, mode: VehicleMode, kind: SearchOutcome.Kind): SearchOutcome =
        load(r.routeCodes, legPairs(r.busLegs), r.journeys, if (r.routeCodes.isEmpty()) SearchOutcome.Kind.NONE else kind, mode)

    /** For each route code (a leg's own and its alternates), the first stop pair a leg searched it with. */
    private fun legPairs(legs: List<PinSearchBusLeg>): Map<String, StopPair> {
        val pairs = LinkedHashMap<String, StopPair>()
        for (leg in legs) {
            val pair = StopPair(leg.fromStationCode, leg.toStationCode)
            for (code in listOf(leg.routeCode) + leg.alternateRouteCodes) pairs.putIfAbsent(code, pair)
        }
        return pairs
    }

    private suspend fun load(
        codes: List<String>,
        pairs: Map<String, StopPair>,
        journeys: List<Journey>,
        kind: SearchOutcome.Kind,
        mode: VehicleMode,
    ): SearchOutcome {
        val capped = codes.distinct().take(MAX_OVERLAY_ROUTES)
        val routes = coroutineScope {
            capped.map { code ->
                async {
                    try {
                        catalog.route(code, mode)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: ApiException) {
                        if (e.isInvalidToken) throw e
                        null // one route that won't load shouldn't hide the rest
                    }
                }
            }.awaitAll()
        }.filterNotNull()
        return SearchOutcome(routes, pairs, journeys, kind, codes.distinct().size, mode)
    }
}
