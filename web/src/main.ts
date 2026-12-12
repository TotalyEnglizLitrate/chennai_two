import { ChennaiOneClient } from "@chennai-one/sdk";
import { createMap, LiveBusLayer, addStopMarkers } from "./map.js";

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
    await client.verifyOtp(authId, { otp, deviceToken: getDeviceToken(), commsConsent: false });
    loginEl.hidden = true;
    appEl.hidden = false;
    await startMap();
  } catch (err) {
    showLoginError(err);
  }
});

let pollHandle: ReturnType<typeof setTimeout> | undefined;

async function startMap() {
  const center = { lat: 13.0827, lon: 80.2707 }; // Chennai; replace with real geolocation
  const map = createMap("map", center);
  const liveBuses = new LiveBusLayer(map);

  document.getElementById("load-route")!.addEventListener("click", async () => {
    const typed = (document.getElementById("route-code") as HTMLInputElement).value.trim();
    if (!typed) return;

    try {
      statusEl.textContent = `Looking up "${typed}"...`;
      // "typed" might be a bus number (e.g. "7H") or already an internal
      // route code (e.g. "205") — there's no API that tells them apart, so
      // try resolving it as a bus number first (via a live nearbyDrivers
      // scan), and fall back to treating it as a route code directly if
      // that finds nothing (it might just not have a live vehicle nearby
      // right now).
      let routeCode = typed;
      const resolved = await client.resolveRouteCodeByShortName(center, typed);
      if (resolved) {
        statusEl.textContent = `Matched bus number "${typed}" → route code ${resolved}.`;
        routeCode = resolved;
      } else {
        statusEl.textContent = `No live bus numbered "${typed}" found nearby; trying it as a route code directly...`;
      }

      const route = await client.frfsRoute(routeCode);
      addStopMarkers(map, route.stops);
      map.setView([route.startPoint.lat, route.startPoint.lon]);
      statusEl.textContent = `${route.shortName}: ${route.stops.length} stops loaded.`;
      startPolling(route, routeCode);
    } catch (err) {
      statusEl.textContent = `Failed: ${err instanceof Error ? err.message : String(err)}`;
    }
  });

  function startPolling(route: Awaited<ReturnType<typeof client.frfsRoute>>, routeCode: string) {
    if (pollHandle) clearTimeout(pollHandle);
    const poll = async () => {
      try {
        const res = await client.nearbyDrivers({
          location: { lat: route.startPoint.lat, lon: route.startPoint.lon },
          radius: 5000,
          travelMode: "Bus",
        });
        const vehicles = res.vehicleDataBuckets
          .flatMap((b) => b.vehicleInfo.contents.vehicles)
          .filter((v) => v.routeCode === routeCode);
        liveBuses.update(vehicles);
        statusEl.textContent = `${route.shortName}: ${vehicles.length} live bus(es) on this route.`;
      } catch (err) {
        statusEl.textContent = `Poll failed: ${(err as Error).message}`;
      }
      pollHandle = setTimeout(poll, 5000);
    };
    poll();
  }
}
