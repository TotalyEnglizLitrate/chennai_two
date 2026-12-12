/**
 * Hand-written against the real, captured schemas in ../../openapi.json
 * (search that file for "x-source": "captured traffic" to see the source
 * for each shape below). Only the endpoints needed for the map/tracking/
 * ticket-activation demo are typed; see openapi.json for everything else.
 */

export interface LatLon {
  lat: number;
  lon: number;
}

// GET /assetManifest
export interface AssetManifestResponse {
  assets: {
    assetType: string;
    publishedAt: string;
    sha256: string;
    url: string;
    version: string;
  }[];
}

// The route-master snapshot itself (fetched from an asset's `url` above, not
// from api.moving.tech) — one entry per route *direction/variant*, so one
// bus number (sN) can legitimately map to several route codes (cd).
export interface RouteMasterEntry {
  cd: string; // route code
  sN: string; // bus number / shortName
  lN: string; // long name ("A To B")
  ibc?: string; // integratedBppConfigId
  vt: string; // vehicle type, e.g. "BUS"
}

export interface StopMasterEntry {
  cd: string; // stop code
  nm: string; // stop name
  lt: number; // lat
  ln: number; // lon
  ad?: string; // address/sub-area
  pf?: string; // platform/direction info, e.g. "Towards X"
  psc?: string; // parent stop code
  vt: string; // vehicle type, e.g. "BUS"
}

export interface RouteMasterSnapshot {
  rs: RouteMasterEntry[]; // routes
  ss: StopMasterEntry[]; // stops
}

// POST /maps/getPlaceName — reverse geocode a pin. The app calls this for
// each dropped pin and feeds the result into multimodalSearch's address.
export interface PlaceAddressComponent {
  longName: string;
  shortName: string;
  types: string[]; // e.g. "street_number", "route", "locality", "postal_code"
}

export interface PlaceNameResult {
  addressComponents: PlaceAddressComponent[];
  formattedAddress: string;
  location: LatLon;
  placeId: string;
  plusCode?: string;
  source: string;
}

// POST /multimodalSearch — the app's pin-based "from / to" search. Both
// pins go to the backend as raw GPS plus an address blob; the backend snaps
// them to stops itself and returns whole journeys (Walk/Bus/Metro/... legs).
export interface MultimodalSearchAddress {
  title: string;
  area: string;
  areaCode: string;
  city: string;
  state: string;
  country: string;
  placeId?: string;
  door?: string;
  street?: string;
  extras: string;
  instructions: string;
}

export interface MultimodalSearchLocation {
  address: MultimodalSearchAddress;
  gps: LatLon;
}

export interface MultimodalSearchRequest {
  contents: {
    origin: MultimodalSearchLocation;
    destination: MultimodalSearchLocation;
    isSourceManuallyMoved: boolean;
    isDestinationManuallyMoved: boolean;
    isReallocationEnabled: boolean;
    isSpecialLocation: boolean;
    stops: unknown[];
    sessionToken: string;
    quotesUnifiedFlow: boolean;
  };
  fareProductType: "ONE_WAY";
}

export interface JourneyLegRouteDetail {
  routeCode: string | null; // null on Walk legs
  alternateRouteIds: string[]; // other route codes serving the same stops
  alternateShortNames: string[]; // bus numbers, parallel to alternateRouteIds
  fromStationCode: string | null;
  toStationCode: string | null;
  fromStationLatLong: LatLon;
  toStationLatLong: LatLon;
  color: string | null;
  colorCode: string | null;
}

export interface JourneyLeg {
  journeyLegId: string;
  journeyLegOrder: number;
  journeyMode: "Walk" | "Bus" | "Metro" | "Subway" | (string & {});
  duration: number; // seconds
  distance: { unit: string; value: number };
  estimatedMinFare: number;
  estimatedMaxFare: number;
  fromLatLong: LatLon;
  toLatLong: LatLon;
  fromStationCode: string | null;
  toStationCode: string | null;
  routeDetails: JourneyLegRouteDetail[];
}

export interface Journey {
  journeyId: string;
  duration: number; // seconds
  distance: { unit: string; value: number };
  startTime: string;
  endTime: string;
  modes: string[];
  journeyLegs: JourneyLeg[];
  totalMinFare: number;
  totalMaxFare: number;
  relevanceScore: number;
}

export interface MultimodalSearchResponse {
  searchId: string;
  searchExpiry: string;
  journeys: Journey[];
  firstJourney: Journey;
  firstJourneyInfo: unknown;
  viaRoutes: unknown[];
  multimodalWarning: unknown;
  showMultimodalWarning: boolean;
  crisSdkToken: string | null;
}

