import { randomUUID } from "./uuid.js";
import type {
  VehicleMode,
  AssetManifestResponse,
  AuthInfo,
  AuthRequest,
  FrfsBooking,
  FrfsConfirmQuoteRequest,
  FrfsQuote,
  FrfsSearchRequest,
  FrfsSearchResponse,
  InitiatedJourney,
  JourneyConfirmRequest,
  JourneyConfirmResponse,
  JourneyInfo,
  JourneyPaymentStatus,
  JourneyListResponse,
  LatLon,
  MultimodalSearchAddress,
  MultimodalSearchRequest,
  MultimodalSearchResponse,
  PinSearchBusLeg,
  PinSearchResult,
  PlaceNameResult,
  NearbyDriversRequest,
  NearbyDriversResponse,
  NextVehicleDetailsResponse,
  PassingRoute,
  RouteDetails,
  RouteServiceabilityResponse,
  SetOnboardedVehicleDetailsRequest,
  VerifyOtpRequest,
  VerifyOtpResponse,
} from "./types.js";

export interface ChennaiOneClientOptions {
  /** Default: the real production host this was reverse-engineered against. */
  baseUrl?: string;
  /** Headers the backend expects on every call (see README). Set x-package etc. to values accurate for your client. */
  headers?: Record<string, string>;
  /** Populated after auth/verify; also settable directly if you already have one. */
  token?: string;
}

function addressFromPlace(place: PlaceNameResult | undefined): MultimodalSearchAddress {
  const part = (type: string) =>
    place?.addressComponents.find((c) => c.types.includes(type))?.longName ?? "";
  return {
    title: part("street_number") || place?.formattedAddress.split(",")[0] || "",
    area: part("route"),
    areaCode: part("postal_code"),
    city: part("locality"),
    state: part("administrative_area_level_1"),
    country: part("country"),
    placeId: place?.placeId,
    extras: "",
    instructions: "",
  };
}

export class ApiError extends Error {
  constructor(
    public status: number,
    public errorCode: string | undefined,
    message: string,
  ) {
    super(message);
  }
}

export class ChennaiOneClient {
  private baseUrl: string;
  private headers: Record<string, string>;
  private token?: string;

  constructor(opts: ChennaiOneClientOptions = {}) {
    this.baseUrl = opts.baseUrl ?? "https://api.moving.tech/pilot/app/v2";
    this.headers = {
      "content-type": "application/json",
      accept: "application/json",
      ...opts.headers,
    };
    this.token = opts.token;
  }

  setToken(token: string | undefined) {
    this.token = token;
  }

  private async request<T>(
    method: string,
    path: string,
    body?: unknown,
  ): Promise<T> {
    const headers: Record<string, string> = { ...this.headers };
    if (this.token) headers.token = this.token;

    const res = await fetch(this.baseUrl + path, {
      method,
      headers,
      body: body !== undefined ? JSON.stringify(body) : undefined,
    });

    const text = await res.text();
    let data: any;
    try {
      data = text ? JSON.parse(text) : undefined;
    } catch {
      // Some errors come back as plain text, not JSON.
      if (!res.ok) throw new ApiError(res.status, undefined, text || res.statusText);
      throw new ApiError(res.status, undefined, `Non-JSON response: ${text.slice(0, 200)}`);
    }

    if (!res.ok) {
      throw new ApiError(res.status, data?.errorCode, data?.errorMessage ?? res.statusText);
    }
    return data as T;
  }

  // --- auth -----------------------------------------------------------

  auth(req: AuthRequest): Promise<AuthInfo> {
    return this.request("POST", "/auth", req);
  }

  verifyOtp(authId: string, req: VerifyOtpRequest): Promise<VerifyOtpResponse> {
    return this.request<VerifyOtpResponse>("POST", `/auth/${authId}/verify`, req).then((r) => {
      this.token = r.token;
      return r;
    });
  }

  logout(): Promise<{ result: string }> {
    return this.request("POST", "/auth/logout", {});
  }

  // --- live tracking ---

  nearbyDrivers(req: NearbyDriversRequest): Promise<NearbyDriversResponse> {
    return this.request("POST", "/nearbyDrivers", req);
  }

  /** Every live vehicle on a route in one call, with per-stop ETAs. Preferred over nearbyDrivers area scans. */
  routeServiceability(routeCode: string, legOrder = 0): Promise<RouteServiceabilityResponse> {
    return this.request("POST", "/multimodal/routeServiceability", {
      routeCodes: [{ legOrder, routeCodes: [routeCode] }],
    });
  }

  /** Every route through a stop with the live vehicles heading there (and their ETAs): one call per stop. */
  stopRoutes(stopCode: string): Promise<PassingRoute[]> {
    return this.request("GET", `/multimodal/track/stop/${encodeURIComponent(stopCode)}/routes?`);
  }

