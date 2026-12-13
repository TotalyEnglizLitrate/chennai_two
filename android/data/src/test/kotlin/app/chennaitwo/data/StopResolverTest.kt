package app.chennaitwo.data

import app.chennaitwo.api.RouteDetails
import app.chennaitwo.api.RouteStop
import app.chennaitwo.api.StopMasterEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StopResolverTest {
    private fun rs(code: String, name: String, lat: Double, lon: Double) = RouteStop(code = code, name = name, lat = lat, lon = lon)
    private fun se(code: String, name: String, lat: Double, lon: Double) = StopMasterEntry(cd = code, nm = name, lt = lat, ln = lon)

    private val route = RouteDetails(
        code = "r",
        stops = listOf(rs("A", "Guindy Bus Stand", 13.0100, 80.2200), rs("B", "Saidapet", 13.0200, 80.2300), rs("C", "T.Nagar", 13.0400, 80.2300)),
    )

    private val index = StopIndex(
        listOf(
            se("A", "Guindy Bus Stand", 13.0100, 80.2200),
            se("X1", "GUINDY  bus-stand", 13.0150, 80.2250), // other code, same name once normalised
            se("X2", "Some Other Name", 13.0201, 80.2301), // ~15 m from Saidapet
            se("X3", "Far Away", 13.2000, 80.2300),
        ),
    )

    @Test
    fun exactCodeWins() = assertEquals("A", StopResolver.onRoute(route, "A", index)?.code)

    @Test
    fun sameNameUnderAnotherCode() = assertEquals("A", StopResolver.onRoute(route, "X1", index)?.code)

    @Test
    fun nearestStopWithin400Metres() = assertEquals("B", StopResolver.onRoute(route, "X2", index)?.code)

    @Test
    fun tooFarOrUnknownIsNull() {
        assertNull(StopResolver.onRoute(route, "X3", index))
        assertNull(StopResolver.onRoute(route, "nope", index))
        assertNull(StopResolver.onRoute(route, "X1", null))
    }

    @Test
    fun aPairNeedsBothEnds() {
        assertEquals("A" to "B", StopResolver.pairOnRoute(route, StopPair("A", "B"), index)?.let { it.first.code to it.second.code })
        assertNull(StopResolver.pairOnRoute(route, StopPair("A", "X3"), index))
    }
}
