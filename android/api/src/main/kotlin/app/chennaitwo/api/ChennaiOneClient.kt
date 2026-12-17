package app.chennaitwo.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import io.ktor.http.isSuccess
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.net.URLEncoder
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Port of sdk/src/client.ts.
 *
 * - There is deliberately no retry plugin: `/auth` escalates its rate limit (600 s, then 10 h)
 *   on repeats, so no call here is ever retried automatically. Callers persist the verified
 *   token instead of re-authenticating.
 * - Money: [confirmQuote] and [confirmJourney] create payment orders. `isMockPayment` is
 *   intentionally not exposed.
 */
class ChennaiOneClient(
    private val http: HttpClient = HttpClient(OkHttp),
    private val baseUrl: String = DEFAULT_BASE_URL,
    /** Sent on every call (x-package, x-device, ...). No allowlist is known; keep them consistent. */
    private val defaultHeaders: Map<String, String> = emptyMap(),
    @Volatile var token: String? = null,
) {
    companion object {
        const val DEFAULT_BASE_URL = "https://api.moving.tech/pilot/app/v2"
    }

    @PublishedApi
    internal suspend fun call(method: HttpMethod, path: String, body: String? = null): String {
        val res = http.request {
            url(baseUrl + path)
            this.method = method
            header("accept", "application/json")
            defaultHeaders.forEach { (k, v) -> header(k, v) }
            token?.let { header("token", it) }
            if (body != null) setBody(TextContent(body, ContentType.Application.Json))
        }
        val text = res.bodyAsText()
        if (!res.status.isSuccess()) throw apiError(res.status.value, text, res.status.description, res.headers["retry-after"])
        return text
    }

    private fun apiError(status: Int, text: String, fallback: String, retryAfter: String? = null): ApiException {
        // Some errors come back as plain text, not JSON.
        val obj = runCatching { ApiJson.parseToJsonElement(text).jsonObject }.getOrNull()
        val code = obj?.get("errorCode")?.jsonPrimitive?.contentOrNull
        val msg = obj?.get("errorMessage")?.jsonPrimitive?.contentOrNull
        return ApiException(status, code, msg ?: text.ifBlank { fallback }, retryAfter?.trim()?.toLongOrNull())
    }

    private suspend inline fun <reified T> get(path: String): T =
        decode(call(HttpMethod.Get, path))

    private suspend inline fun <reified T> post(path: String, body: String = "{}"): T =
        decode(call(HttpMethod.Post, path, body))

    private inline fun <reified T> decode(text: String): T =
        try {
            ApiJson.decodeFromString<T>(text)
        } catch (e: kotlinx.serialization.SerializationException) {
            throw ApiException(200, null, "Unexpected response shape: ${e.message?.take(200)}")
        }

    private inline fun <reified T> json(value: T): String = ApiJson.encodeToString(value)

    // --- auth ---

    suspend fun auth(req: AuthRequest): AuthInfo = post("/auth", json(req))

    /** Stores the returned token on this client. The caller must persist it. */
    suspend fun verifyOtp(authId: String, req: VerifyOtpRequest): VerifyOtpResponse =
        post<VerifyOtpResponse>("/auth/$authId/verify", json(req)).also { token = it.token }

    suspend fun logout() {
        call(HttpMethod.Post, "/auth/logout", "{}")
        token = null
    }

    // --- live tracking ---

    suspend fun nearbyDrivers(req: NearbyDriversRequest): NearbyDriversResponse =
        post("/nearbyDrivers", json(req))

    /** Every live vehicle on a route in one call, with per-stop ETAs. Preferred over nearbyDrivers area scans. */
    suspend fun routeServiceability(routeCode: String, legOrder: Int = 0): RouteServiceabilityResponse =
        post(
            "/multimodal/routeServiceability",
            json(RouteServiceabilityRequest(routeCodes = listOf(LegRouteCodes(legOrder, listOf(routeCode))))),
        )

    /** Every route through a stop with the live vehicles heading there (and their ETAs): one call per stop. */
    suspend fun stopRoutes(stopCode: String): List<PassingRoute> =
        get("/multimodal/track/stop/${URLEncoder.encode(stopCode, Charsets.UTF_8)}/routes?")

    /** Routes connecting two stops (`alternateRouteCodes`); the backend works them out. */
    suspend fun routesBetweenStops(sourceStopCode: String, destinationStopCode: String): RouteServiceabilityResponse =
        post(
            "/multimodal/routeServiceability",
            json(RouteServiceabilityRequest(
                sourceStopCode = sourceStopCode,
                destinationStopCode = destinationStopCode,
                allowClusteredStops = true,
            )),
        )

    /** Reverse-geocode a pin (what the app does for every dropped pin). */
    suspend fun placeName(pin: LatLon): List<PlaceNameResult> =
        post(
            "/maps/getPlaceName",
            buildJsonObject {
                putJsonObject("getBy") {
                    put("tag", "ByLatLong")
                    putJsonObject("contents") { put("lat", pin.lat); put("lon", pin.lon) }
                }
            }.toString(),
        )

    @Serializable
    private data class SearchContents(
        val origin: MultimodalSearchLocation,
        val destination: MultimodalSearchLocation,
        val isSourceManuallyMoved: Boolean = false,
        val isDestinationManuallyMoved: Boolean = false,
        val isReallocationEnabled: Boolean = true,
        val isSpecialLocation: Boolean = false,
        val stops: List<String> = emptyList(),
        val sessionToken: String,
        val quotesUnifiedFlow: Boolean = true,
    )

    @Serializable
    private data class SearchRequest(val contents: SearchContents, val fareProductType: String = "ONE_WAY")

    /** Raw pin-to-pin journey search as the app sends it. Creates server-side journeys. */
    suspend fun multimodalSearch(
        origin: MultimodalSearchLocation,
        destination: MultimodalSearchLocation,
    ): MultimodalSearchResponse =
        post("/multimodalSearch", json(SearchRequest(SearchContents(origin, destination, sessionToken = UUID.randomUUID().toString()))))

    /**
     * Pin-based route search as the app does it: geocode both pins, call /multimodalSearch,
     * collect the Bus legs. Pass [addresses] to skip the geocoding.
     */
    suspend fun routesBetweenPins(
        start: LatLon,
        end: LatLon,
        addresses: Pair<MultimodalSearchAddress, MultimodalSearchAddress>? = null,
    ): PinSearchResult {
        val (from, to) = addresses ?: coroutineScope {
            val a = async { placeName(start) }
            val b = async { placeName(end) }
            addressFromPlace(a.await().firstOrNull()) to addressFromPlace(b.await().firstOrNull())
        }
        val res = multimodalSearch(
            MultimodalSearchLocation(from, start),
            MultimodalSearchLocation(to, end),
        )
        return collectLegs(res, includeAlternates = true) { it.journeyMode == "Bus" }
    }

    /**
     * Metro / suburban (MRTS) journeys between two stations: the stop-pair routeServiceability call
     * fails for rail, so the app uses /multimodalSearch with `originStopCode` / `destinationStopCode`
     * + `vehicleCategory` ("PTSearch").
     */
    suspend fun railJourneysBetweenStops(
        mode: VehicleMode,
        from: StopPoint,
        to: StopPoint,
    ): PinSearchResult {
        require(mode != VehicleMode.BUS) { "use routesBetweenPins/routesBetweenStops for buses" }
        fun place(s: StopPoint) = buildJsonObject {
            putJsonObject("address") { put("title", s.name); put("area", s.name); put("door", s.name) }
            putJsonObject("gps") { put("lat", s.lat); put("lon", s.lon) }
        }
        val body = buildJsonObject {
            putJsonObject("contents") {
                put("origin", place(from))
                put("destination", place(to))
                put("originStopCode", from.code)
                put("destinationStopCode", to.code)
                put("firstMileRemoved", true)
                put("recentLocationId", kotlinx.serialization.json.JsonNull)
                put("startTime", Instant.now().truncatedTo(ChronoUnit.MILLIS).toString())
                put("platformType", "MULTIMODAL")
                put("vehicleCategory", mode.api)
                putJsonObject("currentLocation") { put("lat", from.lat); put("lon", from.lon) }
                put("routeCodeEditedManually", false)
            }
            put("fareProductType", "PTSearch")
        }
        val res: MultimodalSearchResponse = post("/multimodalSearch", body.toString())
        return collectLegs(res, includeAlternates = false) { it.journeyMode !in setOf("Walk", "Taxi", "Bus") }
    }

    data class StopPoint(val code: String, val name: String, val lat: Double, val lon: Double)

    private fun collectLegs(
        res: MultimodalSearchResponse,
        includeAlternates: Boolean,
        accept: (JourneyLeg) -> Boolean,
    ): PinSearchResult {
        val legs = mutableListOf<PinSearchBusLeg>()
        val codes = linkedSetOf<String>()
        for (journey in res.journeys.orEmpty()) {
            for (leg in journey.journeyLegs.filter(accept)) {
                for (d in leg.routeDetails) {
                    val route = d.routeCode ?: continue
                    val from = d.fromStationCode ?: continue
                    val to = d.toStationCode ?: continue
                    codes += route
                    if (includeAlternates) codes += d.alternateRouteIds
                    if (legs.any { it.routeCode == route && it.fromStationCode == from && it.toStationCode == to }) continue
                    legs += PinSearchBusLeg(
                        journeyId = journey.journeyId,
                        routeCode = route,
                        // Rail trips each have their own code; the list would be dozens of identical shapes.
                        alternateRouteCodes = if (includeAlternates) d.alternateRouteIds else emptyList(),
                        shortName = d.alternateShortNames.firstOrNull() ?: d.color ?: route,
                        fromStationCode = from,
                        toStationCode = to,
                        fromStationLatLong = d.fromStationLatLong,
                        toStationLatLong = d.toStationLatLong,
                    )
                }
            }
        }
        return PinSearchResult(res.searchId, res.journeys.orEmpty(), legs, codes.toList())
    }

    private fun addressFromPlace(place: PlaceNameResult?): MultimodalSearchAddress {
        fun part(type: String) = place?.addressComponents?.firstOrNull { type in it.types }?.longName ?: ""
        return MultimodalSearchAddress(
            title = part("street_number").ifEmpty { place?.formattedAddress?.substringBefore(",") ?: "" },
            area = part("route"),
            areaCode = part("postal_code"),
            city = part("locality"),
            state = part("administrative_area_level_1"),
            country = part("country"),
            placeId = place?.placeId,
        )
    }

    // --- static data ---

    /** Pointer to the static route-master snapshot on a CDN (versioned by sha256). Needs a token. */
    suspend fun assetManifest(assetTypes: List<String>): AssetManifestResponse {
        val q = URLEncoder.encode(ApiJson.encodeToString(assetTypes), Charsets.UTF_8).replace("+", "%20")
        return get("/assetManifest?assetTypes=$q")
    }

    /** GET an absolute URL with no token and none of our headers (CDN files, map styles). */
    suspend fun fetchText(url: String, extraHeaders: Map<String, String> = emptyMap()): String {
        val res = http.request { url(url); method = HttpMethod.Get; extraHeaders.forEach { (k, v) -> header(k, v) } }
        val text = res.bodyAsText()
        if (!res.status.isSuccess()) throw apiError(res.status.value, text, res.status.description)
        return text
    }

    /** The snapshot file itself is fetchable without auth and without our headers. */
    suspend fun fetchRouteMaster(url: String): RouteMasterSnapshot = decode(fetchText(url))

    suspend fun frfsRoute(routeCode: String, city: String = "Chennai", vehicleType: VehicleMode = VehicleMode.BUS): RouteDetails =
        get("/frfs/route/$routeCode/?city=${URLEncoder.encode(city, Charsets.UTF_8)}&platformType=%22MULTIMODAL%22&vehicleType=%22${vehicleType.api}%22&")

    suspend fun nextVehicleDetails(routeCode: String, stopCode: String): NextVehicleDetailsResponse =
        get("/nextVehicleDetails/$routeCode/$stopCode/?vehicleType=%22BUS%22&")

    // --- ticket purchase (single bus ticket) ---

    /** Fares for a boarding/alighting stop pair on one route. Side-effect free apart from a search record. */
    suspend fun frfsSearch(req: FrfsSearchRequest): FrfsSearchResponse {
        val tiers = URLEncoder.encode(ApiJson.encodeToString(listOf(req.serviceTier)), Charsets.UTF_8)
        return post("/frfs/search?vehicleType=%22BUS%22&newServiceTiers=$tiers&", json(req))
    }

    /** Creates the booking (PAYMENT_PENDING) and payment order; no ticket until paid. */
    suspend fun confirmQuote(quote: FrfsQuote, quantity: Int = quote.quantity): FrfsBooking {
        val category = quote.categories.firstOrNull() ?: error("Quote has no fare categories")
        val body = FrfsConfirmQuoteRequest(quantity, listOf(OfferedCategory(category.categoryId, quantity)))
        return post("/frfs/quote/v2/${quote.quoteId}/confirm?", json(body))
    }

    suspend fun frfsBookingStatus(bookingId: String): FrfsBooking = get("/frfs/booking/$bookingId/status?")

    /** Booked journeys, newest first. First page only (paging params weren't captured). */
    suspend fun listJourneys(limit: Int = 5): JourneyListResponse =
        get("/rideBooking/listV2?limit=$limit&isPaymentSuccess=true&bookingRequestType=%22JourneyRequest%22&")

    // --- multi-leg journey booking ---

    /** Prices a journey from multimodalSearch's `journeys[]`; books nothing. */
    suspend fun initiateJourney(journeyId: String): InitiatedJourney = post("/multimodal/$journeyId/initiate?")

    /**
     * Books every bookable leg of an initiated journey (`quantity` tickets each; callers must respect
     * [MaxTickets]) and creates the single payment order. Walk legs get no selection.
     *
     * Subway (MRTS) legs need a `crisSdkResponse` that only CRIS's own native SDK inside the official
     * app can produce, so they are sent with `skipBooking = true` and the rest of the journey still
     * books. Pass [subwayResponses] (keyed by leg order) only if you already hold one from elsewhere.
     */
    suspend fun confirmJourney(
        journey: InitiatedJourney,
        subwayResponses: Map<Int, String> = emptyMap(),
        quantity: Int = 1,
    ): JourneyConfirmResponse {
        val elements = journey.legs.map { leg ->
            val category = leg.legExtraInfo?.contents?.categories?.firstOrNull()
            val cris = if (leg.travelMode == "Subway") subwayResponses[leg.order] else null
            val unbookableSubway = leg.travelMode == "Subway" && cris == null
            // Taxi/auto legs are ride-hailing bookings made in the official app: never pick a category for one.
            val ride = Regex("taxi|auto|cab|rickshaw", RegexOption.IGNORE_CASE).containsMatchIn(leg.travelMode)
            JourneyConfirmElement(
                journeyLegOrder = leg.order,
                skipBooking = unbookableSubway,
                categorySelectionReq =
                    if (leg.bookingAllowed && category != null && !unbookableSubway && !ride)
                        listOf(CategorySelection(category.categoryId, quantity))
                    else emptyList(),
                crisSdkResponse = cris,
            )
        }
        return post("/multimodal/${journey.journeyId}/confirm?", json(JourneyConfirmRequest(elements)))
    }

    suspend fun journeyPaymentStatus(journeyId: String): JourneyPaymentStatus =
        get("/multimodal/$journeyId/booking/paymentStatus?")

    // --- ticket activation ("Bus OTP" == the vehicle's own plate number) ---

    suspend fun bookingInfo(journeyId: String): JourneyInfo = get("/multimodal/$journeyId/booking/info?")

    /**
     * Activates one bus leg's ticket on the vehicle being boarded. [legOrder] is the leg's `order`
     * (Walk legs take numbers too). IRREVERSIBLE: the ticket becomes USED and unifiedQR changes.
     * The backend rejects a vehicle on the wrong route or tier (400 VEHICLE_SERVICE_TIER_UNSERVICEABLE);
     * use [ActivationRules] to avoid sending those. [subLegOrder] is 1 in every case observed.
     */
    suspend fun activateLeg(journeyId: String, legOrder: Int, vehicleNumber: String, subLegOrder: Int = 1): JourneyInfo =
        post(
            "/multimodal/$journeyId/order/$legOrder/subleg/$subLegOrder/setOnboardedVehicleDetails?",
            json(SetOnboardedVehicleDetailsRequest(vehicleNumber)),
        )
}
