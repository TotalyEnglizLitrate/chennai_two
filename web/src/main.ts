import { ChennaiOneClient, ApiError, BUS_SERVICE_TIERS, type BookedJourney, type BookedLeg, type InitiatedJourney, type Journey, type FrfsQuote, type PinSearchBusLeg, type FrfsTicket, type RouteDetails, type StopMasterEntry } from "@chennai-one/sdk";
import {
  createMap,
  LiveBusLayer,
  StopLayer,
  RouteOverlayLayer,
  PinLayer,
  AllStopsLayer,
  StopSelectionLayer,
  ROUTE_OVERLAY_COLORS,
  type DisplayVehicle,
} from "./map.js";
import { loadRouteMaster } from "./transitData.js";
import { wireStopAutocomplete } from "./stopSearch.js";
import { logBooking } from "./debugLog.js";
import QRCode from "qrcode";

// routesBetweenStops' alternateRouteCodes can run long; cap how many we
// draw/fetch at once so one P2P search doesn't fire dozens of frfsRoute
// calls or a map with 20 overlapping colors.
const MAX_OVERLAY_ROUTES = ROUTE_OVERLAY_COLORS.length;

const POLL_INTERVAL_MS = 5000;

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

const loginEl = document.getElementById("login")!; // the signed-out welcome screen
const appEl = document.getElementById("app")!;
const statusEl = document.getElementById("status")!;
const loginStatusEl = document.getElementById("login-status")!;

const loginDialog = document.getElementById("login-dialog") as HTMLDialogElement;
const loginOpenBtn = document.getElementById("login-open")!;
const accountSignedInEl = document.getElementById("account-signed-in")!;
const phoneForm = document.getElementById("phone-form") as HTMLFormElement;
const otpForm = document.getElementById("otp-form") as HTMLFormElement;
const phoneInput = document.getElementById("phone") as HTMLInputElement;
const otpInput = document.getElementById("otp") as HTMLInputElement;
const phoneSubmit = document.getElementById("phone-submit") as HTMLButtonElement;
const otpSubmit = document.getElementById("otp-submit") as HTMLButtonElement;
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

/** One place that flips the whole page between logged-out and logged-in. */
function setSignedIn(signedIn: boolean) {
  loginEl.hidden = signedIn;
  appEl.hidden = !signedIn;
  loginOpenBtn.hidden = signedIn;
  accountSignedInEl.hidden = !signedIn;
  if (signedIn && loginDialog.open) loginDialog.close();
}

function setLoginMessage(text: string, kind: "error" | "info" = "error") {
  loginStatusEl.textContent = text;
  loginStatusEl.classList.toggle("info", kind === "info");
}

function showLoginError(err: unknown) {
  // eslint-disable-next-line no-console
  console.error(err);
  setLoginMessage(err instanceof Error ? err.message : String(err));
}

function showLoginStep(step: "phone" | "otp") {
  phoneForm.hidden = step !== "phone";
  otpForm.hidden = step !== "otp";
}

function openLogin() {
  if (loginDialog.open) return;
  setLoginMessage("");
  // If a code was already sent, go straight to entering it — asking for a
  // new one would hit the (rate-limited) /auth endpoint again.
  showLoginStep(authId ? "otp" : "phone");
  renderPhoneButton();
  loginDialog.showModal();
  (authId ? otpInput : phoneInput).focus();
}

// --- /auth rate limit ------------------------------------------------------
// The backend throttles /auth with escalating waits (minutes, then hours on
// repeat). So: never retry on our own, ignore double-clicks while a request
// is in flight, and remember a cooldown across reloads so reloading the page
// can't be used to hammer it.
const AUTH_COOLDOWN_KEY = "chennai-one-web-auth-cooldown-until";
let cooldownTimer: ReturnType<typeof setTimeout> | undefined;
let sendingCode = false;

function authCooldownSeconds(): number {
  const until = Number(localStorage.getItem(AUTH_COOLDOWN_KEY) ?? 0);
  return Math.max(0, Math.ceil((until - Date.now()) / 1000));
}

function startAuthCooldown(seconds: number) {
  localStorage.setItem(AUTH_COOLDOWN_KEY, String(Date.now() + seconds * 1000));
  renderPhoneButton();
}

function formatWait(totalSeconds: number): string {
  if (totalSeconds >= 3600) return `${Math.ceil(totalSeconds / 3600)} hour(s)`;
  const m = Math.floor(totalSeconds / 60);
  const sec = String(totalSeconds % 60).padStart(2, "0");
  return `${m}:${sec}`;
}

