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
export interface JourneyInfo {
  journeyId: string;
  journeyStatus: string;
  legs: unknown[];
  totalFare: { amount: number; currency: string };
  [key: string]: unknown;
}