/** A single bus leg pulled out of a journey by routesBetweenPins(). */
export interface PinSearchBusLeg {
  journeyId: string;
  routeCode: string;
  /** Other route codes the backend says serve the same boarding/alighting stops. */
  alternateRouteCodes: string[];
  shortName: string;
  fromStationCode: string;
  toStationCode: string;
  fromStationLatLong: LatLon;
  toStationLatLong: LatLon;
}

export interface PinSearchResult {
  searchId: string;
  journeys: Journey[];
  /** De-duplicated bus legs across all journeys (primary routeCode only). */
  busLegs: PinSearchBusLeg[];
  /** Every distinct bus route code found, primary + alternates, in order seen. */
  routeCodes: string[];
}

// --- single bus ticket purchase (FRFS) -----------------------------------
// Flow: frfsSearch -> frfsConfirmQuote (creates a booking in PAYMENT_PENDING
// and returns a hosted payment page URL) -> user pays there -> poll
// frfsBookingStatus. Captured traffic only ever reached PAYMENT_PENDING, so
// only PAYMENT_PENDING -> CONFIRMED has been observed (cancel/refund/expiry states are unknown).

export interface Money {
  amount: number;
  currency: string; // "INR"
}

/**
 * Bus service tiers seen in captured traffic. `type` is what the API takes
 * (frfsSearch's serviceTier / newServiceTiers); `name` is the label the app
 * shows (EXECUTIVE is branded "Delux"). Only ORDINARY has ever been sent to
 * /frfs/search in a capture — the others are what live vehicles and
 * getLegTierOptions report, so treat a search with them as unverified and
 * check the returned quote's serviceTierType.
 */
export const BUS_SERVICE_TIERS = [
  { type: "ORDINARY", name: "Ordinary" },
  { type: "EXECUTIVE", name: "Delux" },
  { type: "AC", name: "AC" },
] as const;

export type BusServiceTier = (typeof BUS_SERVICE_TIERS)[number]["type"];

export interface FrfsSearchRequest {
  fromStationCode: string;
  toStationCode: string;
  routeCode: string;
  quantity: number;
  serviceTier: string; // see BUS_SERVICE_TIERS; default "ORDINARY"
  platformType: "MULTIMODAL";
  /** Per-install device id the app sends (named imeiNumber by the backend). */
  imeiNumber: string;
}

export interface FrfsQuoteCategory {
  categoryId: string;
  categoryName: string; // e.g. "ADULT"
  categoryPrice: Money;
  categoryOfferedPrice: Money;
  categorySelectedQuantity: number;
}

export interface FrfsQuote {
  quoteId: string;
  routeCode: string;
  price: number;
  priceWithCurrency: Money;
  quantity: number;
  serviceTierName: string;
  serviceTierType: string;
  vehicleType: string;
  validTill: string;
  categories: FrfsQuoteCategory[];
}

export interface FrfsSearchResponse {
  searchId: string;
  quotes: FrfsQuote[];
}

export interface FrfsConfirmQuoteRequest {
  ticketQuantity: number;
  offered: { quoteCategoryId: string; quantity: number }[];
  enableOffer: boolean;
  isSpotBooking: boolean;
}

/** Confirmed from a paid booking (CONFIRMED / payment SUCCESS). */
export interface FrfsTicket {
  ticketNumber: string;
  /** Seen: "ACTIVE" (unused), "USED" (activated/consumed), "EXPIRED". */
  status: string;
  /** Human-readable, e.g. "ROUTE: <n> | FROM: <stop> | TO: <stop>". */
  description: string;
  /**
   * Comma-separated string (signature + ticket fields) that the app encodes
   * as the ticket's QR code. Treat as a credential: never log or persist it.
   */
  qrData: string;
  qrEncoding: string | null;
  createdAt: string;
  validTill: string; // ~3h after purchase in the one capture
  isReturnTicket: boolean | null;
  scannedByVehicleNumber: string | null;
}

export interface FrfsBooking {
  bookingId: string;
  /** Seen: "PAYMENT_PENDING" -> "CONFIRMED" (after payment SUCCESS). */
  status: string;
  price: number;
  priceWithCurrency: Money;
  quantity: number;
  vehicleType: string;
  validTill: string;
  /** Empty until paid; "CONFIRMED" bookings carry their tickets here. */
  tickets: FrfsTicket[];
  payment: {
    status: string; // "NEW" until paid
    transactionId: string | null;
    paymentOrder: {
      order_id: string;
      status: string;
      /** `web` is a hosted payment page the user completes in a browser. */
      payment_links: {
        web: string | null;
        mobile: string | null;
        deep_link: string | null;
        iframe: string | null;
      };
    };
  } | null;
}

