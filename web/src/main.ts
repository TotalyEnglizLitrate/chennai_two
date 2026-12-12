import { ChennaiOneClient } from "@chennai-one/sdk";
import { loadGoogleMaps } from "./mapsLoader.js";
import { LiveBusLayer, addStopMarkers } from "./map.js";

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

const phoneForm = document.getElementById("phone-form") as HTMLFormElement;
const otpForm = document.getElementById("otp-form") as HTMLFormElement;
let authId: string | undefined;

phoneForm.addEventListener("submit", async (e) => {
  e.preventDefault();
  const mobileNumber = (document.getElementById("phone") as HTMLInputElement).value;
  const info = await client.auth({ mobileNumber, mobileCountryCode: "+91" });
  authId = info.authId;
  phoneForm.hidden = true;
  otpForm.hidden = false;
});

otpForm.addEventListener("submit", async (e) => {
  e.preventDefault();
  if (!authId) return;
  const otp = (document.getElementById("otp") as HTMLInputElement).value;
  await client.verifyOtp(authId, { otp });
  loginEl.hidden = true;
  appEl.hidden = false;
  await startMap();
});

let pollHandle: ReturnType<typeof setTimeout> | undefined;

async function startMap() {
  const google = await loadGoogleMaps();
  const center = { lat: 13.0827, lng: 80.2707 }; // Chennai; replace with real geolocation
  const map = new google.maps.Map(document.getElementById("map")!, {
    center,
    zoom: 14,
    mapId: "CHENNAI_ONE_PRELIM", // required for AdvancedMarkerElement
  });
  const liveBuses = new LiveBusLayer(map);

  document.getElementById("load-route")!.addEventListener("click", async () => {
    const routeCode = (document.getElementById("route-code") as HTMLInputElement).value.trim();
    if (!routeCode) return;

    statusEl.textContent = "Loading route...";
    const route = await client.frfsRoute(routeCode);
    addStopMarkers(map, route.stops);
    map.setCenter({ lat: route.startPoint.lat, lng: route.startPoint.lon });
    statusEl.textContent = `${route.shortName}: ${route.stops.length} stops loaded.`;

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
  });
}
