package app.chennaitwo.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/*
 * Ported from sdk/src/types.ts (hand-written from captured traffic; see openapi.json).
 * Responses are deliberately lenient: the backend's shapes are only partly observed, so most
 * fields are nullable or defaulted and unknown keys are ignored (see ApiJson).
 */

@Serializable
data class LatLon(val lat: Double, val lon: Double)

@Serializable
data class Money(val amount: Double = 0.0, val currency: String = "INR")

/** Vehicle types in the route master. "SUBWAY" is suburban rail + MRTS. */
enum class VehicleMode(val api: String) { BUS("BUS"), METRO("METRO"), SUBWAY("SUBWAY") }

// --- asset manifest / route master ---

@Serializable
data class AssetManifestResponse(val assets: List<Asset> = emptyList()) {
    @Serializable
    data class Asset(
        val assetType: String,
        val publishedAt: String? = null,
        val sha256: String,
        val url: String,
        val version: String? = null,
    )
}

/** One route direction: one bus number (`sN`) can map to several route codes (`cd`). */
@Serializable
data class RouteMasterEntry(
    val cd: String,
    val sN: String,
    val lN: String = "",
    val ibc: String? = null,
    val vt: String = "BUS",
)

@Serializable
data class StopMasterEntry(
    val cd: String,
    val nm: String,
    val lt: Double,
    val ln: Double,
    val ad: String? = null,
    val pf: String? = null,
    val psc: String? = null,
    val vt: String = "BUS",
)

@Serializable
data class RouteMasterSnapshot(
    val rs: List<RouteMasterEntry> = emptyList(),
    val ss: List<StopMasterEntry> = emptyList(),
)

// --- place name / pin search ---

@Serializable
data class PlaceAddressComponent(
    val longName: String = "",
    val shortName: String = "",
    val types: List<String> = emptyList(),
)

@Serializable
data class PlaceNameResult(
    val addressComponents: List<PlaceAddressComponent> = emptyList(),
    val formattedAddress: String = "",
    val location: LatLon? = null,
    val placeId: String? = null,
    val plusCode: String? = null,
    val source: String? = null,
)

@Serializable
data class MultimodalSearchAddress(
    val title: String = "",
    val area: String = "",
    val areaCode: String = "",
    val city: String = "",
    val state: String = "",
    val country: String = "",
    val placeId: String? = null,
    val door: String? = null,
    val street: String? = null,
    val extras: String = "",
    val instructions: String = "",
)

@Serializable
data class MultimodalSearchLocation(val address: MultimodalSearchAddress, val gps: LatLon)

@Serializable
data class JourneyLegRouteDetail(
    val routeCode: String? = null, // null on Walk legs
    val alternateRouteIds: List<String> = emptyList(),
    /** Bus numbers, parallel to [alternateRouteIds]. */
    val alternateShortNames: List<String> = emptyList(),
    val fromStationCode: String? = null,
    val toStationCode: String? = null,
    val fromStationLatLong: LatLon? = null,
    val toStationLatLong: LatLon? = null,
    val color: String? = null,
    val colorCode: String? = null,
)

@Serializable
data class Distance(val unit: String = "", val value: Double = 0.0)

@Serializable
data class JourneyLeg(
    val journeyLegId: String? = null,
    val journeyLegOrder: Int = 0,
    /** "Walk" | "Bus" | "Metro" | "Subway" | ... */
    val journeyMode: String = "",
    val duration: Int = 0, // seconds
    val distance: Distance? = null,
    val estimatedMinFare: Double? = null,
    val estimatedMaxFare: Double? = null,
    val fromLatLong: LatLon? = null,
    val toLatLong: LatLon? = null,
    val fromStationCode: String? = null,
    val toStationCode: String? = null,
    val routeDetails: List<JourneyLegRouteDetail> = emptyList(),
)

@Serializable
data class Journey(
    val journeyId: String,
    val duration: Int = 0, // seconds
    val distance: Distance? = null,
    val startTime: String? = null,
    val endTime: String? = null,
    val modes: List<String> = emptyList(),
    val journeyLegs: List<JourneyLeg> = emptyList(),
    val totalMinFare: Double? = null,
    val totalMaxFare: Double? = null,
    val relevanceScore: Double? = null,
)

