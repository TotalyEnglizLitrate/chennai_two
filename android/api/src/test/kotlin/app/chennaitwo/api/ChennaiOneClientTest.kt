package app.chennaitwo.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** All offline: a MockEngine stands in for api.moving.tech. */
class ChennaiOneClientTest {
    private class Recorder(private val reply: MockRequestHandleScope.(HttpRequestData) -> HttpResponseData) {
        val requests = mutableListOf<HttpRequestData>()
        val bodies = mutableListOf<String>()
        val engine = MockEngine { req ->
            requests += req
            bodies += req.body.toByteArray().decodeToString()
            reply(req)
        }
    }

    private fun MockRequestHandleScope.json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
        respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))

    private fun client(r: Recorder, token: String? = null) =
        ChennaiOneClient(HttpClient(r.engine), baseUrl = "https://example.test/v2", defaultHeaders = mapOf("x-package" to "test"), token = token)

    @Test
    fun sendsTokenAndDefaultHeaders() = runTest {
        val r = Recorder { json("""{"bookingId":"b1","status":"CONFIRMED"}""") }
        client(r, token = "tok").frfsBookingStatus("b1")
        val req = r.requests.single()
        assertEquals("https://example.test/v2/frfs/booking/b1/status?", req.url.toString())
        assertEquals("tok", req.headers["token"])
        assertEquals("test", req.headers["x-package"])
    }

    @Test
    fun verifyOtpStoresTheToken() = runTest {
        val r = Recorder { json("""{"token":"new-token","person":{"id":"x"}}""") }
        val c = client(r)
        c.verifyOtp("auth1", VerifyOtpRequest(otp = "1234", deviceToken = "dev"))
        assertEquals("new-token", c.token)
        assertEquals("/v2/auth/auth1/verify", r.requests.single().url.encodedPath)
    }

    @Test
    fun errorsKeepTheBackendCode() = runTest {
        val r = Recorder { json("""{"errorCode":"VEHICLE_SERVICE_TIER_UNSERVICEABLE","errorMessage":"no"}""", HttpStatusCode.BadRequest) }
        val e = assertFailsWith<ApiException> { client(r).activateLeg("j", 1, "J1") }
        assertEquals(400, e.status)
        assertTrue(e.isTierUnserviceable)
    }

    @Test
    fun plainTextErrorsAreSurfaced() = runTest {
        val r = Recorder { respond("slow down", HttpStatusCode.TooManyRequests) }
        val e = assertFailsWith<ApiException> { client(r).auth(AuthRequest("9", "+91")) }
        assertTrue(e.isRateLimited)
        assertEquals("slow down", e.message)
    }

    @Test
    fun retryAfterIsParsed() = runTest {
        val r = Recorder { respond("slow", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "600")) }
        val e = assertFailsWith<ApiException> { client(r).auth(AuthRequest("9", "+91")) }
        assertEquals(600L, e.retryAfterSeconds)
    }

    @Test
    fun authIsNeverRetried() = runTest {
        val r = Recorder { json("""{"errorCode":"HITS_LIMIT"}""", HttpStatusCode.TooManyRequests) }
        assertFailsWith<ApiException> { client(r).auth(AuthRequest("9", "+91")) }
        assertEquals(1, r.requests.size)
    }

    @Test
    fun authBodyCarriesMerchantId() = runTest {
        val r = Recorder { json("""{"authId":"a","attempts":3}""") }
        client(r).auth(AuthRequest("9876543210", "+91"))
        val body = ApiJson.parseToJsonElement(r.bodies.single()).jsonObject
        assertEquals("ANNA_APP", body["merchantId"]!!.jsonPrimitive.content)
        assertNull(body["allowBlockedUserLogin"]) // null fields are omitted
    }

    @Test
    fun activationUrlAndBody() = runTest {
        val r = Recorder { json("""{"journeyId":"j","result":"Success","legs":[]}""") }
        val info = client(r).activateLeg("j1", 3, "J1181")
        assertEquals("Success", info.result)
        assertEquals("/v2/multimodal/j1/order/3/subleg/1/setOnboardedVehicleDetails", r.requests.single().url.encodedPath)
        assertEquals("J1181", ApiJson.parseToJsonElement(r.bodies.single()).jsonObject["vehicleNumber"]!!.jsonPrimitive.content)
    }

    @Test
    fun routeServiceabilityBodyAndLiveVehicles() = runTest {
        val r = Recorder {
            json("""{"legs":[{"legOrder":0,"routeWithLiveVehicles":[{"liveVehicles":[
                {"number":"J1181","position":{"lat":13.0,"lon":80.2},"bearing":10,"isUpcomingTrip":false,
                 "serviceTierType":"ORDINARY","unknownField":1,"eta":[{"stop_id":"S1","stop_name":"A","eta_seconds":60}]}]}]}]}""")
        }
        val res = client(r).routeServiceability("205")
        val sent = ApiJson.parseToJsonElement(r.bodies.single()).jsonObject["routeCodes"]!!.jsonArray.single().jsonObject
        assertEquals("205", sent["routeCodes"]!!.jsonArray.single().jsonPrimitive.content)
        assertEquals("J1181", res.liveVehicles.single().number)
        assertEquals(60L, res.liveVehicles.single().eta.single().etaSeconds)
    }

    @Test
    fun confirmJourneySkipsSubwayAndWalkLegs() = runTest {
        val r = Recorder { json("""{"orderSdkPayload":{"order_id":"o","payment_links":{"web":"https://pay.test/x"}}}""") }
        fun cat(id: String) = InitiatedLegExtraInfo(InitiatedLegExtra(categories = listOf(FrfsQuoteCategory(categoryId = id))))
        val journey = InitiatedJourney(
            journeyId = "j",
            legs = listOf(
                InitiatedLeg(0, "Walk"),
                InitiatedLeg(1, "Bus", bookingAllowed = true, legExtraInfo = cat("bus-cat")),
                InitiatedLeg(2, "Subway", bookingAllowed = true, legExtraInfo = cat("rail-cat")),
                InitiatedLeg(3, "Metro", bookingAllowed = true, legExtraInfo = cat("metro-cat")),
            ),
        )
        val res = client(r).confirmJourney(journey, quantity = 2)
        assertEquals("https://pay.test/x", res.orderSdkPayload?.paymentLinks?.web)

        val els = ApiJson.parseToJsonElement(r.bodies.single()).jsonObject["journeyConfirmReqElements"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf(false, false, true, false), els.map { it["skipBooking"]!!.jsonPrimitive.content.toBoolean() })
        assertEquals(0, els[0]["categorySelectionReq"]!!.jsonArray.size)
        assertEquals(0, els[2]["categorySelectionReq"]!!.jsonArray.size)
        val bus = els[1]["categorySelectionReq"]!!.jsonArray.single().jsonObject
        assertEquals("bus-cat", bus["quoteCategoryId"]!!.jsonPrimitive.content)
        assertEquals(2, bus["quantity"]!!.jsonPrimitive.content.toInt())
        assertTrue("crisSdkResponse" !in els[2])
    }

    @Test
    fun confirmQuoteBody() = runTest {
        val r = Recorder { json("""{"bookingId":"b","status":"PAYMENT_PENDING"}""") }
        val quote = FrfsQuote(quoteId = "q1", quantity = 3, categories = listOf(FrfsQuoteCategory(categoryId = "adult")))
        client(r).confirmQuote(quote)
        assertEquals("/v2/frfs/quote/v2/q1/confirm", r.requests.single().url.encodedPath)
        val body = ApiJson.parseToJsonElement(r.bodies.single()).jsonObject
        assertEquals(3, body["ticketQuantity"]!!.jsonPrimitive.content.toInt())
        assertEquals("false", body["isSpotBooking"]!!.jsonPrimitive.content)
    }

    @Test
    fun routesBetweenPinsCollectsBusLegsAndAlternates() = runTest {
        val r = Recorder { req ->
            when {
                req.url.encodedPath.endsWith("/maps/getPlaceName") -> json("""[{"formattedAddress":"1 Main St, Chennai","placeId":"p"}]""")
                else -> json("""{"searchId":"s","journeys":[{"journeyId":"jn","journeyLegs":[
                    {"journeyMode":"Walk","routeDetails":[{"routeCode":null}]},
                    {"journeyMode":"Bus","routeDetails":[{"routeCode":"205","alternateRouteIds":["205A"],"alternateShortNames":["205"],
                      "fromStationCode":"A","toStationCode":"B"}]}]}]}""")
            }
        }
        val res = client(r).routesBetweenPins(LatLon(13.0, 80.0), LatLon(13.1, 80.1))
        assertEquals(listOf("205", "205A"), res.routeCodes)
        assertEquals("205", res.busLegs.single().shortName)
        assertEquals("jn", res.busLegs.single().journeyId)
    }

    @Test
    fun unexpectedShapeBecomesApiException() = runTest {
        val r = Recorder { json("""{"quotes":"not a list"}""") }
        assertFailsWith<ApiException> {
            client(r).frfsSearch(FrfsSearchRequest("a", "b", "r", imeiNumber = "d"))
        }
    }
}