  /** Routes connecting two stops (`alternateRouteCodes`); the backend works them out, no routeCodes in the request. */
  routesBetweenStops(
    sourceStopCode: string,
    destinationStopCode: string,
  ): Promise<RouteServiceabilityResponse> {
    return this.request("POST", "/multimodal/routeServiceability", {
      sourceStopCode,
      destinationStopCode,
      allowClusteredStops: true,
    });
  }

  /** Reverse-geocode a pin (what the app does for every dropped pin). */
  placeName(pin: LatLon): Promise<PlaceNameResult[]> {
    return this.request("POST", "/maps/getPlaceName", {
      getBy: { tag: "ByLatLong", contents: { lat: pin.lat, lon: pin.lon } },
    });
  }

  /** Raw pin-to-pin journey search as the app sends it (GPS point + address per end). Creates server-side journeys. */
  multimodalSearch(
    origin: { gps: LatLon; address: MultimodalSearchAddress },
    destination: { gps: LatLon; address: MultimodalSearchAddress },
  ): Promise<MultimodalSearchResponse> {
    const body: MultimodalSearchRequest = {
      contents: {
        origin,
        destination,
        isSourceManuallyMoved: false,
        isDestinationManuallyMoved: false,
        isReallocationEnabled: true,
        isSpecialLocation: false,
        stops: [],
        sessionToken: randomUUID(),
        quotesUnifiedFlow: true,
      },
      fareProductType: "ONE_WAY",
    };
    return this.request("POST", "/multimodalSearch", body);
  }

  /**
   * Pin-based route search as the app does it: geocode both pins, call
   * /multimodalSearch, collect the Bus legs. Pass `addresses` to skip the
   * geocoding. Journeys are full trips; use `busLegs` / `routeCodes` to draw routes.
   */
  async routesBetweenPins(
    start: LatLon,
    end: LatLon,
    addresses?: { start: MultimodalSearchAddress; end: MultimodalSearchAddress },
  ): Promise<PinSearchResult> {
    const [from, to] = addresses
      ? [addresses.start, addresses.end]
      : await Promise.all([this.placeName(start), this.placeName(end)]).then(([a, b]) => [
          addressFromPlace(a[0]),
          addressFromPlace(b[0]),
        ]);

    const res = await this.multimodalSearch(
      { gps: start, address: from },
      { gps: end, address: to },
    );

    const busLegs: PinSearchBusLeg[] = [];
    const routeCodes: string[] = [];
    const addCode = (c: string | null | undefined) => {
      if (c && !routeCodes.includes(c)) routeCodes.push(c);
    };
    for (const journey of res.journeys ?? []) {
      for (const leg of journey.journeyLegs) {
        if (leg.journeyMode !== "Bus") continue;
        for (const d of leg.routeDetails) {
          if (!d.routeCode || !d.fromStationCode || !d.toStationCode) continue;
          addCode(d.routeCode);
          d.alternateRouteIds.forEach(addCode);
          if (busLegs.some((b) => b.routeCode === d.routeCode && b.fromStationCode === d.fromStationCode && b.toStationCode === d.toStationCode)) continue;
          busLegs.push({
            journeyId: journey.journeyId,
            routeCode: d.routeCode,
            alternateRouteCodes: d.alternateRouteIds,
            shortName: d.alternateShortNames[0] ?? d.color ?? d.routeCode,
            fromStationCode: d.fromStationCode,
            toStationCode: d.toStationCode,
            fromStationLatLong: d.fromStationLatLong,
            toStationLatLong: d.toStationLatLong,
          });
        }
      }
    }
    return { searchId: res.searchId, journeys: res.journeys ?? [], busLegs, routeCodes };
  }