@Serializable
data class MultimodalSearchResponse(
    val searchId: String,
    val searchExpiry: String? = null,
    val journeys: List<Journey>? = null,
    val crisSdkToken: String? = null,
)

/** A single bus (or rail) leg pulled out of a journey by routesBetweenPins(). */
data class PinSearchBusLeg(
    val journeyId: String,
    val routeCode: String,
    /** Other route codes the backend says serve the same boarding/alighting stops. */
    val alternateRouteCodes: List<String>,
    val shortName: String,
    val fromStationCode: String,
    val toStationCode: String,
    val fromStationLatLong: LatLon?,
    val toStationLatLong: LatLon?,
)

data class PinSearchResult(
    val searchId: String,
    val journeys: List<Journey>,
    /** De-duplicated legs across all journeys (primary routeCode only). */
    val busLegs: List<PinSearchBusLeg>,
    /** Every distinct route code found, primary + alternates, in order seen. */
    val routeCodes: List<String>,
)

// --- single bus ticket purchase (FRFS) ---

enum class BusServiceTier(val api: String, val label: String) {
    ORDINARY("ORDINARY", "Ordinary"),
    EXECUTIVE("EXECUTIVE", "Delux"),
    AC("AC", "AC"),
}

/** Most tickets one booking may hold, by the leg's `travelMode`. */
object MaxTickets {
    const val BUS = 4
    const val METRO = 5
    fun forMode(travelMode: String): Int? = when (travelMode) {
        "Bus" -> BUS
        "Metro" -> METRO
        else -> null
    }
}

@Serializable
data class FrfsSearchRequest(
    val fromStationCode: String,
    val toStationCode: String,
    val routeCode: String,
    val quantity: Int = 1,
    val serviceTier: String = "ORDINARY",
    val platformType: String = "MULTIMODAL",
    /** Per-install device id the app sends (named imeiNumber by the backend). */
    val imeiNumber: String,
)

@Serializable
data class FrfsQuoteCategory(
    val categoryId: String,
    val categoryName: String = "",
    val categoryPrice: Money? = null,
    val categoryOfferedPrice: Money? = null,
    val categorySelectedQuantity: Int = 0,
)

@Serializable
data class FrfsQuote(
    val quoteId: String,
    val routeCode: String? = null,
    val price: Double = 0.0,
    val priceWithCurrency: Money? = null,
    val quantity: Int = 1,
    val serviceTierName: String? = null,
    val serviceTierType: String? = null,
    val vehicleType: String? = null,
    val validTill: String? = null,
    val categories: List<FrfsQuoteCategory> = emptyList(),
)

@Serializable
data class FrfsSearchResponse(val searchId: String? = null, val quotes: List<FrfsQuote> = emptyList())

@Serializable
data class OfferedCategory(val quoteCategoryId: String, val quantity: Int)

@Serializable
data class FrfsConfirmQuoteRequest(
    val ticketQuantity: Int,
    val offered: List<OfferedCategory>,
    val enableOffer: Boolean = true,
    val isSpotBooking: Boolean = false,
)

@Serializable
data class FrfsTicket(
    val ticketNumber: String,
    /** Seen: "ACTIVE" (unused), "USED" (activated/consumed), "EXPIRED". */
    val status: String = "",
    val description: String? = null,
    /** A credential: never log or persist. */
    val qrData: String? = null,
    val qrEncoding: String? = null,
    val createdAt: String? = null,
    val validTill: String? = null,
    val isReturnTicket: Boolean? = null,
    val scannedByVehicleNumber: String? = null,
)

@Serializable
data class PaymentLinks(
    /** A hosted payment page the user completes in a browser. */
    val web: String? = null,
    val mobile: String? = null,
    @SerialName("deep_link") val deepLink: String? = null,
    val iframe: String? = null,
)

@Serializable
data class PaymentOrder(
    @SerialName("order_id") val orderId: String? = null,
    val status: String? = null,
    @SerialName("payment_links") val paymentLinks: PaymentLinks? = null,
)

