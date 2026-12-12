import type {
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
  RouteDetails,
  RouteServiceabilityResponse,
  SetOnboardedVehicleDetailsRequest,
  VerifyOtpRequest,
  VerifyOtpResponse,
} from "./types.js";

export interface ChennaiOneClientOptions {
  /** Default: the real production host this was reverse-engineered against. */
  baseUrl?: string;
  /**
   * Headers the real backend expects on every call (see README's "Base URL
   * and headers" section). x-package/x-rn-version identify the calling app
   * to the backend; set them to whatever is accurate for your client, not
   * necessarily the original app's values.
   */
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
      // Some error responses (e.g. request-body decode failures) come back
      // as a plain-text message, not JSON.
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

  // --- live tracking (the part that was slow/clunky in the RN app) ----

  nearbyDrivers(req: NearbyDriversRequest): Promise<NearbyDriversResponse> {
    return this.request("POST", "/nearbyDrivers", req);
  }

  /**
   * The real way to get every live vehicle on a route: one targeted call,
   * no area-scanning, no rate-limit risk, and it comes with per-stop ETAs
   * as a bonus. Found by tracing the app's own "search by bus route
   * number" flow — nearbyDrivers (area-radius scanning) was a workaround
   * for not knowing this endpoint existed, not the right tool for this.
   */
  routeServiceability(routeCode: string, legOrder = 0): Promise<RouteServiceabilityResponse> {
    return this.request("POST", "/multimodal/routeServiceability", {
      routeCodes: [{ legOrder, routeCodes: [routeCode] }],
    });
  }

  /**
   * Point-to-point route search: given two stop codes, the backend itself
   * works out which routes connect them (`alternateRouteCodes`) — no
   * routeCodes in the request at all. This is a different flow than
   * tracking one known route; see web/src/main.ts's "find routes" handler.
   */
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

  /**
   * Raw pin-to-pin journey search, exactly as the app sends it: each end is
   * a GPS point plus an address. The backend snaps pins to stops itself.
   * Note each call creates server-side journeys (journeyId/searchId).
   */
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
        sessionToken: crypto.randomUUID(),
        quotesUnifiedFlow: true,
      },
      fareProductType: "ONE_WAY",
    };
    return this.request("POST", "/multimodalSearch", body);
  }

  /**
   * Pin-based start/stop route search, the way the app does it: reverse-
   * geocode both pins (/maps/getPlaceName), send them to /multimodalSearch,
   * and collect the Bus legs of the journeys it returns. Needs no local stop
   * list. Pass `addresses` to skip the two geocode calls.
   *
   * Every returned journey is a full trip (walk + bus/metro legs); use
   * `busLegs` / `routeCodes` to draw routes via frfsRoute(), or `journeys`
   * for the full itinerary.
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
   * Points to the app's full offline route master list (bus-number ->
   * route-code, every direction/variant, city-wide) — a static JSON
   * snapshot on a CDN, versioned by sha256/publishedAt, not an
   * api.moving.tech endpoint. Earlier code tried to resolve a bus number by
   * scanning live nearbyDrivers data for a matching vehicle, which only
   * worked for routes with a vehicle live nearby right now; this is the
   * actual, complete source — see web/src/transitData.ts for how it's
   * fetched and cached.
   */
  assetManifest(assetTypes: string[]): Promise<AssetManifestResponse> {
    return this.request("GET", `/assetManifest?assetTypes=${encodeURIComponent(JSON.stringify(assetTypes))}`);
  }

  frfsRoute(routeCode: string, city = "Chennai"): Promise<RouteDetails> {
    const qs = `?city=${encodeURIComponent(city)}&platformType=%22MULTIMODAL%22&vehicleType=%22BUS%22&`;
    return this.request("GET", `/frfs/route/${routeCode}/${qs}`);
  }

  nextVehicleDetails(routeCode: string, stopCode: string): Promise<NextVehicleDetailsResponse> {
    return this.request(
      "GET",
      `/nextVehicleDetails/${routeCode}/${stopCode}/?vehicleType=%22BUS%22&`,
    );
  }

  // --- ticket purchase (single bus ticket) ------------------------------
  //
  // Money is involved: confirmQuote creates a real booking and payment
  // order. The user pays on the hosted page in booking.payment.paymentOrder
  // .payment_links.web — nothing here skips or fakes payment (the spec lists
  // an `isMockPayment` query flag on confirm; deliberately unsupported).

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

  /**
   * Creates the booking (status PAYMENT_PENDING) and its payment order.
   * Defaults to buying `quantity` of the quote's first category (ADULT).
   * The ticket is NOT issued until the user pays.
   */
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

  /**
   * The user's booked journeys, newest first (what the app's "My tickets"
   * shows). Single bus tickets appear as one-leg journeys. Only the first
   * page is supported: the next-page request params weren't captured.
   */
  listJourneys(limit = 5): Promise<JourneyListResponse> {
    return this.request(
      "GET",
      `/rideBooking/listV2?limit=${limit}&isPaymentSuccess=true&bookingRequestType=%22JourneyRequest%22&`,
    );
  }

  // --- multi-leg journey booking (Walk/Metro/Bus... in one purchase) -------
  //
  // Money is involved: confirmJourney creates a real payment order for every
  // bookable leg at once. The user pays on the hosted page in
  // orderSdkPayload.payment_links.web; nothing here skips or fakes payment.

  /**
   * Prices a journey from multimodalSearch's `journeys[]` (no body, as the
   * app sends it). Safe to call repeatedly; it books nothing, but the
   * returned legs carry the fare categories confirmJourney needs.
   */
  initiateJourney(journeyId: string): Promise<InitiatedJourney> {
    return this.request("POST", `/multimodal/${journeyId}/initiate?`, {});
  }

  /**
   * Books every bookable leg of an initiated journey (1 adult each) and
   * creates the single payment order. Walk legs get no selection.
   */
  confirmJourney(journey: InitiatedJourney): Promise<JourneyConfirmResponse> {
    const body: JourneyConfirmRequest = {
      journeyConfirmReqElements: journey.legs.map((leg) => {
        const category = leg.legExtraInfo?.contents.categories?.[0];
        return {
          journeyLegOrder: leg.order,
          skipBooking: false,
          categorySelectionReq:
            leg.bookingAllowed && category ? [{ quoteCategoryId: category.categoryId, quantity: 1 }] : [],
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
   * Activates one bus leg's ticket on the vehicle you're boarding. `legOrder`
   * is the leg's own `order` in the journey (e.g. 1 and 3 for a
   * Walk,Bus,Walk,Bus,Walk journey — Walk legs take numbers too); each bus
   * leg has its own ticket and is activated separately.
   *
   * `subLegOrder` defaults to 1. Verified live on both bus legs (orders 1
   * and 3) of a Walk,Bus,Walk,Bus,Walk journey and on a single-bus journey
   * (leg 0), so `order/{legOrder}/subleg/1` is the working form; what other
   * sub-leg values would mean (if anything) is still unknown. IRREVERSIBLE:
   * the ticket becomes USED, the leg moves to FEEDBACK_PENDING (feedback
   * wait, not a success flag) and the journey's unifiedQR changes. A
   * `Success` reply was NOT enough to make the real app show the ticket as
   * activated once, so don't treat it as proof. The
   * backend also rejects a vehicle on the wrong route or tier (400, e.g.
   * VEHICLE_SERVICE_TIER_UNSERVICEABLE).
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
