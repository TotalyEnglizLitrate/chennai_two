@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package app.chennaitwo.data

import app.chennaitwo.api.ApiJson
import app.chennaitwo.api.BusServiceTier
import app.chennaitwo.api.ChennaiOneClient
import app.chennaitwo.api.FrfsQuote
import app.chennaitwo.api.FrfsQuoteCategory
import app.chennaitwo.api.InitiatedJourney
import app.chennaitwo.api.InitiatedLeg
import app.chennaitwo.api.InitiatedLegExtra
import app.chennaitwo.api.InitiatedLegExtraInfo
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** All offline. Nothing here can reach a payment gateway or the live API. */
class BookingRepositoryTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val requests = mutableListOf<Pair<String, String>>() // path to body
    private var handler: MockRequestHandleScope.(path: String, n: Int) -> HttpResponseData = { _, _ -> respond("{}", HttpStatusCode.OK, json) }
    private var calls = 0

    private val engine = MockEngine { req ->
        calls++
        requests += req.url.encodedPath.removePrefix("/v2") to req.body.toByteArray().decodeToString()
        handler(req.url.encodedPath.removePrefix("/v2"), calls)
    }
    private val client = ChennaiOneClient(HttpClient(engine), baseUrl = "https://example.test/v2", token = "t")
    private val repo = BookingRepository(client)

    private fun searchBody(vararg tiers: Pair<String, Double>) =
        """{"searchId":"s","quotes":[${tiers.joinToString(",") { (t, p) ->
            """{"quoteId":"q-$t","price":$p,"quantity":1,"serviceTierType":"$t","serviceTierName":"${t.lowercase()}","categories":[{"categoryId":"adult","categoryName":"ADULT"}]}"""
        }}]}"""

    // --- single route ---

    @Test
    fun fareMultipliesThePerPersonPriceAndPicksTheChosenTier() = runTest {
        handler = { _, _ -> respond(searchBody("ORDINARY" to 12.5, "AC" to 30.0), HttpStatusCode.OK, json) }
        val r = repo.fare("r1", "A", "B", 3, BusServiceTier.AC, "dev")
        val q = assertIs<FareResult.Quoted>(r)
        assertEquals("q-AC", q.quote.quoteId)
        assertEquals(90.0, q.total)
        assertEquals(3, q.quantity)
        val sent = ApiJson.parseToJsonElement(requests.single().second).jsonObject
        assertEquals("dev", sent["imeiNumber"]!!.jsonPrimitive.content)
        assertEquals("AC", sent["serviceTier"]!!.jsonPrimitive.content)
    }

    @Test
    fun fareRoundsToPaise() = runTest {
        handler = { _, _ -> respond(searchBody("ORDINARY" to 7.3333), HttpStatusCode.OK, json) }
        val q = assertIs<FareResult.Quoted>(repo.fare("r", "A", "B", 3, BusServiceTier.ORDINARY, "d"))
        assertEquals(22.0, q.total)
    }

    @Test
    fun aMissingTierReportsWhatIsOffered() = runTest {
        handler = { _, _ -> respond(searchBody("ORDINARY" to 10.0), HttpStatusCode.OK, json) }
        val r = assertIs<FareResult.NoFare>(repo.fare("r", "A", "B", 1, BusServiceTier.EXECUTIVE, "d"))
        assertEquals("Delux", r.tierName)
        assertEquals(listOf("ordinary"), r.offered)
    }

    @Test
    fun quantityIsClampedToFour() = runTest {
        handler = { _, _ -> respond(searchBody("ORDINARY" to 10.0), HttpStatusCode.OK, json) }
        val q = assertIs<FareResult.Quoted>(repo.fare("r", "A", "B", 9, BusServiceTier.ORDINARY, "d"))
        assertEquals(4, q.quantity)
        assertEquals(40.0, q.total)
        assertEquals(1, BookingRepository.clampQuantity(0))
    }

    @Test
    fun buyConfirmsTheQuoteWithItsQuantityAndExposesThePaymentPage() = runTest {
        handler = { path, _ ->
            if (path.contains("/frfs/quote/v2/")) respond(
                """{"bookingId":"b1","status":"PAYMENT_PENDING","payment":{"status":"NEW","paymentOrder":{"order_id":"o","payment_links":{"web":"https://pay.test/x"}}}}""",
                HttpStatusCode.OK, json,
            ) else respond("{}", HttpStatusCode.OK, json)
        }
        val quote = FareResult.Quoted(FrfsQuote(quoteId = "q9", categories = listOf(FrfsQuoteCategory(categoryId = "adult"))), 2, 20.0, "Ordinary", "ADULT")
        val booking = repo.buy(quote)
        assertEquals("https://pay.test/x", BookingRepository.paymentUrl(booking))
        assertEquals("/frfs/quote/v2/q9/confirm", requests.single().first.substringBefore("?"))
        val body = ApiJson.parseToJsonElement(requests.single().second).jsonObject
        assertEquals(2, body["ticketQuantity"]!!.jsonPrimitive.content.toInt())
        assertEquals("adult", body["offered"]!!.jsonArray.single().jsonObject["quoteCategoryId"]!!.jsonPrimitive.content)
    }

    @Test
    fun bookingWatchWaitsThenFinishes() = runTest {
        handler = { _, n -> respond("""{"bookingId":"b","status":"${if (n < 3) "PAYMENT_PENDING" else "CONFIRMED"}","tickets":[{"ticketNumber":"T1","status":"ACTIVE"}]}""", HttpStatusCode.OK, json) }
        val got = repo.watchBooking("b", 0) { currentTime }.toList()
        assertEquals(listOf(BookingWatch.Waiting, BookingWatch.Waiting), got.take(2))
        assertEquals("CONFIRMED", assertIs<BookingWatch.Done>(got[2]).booking.status)
        assertEquals(10_000L, currentTime)
    }

    @Test
    fun bookingWatchGivesUpAfterTenMinutes() = runTest {
        handler = { _, _ -> respond("""{"bookingId":"b","status":"PAYMENT_PENDING"}""", HttpStatusCode.OK, json) }
        val got = repo.watchBooking("b", 0) { currentTime }.toList()
        assertEquals(BookingWatch.TimedOut, got.last())
        assertTrue(currentTime > BookingRepository.WATCH_TIMEOUT_MS)
    }

    @Test
    fun bookingWatchBacksOffOnRateLimitThenRecovers() = runTest {
        handler = { _, n ->
            if (n == 1) respond("slow", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "10"))
            else respond("""{"bookingId":"b","status":"CONFIRMED"}""", HttpStatusCode.OK, json)
        }
        val got = repo.watchBooking("b", 0) { currentTime }.toList()
        assertEquals(11_000L, assertIs<BookingWatch.Problem>(got[0]).retryInMs)
        assertIs<BookingWatch.Done>(got[1])
    }

    @Test
    fun bookingWatchStopsOnAnInvalidToken() = runTest {
        handler = { _, _ -> respond("""{"errorCode":"INVALID_TOKEN"}""", HttpStatusCode.Unauthorized, json) }
        assertEquals(listOf(BookingWatch.AuthExpired), repo.watchBooking("b", 0) { currentTime }.toList())
        assertEquals(1, calls)
    }

    // --- journeys ---

    private fun legOf(order: Int, mode: String, bookable: Boolean = true) = InitiatedLeg(
        order = order, travelMode = mode, bookingAllowed = bookable,
        legExtraInfo = InitiatedLegExtraInfo(InitiatedLegExtra(categories = if (bookable) listOf(FrfsQuoteCategory(categoryId = "c$order")) else null)),
    )

    @Test
    fun planCapsAtTheTightestModeAndSkipsSubwayAndWalk() {
        val bus = BookingRepository.plan(InitiatedJourney("j", legs = listOf(legOf(0, "Walk", false), legOf(1, "Bus"), legOf(2, "Metro"))))
        assertEquals(4, bus.maxQuantity) // bus 4 beats metro 5
        assertEquals(listOf(1, 2), bus.bookableLegs.map { it.order })

        val metroOnly = BookingRepository.plan(InitiatedJourney("j", legs = listOf(legOf(0, "Metro"))))
        assertEquals(5, metroOnly.maxQuantity)
        assertEquals(5, metroOnly.clamp(9))
        assertEquals(1, metroOnly.clamp(0))

        val trainOnly = BookingRepository.plan(InitiatedJourney("j", legs = listOf(legOf(0, "Subway"))))
        assertEquals(false, trainOnly.bookable)
        assertEquals(true, trainOnly.hasSubway)

        val taxiAndBus = BookingRepository.plan(InitiatedJourney("j", legs = listOf(legOf(0, "Taxi"), legOf(1, "Bus"))))
        assertEquals(listOf(1), taxiAndBus.bookableLegs.map { it.order })
        assertEquals(true, taxiAndBus.hasRide)
        val taxiOnly = BookingRepository.plan(InitiatedJourney("j", legs = listOf(legOf(0, "Taxi"))))
        assertEquals(false, taxiOnly.bookable)
        assertEquals(true, taxiOnly.hasRide)
        assertEquals(false, trainOnly.hasRide)
    }

    @Test
    fun bookClampsTheQuantityAndSkipsSubway() = runTest {
        handler = { _, _ -> respond("""{"orderSdkPayload":{"order_id":"o","payment_links":{"web":"https://pay.test/j"}}}""", HttpStatusCode.OK, json) }
        val j = InitiatedJourney("jn", legs = listOf(legOf(0, "Bus"), legOf(1, "Subway")))
        val res = repo.book(j, quantity = 9)
        assertEquals("https://pay.test/j", BookingRepository.paymentUrl(res))
        val els = ApiJson.parseToJsonElement(requests.single().second).jsonObject["journeyConfirmReqElements"]!!.jsonArray.map { it.jsonObject }
        assertEquals(4, els[0]["categorySelectionReq"]!!.jsonArray.single().jsonObject["quantity"]!!.jsonPrimitive.content.toInt())
        assertEquals("true", els[1]["skipBooking"]!!.jsonPrimitive.content)
    }

    private fun statusAndInfo(payment: String, legStatusTag: String): MockRequestHandleScope.(String, Int) -> HttpResponseData = { path, _ ->
        when {
            path.endsWith("/booking/paymentStatus") -> respond("""{"journeyId":"j","paymentOrder":{"status":"$payment"}}""", HttpStatusCode.OK, json)
            path.endsWith("/booking/info") -> respond(
                """{"journeyId":"j","journeyStatus":"INPROGRESS","legs":[{"order":0,"travelMode":"Walk","bookingStatus":{"tag":"Initial","contents":"X"}},
                    {"order":1,"travelMode":"Bus","bookingStatus":{"tag":"$legStatusTag","contents":"ACTIVE"}}]}""", HttpStatusCode.OK, json)
            else -> respond("{}", HttpStatusCode.NotFound)
        }
    }

    @Test
    fun ticketsAreDetectedEvenWhilePaymentStatusStaysPending() = runTest {
        handler = statusAndInfo("PENDING", "FRFSTicket")
        val got = repo.watchJourney("j", 0) { currentTime }.toList()
        val t = assertIs<JourneyWatch.Ticketed>(got.single())
        assertEquals("Bus ACTIVE", t.legs)
    }

    @Test
    fun aNonPendingPaymentWithoutTicketsEndsTheWatch() = runTest {
        handler = statusAndInfo("FAILED", "Initial")
        val got = repo.watchJourney("j", 0) { currentTime }.toList()
        assertEquals("FAILED", assertIs<JourneyWatch.PaymentEnded>(got.single()).paymentStatus)
    }

    @Test
    fun journeyWatchWaitsWhilePendingAndTimesOut() = runTest {
        handler = statusAndInfo("PENDING", "Initial")
        val got = repo.watchJourney("j", 0) { currentTime }.toList()
        assertEquals(JourneyWatch.Waiting, got.first())
        assertEquals(JourneyWatch.TimedOut, got.last())
    }

    @Test
    fun isTicketedNeedsARealLegState() {
        fun info(vararg legs: String) = ApiJson.decodeFromString<app.chennaitwo.api.JourneyInfo>(
            """{"journeyId":"j","legs":[${legs.joinToString(",")}]}""",
        )
        assertEquals(false, BookingRepository.isTicketed(info("""{"order":0,"travelMode":"Bus"}""")))
        assertEquals(false, BookingRepository.isTicketed(info("""{"order":0,"travelMode":"Taxi","bookingStatus":{"tag":"Booked"}}""")))
        assertEquals(true, BookingRepository.isTicketed(info("""{"order":0,"travelMode":"Metro","bookingStatus":{"tag":"CMRL"}}""")))
    }
}
