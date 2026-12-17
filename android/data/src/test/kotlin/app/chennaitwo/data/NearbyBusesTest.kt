package app.chennaitwo.data

import app.chennaitwo.api.ChennaiOneClient
import app.chennaitwo.api.PassingRoute
import app.chennaitwo.api.PassingVehicle
import app.chennaitwo.api.StopMasterEntry
import app.chennaitwo.api.VehicleEta
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NearbyBusesTest {
    // 0.001 degrees of latitude is about 111 m.
    private fun stop(code: String, dLat: Double, vt: String = "BUS") = StopMasterEntry(cd = code, nm = code, lt = 13.0 + dLat, ln = 80.0, vt = vt)
    private fun vehicle(n: String, eta: Long?) = PassingVehicle(n, "Ordinary", null, eta?.let { VehicleEta(etaSeconds = it) })

    @Test
    fun keepsBusStopsWithinRadiusNearestFirst() {
        val stops = listOf(stop("far", 0.006), stop("b", 0.003), stop("a", 0.001), stop("metro", 0.0005, "METRO"))
        assertEquals(listOf("a", "b"), NearbyBuses.stopsWithin(stops, 13.0, 80.0).map { it.stop.cd })
    }

    @Test
    fun capsHowManyStopsAreQueried() {
        val stops = (1..20).map { stop("s$it", it * 0.0001) }
        val near = NearbyBuses.stopsWithin(stops, 13.0, 80.0)
        assertEquals(NearbyBuses.MAX_STOPS, near.size)
        assertEquals("s1", near.first().stop.cd)
    }

    @Test
    fun arrivalsAreSoonestFirstAndSkipTerminatingRoutesAndMissingEtas() {
        val routes = listOf(
            PassingRoute("r1", "19", liveVehicles = listOf(vehicle("B", 600), vehicle("A", 120), vehicle("NoEta", null))),
            PassingRoute("r2", "7H", liveVehicles = listOf(vehicle("C", 30))),
            PassingRoute("r3", "5", isLastStop = true, liveVehicles = listOf(vehicle("D", 10))),
            PassingRoute("r4", "9", liveVehicles = null),
        )
        val got = NearbyBuses.arrivalsFrom(routes)
        assertEquals(listOf("C", "A", "B"), got.map { it.vehicleNumber })
        assertEquals("7H", got.first().shortName)
    }

    @Test
    fun pickedStopsComeFirstAndAreNotRepeatedAmongTheNearbyOnes() {
        val stops = listOf(stop("a", 0.001), stop("b", 0.002), stop("far", 0.05))
        val got = NearbyBuses.stopsToQuery(stops, 13.0, 80.0, listOf(stops[2], stops[0]))
        assertEquals(listOf("far", "a", "b"), got.map { it.stop.cd })
        assertEquals(listOf(true, true, false), got.map { it.picked })
        assertTrue(got.all { it.distanceM != null })
    }

    @Test
    fun pickedStopsWorkWithoutALocation() {
        val stops = listOf(stop("a", 0.001), stop("b", 0.002))
        val got = NearbyBuses.stopsToQuery(stops, null, null, listOf(stops[1]))
        assertEquals(listOf("b"), got.map { it.stop.cd })
        assertNull(got.single().distanceM)
        assertTrue(NearbyBuses.stopsToQuery(stops, null, null, emptyList()).isEmpty())
    }

    @Test
    fun scheduledSkipsRunningBusesPastTimesAndTerminatingRoutes() {
        val now = 1_800_000_000_000L
        fun sched(n: String, unixSec: Long?, eta: Long = 0) = PassingVehicle(n, "Ordinary", null, VehicleEta(etaSeconds = eta, arrivalTimeUnix = unixSec))
        val routes = listOf(
            PassingRoute(
                "r1", "19",
                liveVehicles = listOf(vehicle("LIVE", 100)),
                schedules = listOf(sched("LIVE", now / 1000 + 60), sched("B", now / 1000 + 1800), sched("A", now / 1000 + 600), sched("Past", now / 1000 - 600), sched("NoTime", null)),
            ),
            PassingRoute("r2", "5", isLastStop = true, schedules = listOf(sched("X", now / 1000 + 60))),
        )
        val got = NearbyBuses.scheduledFrom(routes, now)
        assertEquals(listOf(now + 600_000, now + 1_800_000), got.map { it.atMs })
        assertEquals("19", got.first().shortName)
    }

    @Test
    fun destinationComesFromTheLongNameAndFiltersBuses() {
        assertEquals("KILAMBAKKAM BUS TERMINUS", NearbyBuses.destinationOf("ISLAND GROUND To KILAMBAKKAM BUS TERMINUS"))
        assertEquals("B", NearbyBuses.destinationOf("A to X to B"))
        assertNull(NearbyBuses.destinationOf("No separator"))
        assertNull(NearbyBuses.destinationOf(null))

        val names = mapOf("r1" to "A To Tambaram", "r2" to "A To Broadway")
        val routes = listOf(
            PassingRoute("r1", "19", liveVehicles = listOf(vehicle("X", 100))),
            PassingRoute("r2", "7H", liveVehicles = listOf(vehicle("Y", 200))),
        )
        val stop = StopArrivals(WatchedStop(stop("s", 0.0), 0.0), NearbyBuses.arrivalsFrom(routes) { names[it]?.let(NearbyBuses::destinationOf) })
        assertEquals(listOf("Broadway", "Tambaram"), NearbyBuses.destinations(listOf(stop)))
        val only = NearbyBuses.filter(listOf(stop), "Tambaram").single()
        assertEquals(listOf("X"), only.arrivals!!.map { it.vehicleNumber })
        assertEquals(2, NearbyBuses.filter(listOf(stop), null).single().arrivals!!.size)
    }

    @Test
    fun aRouteFilterKeepsOnlyThatRoutesBuses() {
        val routes = listOf(
            PassingRoute("r1", "19", liveVehicles = listOf(vehicle("X", 100))),
            PassingRoute("r2", "7H", liveVehicles = listOf(vehicle("Y", 200))),
        )
        val stop = StopArrivals(WatchedStop(stop("s", 0.0), 0.0), NearbyBuses.arrivalsFrom(routes))
        assertEquals(listOf("Y"), NearbyBuses.filter(listOf(stop), null, "r2").single().arrivals!!.map { it.vehicleNumber })
        assertTrue(NearbyBuses.filter(listOf(stop), "nowhere", "r2").single().arrivals!!.isEmpty())
    }

    @Test
    fun formatsEtas() {
        assertEquals("Due", NearbyBuses.formatEta(40))
        assertEquals("7 min", NearbyBuses.formatEta(420))
        assertEquals("1 h 5 min", NearbyBuses.formatEta(3900))
    }

    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private fun repo(responder: io.ktor.client.engine.mock.MockRequestHandleScope.(String) -> io.ktor.client.request.HttpResponseData): NearbyRepository {
        val engine = MockEngine { responder(it.url.encodedPath) }
        return NearbyRepository(ChennaiOneClient(HttpClient(engine), baseUrl = "https://example.test/v2", token = "t"))
    }

    @Test
    fun loadsEachNearbyStopAndToleratesOneFailing() = runTest {
        val body = """[{"routeCode":"r1","routeShortName":"19","isLastStop":false,"liveVehicles":[{"vehicleNumber":"A","serviceTierName":"Ordinary","eta":{"eta_seconds":90}}]}]"""
        val r = repo { path -> if (path.contains("bad")) respond("boom", HttpStatusCode.InternalServerError) else respond(body, HttpStatusCode.OK, json) }
        val got = assertIs<NearbyResult.Loaded>(r.load(listOf(stop("good", 0.001), stop("bad", 0.002)), 13.0, 80.0))
        assertEquals("A", got.stops[0].arrivals!!.single().vehicleNumber)
        assertNull(got.stops[1].arrivals)
        assertNull(got.rateLimitedForMs)
    }

    @Test
    fun reportsRateLimitWait() = runTest {
        val r = repo { respond("slow", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "20")) }
        val got = assertIs<NearbyResult.Loaded>(r.load(listOf(stop("a", 0.001)), 13.0, 80.0))
        assertEquals(21_000L, got.rateLimitedForMs)
        assertTrue(got.stops.all { it.arrivals == null })
    }

    @Test
    fun anInvalidTokenAbortsSoTheCallerCanSignOut() = runTest {
        val r = repo { respond("""{"errorCode":"INVALID_TOKEN"}""", HttpStatusCode.Unauthorized, json) }
        assertIs<NearbyResult.AuthExpired>(r.load(listOf(stop("a", 0.001)), 13.0, 80.0))
    }
}