@Serializable
data class FrfsBookingPayment(
    /** "NEW" until paid. */
    val status: String = "",
    val transactionId: String? = null,
    val paymentOrder: PaymentOrder? = null,
)

@Serializable
data class FrfsBooking(
    val bookingId: String,
    /** Seen: "PAYMENT_PENDING" -> "CONFIRMED" (after payment SUCCESS). */
    val status: String = "",
    val price: Double = 0.0,
    val priceWithCurrency: Money? = null,
    val quantity: Int = 0,
    val vehicleType: String? = null,
    val validTill: String? = null,
    /** Empty until paid. */
    val tickets: List<FrfsTicket> = emptyList(),
    val payment: FrfsBookingPayment? = null,
)

// --- multi-leg journey booking ---

@Serializable
data class TagContents(val tag: String = "", val contents: JsonElement? = null)

@Serializable
data class SubwayRouteInfo(
    val allAvailableRoutes: List<String> = emptyList(),
    val originStop: StopRef? = null,
    val destinationStop: StopRef? = null,
    val providerRouteId: String? = null,
    val ticketTypeCode: String? = null,
) {
    @Serializable
    data class StopRef(val code: String = "", val name: String = "")
}

@Serializable
data class InitiatedLegExtra(
    val categories: List<FrfsQuoteCategory>? = null,
    /** Present on Subway legs; see confirmJourney for why they can't be booked. */
    val routeInfo: List<SubwayRouteInfo>? = null,
)

@Serializable
data class InitiatedLegExtraInfo(val contents: InitiatedLegExtra? = null)

@Serializable
data class InitiatedLeg(
    val order: Int,
    /** "Walk" | "Metro" | "Bus" | "Subway" | ... */
    val travelMode: String = "",
    val bookingStatus: TagContents? = null,
    /** False for Walk legs. */
    val bookingAllowed: Boolean = false,
    val skipBooking: Boolean = false,
    val estimatedMinFare: Money? = null,
    val estimatedMaxFare: Money? = null,
    val legExtraInfo: InitiatedLegExtraInfo? = null,
)

@Serializable
data class InitiatedJourney(
    val journeyId: String,
    /** Seen: "INITIATED". */
    val journeyStatus: String = "",
    val estimatedMinFare: Money? = null,
    val estimatedMaxFare: Money? = null,
    val legs: List<InitiatedLeg> = emptyList(),
)

@Serializable
data class CategorySelection(val quoteCategoryId: String, val quantity: Int)

@Serializable
data class JourneyConfirmElement(
    val journeyLegOrder: Int,
    val skipBooking: Boolean,
    val categorySelectionReq: List<CategorySelection>,
    /** Subway legs only; this client cannot produce one (see confirmJourney). */
    val crisSdkResponse: String? = null,
)

@Serializable
data class JourneyConfirmRequest(
    val journeyConfirmReqElements: List<JourneyConfirmElement>,
    val enableOffer: Boolean = true,
)

@Serializable
data class JourneyConfirmResponse(
    /** Hosted payment page lives in `.paymentLinks.web`. Null when nothing is payable. */
    val orderSdkPayload: PaymentOrder? = null,
    val gatewayReferenceId: String? = null,
)

@Serializable
data class JourneyPaymentStatus(
    val journeyId: String? = null,
    val gatewayReferenceId: String? = null,
    /** Seen: "PENDING". Paid values unconfirmed. */
    val paymentOrder: PaymentStatusOrder? = null,
) {
    @Serializable
    data class PaymentStatusOrder(val status: String = "")
}

// --- booked tickets (GET /rideBooking/listV2) ---

@Serializable
data class BookedStop(
    val code: String = "",
    val name: String = "",
    val lat: Double = 0.0,
    val lon: Double = 0.0,
)

@Serializable
data class SelectedServiceTier(val serviceTierType: String = "", val serviceTierName: String = "")

