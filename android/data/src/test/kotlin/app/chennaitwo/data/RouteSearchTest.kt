package app.chennaitwo.data

import app.chennaitwo.api.ApiException
import app.chennaitwo.api.ChennaiOneClient
import app.chennaitwo.api.LatLon
import app.chennaitwo.api.StopMasterEntry
import app.chennaitwo.api.VehicleMode
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RouteSearchTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val paths = mutableListOf<String>()
    private var directCodes = listOf("r1", "r2")
    private var failRoute: String? = null
    private var authFailsOn: String? = null
    private var journeyBody = """{"searchId":"s","journeys":[]}"""

    private fun routeJson(code: String) =
        """{"code":"$code","shortName":"N$code","longName":"L$code","stops":[{"code":"a","name":"A","lat":13.0,"lon":80.0,"sequenceNum":1}]}"""

    private val engine = MockEngine { req ->
        val path = req.url.encodedPath
        paths += path
        when {
            path.endsWith("/multimodal/routeServiceability") ->
                respond("""{"alternateRouteCodes":${directCodes.joinToString(prefix = "[", postfix = "]") { "\"$it\"" }}}""", HttpStatusCode.OK, json)
            path.contains("/frfs/route/") -> {
                val code = path.substringAfter("/frfs/route/").trimEnd('/')
                when (code) {
                    failRoute -> respond("""{"errorCode":"NOT_FOUND"}""", HttpStatusCode.NotFound, json)
                    authFailsOn -> respond("""{"errorCode":"INVALID_TOKEN"}""", HttpStatusCode.Unauthorized, json)
                    else -> respond(routeJson(code), HttpStatusCode.OK, json)
                }
            }
            path.endsWith("/maps/getPlaceName") -> respond("""[{"formattedAddress":"X, Chennai"}]""", HttpStatusCode.OK, json)
            path.endsWith("/multimodalSearch") -> respond(journeyBody, HttpStatusCode.OK, json)
            else -> respond("{}", HttpStatusCode.NotFound)
        }
    }
    private val client = ChennaiOneClient(HttpClient(engine), baseUrl = "https://example.test/v2", token = "t")
    private val search = RouteSearch(client, RouteCatalog(client))

    private fun stop(code: String, vt: String = "BUS") = StopMasterEntry(cd = code, nm = "Stop $code", lt = 13.0, ln = 80.0, vt = vt)

    private val transferJourney = """{"searchId":"s","journeys":[{"journeyId":"j1","journeyLegs":[
        {"journeyMode":"Bus","routeDetails":[{"routeCode":"t1","alternateRouteIds":["t2"],"alternateShortNames":["9"],"fromStationCode":"X","toStationCode":"Y"}]}]}]}"""

    @Test
    fun directRoutesAreLoadedWithTheSearchedStopPair() = runTest {
        val out = search.stops(stop("A"), stop("B"), VehicleMode.BUS)
        assertEquals(SearchOutcome.Kind.DIRECT, out.kind)
        assertEquals(listOf("r1", "r2"), out.routes.map { it.code })
        assertEquals(StopPair("A", "B"), out.legPairs["r2"])
        assertEquals(false, paths.any { it.endsWith("/multimodalSearch") }) // no fallback needed
    }

    @Test
    fun noDirectRouteFallsBackToTheJourneySearchAtTheStopCoordinates() = runTest {
        directCodes = emptyList()
        journeyBody = transferJourney
        val out = search.stops(stop("A"), stop("B"), VehicleMode.BUS)
        assertEquals(SearchOutcome.Kind.VIA_JOURNEYS, out.kind)
        assertEquals(listOf("t1", "t2"), out.routes.map { it.code })
        assertEquals(1, out.journeys.size)
        assertEquals(StopPair("X", "Y"), out.legPairs["t2"]) // alternates share the leg's pair
    }

    @Test
    fun nothingFoundAnywhereIsNone() = runTest {
        directCodes = emptyList()
        val out = search.stops(stop("A"), stop("B"), VehicleMode.BUS)
        assertEquals(SearchOutcome.Kind.NONE, out.kind)
        assertEquals(emptyList(), out.routes)
    }

    @Test
    fun candidatesAreCappedAtTheOverlayPalette() = runTest {
        directCodes = (1..15).map { "r$it" }
        val out = search.stops(stop("A"), stop("B"), VehicleMode.BUS)
        assertEquals(RouteSearch.MAX_OVERLAY_ROUTES, out.routes.size)
        assertEquals(15, out.totalCandidates)
        assertEquals(RouteSearch.MAX_OVERLAY_ROUTES, paths.count { it.contains("/frfs/route/") })
    }

    @Test
    fun oneRouteThatFailsToLoadDoesNotHideTheOthers() = runTest {
        failRoute = "r1"
        val out = search.stops(stop("A"), stop("B"), VehicleMode.BUS)
        assertEquals(listOf("r2"), out.routes.map { it.code })
    }

    @Test
    fun anInvalidTokenIsNotSwallowed() = runTest {
        authFailsOn = "r2"
        assertFailsWith<ApiException> { search.stops(stop("A"), stop("B"), VehicleMode.BUS) }
    }

    @Test
    fun railUsesTheJourneySearchNotTheStopPairCall() = runTest {
        journeyBody = """{"searchId":"s","journeys":[{"journeyId":"j","journeyLegs":[
            {"journeyMode":"Metro","routeDetails":[{"routeCode":"m1","alternateShortNames":["Blue"],"fromStationCode":"M1","toStationCode":"M2"}]}]}]}"""
        val out = search.stops(stop("M1", "METRO"), stop("M2", "METRO"), VehicleMode.METRO)
        assertEquals(listOf("m1"), out.routes.map { it.code })
        assertEquals(VehicleMode.METRO, out.mode)
        assertEquals(false, paths.any { it.endsWith("/multimodal/routeServiceability") })
        assertEquals(true, paths.any { it.contains("/frfs/route/m1") })
    }

    @Test
    fun pinSearchGeocodesBothPinsThenSearches() = runTest {
        journeyBody = transferJourney
        val out = search.pins(LatLon(13.0, 80.0), LatLon(13.1, 80.1))
        assertEquals(2, paths.count { it.endsWith("/maps/getPlaceName") })
        assertEquals(listOf("t1", "t2"), out.routes.map { it.code })
    }

    @Test
    fun theCatalogCachesRouteShapes() = runTest {
        search.stops(stop("A"), stop("B"), VehicleMode.BUS)
        val first = paths.count { it.contains("/frfs/route/") }
        search.stops(stop("A"), stop("B"), VehicleMode.BUS)
        assertEquals(first, paths.count { it.contains("/frfs/route/") })
    }
}