  /**
   * Metro / suburban (MRTS) journeys between two stations, as the app does it: the stop-pair
   * `routeServiceability` call fails for rail, so the app uses /multimodalSearch with
   * `originStopCode` / `destinationStopCode` + `vehicleCategory` ("PTSearch"). Journeys are
   * returned whole; `railLegs` / `routeCodes` pull out the rail legs for drawing routes.
   */
  async railJourneysBetweenStops(
    mode: Exclude<VehicleMode, "BUS">,
    from: { code: string; name: string; lat: number; lon: number },
    to: { code: string; name: string; lat: number; lon: number },
  ): Promise<PinSearchResult> {
    const place = (s: typeof from) => ({
      address: { title: s.name, area: s.name, door: s.name },
      gps: { lat: s.lat, lon: s.lon },
    });
    const body = {
      contents: {
        origin: place(from),
        destination: place(to),
        originStopCode: from.code,
        destinationStopCode: to.code,
        firstMileRemoved: true,
        recentLocationId: null,
        startTime: new Date().toISOString(),
        platformType: "MULTIMODAL",
        vehicleCategory: mode,
        currentLocation: { lat: from.lat, lon: from.lon },
        routeCodeEditedManually: false,
      },
      fareProductType: "PTSearch",
    };
    const res: MultimodalSearchResponse = await this.request("POST", "/multimodalSearch", body);
    const busLegs: PinSearchBusLeg[] = []; // rail legs, same shape
    const routeCodes: string[] = [];
    for (const journey of res.journeys ?? []) {
      for (const leg of journey.journeyLegs) {
        if (leg.journeyMode === "Walk" || leg.journeyMode === "Taxi" || leg.journeyMode === "Bus") continue;
        for (const d of leg.routeDetails) {
          if (!d.routeCode || !d.fromStationCode || !d.toStationCode) continue;
          if (busLegs.some((b) => b.routeCode === d.routeCode && b.fromStationCode === d.fromStationCode && b.toStationCode === d.toStationCode)) continue;
          if (!routeCodes.includes(d.routeCode)) routeCodes.push(d.routeCode);
          busLegs.push({
            journeyId: journey.journeyId,
            routeCode: d.routeCode,
            alternateRouteCodes: [], // rail trips each have their own code; the list would be dozens of identical shapes
            shortName: d.alternateShortNames[0] ?? d.color ?? d.routeCode,
            fromStationCode: d.fromStationCode,
            toStationCode: d.toStationCode,
            fromStationLatLong: d.fromStationLatLong,
            toStationLatLong: d.toStationLatLong,
          });
        }
      }
    }
    return { searchId: res.searchId, journeys: res.journeys ?? [], busLegs, routeCodes };
  }

  /** Pointer to the static route-master snapshot on a CDN (versioned by sha256). See web/src/transitData.ts. */
  assetManifest(assetTypes: string[]): Promise<AssetManifestResponse> {
    return this.request("GET", `/assetManifest?assetTypes=${encodeURIComponent(JSON.stringify(assetTypes))}`);
  }

  frfsRoute(routeCode: string, city = "Chennai", vehicleType: VehicleMode = "BUS"): Promise<RouteDetails> {
    const qs = `?city=${encodeURIComponent(city)}&platformType=%22MULTIMODAL%22&vehicleType=%22${vehicleType}%22&`;
    return this.request("GET", `/frfs/route/${routeCode}/${qs}`);
  }

  nextVehicleDetails(routeCode: string, stopCode: string): Promise<NextVehicleDetailsResponse> {
    return this.request(
      "GET",
      `/nextVehicleDetails/${routeCode}/${stopCode}/?vehicleType=%22BUS%22&`,
    );
  }

  // --- ticket purchase (single bus ticket) ---
  //
  // Real money: confirmQuote creates a booking and payment order, and the user
  // pays on the hosted page. Nothing here skips payment (the spec's
  // `isMockPayment` flag is deliberately unsupported).

  /** Fares for a boarding/alighting stop pair on one route. Side-effect free apart from a search record. */
  frfsSearch(
    req: Omit<FrfsSearchRequest, "platformType" | "quantity" | "serviceTier"> &
      Partial<Pick<FrfsSearchRequest, "quantity" | "serviceTier">>,
  ): Promise<FrfsSearchResponse> {
    const body: FrfsSearchRequest = {
      quantity: 1,
      serviceTier: "ORDINARY",
      platformType: "MULTIMODAL",
      ...req,
    };
    const qs = `?vehicleType=%22BUS%22&newServiceTiers=${encodeURIComponent(JSON.stringify([body.serviceTier]))}&`;
    return this.request("POST", `/frfs/search${qs}`, body);
  }

  /** Creates the booking (PAYMENT_PENDING) and payment order; no ticket until paid. Defaults to `quantity` of the first category (ADULT). */
  confirmQuote(quote: FrfsQuote, quantity = quote.quantity): Promise<FrfsBooking> {
    const category = quote.categories[0];
    if (!category) throw new Error("Quote has no fare categories");
    const body: FrfsConfirmQuoteRequest = {
      ticketQuantity: quantity,
      offered: [{ quoteCategoryId: category.categoryId, quantity }],
      enableOffer: true,
      isSpotBooking: false,
    };
    return this.request("POST", `/frfs/quote/v2/${quote.quoteId}/confirm?`, body);
  }

  frfsBookingStatus(bookingId: string): Promise<FrfsBooking> {
    return this.request("GET", `/frfs/booking/${bookingId}/status?`);
  }

  /** Booked journeys, newest first. Single bus tickets are one-leg journeys. First page only (paging params weren't captured). */
  listJourneys(limit = 5): Promise<JourneyListResponse> {
    return this.request(
      "GET",
      `/rideBooking/listV2?limit=${limit}&isPaymentSuccess=true&bookingRequestType=%22JourneyRequest%22&`,
    );
  }