// --- multi-leg journey booking (POST /multimodal/{journeyId}/initiate|confirm) ---
// Flow (from captured traffic): multimodalSearch -> pick a journey ->
// initiateJourney (empty body; returns per-leg fares and fare categories) ->
// confirmJourney (one entry per leg; ONE payment order for the whole trip)
// -> pay on the hosted page -> poll journeyPaymentStatus. Only PENDING was
// ever captured, so the paid status values are unconfirmed.

export interface InitiatedLeg {
  order: number;
  travelMode: string; // "Walk" | "Metro" | "Bus" | ...
  bookingStatus: { tag: string; contents: unknown }; // e.g. {tag:"Initial",contents:"BOOKING_PENDING"}
  /** False for Walk legs. */
  bookingAllowed: boolean;
  skipBooking: boolean;
  estimatedMinFare: Money | null;
  estimatedMaxFare: Money | null;
  legExtraInfo: { contents: { categories?: FrfsQuoteCategory[] } } | null;
}

export interface InitiatedJourney {
  journeyId: string;
  /** Seen: "INITIATED". */
  journeyStatus: string;
  estimatedMinFare: Money;
  estimatedMaxFare: Money;
  legs: InitiatedLeg[];
}

export interface JourneyConfirmRequest {
  journeyConfirmReqElements: {
    journeyLegOrder: number;
    skipBooking: boolean;
    categorySelectionReq: { quoteCategoryId: string; quantity: number }[];
  }[];
  enableOffer: boolean;
}

export interface JourneyPaymentOrder {
  order_id: string;
  status?: string;
  payment_links: {
    web: string | null;
    mobile: string | null;
    deep_link: string | null;
    iframe: string | null;
  };
}

export interface JourneyConfirmResponse {
  /** Hosted payment page lives in .payment_links.web. Null when nothing is payable. */
  orderSdkPayload: JourneyPaymentOrder | null;
  gatewayReferenceId: string | null;
  orderCreationReq: unknown;
}

export interface JourneyPaymentStatus {
  journeyId: string;
  gatewayReferenceId: string | null;
  /** Seen: "PENDING". Paid values unconfirmed. */
  paymentOrder: { status: string; sdkPayload: unknown };
}

// --- viewing booked tickets (GET /rideBooking/listV2) ----------------------
// A single bus ticket is a one-leg "journey" (isSingleMode) whose leg has
// bookingStatus {tag: "FRFSTicket", contents: "ACTIVE"}. After activation
// (setOnboardedVehicleDetails) the leg moves to {tag: "Feedback", contents:
// "FEEDBACK_PENDING"}. Shapes from captured traffic; only first-page,
// all-bus, ordinary-tier data was seen.

export interface BookedStop {
  code: string;
  name: string;
  lat: number;
  lon: number;
}

export interface BookedLeg {
  order: number;
  travelMode: string; // "Bus", ...
  /** e.g. {tag:"FRFSTicket",contents:"ACTIVE"} or {tag:"Feedback",contents:"FEEDBACK_PENDING"} */
  bookingStatus: { tag: string; contents: unknown };
  validTill: string;
  legExtraInfo: {
    contents: {
      bookingId: string;
      routeCode: string;
      routeName: string;
      originStop: BookedStop;
      destinationStop: BookedStop;
      adultTicketQuantity: number;
      /** QR payload strings — credentials; never log or persist. */
      tickets: string[];
      ticketNo: string[];
      ticketValidity: string[];
      fleetNo: string | null;
      /** The tier the ticket was bought for; activation only works on a matching bus. */
      selectedServiceTier: { serviceTierType: string; serviceTierName: string } | null;
    };
  } | null;
}

export interface BookedJourney {
  journeyId: string;
  /** Seen: "INPROGRESS", "EXPIRED". */
  journeyStatus: string;
  isSingleMode: boolean;
  startTime: string;
  endTime: string;
  legs: BookedLeg[];
  /** The ticket QR content; see UnifiedQR. A credential. */
  unifiedQR?: UnifiedQR | null;
}

export interface JourneyListResponse {
  list: { tag: string; contents: BookedJourney }[];
  hasMoreData: boolean;
  /** Paging cursors the server returns; the request-side parameter names are unconfirmed. */
  journeyOffset: number | null;
  bookingOffset: number | null;
}

// POST /auth
export interface AuthRequest {
  mobileNumber: string;
  mobileCountryCode: string;
  /** Required by the backend (not optional) — "ANNA_APP" for Chennai One. */
  merchantId: string;
  allowBlockedUserLogin?: boolean;
}

export interface AuthInfo {
  attempts: number;
  authId: string;
  authType: string;
  depotCode: string | null;
  isDepotAdmin: boolean | null;
  isPersonBlocked?: boolean;
  person: unknown | null;
  token: string | null;
}

// POST /auth/{authId}/verify
export interface VerifyOtpRequest {
  otp: string;
  /** Required by the backend — a per-install UUID identifying this device/browser, not a push token despite the name. */
  deviceToken: string;
  commsConsent?: boolean;
}

