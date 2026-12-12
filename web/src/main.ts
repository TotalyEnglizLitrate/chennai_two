import { ChennaiOneClient, ApiError, type RouteDetails, type TrackedVehicle } from "@chennai-one/sdk";
import { createMap, LiveBusLayer, StopLayer } from "./map.js";
import { sampleRouteCenters } from "./geo.js";

// Covers the whole route with circles that don't overlap (see geo.ts),
// capped so one poll never fans out into more than this many parallel
// nearbyDrivers calls. Kept small and the poll interval long (below) — the
// real app only ever makes ONE nearbyDrivers call at a time (radius 500,
// following the map's current center), and ours already fans out several
// times that; going further triggers the backend's burst rate limit
// ("Hits limit reached. Try again in N sec.").
const SAMPLE_RADIUS_METERS = 4000;
const MAX_SAMPLE_POINTS = 3;
const POLL_INTERVAL_MS = 10000;

function parseRetryAfterSeconds(message: string): number | null {
  const m = message.match(/try again in\s*(\d+)\s*sec/i);
  return m ? Number(m[1]) : null;
}

// Headers the real backend expects alongside `token` (see README's "Base
// URL and headers" section / openapi.json's header components). The
// package/version values identify this as a non-production test client;
// if the backend starts rejecting requests, that itself is a useful finding
// (see STACK.md's "open questions" section) — it'd mean the API enforces an
// app allowlist and this approach needs a backend-for-frontend instead of
// calling it straight from the browser.
const client = new ChennaiOneClient({
  baseUrl: "/api/pilot/app/v2",
  headers: {
    "x-package": "chennai-one-web-preliminary",
    "x-client-version": "0.1.0",
    "x-device": "web/browser/preliminary-test",
  },
});

const loginEl = document.getElementById("login")!;
const appEl = document.getElementById("app")!;
const statusEl = document.getElementById("status")!;
const loginStatusEl = document.getElementById("login-status")!;

const phoneForm = document.getElementById("phone-form") as HTMLFormElement;
const otpForm = document.getElementById("otp-form") as HTMLFormElement;
let authId: string | undefined;

// The backend requires a "deviceToken" on verify — a per-install UUID, not a
// real push token. Generate one once and keep it stable across sessions.
function getDeviceToken(): string {
  const key = "chennai-one-web-device-token";
  let token = localStorage.getItem(key);
  if (!token) {
    token = crypto.randomUUID();
    localStorage.setItem(key, token);
  }
  return token;
}

function showLoginError(err: unknown) {
  // eslint-disable-next-line no-console
  console.error(err);
  loginStatusEl.textContent = err instanceof Error ? err.message : String(err);
}

// Cache the auth token so a page reload doesn't need a fresh OTP — the
// backend rate-limits /auth, and re-triggering it on every reload during
// testing is what caused that.
const TOKEN_KEY = "chennai-one-web-token";

function cacheToken(token: string) {
  localStorage.setItem(TOKEN_KEY, token);
}

function clearCachedToken() {
  localStorage.removeItem(TOKEN_KEY);
}

// A cached token can be stale (expired, or invalidated by logging in
// elsewhere) — when a call 401s, drop it and bounce back to a fresh login
// instead of leaving the app stuck showing stale state.
function handleIfAuthError(err: unknown): boolean {
  if (err instanceof ApiError && err.status === 401) {
    clearCachedToken();
    appEl.hidden = true;
    loginEl.hidden = false;
    showLoginError(err);
    return true;
  }
  return false;
}

phoneForm.addEventListener("submit", async (e) => {
  e.preventDefault();
  loginStatusEl.textContent = "";
  try {
    const mobileNumber = (document.getElementById("phone") as HTMLInputElement).value;
    const info = await client.auth({
      mobileNumber,
      mobileCountryCode: "+91",
      merchantId: "ANNA_APP",
    });
    authId = info.authId;
    phoneForm.hidden = true;
    otpForm.hidden = false;
  } catch (err) {
    showLoginError(err);
  }
});

otpForm.addEventListener("submit", async (e) => {
  e.preventDefault();
  loginStatusEl.textContent = "";
  if (!authId) return;
  try {
    const otp = (document.getElementById("otp") as HTMLInputElement).value;
    const result = await client.verifyOtp(authId, {
      otp,
      deviceToken: getDeviceToken(),
      commsConsent: false,
    });
    cacheToken(result.token);
    loginEl.hidden = true;
    appEl.hidden = false;
    await startMap();
  } catch (err) {
    showLoginError(err);
  }
});

document.getElementById("logout")!.addEventListener("click", async () => {
  clearCachedToken();
  try {
    await client.logout();
  } catch {
    // token may already be stale/expired server-side; the cache is cleared
    // either way, which is what matters locally.
  }
  location.reload();
});

