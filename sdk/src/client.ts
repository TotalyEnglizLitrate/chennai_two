import type {
  AuthInfo,
  AuthRequest,
  JourneyInfo,
  LatLon,
  NearbyDriversRequest,
  NearbyDriversResponse,
  NextVehicleDetailsResponse,
  RouteDetails,
  RouteServiceabilityResponse,
  SetOnboardedVehicleDetailsRequest,
  TrackedVehicle,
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
   * There is no endpoint in the reverse-engineered API that resolves a
   * rider-facing bus number (e.g. "7H", the `shortName` field) to the
   * internal numeric `routeCode` the rest of the API needs — `routeCode`
   * and `shortName` are unrelated identifiers (frfs/activeRoutes doesn't
   * even carry shortName). The only data source that has both together is
   * live vehicle tracking, so this scans a nearbyDrivers call for a
   * currently-active vehicle with a matching shortName. Returns undefined
   * if no live vehicle with that number is within range right now (the bus
   * number itself might still be valid, just not currently operating/
   * nearby — this can't tell the difference).
   */
  async resolveRouteCodeByShortName(
    location: LatLon,
    shortName: string,
    radius = 20000,
  ): Promise<string | undefined> {
    const res = await this.nearbyDrivers({ location, radius, travelMode: "Bus" });
    const vehicles: TrackedVehicle[] = res.vehicleDataBuckets.flatMap(
      (b) => b.vehicleInfo.contents.vehicles,
    );
    const match = vehicles.find(
      (v) => v.shortName.trim().toLowerCase() === shortName.trim().toLowerCase(),
    );
    return match?.routeCode;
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

  // --- ticket activation ("Bus OTP" == the vehicle's own plate number) -

  bookingInfo(journeyId: string): Promise<JourneyInfo> {
    return this.request("GET", `/multimodal/${journeyId}/booking/info?`);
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