@Serializable
data class BookedLegContents(
    val bookingId: String? = null,
    val routeCode: String? = null,
    val routeName: String? = null,
    val originStop: BookedStop? = null,
    val destinationStop: BookedStop? = null,
    val adultTicketQuantity: Int = 0,
    /** QR payload strings: credentials, never log or persist. */
    val tickets: List<String> = emptyList(),
    val ticketNo: List<String> = emptyList(),
    val ticketValidity: List<String> = emptyList(),
    val fleetNo: String? = null,
    /** The tier the ticket was bought for; activation only works on an accepted bus. */
    val selectedServiceTier: SelectedServiceTier? = null,
)

@Serializable
data class BookedLegExtraInfo(val contents: BookedLegContents? = null)

@Serializable
data class BookedLeg(
    val order: Int,
    val travelMode: String = "",
    /** e.g. {tag:"FRFSTicket",contents:"ACTIVE"} or {tag:"Feedback",contents:"FEEDBACK_PENDING"} */
    val bookingStatus: TagContents? = null,
    val validTill: String? = null,
    val legExtraInfo: BookedLegExtraInfo? = null,
)

@Serializable
data class BookedJourney(
    val journeyId: String,
    /** Seen: "INPROGRESS", "EXPIRED". */
    val journeyStatus: String = "",
    val isSingleMode: Boolean = false,
    val startTime: String? = null,
    val endTime: String? = null,
    val legs: List<BookedLeg> = emptyList(),
    /**
     * The ticket QR content, kept as the raw JSON the server sent: the whole object is probably what the
     * app encodes, so it must not be re-encoded through a model that could drop unknown fields.
     * `{type, version, txnId, createdAt, CMRL: [], CRIS: [], MTC: [{bookingId, isRoundTrip, ticketData: []}]}`.
     * A credential: never log or persist it.
     */
    val unifiedQR: JsonElement? = null,
)

@Serializable
data class JourneyListItem(val tag: String = "", val contents: BookedJourney)

@Serializable
data class JourneyListResponse(
    val list: List<JourneyListItem> = emptyList(),
    val hasMoreData: Boolean = false,
    val journeyOffset: Int? = null,
    val bookingOffset: Int? = null,
)

/** booking/info and the activation response: the full updated journey. */
@Serializable
data class JourneyInfo(
    val journeyId: String,
    val journeyStatus: String = "",
    val legs: List<BookedLeg> = emptyList(),
    val totalFare: Money? = null,
    /** "Success" on a successful activation. */
    val result: String? = null,
    /** Raw, as in [BookedJourney.unifiedQR]. It changes on activation: always render a fresh one. */
    val unifiedQR: JsonElement? = null,
)

// --- auth ---

@Serializable
data class AuthRequest(
    val mobileNumber: String,
    val mobileCountryCode: String,
    /** Required by the backend: "ANNA_APP" for Chennai One. */
    val merchantId: String = "ANNA_APP",
    val allowBlockedUserLogin: Boolean? = null,
)

@Serializable
data class AuthInfo(
    val attempts: Int = 0,
    val authId: String,
    val authType: String? = null,
    val token: String? = null,
    val isPersonBlocked: Boolean? = null,
)

@Serializable
data class VerifyOtpRequest(
    val otp: String,
    /** A per-install UUID identifying this device, not a push token despite the name. */
    val deviceToken: String,
    val commsConsent: Boolean? = null,
)

@Serializable
data class VerifyOtpResponse(val token: String, val person: JsonElement? = null)

// --- live tracking ---

@Serializable
data class NearbyDriversRequest(val location: LatLon, val radius: Int, val travelMode: String = "Bus")

@Serializable
data class TrackedVehicle(
    val bearing: Double = 0.0,
    val currentLocation: LatLon? = null,
    val distance: Double = 0.0,
    val routeCode: String? = null,
    val routeState: String? = null,
    val shortName: String? = null,
    val vehicleNumber: String,
)

@Serializable
data class VehicleInfoContents(
    val serviceTierName: String? = null,
    val serviceType: String? = null,
    val vehicles: List<TrackedVehicle> = emptyList(),
)

@Serializable
data class VehicleInfo(val tag: String = "", val contents: VehicleInfoContents? = null)