// Skip the login form entirely if we already have a cached token.
{
  const cached = localStorage.getItem(TOKEN_KEY);
  if (cached) {
    client.setToken(cached);
    loginEl.hidden = true;
    appEl.hidden = false;
    startMap().catch((err) => {
      if (!handleIfAuthError(err)) showLoginError(err);
    });
  }
}

let pollHandle: ReturnType<typeof setTimeout> | undefined;

async function startMap() {
  const center = { lat: 13.0827, lon: 80.2707 }; // Chennai; replace with real geolocation
  const map = createMap("map", center);
  const liveBuses = new LiveBusLayer(map);
  const stops = new StopLayer(map);

  // Session-lifetime caches: both the bus-number→route-code match and a
  // route's stop list are stable for the session, so repeat lookups of a
  // route already seen shouldn't re-hit the API at all.
  const shortNameCache = new Map<string, string>();
  const routeCache = new Map<string, RouteDetails>();

  document.getElementById("load-route")!.addEventListener("click", async () => {
    const typed = (document.getElementById("route-code") as HTMLInputElement).value.trim();
    if (!typed) return;
    const typedKey = typed.toLowerCase();

    try {
      let routeCode = typed;
      const cachedCode = shortNameCache.get(typedKey);
      if (cachedCode) {
        routeCode = cachedCode;
        statusEl.textContent = `Using cached match: "${typed}" → route code ${routeCode}.`;
      } else {
        statusEl.textContent = `Looking up "${typed}"...`;
        // "typed" might be a bus number (e.g. "7H") or already an internal
        // route code (e.g. "205") — there's no API that tells them apart,
        // so try resolving it as a bus number first (via a live
        // nearbyDrivers scan), and fall back to treating it as a route
        // code directly if that finds nothing (it might just not have a
        // live vehicle nearby right now).
        const resolved = await client.resolveRouteCodeByShortName(center, typed);
        if (resolved) {
          shortNameCache.set(typedKey, resolved);
          statusEl.textContent = `Matched bus number "${typed}" → route code ${resolved}.`;
          routeCode = resolved;
        } else {
          statusEl.textContent = `No live bus numbered "${typed}" found nearby; trying it as a route code directly...`;
        }
      }

      let route = routeCache.get(routeCode);
      if (!route) {
        route = await client.frfsRoute(routeCode);
        routeCache.set(routeCode, route);
      }
      stops.setStops(route.stops);
      map.setView([route.startPoint.lat, route.startPoint.lon]);
      statusEl.textContent = `${route.shortName}: ${route.stops.length} stops loaded.`;
      startPolling(route, routeCode);
    } catch (err) {
      if (!handleIfAuthError(err)) {
        statusEl.textContent = `Failed: ${err instanceof Error ? err.message : String(err)}`;
      }
    }
  });

  function startPolling(route: RouteDetails, routeCode: string) {
    if (pollHandle) clearTimeout(pollHandle);
    // A single circle around the route's start point only sees vehicles
    // currently near that one end — on anything longer than the search
    // radius, that's most of the route invisible, which is why routes kept
    // showing 0-1 live buses. Scan a spread of non-overlapping points along
    // the whole route instead and merge the results.
    const centers = sampleRouteCenters(route.stops, SAMPLE_RADIUS_METERS, MAX_SAMPLE_POINTS);
    const poll = async () => {
      try {
        const results = await Promise.all(
          centers.map((location) =>
            client.nearbyDrivers({ location, radius: SAMPLE_RADIUS_METERS, travelMode: "Bus" }),
          ),
        );
        const byVehicleNumber = new Map<string, TrackedVehicle>();
        for (const res of results) {
          for (const v of res.vehicleDataBuckets.flatMap((b) => b.vehicleInfo.contents.vehicles)) {
            if (v.routeCode === routeCode) byVehicleNumber.set(v.vehicleNumber, v);
          }
        }
        const vehicles = [...byVehicleNumber.values()];
        liveBuses.update(vehicles);
        statusEl.textContent =
          `${route.shortName}: ${vehicles.length} live bus(es) on this route ` +
          `(scanned ${centers.length} point(s) along it).`;
      } catch (err) {
        if (handleIfAuthError(err)) return; // stop polling, we're logged out
        const message = err instanceof Error ? err.message : String(err);
        const retryAfterSec = parseRetryAfterSeconds(message);
        if (retryAfterSec) {
          // Retrying at the normal cadence while still rate-limited would
          // just keep re-triggering this — wait out the window it gave us.
          statusEl.textContent = `Rate limited — pausing ${retryAfterSec}s before retrying.`;
          pollHandle = setTimeout(poll, retryAfterSec * 1000 + 1000);
          return;
        }
        statusEl.textContent = `Poll failed: ${message}`;
      }
      pollHandle = setTimeout(poll, POLL_INTERVAL_MS);
    };
    poll();
  }
}