export interface VerifyOtpResponse {
  person: unknown;
  token: string;
}

// POST /nearbyDrivers
export interface NearbyDriversRequest {
  location: LatLon;
  radius: number;
  travelMode: "Bus";
}

export interface TrackedVehicle {
  bearing: number;
  currentLocation: LatLon;
  distance: number;
  routeCode: string;
  routeState: string;
  serviceSubTypes: string[] | null;
  shortName: string;
  vehicleNumber: string;
}

export interface VehicleDataBucket {
  radius: number;
  travelMode: "Bus";
  vehicleInfo: {
    contents: {
      serviceTierName: string;
      serviceType: string;
      vehicles: TrackedVehicle[];
    };
    tag: string;
  };
}

export interface NearbyDriversResponse {
  vehicleDataBuckets: VehicleDataBucket[];
}

// GET /frfs/route/{routeCode}
export interface RouteStop {
  code: string;
  name: string;
  lat: number;
  lon: number;
  sequenceNum: number;
  distance: number | null;
  towards: string | null;
}

export interface RouteDetails {
  code: string;
  shortName: string;
  longName: string;
  startPoint: LatLon;
  endPoint: LatLon;
  stops: RouteStop[];
  totalStops: number;
  integratedBppConfigId: string;
}

// GET /nextVehicleDetails/{routeCode}/{stopCode}
export interface UpcomingVehicle {
  arrivalTimeInSeconds: number | null;
  routeCode: string;
  serviceName: string;
  serviceType: string;
  source: string;
}

export interface NextVehicleDetailsResponse {
  upcomingVehicles: UpcomingVehicle[];
}

// POST /multimodal/routeServiceability — the real way to get every live
// vehicle on a route in one call. Confirmed minimal request body works with
// just routeCodes (no stop codes needed); the rest of the fields appear in
// capture when the UI also had a trip/stops selected, but aren't required.
export interface RouteServiceabilityRequest {
  // Omitted entirely (not even an empty array) for a stop-to-stop search —
  // captured traffic shows the backend's own UI sends just
  // {sourceStopCode, destinationStopCode, allowClusteredStops} with no
  // routeCodes key at all in that case, and returns candidate routes via
  // alternateRouteCodes instead.
  routeCodes?: { legOrder: number; routeCodes: string[] }[];
  sourceStopCode?: string;
  destinationStopCode?: string;
  allowClusteredStops?: boolean;
  vehicleNumber?: string;
}

export interface VehicleEta {
  stop_id: string;
  stop_name: string;
  eta_seconds: number;
  arrival_time: number;
  arrival_time_unix: number;
}

export interface LiveRouteVehicle {
  number: string;
  position: LatLon;
  bearing: number;
  currentTripId: string;
  isUpcomingTrip: boolean;
  locationUTCTimestamp: string;
  serviceTierName: string | null;
  serviceTierType: string | null;
  availableSeats: number | null;
  occupiedSeats: number | null;
  eta: VehicleEta[];
}

export interface RouteServiceabilityResponse {
  alternateRouteCodes: string[] | null;
  effectiveStops: unknown;
  legs: {
    legOrder: number;
    routeWithLiveVehicles: { liveVehicles: LiveRouteVehicle[] }[];
  }[];
}

// POST /multimodal/{journeyId}/order/{legOrder}/subleg/{subLegOrder}/setOnboardedVehicleDetails
export interface SetOnboardedVehicleDetailsRequest {
  vehicleNumber: string;
}

export interface ApiError {
  errorCode: string;
  errorMessage: string | null;
  errorPayload: unknown;
}

// Deliberately loose: the real journey object is large (fare, stops, ticket
// QR payload, ...) and not all of it matters for this demo. See
// JourneyInfoResp in openapi.json for the full shape if you need more of it.
export interface UnifiedQR {
  type: string;
  version: string;
  txnId: string;
  createdAt: string;
  CMRL: unknown[]; // metro
  CRIS: unknown[]; // suburban rail
  MTC: { bookingId: string; isRoundTrip: boolean; ticketData: string[] }[]; // bus
}

export interface JourneyInfo {
  journeyId: string;
  journeyStatus: string;
  legs: unknown[];
  totalFare?: { amount: number; currency: string };
  /** "Success" on a successful activation (setOnboardedVehicleDetails). */
  result?: string;
  /**
   * The JSON object the app (most likely) encodes whole as the ticket QR:
   * a multi-provider envelope whose MTC (bus) entries carry the per-ticket
   * qrData strings in `ticketData`. Present before and after activation.
   * A credential: never log or persist. Exact serialization used for the QR
   * (compact JSON?) is unconfirmed.
   */
  unifiedQR?: UnifiedQR | null;
  [key: string]: unknown;
}
