/**
 * Hand-written from captured traffic; see openapi.json (`x-source: captured
 * traffic`) for the full schemas. Only the endpoints this client uses are typed.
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

// The route-master snapshot (fetched from an asset's `url`): one entry per route
// direction, so one bus number (sN) can map to several route codes (cd).
export interface RouteMasterEntry {
  cd: string; // route code
  sN: string; // bus number / shortName
  lN: string; // long name ("A To B")
  ibc?: string; // integratedBppConfigId
  vt: string; // vehicle type, e.g. "BUS"
}

/** Stop vehicle types in the route master. "SUBWAY" is suburban rail + MRTS. */
export type VehicleMode = "BUS" | "METRO" | "SUBWAY";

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

// POST /maps/getPlaceName: reverse-geocodes a pin; feeds multimodalSearch's address.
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

// POST /multimodalSearch: pin-based search. The backend snaps raw GPS + address to
// stops itself and returns whole journeys.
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

// --- single bus ticket purchase (FRFS) ---
// frfsSearch -> frfsConfirmQuote (booking in PAYMENT_PENDING + hosted payment URL) ->
// user pays -> poll frfsBookingStatus. Only PAYMENT_PENDING -> CONFIRMED was observed;
// cancel/refund/expiry states are unknown.

export interface Money {
  amount: number;
  currency: string; // "INR"
}

/**
 * Bus service tiers seen in traffic. `type` is the API value, `name` the app's
 * label (EXECUTIVE is "Delux"). Only ORDINARY was ever sent to /frfs/search;
 * treat the others as unverified and check the quote's serviceTierType.
 */
export const BUS_SERVICE_TIERS = [
  { type: "ORDINARY", name: "Ordinary" },
  { type: "EXECUTIVE", name: "Delux" },
  { type: "AC", name: "AC" },
] as const;

/** Most tickets one booking may hold, by the leg's `travelMode`. */
export const MAX_TICKETS_BY_MODE = { Bus: 4, Metro: 5 } as const;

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
// multimodalSearch -> initiateJourney (per-leg fares/categories) -> confirmJourney
// (one payment order for the trip) -> pay on the hosted page -> poll
// journeyPaymentStatus. Only PENDING was captured; paid values are unconfirmed.

export interface InitiatedLeg {
  order: number;
  travelMode: string; // "Walk" | "Metro" | "Bus" | ...
  bookingStatus: { tag: string; contents: unknown }; // e.g. {tag:"Initial",contents:"BOOKING_PENDING"}
  /** False for Walk legs. */
  bookingAllowed: boolean;
  skipBooking: boolean;
  estimatedMinFare: Money | null;
  estimatedMaxFare: Money | null;
  legExtraInfo: {
    contents: {
      categories?: FrfsQuoteCategory[];
      /**
       * Present on Subway ("SUBWAY"/MRTS) legs. The app derives its CRIS UTS SDK booking
       * input from the first and last entries: `sourceStationCode` = routeInfo[0].originStop.code,
       * `destinationStationCode` = routeInfo[routeInfo.length-1].destinationStop.code,
       * plus that last entry's `providerRouteId`/`ticketTypeCode`. See confirmJourney's doc comment:
       * this client cannot complete a Subway leg, since the booking authorization (`crisSdkResponse`)
       * can only be produced by CRIS's own native UTS SDK running inside the official app.
       */
      routeInfo?: {
        allAvailableRoutes: string[];
        originStop: { code: string; name: string };
        destinationStop: { code: string; name: string };
        providerRouteId: string;
        ticketTypeCode: string;
      }[];
    };
  } | null;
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
    /**
     * Subway ("SUBWAY"/MRTS) legs only. A booking-authorization token the app obtains by calling
     * CRIS's own native UTS SDK (in.org.cris.utsmasdk, bundled in the Android app) with the rider's
     * phone number and a device registration it holds (deviceID/zone/agentAccountID/sdkActivationKey
     * from a prior `/cris/getSDKData` + `/cris/otp/generation` device-binding flow). That SDK talks
     * directly to CRIS's backend — not api.moving.tech — and the token is opaque and device-bound.
     * There's no way to obtain one outside the real app on a real device, and this client doesn't
     * try: see confirmJourney.
     */
    crisSdkResponse?: string;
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

// --- booked tickets (GET /rideBooking/listV2) ---
// A single bus ticket is a one-leg journey (isSingleMode). Leg state is
// {FRFSTicket, ACTIVE}, then {Feedback, FEEDBACK_PENDING} after activation.
// Only first-page, all-bus, ordinary-tier data was seen.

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
  /** Line colour as hex ("#000092" for Metro Blue); seen on metro stops, may be null elsewhere. */
  color?: string | null;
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

// POST /multimodal/routeServiceability: every live vehicle on a route in one call.
// routeCodes alone is enough.
export interface RouteServiceabilityRequest {
  // Omitted entirely for stop-to-stop search: the app sends just
  // {sourceStopCode, destinationStopCode, allowClusteredStops} and gets candidates
  // back via alternateRouteCodes.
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

// GET /multimodal/track/stop/{stopCode}/routes: every route through one stop, with the
// vehicles heading to it. `eta` here is for that stop only. Shapes from captured traffic.
export interface PassingVehicle {
  vehicleNumber: string;
  serviceTierName?: string | null;
  serviceTierType?: string | null;
  eta?: VehicleEta | null;
}

export interface PassingRoute {
  routeCode: string;
  routeShortName: string;
  /** True when the route ends at this stop, so nobody can board there. */
  isLastStop?: boolean;
  liveVehicles?: PassingVehicle[] | null;
  schedules?: PassingVehicle[] | null;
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

// Deliberately loose: the real journey object is large; see JourneyInfoResp in openapi.json.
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
   * Most likely the whole object is the ticket QR: a multi-provider envelope whose
   * MTC entries carry per-ticket qrData in `ticketData`. A credential: never log or
   * persist. The exact serialization is unconfirmed.
   */
  unifiedQR?: UnifiedQR | null;
  [key: string]: unknown;
}