function renderPhoneButton() {
  if (cooldownTimer) clearTimeout(cooldownTimer);
  const left = authCooldownSeconds();
  if (sendingCode) {
    phoneSubmit.disabled = true;
    phoneSubmit.textContent = "Sending…";
  } else if (left > 0) {
    phoneSubmit.disabled = true;
    phoneSubmit.textContent = `Try again in ${formatWait(left)}`;
    setLoginMessage("Too many code requests. Please wait before asking for another code.", "info");
    cooldownTimer = setTimeout(renderPhoneButton, 1000);
  } else {
    phoneSubmit.disabled = false;
    phoneSubmit.textContent = "Send code";
    if (loginStatusEl.classList.contains("info")) setLoginMessage("");
  }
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
// elsewhere) — when a call 401s, drop it and show the login popup instead of
// leaving the app stuck showing stale state.
function handleIfAuthError(err: unknown): boolean {
  if (err instanceof ApiError && err.status === 401) {
    clearCachedToken();
    authId = undefined;
    setSignedIn(false);
    openLogin();
    setLoginMessage("Your session has ended. Please log in again.", "info");
    return true;
  }
  return false;
}

loginOpenBtn.addEventListener("click", openLogin);
document.getElementById("login-open-hero")!.addEventListener("click", openLogin);
document.getElementById("login-close")!.addEventListener("click", () => loginDialog.close());
document.getElementById("otp-back")!.addEventListener("click", () => {
  setLoginMessage("");
  showLoginStep("phone");
  renderPhoneButton();
  phoneInput.focus();
});

phoneForm.addEventListener("submit", async (e) => {
  e.preventDefault();
  if (sendingCode || authCooldownSeconds() > 0) return;
  setLoginMessage("");
  // Accept "98765 43210", "+91 98765 43210" etc.; the backend wants 10 digits.
  const digits = phoneInput.value.replace(/\D/g, "").replace(/^91(?=\d{10}$)/, "");
  if (digits.length !== 10) {
    setLoginMessage("Enter your 10-digit mobile number.");
    return;
  }
  sendingCode = true;
  renderPhoneButton();
  try {
    const info = await client.auth({
      mobileNumber: digits,
      mobileCountryCode: "+91",
      merchantId: "ANNA_APP",
    });
    authId = info.authId;
    showLoginStep("otp");
    otpInput.focus();
  } catch (err) {
    const wait = err instanceof Error ? parseRetryAfterSeconds(err.message) : null;
    if (wait || (err instanceof ApiError && err.status === 429)) {
      startAuthCooldown(wait ?? 600);
    } else {
      showLoginError(err);
    }
  } finally {
    sendingCode = false;
    renderPhoneButton();
  }
});

otpForm.addEventListener("submit", async (e) => {
  e.preventDefault();
  if (!authId || otpSubmit.disabled) return;
  setLoginMessage("");
  otpSubmit.disabled = true;
  otpSubmit.textContent = "Checking…";
  try {
    const result = await client.verifyOtp(authId, {
      otp: otpInput.value.trim(),
      deviceToken: getDeviceToken(),
      commsConsent: false,
    });
    cacheToken(result.token);
    authId = undefined;
    otpInput.value = "";
    phoneInput.value = "";
    showLoginStep("phone");
    setSignedIn(true);
    await startMap();
  } catch (err) {
    showLoginError(err);
  } finally {
    otpSubmit.disabled = false;
    otpSubmit.textContent = "Verify and log in";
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

// Skip the login popup entirely if we already have a cached token.
{
  const cached = localStorage.getItem(TOKEN_KEY);
  if (cached) {
    client.setToken(cached);
    setSignedIn(true);
    startMap().catch((err) => {
      if (!handleIfAuthError(err)) statusEl.textContent = `Couldn't load the map: ${err instanceof Error ? err.message : String(err)}`;
    });
  }
}

// --- mobile bottom sheet --------------------------------------------------
// On phones the panel is a sheet over a full-screen map with three heights.
// (On desktop these classes do nothing — the CSS only applies them in the
// narrow-screen media query.)
type SheetState = "peek" | "half" | "full";
const SHEET_ORDER: SheetState[] = ["peek", "half", "full"];
const panelEl = document.getElementById("panel")!;
const sheetHandle = document.getElementById("sheet-handle") as HTMLButtonElement;
let sheetState: SheetState = "half";
let swipeHandled = false;

function setSheet(state: SheetState) {
  sheetState = state;
  panelEl.classList.remove("sheet-peek", "sheet-half", "sheet-full");
  panelEl.classList.add(`sheet-${state}`);
  sheetHandle.setAttribute("aria-expanded", String(state !== "peek"));
}
setSheet("half");

const stepSheet = (dir: 1 | -1) => {
  const i = SHEET_ORDER.indexOf(sheetState) + dir;
  setSheet(SHEET_ORDER[Math.min(SHEET_ORDER.length - 1, Math.max(0, i))]);
};

{
  let startY = 0;
  sheetHandle.addEventListener("pointerdown", (e) => {
    startY = e.clientY;
    swipeHandled = false;
    sheetHandle.setPointerCapture(e.pointerId);
  });
  sheetHandle.addEventListener("pointerup", (e) => {
    const dy = e.clientY - startY;
    if (Math.abs(dy) > 30) {
      swipeHandled = true; // the click that follows is the end of this swipe, not a tap
      stepSheet(dy < 0 ? 1 : -1);
    }
  });
  // A plain tap (or Enter/Space) cycles peek -> half -> full -> peek.
  sheetHandle.addEventListener("click", () => {
    if (swipeHandled) {
      swipeHandled = false;
      return;
    }
    setSheet(SHEET_ORDER[(SHEET_ORDER.indexOf(sheetState) + 1) % SHEET_ORDER.length]);
  });
}

// When an action needs the map (placing a pin), tuck the sheet away and
// bring it back afterwards; searching reveals the results.
let sheetAutoCollapsed = false;
function collapseForMapTap() {
  if (sheetState === "peek") return;
  sheetAutoCollapsed = true;
  setSheet("peek");
}
function restoreAfterMapTap() {
  if (!sheetAutoCollapsed) return;
  sheetAutoCollapsed = false;
  setSheet("half");
}
function revealResults() {
  sheetAutoCollapsed = false;
  if (sheetState === "peek") setSheet("half");
}

let pollHandle: ReturnType<typeof setTimeout> | undefined;

async function startMap() {
  const center = { lat: 13.0827, lon: 80.2707 }; // Chennai; replace with real geolocation
  const map = createMap("map", center);
  const liveBuses = new LiveBusLayer(map);
  const stops = new StopLayer(map);
  const routeOverlay = new RouteOverlayLayer(map);

  // Fetch once per session: the app's full offline route master list (bus
  // number -> every route code for it, all directions/variants). This is
  // what the shortName lookup should have been from the start — it doesn't
  // depend on a vehicle being live nearby right now, unlike scanning
  // nearbyDrivers (which is why e.g. "515B"/"515M" never resolved: real
  // routes, just no live vehicle near the test point when tried).
  statusEl.textContent = "Loading route data...";
  const routeMaster = await loadRouteMaster(client).catch((err) => {
    statusEl.textContent = `Failed to load route data: ${err instanceof Error ? err.message : String(err)}`;
    throw err;
  });
  statusEl.textContent = "";

  // Idle backdrop: every bus stop, hidden whenever a route or search is
  // shown (each of those draws its own stops) and restored by "Clear".
  const stopSelection = new StopSelectionLayer(map);
  const allStops = new AllStopsLayer(map, routeMaster.stops, (stop) => selectStop(stop));
  allStops.setVisible(true);

  // Route details are stable for the session, so a route already looked up
  // shouldn't re-hit the API.
  const routeCache = new Map<string, RouteDetails>();

  // Switching routes while a lookup/poll for the previous one is still
  // in flight could let its late-arriving response overwrite the new
  // route's markers/stops (it was still "seen" as far as that stale call
  // knew) — every async step below checks this hasn't been superseded by
  // a newer click before applying its result.
  let currentGeneration = 0;

  async function withGeneration(fn: (myGeneration: number) => Promise<void>) {
    const myGeneration = ++currentGeneration;
    try {
      await fn(myGeneration);
    } catch (err) {
      if (myGeneration !== currentGeneration) return;
      if (!handleIfAuthError(err)) {
        statusEl.textContent = `Failed: ${err instanceof Error ? err.message : String(err)}`;
      }
    }
  }

  const variantLabel = document.getElementById("route-variant-label")!;
  const variantSelect = document.getElementById("route-variant") as HTMLSelectElement;

  document.getElementById("load-route")!.addEventListener("click", () =>
    withGeneration(async (myGeneration) => {
      const typed = (document.getElementById("route-code") as HTMLInputElement).value.trim();
      if (!typed) return;
      variantLabel.hidden = true;
      variantSelect.innerHTML = "";

      // "typed" might be a bus number (e.g. "7H") or already an internal
      // route code (e.g. "205"). A bus number can genuinely map to several
      // *different* routes, not just a forward/reverse of one path — e.g.
      // "19" covers 9 distinct endpoint-pairs — so when there's more than
      // one, show a picker instead of guessing which one the user meant.
      const variants = routeMaster.lookup(typed);
      if (!variants) {
        statusEl.textContent = `"${typed}" isn't a known bus number; trying it as a route code directly...`;
        await loadRoute(typed, myGeneration);
        return;
      }
      if (variants.length > 1) {
        for (const v of variants) {
          const opt = document.createElement("option");
          opt.value = v.code;
          opt.textContent = `${v.longName} (${v.code})`;
          variantSelect.appendChild(opt);
        }
        variantLabel.hidden = false;
        statusEl.textContent = `"${typed}" has ${variants.length} direction(s)/branch(es) — showing the first; pick another above if needed.`;
      } else {
        statusEl.textContent = `Matched bus number "${typed}" → route code ${variants[0].code}.`;
      }
      await loadRoute(variants[0].code, myGeneration);
    }),
  );

  variantSelect.addEventListener("change", () =>
    withGeneration((myGeneration) => loadRoute(variantSelect.value, myGeneration)),
  );

  /** route code (and its backend-listed alternates) -> boarding/alighting stops of a journey's bus leg. */
  function legPairs(busLegs: PinSearchBusLeg[]): Map<string, { from: string; to: string }> {
    const pairs = new Map<string, { from: string; to: string }>();
    for (const leg of busLegs) {
      const pair = { from: leg.fromStationCode, to: leg.toStationCode };
      for (const code of [leg.routeCode, ...leg.alternateRouteCodes]) if (!pairs.has(code)) pairs.set(code, pair);
    }
    return pairs;
  }

  const stopByCode = new Map(routeMaster.stops.map((st) => [st.cd, st]));

  /**
   * Fetches (cached) route shapes for these codes, draws them all in the
   * overlay with a legend, and returns a "N route(s) shown" summary — or
   * null if a newer action superseded this one meanwhile. Capped at the
   * palette length so one search can't fan out into dozens of calls.
   */
  async function showRouteCodes(
    allCodes: string[],
    myGeneration: number,
    pairs?: Map<string, { from: string; to: string }>,
  ): Promise<string | null> {
    const codes = allCodes.slice(0, MAX_OVERLAY_ROUTES);
    const routes = await Promise.all(
      codes.map(async (code) => {
        let route = routeCache.get(code);
        if (!route) {
          route = await client.frfsRoute(code);
          routeCache.set(code, route);
        }
        return route;
      }),
    );
    if (myGeneration !== currentGeneration) return null;

    routeOverlay.show(routes.map((r) => ({ code: r.code, shortName: r.shortName, stops: r.stops })));
    routeLegend.replaceChildren(
      ...routes.map((r, i) => {
        const item = document.createElement("div");
        item.className = "legend-item";
        const swatch = document.createElement("span");
        swatch.className = "legend-swatch";
        swatch.style.background = ROUTE_OVERLAY_COLORS[i % ROUTE_OVERLAY_COLORS.length];
        const label = document.createElement("span");
        label.textContent = `${r.shortName}: ${r.longName}`; // API strings: textContent only
        item.append(swatch, label);

        // Booking = a single bus ticket on this route between the searched
        // boarding/alighting stops (the buy flow below). Only offered when
        // the pair is on this route and in its direction of travel.
        const pair = pairs?.get(r.code);
        const seq = (code: string) => r.stops.find((st) => st.code === code)?.sequenceNum;
        const fromSeq = pair && seq(pair.from);
        const toSeq = pair && seq(pair.to);
        const book = document.createElement("button");
        book.type = "button";
        book.className = "book-route";
        book.textContent = "Book";
        if (pair && fromSeq !== undefined && toSeq !== undefined && fromSeq >= toSeq) {
          book.disabled = true;
          book.title = "This route runs the other way between those stops";
        } else {
          book.addEventListener("click", () => {
            showTicketSection(r, pair && fromSeq !== undefined && toSeq !== undefined ? pair : undefined);
            ticketEl.scrollIntoView({ block: "nearest" });
            ticketStatusEl.textContent = pair
              ? `Booking ${r.shortName}: check the stops, then press Check fare.`
              : `Booking ${r.shortName}: choose where you get on and off, then press Check fare.`;
          });
        }
        item.append(book);
        return item;
      }),
    );
    const omitted = allCodes.length - codes.length;
    return `${codes.length} route(s) shown${omitted > 0 ? ` (${omitted} more omitted)` : ""}.`;
  }

  // --- point-to-point route search: "what buses go from A to B" --------

  let originStopCode: string | undefined;
  let destinationStopCode: string | undefined;

  const originInput = document.getElementById("origin-stop") as HTMLInputElement;
  const destinationInput = document.getElementById("destination-stop") as HTMLInputElement;
  wireStopAutocomplete(
    originInput,
    document.getElementById("origin-suggestions")!,
    routeMaster.stops,
    (stop: StopMasterEntry) => {
      originStopCode = stop.cd;
      stopSelection.set("origin", stop);
      updateSearchButtons();
    },
  );
  wireStopAutocomplete(
    destinationInput,
    document.getElementById("destination-suggestions")!,
    routeMaster.stops,
    (stop: StopMasterEntry) => {
      destinationStopCode = stop.cd;
      stopSelection.set("destination", stop);
      updateSearchButtons();
    },
  );

  const routeLegend = document.getElementById("route-legend")!;

  // Grey out the search buttons until they have what they need (the pin
  // search does the same for A/B).
  const loadRouteBtn = document.getElementById("load-route") as HTMLButtonElement;
  const findRoutesBtn = document.getElementById("find-routes") as HTMLButtonElement;
  const routeCodeInput = document.getElementById("route-code") as HTMLInputElement;
  function updateSearchButtons() {
    loadRouteBtn.disabled = routeCodeInput.value.trim() === "";
    findRoutesBtn.disabled = !(originStopCode && destinationStopCode);
  }
  routeCodeInput.addEventListener("input", updateSearchButtons);
  // Editing a stop box after picking from the list un-picks it, so the
  // button can't search a stop that no longer matches what's typed.
  originInput.addEventListener("input", () => {
    if (originInput.value !== stopByCode.get(originStopCode ?? "")?.nm) originStopCode = undefined;
    updateSearchButtons();
  });
  destinationInput.addEventListener("input", () => {
    if (destinationInput.value !== stopByCode.get(destinationStopCode ?? "")?.nm) destinationStopCode = undefined;
    updateSearchButtons();
  });
  updateSearchButtons();

  // Clicking a stop on the map: first click = From, next = To; clicking
  // again once both are set starts over with a new From. (If a pin is armed,
  // the map click places that pin instead — the stop click is ignored.)
  function selectStop(stop: StopMasterEntry) {
    if (pins.isArmed()) return;
    if (!originStopCode || destinationStopCode) {
      originStopCode = stop.cd;
      destinationStopCode = undefined;
      originInput.value = stop.nm;
      destinationInput.value = "";
      stopSelection.clear();
      stopSelection.set("origin", stop);
      updateSearchButtons();
      statusEl.textContent = `From: ${stop.nm}. Now click the stop you want to go to.`;
    } else {
      destinationStopCode = stop.cd;
      destinationInput.value = stop.nm;
      stopSelection.set("destination", stop);
      updateSearchButtons();
      statusEl.textContent = `To: ${stop.nm}. Press "Find buses".`;
    }
  }

  document.getElementById("find-routes")!.addEventListener("click", () =>
    withGeneration(async (myGeneration) => {
      if (!originStopCode || !destinationStopCode) {
        statusEl.textContent = "Choose a start stop and a destination stop from the suggestions first.";
        return;
      }
      // This is a different mode than single-route tracking — drop its
      // state so stale markers/polling from it don't linger alongside the
      // overlay.
      if (pollHandle) clearTimeout(pollHandle);
      liveBuses.clear();
      stops.setStops([]);
      variantLabel.hidden = true;
      routeOverlay.clear();
      routeLegend.innerHTML = "";
      journeyList.replaceChildren();
      allStops.setVisible(false);
      setSearchActive(true);
      hideTicketSection();

      statusEl.textContent = "Looking for buses...";
      const result = await client.routesBetweenStops(originStopCode, destinationStopCode);
      if (myGeneration !== currentGeneration) return;

      const direct = result.alternateRouteCodes ?? [];
      if (direct.length > 0) {
        const pair = { from: originStopCode, to: destinationStopCode };
        const summary = await showRouteCodes(direct, myGeneration, new Map(direct.map((c) => [c, pair])));
        if (summary) statusEl.textContent = `${summary} Live tracking isn't shown for point-to-point search yet — pick one bus number above to track it live.`;
        return;
      }

      // No direct route between the two stops. Fall back to the same search
      // the map pins use (multimodalSearch at the stops' coordinates), which
      // can find journeys with transfers or a walk between stops.
      const from = stopByCode.get(originStopCode);
      const to = stopByCode.get(destinationStopCode);
      if (!from || !to) {
        statusEl.textContent = "No direct route between those two stops.";
        return;
      }
      statusEl.textContent = "No direct route — searching for journeys with transfers...";
      const viaPins = await client.routesBetweenPins({ lat: from.lt, lon: from.ln }, { lat: to.lt, lon: to.ln });
      if (myGeneration !== currentGeneration) return;
      renderJourneys(viaPins.journeys);
      if (viaPins.routeCodes.length === 0) {
        statusEl.textContent = `No direct route, and the journey search found no bus routes either (${viaPins.journeys.length} journey(s) returned).`;
        return;
      }
      const summary = await showRouteCodes(viaPins.routeCodes, myGeneration, legPairs(viaPins.busLegs));
      if (summary) statusEl.textContent = `No direct route. ${summary} These come from a journey search, so reaching the destination may need a transfer or a walk.`;
    }),
  );

  // --- pin-based route search: drop A/B on the map ----------------------
  // The app does this server-side (/multimodalSearch snaps pins to stops);
  // see STACK.md. Results are drawn through the same overlay as the
  // stop-to-stop search above.

  const findPinBtn = document.getElementById("find-pin-routes") as HTMLButtonElement;
  const pins = new PinLayer(map, () => {
    findPinBtn.disabled = !(pins.get("start") && pins.get("end"));
    restoreAfterMapTap();
  });
  document.getElementById("pick-start")!.addEventListener("click", () => {
    pins.arm("start");
    collapseForMapTap();
  });
  document.getElementById("pick-end")!.addEventListener("click", () => {
    pins.arm("end");
    collapseForMapTap();
  });
  /** Leave any route / journey / bus search and return to the idle view. */
  function quitSearch() {
    // Full reset back to the idle view (all stops, nothing searched).
    currentGeneration++; // invalidate any in-flight search/poll
    if (pollHandle) clearTimeout(pollHandle);
    pins.clear();
    routeOverlay.clear();
    routeLegend.innerHTML = "";
      journeyList.replaceChildren();
    liveBuses.clear();
    stops.setStops([]);
    variantLabel.hidden = true;
    statusEl.textContent = "";
    hideTicketSection();
    stopSelection.clear();
    originStopCode = undefined;
    destinationStopCode = undefined;
    originInput.value = "";
    destinationInput.value = "";
    updateSearchButtons();
    allStops.setVisible(true);
    setSearchActive(false);
  }
  const searchBar = document.getElementById("search-bar")!;
  function setSearchActive(active: boolean) {
    searchBar.hidden = !active;
  }
  document.getElementById("clear-pins")!.addEventListener("click", quitSearch);
  document.getElementById("quit-search")!.addEventListener("click", quitSearch);
  document.addEventListener("keydown", (e) => {
    if (e.key !== "Escape" || searchBar.hidden || pins.isArmed()) return;
    if (document.querySelector("dialog[open]")) return;
    const t = e.target as HTMLElement | null;
    if (t && t.matches("input, select, textarea")) return;
    quitSearch();
  });

  // Searching on a phone: make sure the sheet is open to show the results.
  for (const id of ["load-route", "find-routes", "find-pin-routes"]) {
    document.getElementById(id)!.addEventListener("click", revealResults);
  }

  findPinBtn.addEventListener("click", () =>
    withGeneration(async (myGeneration) => {
      const start = pins.get("start");
      const end = pins.get("end");
      if (!start || !end) return;
      if (pollHandle) clearTimeout(pollHandle);
      liveBuses.clear();
      stops.setStops([]);
      variantLabel.hidden = true;
      routeOverlay.clear();
      routeLegend.innerHTML = "";
      journeyList.replaceChildren();
      allStops.setVisible(false);
      setSearchActive(true);
      hideTicketSection();

      statusEl.textContent = "Looking for buses between your two points...";
      const result = await client.routesBetweenPins(start, end);
      if (myGeneration !== currentGeneration) return;
      renderJourneys(result.journeys);

      if (result.routeCodes.length === 0) {
        statusEl.textContent = `No bus routes found between those pins (${result.journeys.length} journey(s) returned, none using a bus).`;
        return;
      }
      const summary = await showRouteCodes(result.routeCodes, myGeneration, legPairs(result.busLegs));
      if (summary) statusEl.textContent = summary;
    }),
  );

  // --- multi-leg journey booking (Walk + Metro + Bus ... in one purchase) -
  // Same safety shape as the single ticket: "Book" only prices it
  // (initiate), a confirm dialog lists every leg and the total, and only
  // then is a payment order created and the hosted payment page opened. We
  // never mark anything paid ourselves — we poll the backend's own status.

  const journeyList = document.getElementById("journey-list")!;
  const journeyStatusEl = document.getElementById("journey-status")!;
  let journeyPollHandle: ReturnType<typeof setTimeout> | undefined;

  const inr = (m: { amount: number } | null | undefined) => (m ? `₹${m.amount}` : "—");

  function renderJourneys(journeys: Journey[]) {
    journeyList.replaceChildren(
      ...journeys.slice(0, 5).map((j) => {
        const card = document.createElement("div");
        card.className = "ticket";
        const fare = j.totalMinFare === j.totalMaxFare ? `₹${j.totalMinFare}` : `₹${j.totalMinFare}–${j.totalMaxFare}`;
        const text = document.createElement("div");
        text.textContent = `${j.modes.join(" → ")} · ${Math.round(j.duration / 60)} min · ${fare}`;
        const btn = document.createElement("button");
        btn.type = "button";
        btn.textContent = "Book";
        btn.className = "primary";
        btn.addEventListener("click", () => bookJourney(j.journeyId, btn));
        card.append(text, btn);
        return card;
      }),
    );
  }

  function legFareLine(l: InitiatedJourney["legs"][number]): string {
    const bookable = l.bookingAllowed && !!l.legExtraInfo?.contents.categories?.length;
    return `  ${l.travelMode}: ${bookable ? inr(l.estimatedMaxFare) : "no ticket needed"}`;
  }

  async function bookJourney(journeyId: string, btn: HTMLButtonElement) {
    btn.disabled = true;
    try {
      journeyStatusEl.textContent = "Pricing journey...";
      const j = await client.initiateJourney(journeyId);
      logBooking("initiate", j);
      const bookable = j.legs.some((l) => l.bookingAllowed && l.legExtraInfo?.contents.categories?.length);
      if (!bookable) {
        journeyStatusEl.textContent = "Nothing in that journey can be booked as a ticket.";
        return;
      }
      journeyStatusEl.textContent = "";
      const total = j.estimatedMinFare.amount === j.estimatedMaxFare.amount ? inr(j.estimatedMaxFare) : `${inr(j.estimatedMinFare)}–${j.estimatedMaxFare.amount}`;
      if (!confirm(`Book this journey (1 adult)?\n\n${j.legs.map(legFareLine).join("\n")}\n\nTotal ${total}\n\nYou'll then be sent to the payment page.`)) return;

      // Opened here, as close to the click as possible, so popup blockers
      // are less likely to stop it; a visible link is the fallback below.
      const payTab = window.open("about:blank", "_blank");
      let confirmed;
      try {
        confirmed = await client.confirmJourney(j);
      } catch (err) {
        payTab?.close();
        throw err;
      }
      logBooking("journey-confirm", confirmed);
      const payUrl = confirmed.orderSdkPayload?.payment_links.web;
      if (!payUrl) {
        payTab?.close();
        journeyStatusEl.textContent = "Booked, but no payment link was returned — check the Chennai One app.";
        return;
      }
      if (payTab) {
        payTab.location.href = payUrl;
        journeyStatusEl.textContent = "Payment page opened in a new tab.";
      } else {
        const a = document.createElement("a");
        a.href = payUrl;
        a.target = "_blank";
        a.rel = "noopener";
        a.textContent = "Open payment page";
        journeyStatusEl.replaceChildren(a);
      }
      watchJourney(journeyId, Date.now());
    } catch (err) {
      logBooking("journey-error", { message: err instanceof Error ? err.message : String(err) });
      if (!handleIfAuthError(err)) journeyStatusEl.textContent = `Booking failed: ${err instanceof Error ? err.message : String(err)}`;
    } finally {
      btn.disabled = false;
    }
  }

  // A journey counts as paid/ticketed once any non-Walk leg has left the
  // "Initial" booking state (captured: bus legs go Initial/BOOKING_PENDING ->
  // FRFSTicket/ACTIVE). paymentStatus alone isn't enough: in captured traffic
  // it still said PENDING while booking/info already showed ticketed legs.
  // Taxi legs are excluded: they sit in "TaxiEstimate" without any ticket.
  const isTicketed = (info: InitiatedJourney) =>
    info.legs.some((l) => l.travelMode !== "Walk" && l.travelMode !== "Taxi" && l.bookingStatus.tag !== "Initial");

  const legStateText = (info: InitiatedJourney) =>
    info.legs
      .filter((l) => l.travelMode !== "Walk")
      .map((l) => `${l.travelMode} ${typeof l.bookingStatus.contents === "string" ? l.bookingStatus.contents : l.bookingStatus.tag}`)
      .join(", ");

  // Each tick: paymentStatus (catches an explicit failure) then booking/info
  // (catches the actual ticketing). Stops when the legs are ticketed, the
  // payment reports something other than PENDING, or ~10 min pass. Only
  // PENDING has been observed from paymentStatus, so other values are shown
  // as-is rather than interpreted.
  function watchJourney(journeyId: string, startedAt: number) {
    if (journeyPollHandle) clearTimeout(journeyPollHandle);
    const tick = async () => {
      try {
        const st = await client.journeyPaymentStatus(journeyId);
        logBooking("journey-status", st);
        const info = (await client.bookingInfo(journeyId)) as unknown as InitiatedJourney;
        logBooking("journey-info", info);

        if (isTicketed(info)) {
          journeyStatusEl.textContent = `Booked and paid. Journey ${info.journeyStatus}: ${legStateText(info)}. Find it under My tickets.`;
          openTicketsTab();
          return;
        }
        if (st.paymentOrder.status !== "PENDING") {
          journeyStatusEl.textContent = `Payment ${st.paymentOrder.status}; journey ${info.journeyStatus}: ${legStateText(info)}.`;
          openTicketsTab();
          return;
        }
        if (Date.now() - startedAt > 10 * 60_000) {
          journeyStatusEl.textContent = "Still awaiting payment — stopped checking.";
          return;
        }
        journeyStatusEl.textContent = "Waiting for payment...";
        journeyPollHandle = setTimeout(tick, 5000);
      } catch (err) {
        if (handleIfAuthError(err)) return;
        const message = err instanceof Error ? err.message : String(err);
        journeyStatusEl.textContent = `Status check failed: ${message}`;
        const retry = parseRetryAfterSeconds(message);
        if (retry) journeyPollHandle = setTimeout(tick, retry * 1000 + 1000);
      }
    };
    tick();
  }

  // --- ticket purchase (single bus ticket on the loaded route) -----------
  // Buying is two deliberate steps: "Get fare" is read-only; "Buy and pay"
  // asks for confirmation, creates the booking, and opens the backend's
  // hosted payment page. We never mark anything paid ourselves — we only
  // poll the booking status the backend reports.

  const ticketEl = document.getElementById("ticket-section")!;
  const fromSel = document.getElementById("ticket-from") as HTMLSelectElement;
  const toSel = document.getElementById("ticket-to") as HTMLSelectElement;
  const qtyInput = document.getElementById("ticket-qty") as HTMLInputElement;
  const quoteEl = document.getElementById("ticket-quote")!;
  const priceEl = document.getElementById("ticket-price")!;
  const ticketStatusEl = document.getElementById("ticket-status")!;
  const buyBtn = document.getElementById("ticket-buy") as HTMLButtonElement;
  let ticketRoute: RouteDetails | undefined;
  let currentQuote: FrfsQuote | undefined;
  let bookingPollHandle: ReturnType<typeof setTimeout> | undefined;

  function resetQuote() {
    currentQuote = undefined;
    quoteEl.hidden = true;
  }

  function hideTicketSection() {
    ticketEl.hidden = true;
    ticketRoute = undefined;
    resetQuote();
    if (bookingPollHandle) clearTimeout(bookingPollHandle);
    ticketStatusEl.textContent = "";
  }

  function showTicketSection(route: RouteDetails, preset?: { from: string; to: string }) {
    if (ticketRoute?.code !== route.code) {
      if (bookingPollHandle) clearTimeout(bookingPollHandle);
      ticketStatusEl.textContent = "";
    }
    ticketRoute = route;
    resetQuote();
    document.getElementById("ticket-route")!.textContent = `— ${route.shortName}`;
    const ordered = [...route.stops].sort((a, b) => a.sequenceNum - b.sequenceNum);
    for (const sel of [fromSel, toSel]) {
      sel.replaceChildren(
        ...ordered.map((s) => {
          const opt = document.createElement("option");
          opt.value = s.code;
          opt.textContent = s.name; // textContent: stop names come from the API
          return opt;
        }),
      );
    }
    toSel.selectedIndex = Math.max(0, ordered.length - 1);
    if (preset) {
      fromSel.value = preset.from;
      toSel.value = preset.to;
    }
    ticketEl.hidden = false;
  }

  const tierSel = document.getElementById("ticket-tier") as HTMLSelectElement;
  tierSel.replaceChildren(
    ...BUS_SERVICE_TIERS.map((t) => {
      const opt = document.createElement("option");
      opt.value = t.type;
      opt.textContent = t.name;
      return opt;
    }),
  );
  for (const el of [fromSel, toSel, qtyInput, tierSel]) el.addEventListener("change", resetQuote);

  document.getElementById("ticket-fare")!.addEventListener("click", async () => {
    if (!ticketRoute) return;
    resetQuote();
    if (fromSel.value === toSel.value) {
      ticketStatusEl.textContent = "Pick different boarding and destination stops.";
      return;
    }
    const quantity = Math.min(6, Math.max(1, Math.floor(Number(qtyInput.value) || 1)));
    ticketStatusEl.textContent = "Getting fare...";
    try {
      const res = await client.frfsSearch({
        fromStationCode: fromSel.value,
        toStationCode: toSel.value,
        routeCode: ticketRoute.code,
        quantity,
        serviceTier: tierSel.value,
        imeiNumber: getDeviceToken(),
      });
      // Don't trust the search to honour the tier: only Ordinary has been
      // seen in captured searches. Use a quote of exactly the chosen tier.
      const tierName = tierSel.selectedOptions[0]?.textContent ?? tierSel.value;
      const quote = res.quotes.find((q) => q.serviceTierType === tierSel.value);
      if (!quote) {
        const offered = [...new Set(res.quotes.map((q) => q.serviceTierName))];
        ticketStatusEl.textContent = offered.length
          ? `No ${tierName} fare for that stop pair. Offered instead: ${offered.join(", ")} — pick one of those.`
          : `No ${tierName} fare for that stop pair on this route.`;
        return;
      }
      currentQuote = quote;
      priceEl.textContent = `${quote.serviceTierName}: ${quote.quantity} × ${quote.categories[0]?.categoryName ?? "ticket"} = ₹${quote.price}`;
      buyBtn.textContent = `Pay ₹${quote.price} and book`;
      quoteEl.hidden = false;
      ticketStatusEl.textContent = "";
    } catch (err) {
      if (!handleIfAuthError(err)) ticketStatusEl.textContent = `Couldn't check the fare: ${err instanceof Error ? err.message : String(err)}`;
    }
  });

  buyBtn.addEventListener("click", async () => {
    const quote = currentQuote;
    if (!quote || !ticketRoute) return;
    const from = fromSel.selectedOptions[0]?.textContent;
    const to = toSel.selectedOptions[0]?.textContent;
    if (!confirm(`Buy ${quote.quantity} ticket(s) on ${ticketRoute.shortName}\n${from} → ${to}\nTotal ₹${quote.price}?\n\nYou'll then be sent to the payment page.`)) return;
    buyBtn.disabled = true;
    // Open the tab synchronously from the click so popup blockers allow it.
    const payTab = window.open("about:blank", "_blank");
    try {
      const booking = await client.confirmQuote(quote);
      logBooking("confirm", booking);
      const payUrl = booking.payment?.paymentOrder.payment_links.web;
      if (!payUrl) {
        payTab?.close();
        ticketStatusEl.textContent = `Booking ${booking.bookingId} created but no payment link was returned (status ${booking.status}).`;
        return;
      }
      if (payTab) payTab.location.href = payUrl;
      else window.open(payUrl, "_blank", "noopener");
      resetQuote();
      watchBooking(booking.bookingId, Date.now());
    } catch (err) {
      payTab?.close();
      logBooking("confirm-error", { message: err instanceof Error ? err.message : String(err) });
      if (!handleIfAuthError(err)) ticketStatusEl.textContent = `Purchase failed: ${err instanceof Error ? err.message : String(err)}`;
    } finally {
      buyBtn.disabled = false;
    }
  });

  // Tickets are shown in memory only — never stored. qrData is the QR
  // payload (a credential), so it isn't displayed as text here.
  function renderTickets(tickets: FrfsTicket[]) {
    const list = document.getElementById("ticket-list")!;
    list.replaceChildren(
      ...tickets.map((t) => {
        const div = document.createElement("div");
        div.className = "ticket";
        const lines = [
          t.description,
          `Ticket ${t.ticketNumber} — ${t.status}`,
          `Valid till ${new Date(t.validTill).toLocaleTimeString()}`,
        ];
        for (const line of lines) {
          const p = document.createElement("div");
          p.textContent = line;
          div.appendChild(p);
        }
        return div;
      }),
    );
  }

  // --- my tickets: view + activate ----------------------------------------
  // Activation binds the ticket to the bus you're boarding and can't be
  // undone, so it's an explicit, confirmed action. QR payloads are never
  // rendered as text or logged.

  const ticketsActiveEl = document.getElementById("tickets-active")!;
  const ticketsInactiveEl = document.getElementById("tickets-inactive")!;
  const inactiveWrapEl = document.getElementById("tickets-inactive-wrap") as HTMLDetailsElement;
  const viewPlan = document.getElementById("view-plan")!;
  const viewTickets = document.getElementById("view-tickets")!;
  const tabPlan = document.getElementById("tab-plan")!;
  const tabTickets = document.getElementById("tab-tickets")!;
  const ticketsBadge = document.getElementById("tickets-badge")!;
  let lastTicketsRefresh = 0;

  function showTab(tab: "plan" | "tickets") {
    const tickets = tab === "tickets";
    viewPlan.hidden = tickets;
    viewTickets.hidden = !tickets;
    tabPlan.setAttribute("aria-selected", String(!tickets));
    tabTickets.setAttribute("aria-selected", String(tickets));
    panelEl.scrollTop = 0;
    // Refresh when opening unless it was loaded in the last 30s.
    if (tickets && Date.now() - lastTicketsRefresh > 30_000) void refreshMyTickets();
  }
  /** Jump to My tickets and force a fresh load (used right after a purchase). */
  function openTicketsTab() {
    lastTicketsRefresh = 0;
    revealResults(); // lift the phone sheet out of "peek"
    showTab("tickets");
  }
  tabPlan.addEventListener("click", () => {
    revealResults();
    showTab("plan");
  });
  tabTickets.addEventListener("click", () => {
    revealResults();
    showTab("tickets");
  });


  // One block per bus leg: a multi-leg journey has a separate ticket (and a
  // separate activation) for each bus. `legOrder` is the leg's own order.
  function legBlock(journey: BookedJourney, leg: BookedLeg, expired: boolean): HTMLElement | null {
    const info = leg.legExtraInfo?.contents;
    if (leg.travelMode !== "Bus" || !info?.routeCode) return null;
    const state = typeof leg.bookingStatus.contents === "string" ? leg.bookingStatus.contents : "";
    // A leg is usable only while its own validity window is open, even if
    // the journey as a whole still is (e.g. the first bus of two has lapsed).
    const legExpired = expired || new Date(leg.validTill).getTime() <= Date.now();
    const active = leg.bookingStatus.tag === "FRFSTicket" && state === "ACTIVE" && !legExpired;
    const stateLabel = active
      ? "Not activated yet"
      : legExpired
        ? "Expired"
        : leg.bookingStatus.tag === "Feedback"
          ? "Activated"
          : state.toLowerCase().replace("_", " ");

    const block = document.createElement("div");
    block.className = "ticket-leg";
    const line = (text: string) => {
      const d = document.createElement("div");
      d.textContent = text; // API strings: textContent only
      block.appendChild(d);
    };
    if (!journey.isSingleMode) line(`Leg ${leg.order}`);
    line(info.routeName);
    line(`${info.originStop.name} → ${info.destinationStop.name}`);
    line(`${info.ticketNo.join(", ")} — ${stateLabel}`);
    line(`${legExpired ? "Expired" : "Valid till"} ${new Date(leg.validTill).toLocaleString()}`);
    if (!active) return block;

    const input = document.createElement("input");
    input.placeholder = "Bus number on board, e.g. J1181";
    const btn = document.createElement("button");
    btn.type = "button";
    btn.textContent = "Activate";
    btn.className = "primary";
    const result = document.createElement("div");
    btn.addEventListener("click", async () => {
      const vehicleNumber = input.value.trim().toUpperCase();
      if (!vehicleNumber) {
        result.textContent = "Enter the bus's number first (shown inside the bus).";
        return;
      }
      if (!confirm(`Activate this ticket on bus ${vehicleNumber}?\n\n${info.routeName}\n\nThis can't be undone — the ticket is tied to that bus.`)) return;
      btn.disabled = true;
      try {
        const res = await client.activateLeg(journey.journeyId, leg.order, vehicleNumber);
        logBooking("activate", res);
        await refreshMyTickets();
      } catch (err) {
        btn.disabled = false;
        if (!handleIfAuthError(err)) result.textContent = `Activation failed: ${err instanceof Error ? err.message : String(err)}`;
      }
    });

    const busesBtn = document.createElement("button");
    busesBtn.type = "button";
    busesBtn.textContent = "Live buses";
    const busList = document.createElement("div");
    const ticketTier = info.selectedServiceTier?.serviceTierType;
    busesBtn.addEventListener("click", async () => {
      busesBtn.disabled = true;
      busList.textContent = "Looking up live buses...";
      try {
        // One call per click (no polling) — routeServiceability is rate limited.
        const res = await client.routeServiceability(info.routeCode);
        const vehicles = res.legs.flatMap((l) => l.routeWithLiveVehicles).flatMap((r) => r.liveVehicles);
        if (vehicles.length === 0) {
          busList.textContent = "No live buses on this route right now.";
          return;
        }
        // Matching tier first. Other tiers are shown, not hidden: the
        // backend's accepted-tier list can be wider than an exact match
        // (e.g. an ORDINARY ticket also accepts NON AC).
        const sorted = [...vehicles].sort(
          (a, b) => Number(b.serviceTierType === ticketTier) - Number(a.serviceTierType === ticketTier),
        );
        busList.replaceChildren(
          ...sorted.map((v) => {
            const b = document.createElement("button");
            b.type = "button";
            b.className = "suggestion";
            const match = ticketTier && v.serviceTierType === ticketTier;
            b.textContent = `${match ? "✓ " : ""}${v.number} — ${v.serviceTierName ?? v.serviceTierType ?? "unknown tier"}`;
            b.addEventListener("click", () => (input.value = v.number));
            return b;
          }),
        );
      } catch (err) {
        if (!handleIfAuthError(err)) busList.textContent = `Lookup failed: ${err instanceof Error ? err.message : String(err)}`;
      } finally {
        busesBtn.disabled = false;
      }
    });
    block.append(busesBtn, busList, input, btn, result);
    return block;
  }

  const isBusLeg = (l: BookedLeg) => l.travelMode === "Bus" && !!l.legExtraInfo?.contents?.routeCode;
  const hasBusTicket = (j: BookedJourney) => j.legs.some(isBusLeg);
  const validUntil = (l: BookedLeg) => new Date(l.validTill).getTime();

  /**
   * "Active" = still usable: the journey isn't expired and at least one bus
   * leg's validity window is open, whether or not it has been activated yet
   * (the QR is needed after activation too). Everything else is past.
   */
  function isJourneyLive(j: BookedJourney): boolean {
    if (j.journeyStatus === "EXPIRED") return false;
    const now = Date.now();
    return j.legs.some(
      (l) => isBusLeg(l) && validUntil(l) > now && (l.bookingStatus.tag === "FRFSTicket" || l.bookingStatus.tag === "Feedback"),
    );
  }

  const needsActivation = (j: BookedJourney) =>
    j.legs.some(
      (l) => isBusLeg(l) && l.bookingStatus.tag === "FRFSTicket" && l.bookingStatus.contents === "ACTIVE" && validUntil(l) > Date.now(),
    );

  /** When the soonest still-open leg lapses (Infinity if none are open). */
  function nextExpiry(j: BookedJourney): number {
    const now = Date.now();
    const open = j.legs.filter((l) => isBusLeg(l) && validUntil(l) > now).map(validUntil);
    return open.length ? Math.min(...open) : Infinity;
  }

  const lastExpiry = (j: BookedJourney) => Math.max(0, ...j.legs.filter(isBusLeg).map(validUntil));

  function ticketCard(journey: BookedJourney, live: boolean): HTMLElement | null {
    const blocks = journey.legs.map((l) => legBlock(journey, l, !live)).filter((b): b is HTMLElement => b !== null);
    if (blocks.length === 0) return null;

    const card = document.createElement("div");
    card.className = live ? "ticket" : "ticket inactive";
    card.append(...blocks);

    // The app's QR is (most likely) the whole unifiedQR JSON object — see
    // STACK.md. One per journey (it holds every bus ticket). Drawn to a
    // canvas only; the payload is never shown as text, logged or stored.
    // Only for active tickets — nothing to scan once it's past.
    if (live && journey.unifiedQR) {
      const canvas = document.createElement("canvas");
      canvas.className = "ticket-qr";
      QRCode.toCanvas(canvas, JSON.stringify(journey.unifiedQR), { width: 220, margin: 2 }).catch(() => canvas.remove());
      card.appendChild(canvas);
    }
    return card;
  }

  async function refreshMyTickets() {
    lastTicketsRefresh = Date.now();
    if (!ticketsActiveEl.hasChildNodes()) ticketsActiveEl.textContent = "Loading…";
    try {
      const res = await client.listJourneys(15);
      const journeys = res.list.map((j) => j.contents).filter(hasBusTicket);
      const active = journeys.filter(isJourneyLive);
      const past = journeys.filter((j) => !isJourneyLive(j));
      // Active: tickets that still need activating first, then soonest to
      // lapse. Past: most recently valid first.
      active.sort((a, b) => Number(needsActivation(b)) - Number(needsActivation(a)) || nextExpiry(a) - nextExpiry(b));
      past.sort((a, b) => lastExpiry(b) - lastExpiry(a));

      const cards = (list: BookedJourney[], live: boolean) =>
        list.map((j) => ticketCard(j, live)).filter((c): c is HTMLElement => c !== null);

      const activeCards = cards(active, true);
      if (activeCards.length) {
        ticketsActiveEl.replaceChildren(...activeCards);
      } else {
        const none = document.createElement("p");
        none.className = "hint";
        none.textContent = "No active tickets. Book one from the Plan & book tab.";
        ticketsActiveEl.replaceChildren(none);
      }
      document.getElementById("tickets-active-count")!.textContent = active.length ? `(${active.length})` : "";

      const pastCards = cards(past, false);
      inactiveWrapEl.hidden = pastCards.length === 0;
      ticketsInactiveEl.replaceChildren(...pastCards);
      document.getElementById("tickets-inactive-count")!.textContent = pastCards.length ? `(${pastCards.length})` : "";

      ticketsBadge.hidden = active.length === 0;
      ticketsBadge.textContent = String(active.length);
    } catch (err) {
      if (!handleIfAuthError(err)) ticketsActiveEl.textContent = `Couldn't load your tickets: ${err instanceof Error ? err.message : String(err)}`;
    }
  }
  document.getElementById("my-tickets-refresh")!.addEventListener("click", refreshMyTickets);
  void refreshMyTickets(); // fills the badge on the tab

  // Poll the booking until it leaves PAYMENT_PENDING (or ~10 min pass).
  // 5s cadence like the app's own status checks; backs off if rate limited.
  function watchBooking(bookingId: string, startedAt: number) {
    if (bookingPollHandle) clearTimeout(bookingPollHandle);
    const tick = async () => {
      try {
        const b = await client.frfsBookingStatus(bookingId);
        logBooking("status", b);
        if (b.status !== "PAYMENT_PENDING") {
          ticketStatusEl.textContent = `Booking ${bookingId}: ${b.status} (${b.tickets.length} ticket(s)). Payment ${b.payment?.status ?? "n/a"}.`;
          renderTickets(b.tickets);
          openTicketsTab();
          return;
        }
        if (Date.now() - startedAt > 10 * 60_000) {
          ticketStatusEl.textContent = `Booking ${bookingId} is still awaiting payment — stopped checking.`;
          return;
        }
        ticketStatusEl.textContent = `Booking ${bookingId}: waiting for payment...`;
        bookingPollHandle = setTimeout(tick, 5000);
      } catch (err) {
        if (handleIfAuthError(err)) return;
        const message = err instanceof Error ? err.message : String(err);
        const retry = parseRetryAfterSeconds(message);
        ticketStatusEl.textContent = `Status check failed: ${message}`;
        if (retry) bookingPollHandle = setTimeout(tick, retry * 1000 + 1000);
      }
    };
    tick();
  }

  async function loadRoute(routeCode: string, myGeneration: number) {
    let route = routeCache.get(routeCode);
    if (!route) {
      route = await client.frfsRoute(routeCode);
      routeCache.set(routeCode, route);
    }
    if (myGeneration !== currentGeneration) return; // superseded by a newer click

    routeOverlay.clear();
    routeLegend.innerHTML = "";
      journeyList.replaceChildren();
    allStops.setVisible(false);
    setSearchActive(true);
    stops.setStops(route.stops);
    map.setView([route.startPoint.lat, route.startPoint.lon]);
    statusEl.textContent = `${route.shortName}: ${route.stops.length} stops loaded.`;
    showTicketSection(route);
    startPolling(route, routeCode, myGeneration);
  }

  function startPolling(route: RouteDetails, routeCode: string, myGeneration: number) {
    if (pollHandle) clearTimeout(pollHandle);
    liveBuses.clear(); // drop the previous route's markers immediately, don't wait for the next poll
    const poll = async () => {
      try {
        // routeServiceability returns every live vehicle on this specific
        // route (one direction/branch) in one call — no area-scanning
        // needed (see STACK.md's "bus route lookup" note for how this was
        // found). Only the one currently selected variant, since different
        // variants are genuinely different physical paths, not the same
        // route forward vs. reverse.
        const res = await client.routeServiceability(routeCode);
        if (myGeneration !== currentGeneration) return; // a newer route was selected meanwhile

        const vehicles: DisplayVehicle[] = res.legs
          .flatMap((leg) => leg.routeWithLiveVehicles)
          .flatMap((r) => r.liveVehicles)
          .map((v) => ({
            vehicleNumber: v.number,
            position: v.position,
            bearing: v.bearing,
            label: route.shortName,
            tier: v.serviceTierName,
          }));
        liveBuses.update(vehicles);
        statusEl.textContent = `${route.shortName}: ${vehicles.length} live bus(es) on this route.`;
      } catch (err) {
        if (myGeneration !== currentGeneration) return;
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
      if (myGeneration === currentGeneration) {
        pollHandle = setTimeout(poll, POLL_INTERVAL_MS);
      }
    };
    poll();
  }
}
