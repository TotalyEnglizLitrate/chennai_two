package app.chennaitwo.data

import app.chennaitwo.api.ApiJson
import app.chennaitwo.api.BookedJourney
import app.chennaitwo.api.ChennaiOneClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TicketsTest {
    private val now = TicketRules.parseMs("2026-12-13T10:00:00Z")

    private fun leg(order: Int, tag: String, state: String, validTill: String, route: String? = "205", mode: String = "Bus", tier: String? = "ORDINARY") =
        """{"order":$order,"travelMode":"$mode","validTill":"$validTill","bookingStatus":{"tag":"$tag","contents":"$state"},
            "legExtraInfo":{"contents":{"bookingId":"b$order",${if (route != null) "\"routeCode\":\"$route\"," else ""}"routeName":"R$order",
            "originStop":{"code":"S1","name":"A"},"destinationStop":{"code":"S2","name":"B"},
            "selectedServiceTier":${if (tier != null) "{\"serviceTierType\":\"$tier\",\"serviceTierName\":\"x\"}" else "null"}}}}"""

    private fun journey(id: String, status: String, vararg legs: String, qr: String? = null) =
        ApiJson.decodeFromString<BookedJourney>(
            """{"journeyId":"$id","journeyStatus":"$status","isSingleMode":${legs.size == 1},"legs":[${legs.joinToString(",")}]${if (qr != null) ",\"unifiedQR\":$qr" else ""}}""",
        )

    private val future = "2026-12-13T12:00:00Z"
    private val soon = "2026-12-13T10:30:00Z"
    private val past = "2026-12-13T08:00:00Z"

    @Test
    fun timestampsParseWithOrWithoutAZone() {
        assertEquals(now, TicketRules.parseMs("2026-12-13T10:00:00Z"))
        assertEquals(now, TicketRules.parseMs("2026-12-13T15:30:00+05:30"))
        assertEquals(now, TicketRules.parseMs("2026-12-13T15:30:00")) // zone-less = Chennai time
        assertEquals(0, TicketRules.parseMs(null))
        assertEquals(0, TicketRules.parseMs("garbage"))
    }

    @Test
    fun legPhases() {
        val notActivated = journey("j", "INPROGRESS", leg(0, "FRFSTicket", "ACTIVE", future)).legs.single()
        val activated = journey("j", "INPROGRESS", leg(0, "Feedback", "FEEDBACK_PENDING", future)).legs.single()
        val lapsed = journey("j", "INPROGRESS", leg(0, "FRFSTicket", "ACTIVE", past)).legs.single()
        assertEquals(LegPhase.NOT_ACTIVATED, TicketRules.phase(notActivated, now))
        assertEquals(LegPhase.ACTIVATED, TicketRules.phase(activated, now))
        assertEquals(LegPhase.EXPIRED, TicketRules.phase(lapsed, now))
        assertEquals(LegPhase.EXPIRED, TicketRules.phase(notActivated, now, journeyExpired = true))
        val other = journey("j", "INPROGRESS", leg(0, "Initial", "BOOKING_PENDING", future)).legs.single()
        assertEquals(LegPhase.OTHER, TicketRules.phase(other, now))
        assertEquals("booking pending", TicketRules.otherLabel(other))
    }

    @Test
    fun splitsSortsAndDropsNonBusJourneys() {
        val needs = journey("needs", "INPROGRESS", leg(0, "FRFSTicket", "ACTIVE", future))
        val needsSooner = journey("needs-soon", "INPROGRESS", leg(0, "FRFSTicket", "ACTIVE", soon))
        val ridden = journey("ridden", "INPROGRESS", leg(0, "Feedback", "FEEDBACK_PENDING", soon))
        val old1 = journey("old1", "EXPIRED", leg(0, "FRFSTicket", "ACTIVE", past))
        val old2 = journey("old2", "INPROGRESS", leg(0, "FRFSTicket", "ACTIVE", "2026-12-12T08:00:00Z"))
        val metroOnly = journey("metro", "INPROGRESS", leg(0, "FRFSTicket", "ACTIVE", future, route = null, mode = "Metro"))
        val view = TicketRules.split(listOf(ridden, needs, old2, metroOnly, needsSooner, old1), now)
        assertEquals(listOf("needs-soon", "needs", "ridden"), view.active.map { it.journeyId }) // needing activation first, then soonest expiry
        assertEquals(listOf("old1", "old2"), view.past.map { it.journeyId }) // most recent first
    }

    @Test
    fun anExpiredJourneyStatusIsNeverLive() {
        assertEquals(false, TicketRules.isLive(journey("j", "EXPIRED", leg(0, "FRFSTicket", "ACTIVE", future)), now))
    }

    @Test
    fun theQrIsKeptAsTheRawServerJson() {
        val raw = """{"type":"UNIFIED","version":"2","txnId":"t","createdAt":"c","CMRL":[],"CRIS":[],"MTC":[{"bookingId":"b","isRoundTrip":false,"ticketData":["a,b"],"newField":7}],"extra":{"x":1}}"""
        val j = journey("j", "INPROGRESS", leg(0, "FRFSTicket", "ACTIVE", future), qr = raw)
        assertEquals(ApiJson.parseToJsonElement(raw).toString(), j.unifiedQR.toString()) // unknown fields survive
        assertEquals(true, j.unifiedQR!!.jsonObject.containsKey("extra"))
    }

    // --- activation ---

    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val paths = mutableListOf<String>()
    private var clock = now
    private var live = """{"number":"J1","serviceTierType":"ORDINARY","locationUTCTimestamp":"2026-12-13T09:59:50Z","eta":[{"stop_id":"S1","eta_seconds":60}]},
        {"number":"X9","serviceTierType":"ORDINARY","locationUTCTimestamp":"2026-12-13T09:59:50Z"}"""
    private var activateReply: MockRequestHandleScope.() -> HttpResponseData = { respond("""{"journeyId":"j","result":"Success","legs":[]}""", HttpStatusCode.OK, json) }
    private var infoReply: MockRequestHandleScope.() -> HttpResponseData = { respond("""{"journeyId":"j","journeyStatus":"INPROGRESS","legs":[]}""", HttpStatusCode.OK, json) }

    private val engine = MockEngine { req ->
        val path = req.url.encodedPath.removePrefix("/v2")
        paths += path
        when {
            path.endsWith("/multimodal/routeServiceability") -> respond("""{"legs":[{"routeWithLiveVehicles":[{"liveVehicles":[$live]}]}]}""", HttpStatusCode.OK, json)
            path.endsWith("/setOnboardedVehicleDetails") -> activateReply()
            path.endsWith("/booking/info") -> infoReply()
            else -> respond("{}", HttpStatusCode.NotFound)
        }
    }
    private val client = ChennaiOneClient(HttpClient(engine), baseUrl = "https://example.test/v2", token = "t")
    private val repo = ActivationRepository(client) { clock }
    private val busLeg = journey("j", "INPROGRESS", leg(3, "FRFSTicket", "ACTIVE", future)).legs.single()

    private fun activations() = paths.count { it.endsWith("/setOnboardedVehicleDetails") }

    @Test
    fun optionsListViableBusesForTheLegsRouteAndTier() = runTest {
        val o = repo.options(busLeg)
        assertEquals("205", o.routeCode)
        assertEquals("ORDINARY", o.ticketTier)
        assertEquals(listOf("J1", "X9"), o.candidates.map { it.number }) // J1 has an ETA at the boarding stop, so first
    }

    @Test
    fun activatingAViableBusSendsLegOrderAndReturnsFreshInfo() = runTest {
        val o = repo.options(busLeg)
        val r = assertIs<ActivationOutcome.Activated>(repo.activate("j", busLeg, o, " j1 "))
        assertEquals("J1", r.number)
        assertNotNull(r.info)
        assertTrue(paths.any { it == "/multimodal/j/order/3/subleg/1/setOnboardedVehicleDetails" })
        assertTrue(paths.last().endsWith("/booking/info")) // re-read after activating
    }

    @Test
    fun aBusThatIsNotViableIsNeverSent() = runTest {
        val o = repo.options(busLeg)
        val r = assertIs<ActivationOutcome.NotViable>(repo.activate("j", busLeg, o, "NOPE"))
        assertEquals("NOPE", r.number)
        assertEquals(0, activations())
    }

    @Test
    fun aStaleLookupIsRefreshedAndTheChoiceRecheckedBeforeSending() = runTest {
        val o = repo.options(busLeg)
        clock += 60_000
        live = """{"number":"J7","serviceTierType":"ORDINARY","locationUTCTimestamp":"2026-12-13T10:00:55Z"}""" // J1 is gone from the route
        val r = assertIs<ActivationOutcome.NotViable>(repo.activate("j", busLeg, o, "J1"))
        assertEquals(listOf("J7"), r.options.candidates.map { it.number })
        assertEquals(0, activations())
    }

    @Test
    fun aTierRejectionRemovesThatBusFromTheList() = runTest {
        activateReply = { respond("""{"errorCode":"VEHICLE_SERVICE_TIER_UNSERVICEABLE"}""", HttpStatusCode.BadRequest, json) }
        val o = repo.options(busLeg)
        val r = assertIs<ActivationOutcome.TierRejected>(repo.activate("j", busLeg, o, "J1"))
        assertEquals(listOf("X9"), r.options.candidates.map { it.number })
        assertEquals(1, activations()) // asked once, not retried
    }

    @Test
    fun aFailedFollowUpReadDoesNotMakeASuccessLookLikeAFailure() = runTest {
        infoReply = { respond("down", HttpStatusCode.InternalServerError) }
        val o = repo.options(busLeg)
        val r = assertIs<ActivationOutcome.Activated>(repo.activate("j", busLeg, o, "J1"))
        assertEquals(null, r.info)
    }

    @Test
    fun anInvalidTokenIsReported() = runTest {
        activateReply = { respond("""{"errorCode":"INVALID_TOKEN"}""", HttpStatusCode.Unauthorized, json) }
        val o = repo.options(busLeg)
        assertEquals(ActivationOutcome.AuthExpired, repo.activate("j", busLeg, o, "J1"))
    }
}