  // --- multi-leg journey booking ---
  //
  // Real money: confirmJourney creates one payment order for every bookable
  // leg, paid on the hosted page.

  /** Prices a journey from multimodalSearch's `journeys[]`; books nothing. The legs carry the fare categories confirmJourney needs. */
  initiateJourney(journeyId: string): Promise<InitiatedJourney> {
    return this.request("POST", `/multimodal/${journeyId}/initiate?`, {});
  }

  /**
   * Books every bookable leg of an initiated journey (`quantity` adults each, default 1; see
   * MAX_TICKETS_BY_MODE for the per-mode caps, which the caller must respect) and
   * creates the single payment order. Walk legs get no selection.
   *
   * Subway ("SUBWAY"/MRTS) legs are a special case: the app only books one if it has a
   * `crisSdkResponse` for it (see JourneyConfirmRequest), produced by calling CRIS's own native
   * UTS SDK from inside the Android app — a separate, device-registered integration with CRIS's
   * backend, not api.moving.tech. There's no HTTP equivalent to call instead, and this client
   * can't produce that token, so by default a Subway leg is sent with `skipBooking: true` (the
   * rest of the journey still books normally). Pass a `crisSdkResponse` via `subwayResponses`,
   * keyed by `journeyLegOrder`, only if you already have one from elsewhere (e.g. a capture from
   * the real app for that exact rider/leg) — this client has no way to obtain one itself.
   */
  confirmJourney(
    journey: InitiatedJourney,
    subwayResponses?: Record<number, string>,
    quantity = 1,
  ): Promise<JourneyConfirmResponse> {
    const body: JourneyConfirmRequest = {
      journeyConfirmReqElements: journey.legs.map((leg) => {
        const category = leg.legExtraInfo?.contents.categories?.[0];
        const crisSdkResponse = leg.travelMode === "Subway" ? subwayResponses?.[leg.order] : undefined;
        const unbookableSubway = leg.travelMode === "Subway" && !crisSdkResponse;
        // Taxi/auto legs are ride-hailing bookings made in the official app: never pick a category for one.
        const ride = /taxi|auto|cab|rickshaw/i.test(leg.travelMode);
        return {
          journeyLegOrder: leg.order,
          skipBooking: unbookableSubway,
          categorySelectionReq:
            leg.bookingAllowed && category && !unbookableSubway && !ride
              ? [{ quoteCategoryId: category.categoryId, quantity }]
              : [],
          ...(crisSdkResponse ? { crisSdkResponse } : {}),
        };
      }),
      enableOffer: true,
    };
    return this.request("POST", `/multimodal/${journey.journeyId}/confirm?`, body);
  }

  journeyPaymentStatus(journeyId: string): Promise<JourneyPaymentStatus> {
    return this.request("GET", `/multimodal/${journeyId}/booking/paymentStatus?`);
  }

  // --- ticket activation ("Bus OTP" == the vehicle's own plate number) -

  bookingInfo(journeyId: string): Promise<JourneyInfo> {
    return this.request("GET", `/multimodal/${journeyId}/booking/info?`);
  }

  /**
   * Activates one bus leg's ticket on the vehicle being boarded. `legOrder` is
   * the leg's `order` in the journey (Walk legs take numbers too, e.g. 1 and 3
   * in Walk,Bus,Walk,Bus,Walk); each bus leg is activated separately.
   *
   * IRREVERSIBLE: the ticket becomes USED, the leg moves to FEEDBACK_PENDING
   * (not a success flag) and unifiedQR changes. A `Success` reply alone isn't
   * proof the app shows it activated. The backend rejects a vehicle on the
   * wrong route or tier (400, e.g. VEHICLE_SERVICE_TIER_UNSERVICEABLE).
   * `subLegOrder` defaults to 1, the only value observed.
   */
  activateLeg(
    journeyId: string,
    legOrder: number,
    vehicleNumber: string,
    subLegOrder = 1,
  ): Promise<JourneyInfo> {
    return this.activateTicket(journeyId, legOrder, subLegOrder, { vehicleNumber });
  }

  /** Single-bus journey shorthand: leg 0, sub-leg 1 (the verified case). */
  activateSingleTicket(journeyId: string, vehicleNumber: string): Promise<JourneyInfo> {
    return this.activateLeg(journeyId, 0, vehicleNumber);
  }

  activateTicket(
    journeyId: string,
    legOrder: number,
    subLegOrder: number,
    req: SetOnboardedVehicleDetailsRequest,
  ): Promise<JourneyInfo> {
    return this.request(
      "POST",
      `/multimodal/${journeyId}/order/${legOrder}/subleg/${subLegOrder}/setOnboardedVehicleDetails?`,
      req,
    );
  }
}
