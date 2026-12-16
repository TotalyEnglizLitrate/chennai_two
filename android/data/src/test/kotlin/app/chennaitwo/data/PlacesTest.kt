package app.chennaitwo.data

import app.chennaitwo.api.ChennaiOneClient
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlacesTest {
    private val body = """[{"display_name":"T. Nagar, Chennai","lat":"13.0418","lon":"80.2341","extra":1},{"display_name":"bad","lat":"x","lon":"y"}]"""

    private fun stop(code: String, dLat: Double, vt: String = "BUS") = StopMasterEntry(cd = code, nm = code, lt = 13.0 + dLat, ln = 80.0, vt = vt)

    @Test
    fun parsesHitsAndSkipsUnusableOnes() {
        val got = PlaceSearch.parse(body)
        assertEquals(listOf(Place("T. Nagar, Chennai", 13.0418, 80.2341)), got)
    }

    @Test
    fun snapsToTheNearestStopOfTheModeWithinRange() {
        val place = Place("p", 13.0, 80.0)
        val stops = listOf(stop("far", 0.02), stop("near", 0.002), stop("metro", 0.0005, "METRO"))
        assertEquals("near", PlaceSearch.nearestStop(stops, place, VehicleMode.BUS)?.stop?.cd)
        assertEquals("metro", PlaceSearch.nearestStop(stops, place, VehicleMode.METRO)?.stop?.cd)
        assertNull(PlaceSearch.nearestStop(listOf(stop("far", 0.02)), place, VehicleMode.BUS)) // ~2.2 km > 1.5 km
        assertNotNull(PlaceSearch.nearestStop(listOf(stop("far", 0.02, "SUBWAY")), place, VehicleMode.SUBWAY))
    }

    @Test
    fun sendsAnIdentifyingUserAgentOnlyForRealQueriesAndCaches() = runTest {
        var calls = 0
        var ua: String? = null
        var url = ""
        val engine = MockEngine { req -> calls++; ua = req.headers[HttpHeaders.UserAgent]; url = req.url.toString(); respond(body, HttpStatusCode.OK) }
        val waits = mutableListOf<Long>()
        var now = 10_000L
        val search = PlaceSearch(ChennaiOneClient(HttpClient(engine)), "chennai-two-android/test", { now }, { waits += it; now += it })
        assertTrue(search.search("hi").isEmpty()) // too short: no request
        assertEquals(0, calls)
        assertEquals(1, search.search("T Nagar").size)
        assertEquals(1, search.search("t nagar").size) // cached
        assertEquals(1, calls)
        assertEquals("chennai-two-android/test", ua)
        assertTrue(url.contains("q=T+Nagar") && url.contains("bounded=1"))
        search.search("Adyar")
        assertEquals(2, calls)
        assertEquals(listOf(PlaceSearch.MIN_GAP_MS), waits.takeLast(1)) // second real call waited out the gap
    }
}