@Serializable
data class VehicleDataBucket(val radius: Int = 0, val travelMode: String = "Bus", val vehicleInfo: VehicleInfo? = null)

@Serializable
data class NearbyDriversResponse(val vehicleDataBuckets: List<VehicleDataBucket> = emptyList())

// --- routes ---

@Serializable
data class RouteStop(
    val code: String,
    val name: String = "",
    val lat: Double,
    val lon: Double,
    val sequenceNum: Int = 0,
    val distance: Double? = null,
    val towards: String? = null,
    /** Line colour as hex ("#000092" for Metro Blue); seen on metro stops. */
    val color: String? = null,
)

@Serializable
data class RouteDetails(
    val code: String,
    val shortName: String = "",
    val longName: String = "",
    val startPoint: LatLon? = null,
    val endPoint: LatLon? = null,
    val stops: List<RouteStop> = emptyList(),
    val totalStops: Int = 0,
    val integratedBppConfigId: String? = null,
)

@Serializable
data class UpcomingVehicle(
    val arrivalTimeInSeconds: Int? = null,
    val routeCode: String? = null,
    val serviceName: String? = null,
    val serviceType: String? = null,
    val source: String? = null,
)

@Serializable
data class NextVehicleDetailsResponse(val upcomingVehicles: List<UpcomingVehicle> = emptyList())

// --- /multimodal/track/stop/{stopCode}/routes: every route through one stop ---

/** A vehicle heading to the stop; [eta] is for that stop only. */
@Serializable
data class PassingVehicle(
    val vehicleNumber: String = "",
    val serviceTierName: String? = null,
    val serviceTierType: String? = null,
    val eta: VehicleEta? = null,
)

@Serializable
data class PassingRoute(
    val routeCode: String = "",
    val routeShortName: String = "",
    /** True when the route ends at this stop, so nobody can board there. */
    val isLastStop: Boolean = false,
    val liveVehicles: List<PassingVehicle>? = null,
    val schedules: List<PassingVehicle>? = null,
)

// --- routeServiceability: every live vehicle on a route in one call ---

@Serializable
data class LegRouteCodes(val legOrder: Int, val routeCodes: List<String>)

@Serializable
data class RouteServiceabilityRequest(
    // Omitted for stop-to-stop search: the app sends just the stop codes and gets candidates
    // back via alternateRouteCodes.
    val routeCodes: List<LegRouteCodes>? = null,
    val sourceStopCode: String? = null,
    val destinationStopCode: String? = null,
    val allowClusteredStops: Boolean? = null,
)

@Serializable
data class VehicleEta(
    @SerialName("stop_id") val stopId: String = "",
    @SerialName("stop_name") val stopName: String = "",
    @SerialName("eta_seconds") val etaSeconds: Long = 0,
    @SerialName("arrival_time") val arrivalTime: Long? = null,
    @SerialName("arrival_time_unix") val arrivalTimeUnix: Long? = null,
)

@Serializable
data class LiveRouteVehicle(
    val number: String,
    val position: LatLon? = null,
    val bearing: Double = 0.0,
    val currentTripId: String? = null,
    val isUpcomingTrip: Boolean = false,
    val locationUTCTimestamp: String? = null,
    val serviceTierName: String? = null,
    val serviceTierType: String? = null,
    val availableSeats: Int? = null,
    val occupiedSeats: Int? = null,
    val eta: List<VehicleEta> = emptyList(),
)

@Serializable
data class LiveVehiclesGroup(val liveVehicles: List<LiveRouteVehicle> = emptyList())

@Serializable
data class RouteServiceabilityLeg(
    val legOrder: Int = 0,
    val routeWithLiveVehicles: List<LiveVehiclesGroup> = emptyList(),
)

@Serializable
data class RouteServiceabilityResponse(
    val alternateRouteCodes: List<String>? = null,
    val legs: List<RouteServiceabilityLeg> = emptyList(),
) {
    val liveVehicles: List<LiveRouteVehicle>
        get() = legs.flatMap { it.routeWithLiveVehicles }.flatMap { it.liveVehicles }
}

@Serializable
data class SetOnboardedVehicleDetailsRequest(val vehicleNumber: String)
