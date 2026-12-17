import { ChennaiOneClient, randomUUID, ApiError, BUS_SERVICE_TIERS, MAX_TICKETS_BY_MODE, type BookedJourney, type BookedLeg, type InitiatedJourney, type Journey, type FrfsQuote, type PinSearchBusLeg, type FrfsTicket, type RouteDetails, type StopMasterEntry, type VehicleMode } from "@chennai-one/sdk";
import {
  createMap,
  addLocateControl,
  LiveBusLayer,
  StopLayer,
  RouteOverlayLayer,
  PinLayer,
  AllStopsLayer,
  StopSelectionLayer,
  ROUTE_OVERLAY_COLORS,
  type DisplayVehicle,
} from "./map.js";
import { loadRouteMaster, type RouteMaster } from "./transitData.js";
import { wireStopAutocomplete } from "./stopSearch.js";
import { arrivalsFrom, formatDistance, formatEta, loadPickedStops, savePickedStops, destinationOf, scheduledFrom, stopsToQuery, MAX_PICKED_STOPS, NEARBY_RADIUS_M, type Arrival, type Scheduled, type NearbyStop } from "./nearby.js";
import { logBooking } from "./debugLog.js";
import { renderHelp } from "./help.js";
import QRCode from "qrcode";

// Cap on routes drawn per search (each costs a frfsRoute call).
const MAX_OVERLAY_ROUTES = ROUTE_OVERLAY_COLORS.length;

const POLL_INTERVAL_MS = 5000;

function parseRetryAfterSeconds(message: string): number | null {
  const m = message.match(/try again in\s*(\d+)\s*sec/i);
  return m ? Number(m[1]) : null;
}

// Headers the backend expects alongside `token`; identifies a non-production test client.
const client = new ChennaiOneClient({
  baseUrl: "/api/pilot/app/v2",
  headers: {
    "x-package": "chennai-one-web-preliminary",
    "x-client-version": "0.1.0",
    "x-device": "web/browser/preliminary-test",
  },
});

const themeToggle = document.getElementById("theme-toggle")!;
// Like the map button, the glyph shows the current theme (☾ dark, ☀ light); the label says what a click does.
function paintThemeToggle() {
  const dark = document.documentElement.dataset.theme === "dark";
  themeToggle.textContent = dark ? "☾" : "☀";
  const label = `${dark ? "Dark" : "Light"} theme. Switch to ${dark ? "light" : "dark"}`;
  themeToggle.title = label;
  themeToggle.setAttribute("aria-label", label);
}
themeToggle.addEventListener("click", () => {
  const next = document.documentElement.dataset.theme === "dark" ? "light" : "dark";
  document.documentElement.dataset.theme = next;
  try {
    localStorage.setItem("chennai-two-theme", next);
  } catch {
    // storage unavailable: the choice just lasts this page view
  }
  paintThemeToggle();
});
paintThemeToggle();

const loginNote = document.getElementById("login-note")!;
const statusEl = document.getElementById("status")!;
const loginStatusEl = document.getElementById("login-status")!;

const loginDialog = document.getElementById("login-dialog") as HTMLDialogElement;
/** Taxi and auto legs are ride-hailing bookings only the official app can make. */
const isRideLeg = (travelMode: string) => /taxi|auto|cab|rickshaw/i.test(travelMode);
const rideUnsupportedDialog = document.getElementById("ride-unsupported") as HTMLDialogElement;
for (const id of ["ride-unsupported-close", "ride-unsupported-ok"]) {
  document.getElementById(id)!.addEventListener("click", () => rideUnsupportedDialog.close());
}
const trainUnsupportedDialog = document.getElementById("train-unsupported") as HTMLDialogElement;
for (const id of ["train-unsupported-close", "train-unsupported-ok"]) {
  document.getElementById(id)!.addEventListener("click", () => trainUnsupportedDialog.close());
}

// First-visit notice, one point at a time; OK and "don't show again" only on the last.
{
  const NOTICE_KEY = "chennai-two-demo-notice-dismissed";
  const dialog = document.getElementById("demo-notice") as HTMLDialogElement;
  let dismissed = false;
  try {
    dismissed = localStorage.getItem(NOTICE_KEY) === "1";
  } catch {
    // storage unavailable: just show it
  }
  if (!dismissed) {
    const slides = Array.from(dialog.querySelectorAll<HTMLElement>(".slide"));
    const dots = document.getElementById("demo-dots")!;
    const stepEl = document.getElementById("demo-step")!;
    const back = document.getElementById("demo-back") as HTMLButtonElement;
    const next = document.getElementById("demo-next") as HTMLButtonElement;
    const ok = document.getElementById("demo-notice-ok") as HTMLButtonElement;
    const hide = document.getElementById("demo-notice-hide") as HTMLInputElement;
    slides.forEach(() => dots.append(document.createElement("i")));
    let step = 0;
    let acknowledged = false;
    const show = (n: number) => {
      step = Math.max(0, Math.min(slides.length - 1, n));
      const last = step === slides.length - 1;
      slides.forEach((el, i) => el.classList.toggle("active", i === step));
      Array.from(dots.children).forEach((d, i) => d.classList.toggle("on", i <= step));
      stepEl.textContent = `${step + 1} / ${slides.length}`;
      back.hidden = step === 0;
      next.hidden = last;
      ok.hidden = !last;
      (last ? ok : next).focus();
    };
    back.addEventListener("click", () => show(step - 1));
    next.addEventListener("click", () => show(step + 1));
    ok.addEventListener("click", () => {
      acknowledged = true;
      if (hide.checked) {
        try {
          localStorage.setItem(NOTICE_KEY, "1");
        } catch {
          // storage unavailable
        }
      }
      dialog.close();
    });
    // Esc would skip the slides; Chrome ignores cancel's preventDefault before any click.
    dialog.addEventListener("keydown", (e) => {
      if (e.key === "Escape") e.preventDefault();
    });
    dialog.addEventListener("cancel", (e) => e.preventDefault());
    dialog.addEventListener("close", () => {
      if (!acknowledged) dialog.showModal();
    });
    dialog.showModal();
    show(0);
  }
}
// --- sidebar: themes, help and about ---
const sidebar = document.getElementById("sidebar")!;
const sidebarBackdrop = document.getElementById("sidebar-backdrop")!;
const menuOpen = document.getElementById("menu-open")!;
function setSidebar(open: boolean) {
  sidebar.hidden = !open;
  sidebarBackdrop.hidden = !open;
  menuOpen.setAttribute("aria-expanded", String(open));
  if (open) document.getElementById("menu-close")!.focus();
  else if (document.activeElement && sidebar.contains(document.activeElement)) menuOpen.focus();
}
menuOpen.addEventListener("click", () => setSidebar(true));
document.getElementById("menu-close")!.addEventListener("click", () => setSidebar(false));
sidebarBackdrop.addEventListener("click", () => setSidebar(false));
document.addEventListener("keydown", (e) => {
  if (e.key === "Escape" && !sidebar.hidden) setSidebar(false);
});

// --- help: what every feature does ---
const helpDialog = document.getElementById("help-dialog") as HTMLDialogElement;
document.getElementById("help-open")!.addEventListener("click", () => {
  setSidebar(false);
  renderHelp(document.getElementById("help-toc")!, document.getElementById("help-body")!); // worded for this device
  helpDialog.showModal();
});
document.getElementById("help-toc")!.addEventListener("click", (e) => {
  const link = (e.target as Element).closest("a");
  if (!link) return;
  e.preventDefault(); // scroll inside the dialog without touching the page's URL
  document.getElementById(link.getAttribute("href")!.slice(1))?.scrollIntoView({ block: "start" });
});
for (const id of ["help-close", "help-ok"]) document.getElementById(id)!.addEventListener("click", () => helpDialog.close());

// --- about: source, licence, credit and disclaimers ---
const aboutDialog = document.getElementById("about-dialog") as HTMLDialogElement;
document.getElementById("about-version")!.textContent = `v${__APP_VERSION__}`;
document.getElementById("about-open")!.addEventListener("click", () => {
  setSidebar(false);
  aboutDialog.showModal();
});
for (const id of ["about-close", "about-ok"]) document.getElementById(id)!.addEventListener("click", () => aboutDialog.close());

const loginOpenBtn = document.getElementById("login-open")!;
const accountSignedInEl = document.getElementById("account-signed-in")!;
const phoneForm = document.getElementById("phone-form") as HTMLFormElement;
const otpForm = document.getElementById("otp-form") as HTMLFormElement;
const phoneInput = document.getElementById("phone") as HTMLInputElement;
const otpInput = document.getElementById("otp") as HTMLInputElement;
const phoneSubmit = document.getElementById("phone-submit") as HTMLButtonElement;
const otpSubmit = document.getElementById("otp-submit") as HTMLButtonElement;
let authId: string | undefined;

// Per-install UUID the backend requires on verify (not a push token).
function getDeviceToken(): string {
  const key = "chennai-one-web-device-token";
  let token = localStorage.getItem(key);
  if (!token) {
    token = randomUUID();
    localStorage.setItem(key, token);
  }
  return token;
}

/** One place that flips the whole page between logged-out and logged-in. */
let signedIn = false;
let onAuthChange: (() => void) | undefined;
let onSignedIn: (() => Promise<void>) | undefined;

function setSignedIn(value: boolean) {
  signedIn = value;
  document.body.classList.toggle("signed-out", !value);
  loginNote.hidden = value;
  onAuthChange?.();
  loginOpenBtn.hidden = value;
  accountSignedInEl.hidden = !value;
  if (value && loginDialog.open) loginDialog.close();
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
  // Code already sent: skip to entering it (avoids another rate-limited /auth).
  showLoginStep(authId ? "otp" : "phone");
  renderPhoneButton();
  loginDialog.showModal();
  (authId ? otpInput : phoneInput).focus();
}

// --- /auth rate limit: escalating waits. Never auto-retry, ignore double-clicks, persist the cooldown across reloads.
// The cooldown belongs to the phone number that was limited, so other numbers in this browser can still ask for a code.
const AUTH_COOLDOWN_KEY = "chennai-one-web-auth-cooldowns"; // JSON: { "<10 digits>": <until, ms since epoch> }
localStorage.removeItem("chennai-one-web-auth-cooldown-until"); // the old, number-less cooldown
let cooldownTimer: ReturnType<typeof setTimeout> | undefined;
let sendingCode = false;

/** Accepts "98765 43210", "+91 98765 43210" etc.; the backend wants 10 digits. Null until the box holds a full number. */
function phoneDigits(): string | null {
  const digits = phoneInput.value.replace(/\D/g, "").replace(/^91(?=\d{10}$)/, "");
  return digits.length === 10 ? digits : null;
}

function readCooldowns(): Record<string, number> {
  try {
    const all = JSON.parse(localStorage.getItem(AUTH_COOLDOWN_KEY) ?? "{}") as Record<string, number>;
    return Object.fromEntries(Object.entries(all).filter(([, until]) => until > Date.now()));
  } catch {
    return {};
  }
}

/** Seconds left before [digits] may ask for another code (0 when the box doesn't hold a full number yet). */
function authCooldownSeconds(digits = phoneDigits()): number {
  if (!digits) return 0;
  return Math.max(0, Math.ceil(((readCooldowns()[digits] ?? 0) - Date.now()) / 1000));
}

function startAuthCooldown(digits: string, seconds: number) {
  localStorage.setItem(AUTH_COOLDOWN_KEY, JSON.stringify({ ...readCooldowns(), [digits]: Date.now() + seconds * 1000 }));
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
    setLoginMessage("Too many code requests for this number. Please wait before asking for another code.", "info");
    cooldownTimer = setTimeout(renderPhoneButton, 1000);
  } else {
    phoneSubmit.disabled = false;
    phoneSubmit.textContent = "Send code";
    if (loginStatusEl.classList.contains("info")) setLoginMessage("");
  }
}

// Cache the token so reloads don't need a fresh OTP (/auth is rate limited).
const TOKEN_KEY = "chennai-one-web-token";

function cacheToken(token: string) {
  localStorage.setItem(TOKEN_KEY, token);
}

function clearCachedToken() {
  localStorage.removeItem(TOKEN_KEY);
}

// A cached token can be stale: on 401 drop it and show the login popup.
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
document.getElementById("login-note-btn")!.addEventListener("click", openLogin);

// Editing the number switches to that number's own cooldown (or none).
phoneInput.addEventListener("input", renderPhoneButton);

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
  const digits = phoneDigits();
  if (!digits) {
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
      startAuthCooldown(digits, wait ?? 600);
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
    await onSignedIn?.();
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
    // The server-side token may be stale; the local cache is cleared either way.
  }
  location.reload();
});

{
  const cached = localStorage.getItem(TOKEN_KEY);
  if (cached) client.setToken(cached);
  setSignedIn(!!cached);
  startMap().catch((err) => {
    if (!handleIfAuthError(err)) statusEl.textContent = `Couldn't load the map: ${err instanceof Error ? err.message : String(err)}`;
  });
}

// --- mobile map drawer (phones: menus fill the screen, the map is pulled down from the top; CSS applies only in the narrow media query) ---
type SheetState = "closed" | "half" | "full";
const SHEET_ORDER: SheetState[] = ["closed", "half", "full"];
const appEl = document.getElementById("app")!;
const panelEl = document.getElementById("panel")!;

// Login guard: while signed out, any panel button that isn't marked
// data-public opens the login popup instead of running.
panelEl.addEventListener(
  "click",
  (e) => {
    if (signedIn) return;
    const btn = (e.target as Element).closest("button");
    if (!btn || btn.hasAttribute("data-public")) return;
    e.preventDefault();
    e.stopPropagation();
    openLogin();
  },
  true,
);
const sheetHandle = document.getElementById("sheet-handle") as HTMLButtonElement;
let sheetState: SheetState = "closed";
let swipeHandled = false;

function setSheet(state: SheetState) {
  sheetState = state;
  appEl.classList.remove("map-closed", "map-half", "map-full");
  appEl.classList.add(`map-${state}`);
  sheetHandle.setAttribute("aria-expanded", String(state !== "closed"));
}
setSheet("closed");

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
      stepSheet(dy > 0 ? 1 : -1); // pull down to open the map, push up to close it
    }
  });
  // A plain tap (or Enter/Space) cycles closed -> half -> full -> closed.
  sheetHandle.addEventListener("click", () => {
    if (swipeHandled) {
      swipeHandled = false;
      return;
    }
    setSheet(SHEET_ORDER[(SHEET_ORDER.indexOf(sheetState) + 1) % SHEET_ORDER.length]);
  });
}

// Open the map fully while placing a pin; put it back for results.
let sheetBeforeMapTap: SheetState | null = null;
function collapseForMapTap() {
  if (sheetState === "full") return;
  sheetBeforeMapTap = sheetState;
  setSheet("full");
}
function restoreAfterMapTap() {
  if (sheetBeforeMapTap === null) return;
  setSheet(sheetBeforeMapTap);
  sheetBeforeMapTap = null;
}
/** Bring the menus back after something that should be read: results, a tab switch. */
function revealResults() {
  if (sheetBeforeMapTap !== null) restoreAfterMapTap();
  else if (sheetState === "full") setSheet("half");
}
/** Make sure the map is showing, e.g. to follow a tracked bus. */
function revealMap() {
  if (sheetState === "closed") setSheet("half");
}

let pollHandle: ReturnType<typeof setTimeout> | undefined;

async function startMap() {
  const center = { lat: 13.0827, lon: 80.2707 }; // Chennai; replace with real geolocation
  const map = createMap("map", center, document.getElementById("map-theme-toggle") as HTMLButtonElement);
  // The map's box changes as the phone drawer opens and closes.
  new ResizeObserver(() => map.invalidateSize()).observe(document.getElementById("map")!);
  addLocateControl(map, (m) => (statusEl.textContent = m));
  const liveBuses = new LiveBusLayer(map);
  const stops = new StopLayer(map);
  const routeOverlay = new RouteOverlayLayer(map);

  // Bus stops ship with the site (public data, so the map works logged out);
  // the route master (bus number -> route codes) needs a login and is loaded
  // by onSignedIn below.
  const stopList: StopMasterEntry[] = await fetch("stops.json")
    .then((r) => r.json())
    .catch(() => []);
  let lookupRoute: RouteMaster["lookup"] = () => undefined;
  let routeNameOf: RouteMaster["nameOf"] = () => undefined;

  // Idle backdrop: all stops, hidden while a route/search is shown.
  const stopSelection = new StopSelectionLayer(map);
  const allStops = new AllStopsLayer(map, stopList, (stop) => selectStop(stop));
  allStops.setVisible(true);
  allStops.addToggleControl();

  const routeCache = new Map<string, RouteDetails>();

  // Bumped on every new action; async steps bail if superseded so stale responses can't overwrite newer state.
  let currentGeneration = 0;
  // Single-bus tracking: centre the map once, when the tracked bus first appears.
  let trackedFocused = false;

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

      // "typed" may be a bus number or a route code; a number can map to several distinct routes, so offer a picker.
      const variants = lookupRoute(typed);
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

  const stopByCode = new Map(stopList.map((st) => [st.cd, st]));

  // Track a bus: a button to see that route in the Nearby tab.
  const trackNearbyBtn = document.getElementById("track-nearby") as HTMLButtonElement;
  let trackedRoute: { code: string; label: string } | null = null;
  trackNearbyBtn.addEventListener("click", () => {
    if (trackedRoute) showRouteInNearby(trackedRoute.code, trackedRoute.label);
  });

  /** Draws route shapes + legend (capped at the palette length). Returns a summary, or null if superseded. */
  async function showRouteCodes(
    allCodes: string[],
    myGeneration: number,
    pairs?: Map<string, { from: string; to: string }>,
    mode: VehicleMode = "BUS",
  ): Promise<string | null> {
    trackNearbyBtn.hidden = true;
    const codes = allCodes.slice(0, MAX_OVERLAY_ROUTES);
    const routes = await Promise.all(
      codes.map(async (code) => {
        let route = routeCache.get(code);
        if (!route) {
          route = await client.frfsRoute(code, "Chennai", mode);
          routeCache.set(code, route);
        }
        return route;
      }),
    );
    if (myGeneration !== currentGeneration) return null;

    // Metro stops carry their line's colour (Blue, Green...): use it instead of the palette.
    const lineColor = (r: RouteDetails) => (mode === "BUS" ? undefined : r.stops.find((st) => st.color)?.color ?? undefined);
    routeOverlay.show(routes.map((r) => ({ code: r.code, shortName: r.shortName, stops: r.stops, color: lineColor(r) })));
    routeLegend.replaceChildren(
      ...routes.map((r, i) => {
        const item = document.createElement("div");
        item.className = "legend-item";
        const swatch = document.createElement("span");
        swatch.className = "legend-swatch";
        swatch.style.background = lineColor(r) ?? ROUTE_OVERLAY_COLORS[i % ROUTE_OVERLAY_COLORS.length];
        const label = document.createElement("span");
        label.textContent = `${r.shortName}: ${r.longName}`; // API strings: textContent only
        item.append(swatch, label);

        // Book: one ticket between the searched stops; only if they're on this route in travel direction.
        // A route may list the searched stop under another code, so fall back to same name, then nearest within 400 m.
        const pair = pairs?.get(r.code);
        const onRoute = (code: string) => {
          const exact = r.stops.find((st) => st.code === code);
          if (exact) return exact;
          const wanted = stopByCode.get(code);
          if (!wanted) return undefined;
          const norm = (n: string) => n.toLowerCase().replace(/[^a-z0-9]/g, "");
          const sameName = r.stops.find((st) => norm(st.name) === norm(wanted.nm));
          if (sameName) return sameName;
          const metres = (st: { lat: number; lon: number }) =>
            Math.hypot((st.lat - wanted.lt) * 111_000, (st.lon - wanted.ln) * 108_000);
          const nearest = r.stops.reduce((best, st) => (metres(st) < metres(best) ? st : best));
          return metres(nearest) <= 400 ? nearest : undefined;
        };
        const fromStop = pair && onRoute(pair.from);
        const toStop = pair && onRoute(pair.to);
        const resolved = fromStop && toStop ? { from: fromStop.code, to: toStop.code } : undefined;
        const book = document.createElement("button");
        book.type = "button";
        book.className = "book-route";
        book.textContent = "Book";
        if (mode !== "BUS") {
          // Ticketing (tiers, fare search) is only built and checked for buses.
          book.disabled = true;
          book.title = "Booking is only available for buses here";
        } else if (fromStop && toStop && fromStop.sequenceNum >= toStop.sequenceNum) {
          book.disabled = true;
          book.title = "This route runs the other way between those stops";
        } else {
          book.addEventListener("click", () => {
            showTicketSection(r, resolved);
            ticketEl.scrollIntoView({ block: "nearest" });
            if (resolved) {
              // Stops are known from the search: prefill them and fetch the fare (read-only; paying still needs confirming).
              document.getElementById("ticket-fare")!.click();
            } else {
              ticketStatusEl.textContent = `Booking ${r.shortName}: choose where you get on and off, then press Check fare.`;
            }
          });
        }
        item.append(book);
        if (mode === "BUS") {
          const nearby = document.createElement("button");
          nearby.type = "button";
          nearby.className = "book-route nearby-route-btn";
          nearby.textContent = "Nearby";
          nearby.title = "Show this route's buses and the stop in the Nearby tab";
          nearby.addEventListener("click", () => showRouteInNearby(r.code, r.shortName, pair?.from));
          item.append(nearby);
        }
        return item;
      }),
    );
    const omitted = allCodes.length - codes.length;
    return `${codes.length} route(s) shown${omitted > 0 ? ` (${omitted} more omitted)` : ""}.`;
  }

  // --- point-to-point route search: "what buses go from A to B" --------

  let originStopCode: string | undefined;
  let destinationStopCode: string | undefined;

  const modeSel = document.getElementById("stop-mode") as HTMLSelectElement;
  const originInput = document.getElementById("origin-stop") as HTMLInputElement;
  const destinationInput = document.getElementById("destination-stop") as HTMLInputElement;
  wireStopAutocomplete(
    originInput,
    document.getElementById("origin-suggestions")!,
    stopList,
    (stop: StopMasterEntry) => {
      originStopCode = stop.cd;
      stopSelection.set("origin", stop);
      updateSearchButtons();
    },
    (stop) => stop.vt === modeSel.value,
    { mode: () => modeSel.value, say: (m) => (statusEl.textContent = m) },
  );
  wireStopAutocomplete(
    destinationInput,
    document.getElementById("destination-suggestions")!,
    stopList,
    (stop: StopMasterEntry) => {
      destinationStopCode = stop.cd;
      stopSelection.set("destination", stop);
      updateSearchButtons();
    },
    (stop) => stop.vt === modeSel.value,
    { mode: () => modeSel.value, say: (m) => (statusEl.textContent = m) },
  );

  const routeLegend = document.getElementById("route-legend")!;

  // Grey out the search buttons until they have what they need (the pin
  // search does the same for A/B).
  const loadRouteBtn = document.getElementById("load-route") as HTMLButtonElement;
  const findRoutesBtn = document.getElementById("find-routes") as HTMLButtonElement;
  const routeCodeInput = document.getElementById("route-code") as HTMLInputElement;
  function updateSearchButtons() {
    // Signed out they stay enabled (greyed by CSS) so a click can open login.
    loadRouteBtn.disabled = signedIn && routeCodeInput.value.trim() === "";
    findRoutesBtn.disabled = signedIn && !(originStopCode && destinationStopCode);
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

  // A stop only makes sense in its own mode, so switching modes clears the picks.
  modeSel.addEventListener("change", () => {
    originStopCode = undefined;
    destinationStopCode = undefined;
    originInput.value = "";
    destinationInput.value = "";
    stopSelection.clear();
    updateSearchButtons();
  });

  // Map stop click: first = From, next = To, a third restarts. Ignored while a pin is armed.
  function selectStop(stop: StopMasterEntry) {
    if (pins.isArmed()) return;
    // A stop of another mode starts a new search in that mode.
    const startsNew = !originStopCode || destinationStopCode || stop.vt !== modeSel.value;
    if (startsNew) {
      modeSel.value = stop.vt;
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
      statusEl.textContent = `To: ${stop.nm}. Press "Find routes".`;
    }
  }

  document.getElementById("find-routes")!.addEventListener("click", () =>
    withGeneration(async (myGeneration) => {
      if (!originStopCode || !destinationStopCode) {
        statusEl.textContent = "Choose a start stop and a destination stop from the suggestions first.";
        return;
      }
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

      const mode = modeSel.value as VehicleMode;
      if (mode !== "BUS") {
        // Rail: the app's stop-pair routeServiceability call fails for it, so use its journey search (see SDK).
        const from = stopByCode.get(originStopCode);
        const to = stopByCode.get(destinationStopCode);
        if (!from || !to) return;
        statusEl.textContent = "Looking for trains...";
        const rail = await client.railJourneysBetweenStops(
          mode,
          { code: from.cd, name: from.nm, lat: from.lt, lon: from.ln },
          { code: to.cd, name: to.nm, lat: to.lt, lon: to.ln },
        );
        if (myGeneration !== currentGeneration) return;
        renderJourneys(rail.journeys);
        if (rail.routeCodes.length === 0) {
          statusEl.textContent = "No direct route between those two stops. For a trip across modes, use the two map points below.";
          return;
        }
        const summary = await showRouteCodes(rail.routeCodes, myGeneration, legPairs(rail.busLegs), mode);
        if (summary) statusEl.textContent = summary;
        return;
      }
      statusEl.textContent = "Looking for buses...";
      const result = await client.routesBetweenStops(originStopCode, destinationStopCode);
      if (myGeneration !== currentGeneration) return;

      const direct = result.alternateRouteCodes ?? [];
      if (direct.length > 0) {
        const pair = { from: originStopCode, to: destinationStopCode };
        const summary = await showRouteCodes(direct, myGeneration, new Map(direct.map((c) => [c, pair])), mode);
        if (summary) statusEl.textContent = `${summary} Live tracking isn't shown for point-to-point search yet — pick one bus number above to track it live.`;
        return;
      }

      // No direct route: fall back to the pin search at the stops' coordinates (finds transfers/walks).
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

  // --- pin-based route search (server snaps pins to stops; see STACK.md) ---

  const findPinBtn = document.getElementById("find-pin-routes") as HTMLButtonElement;
  const pins = new PinLayer(map, () => {
    updatePinButton();
    restoreAfterMapTap();
  });
  function updatePinButton() {
    findPinBtn.disabled = signedIn && !(pins.get("start") && pins.get("end"));
  }
  updatePinButton();
  document.getElementById("pick-start")!.addEventListener("click", () => {
    pins.arm("start");
    collapseForMapTap();
  });
  document.getElementById("pick-end")!.addEventListener("click", () => {
    pins.arm("end");
    collapseForMapTap();
  });
  function quitSearch() {
    currentGeneration++; // invalidate any in-flight search/poll
    if (pollHandle) clearTimeout(pollHandle);
    pins.clear();
    routeOverlay.clear();
    routeLegend.innerHTML = "";
      journeyList.replaceChildren();
    liveBuses.clear();
    stops.setStops([]);
    variantLabel.hidden = true;
    trackNearbyBtn.hidden = true;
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

  // --- multi-leg journey booking ---
  // "Book" only prices it; a confirm dialog precedes payment; paid state comes from the backend.

  const journeyList = document.getElementById("journey-list")!;
  const journeyStatusEl = document.getElementById("journey-status")!;
  const journeyQty = document.getElementById("journey-qty") as HTMLInputElement;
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
    // Train (Subway/MRTS) legs need a CRIS UTS SDK token this web client can't produce (see
    // confirmJourney's doc comment) — they're priced here but skipped when booking, not bought.
    if (l.travelMode === "Subway") return `  Train: ${inr(l.estimatedMaxFare)} — not bookable from this site, buy separately`;
    if (isRideLeg(l.travelMode)) return `  ${l.travelMode}: not bookable from this site, book it in the official Chennai One app`;
    const bookable = l.bookingAllowed && !!l.legExtraInfo?.contents.categories?.length;
    return `  ${l.travelMode}: ${bookable ? inr(l.estimatedMaxFare) : "no ticket needed"}`;
  }

  async function bookJourney(journeyId: string, btn: HTMLButtonElement) {
    btn.disabled = true;
    try {
      journeyStatusEl.textContent = "Pricing journey...";
      const j = await client.initiateJourney(journeyId);
      logBooking("initiate", j);
      const bookableLegs = j.legs.filter((l) => l.travelMode !== "Subway" && !isRideLeg(l.travelMode) && l.bookingAllowed && l.legExtraInfo?.contents.categories?.length);
      const hasSubway = j.legs.some((l) => l.travelMode === "Subway");
      const hasRide = j.legs.some((l) => isRideLeg(l.travelMode));
      if (bookableLegs.length === 0) {
        if (hasSubway) trainUnsupportedDialog.showModal();
        else if (hasRide) rideUnsupportedDialog.showModal();
        journeyStatusEl.textContent = hasSubway
          ? "This journey's only ticket is a train (MRTS/suburban) leg, which this site can't book — buy it separately."
          : hasRide
            ? "This journey's only bookable leg is a taxi or auto ride, which this site can't book — use the official Chennai One app."
            : "Nothing in that journey can be booked as a ticket.";
        return;
      }
      journeyStatusEl.textContent = "";
      // Every bookable leg gets the same count, so the tightest cap among them applies (bus 4, metro 5).
      const cap = Math.min(...bookableLegs.map((l) => MAX_TICKETS_BY_MODE[l.travelMode as keyof typeof MAX_TICKETS_BY_MODE] ?? MAX_TICKETS));
      const wanted = Math.floor(Number(journeyQty.value) || 1);
      const quantity = Math.min(cap, Math.max(1, wanted));
      journeyQty.value = String(quantity);
      if (wanted > cap) showToast(`You can book at most ${cap} tickets for this journey.`);
      const perPerson = j.estimatedMinFare.amount === j.estimatedMaxFare.amount ? inr(j.estimatedMaxFare) : `${inr(j.estimatedMinFare)}–${j.estimatedMaxFare.amount}`;
      const total = quantity === 1 ? perPerson : `${perPerson} per person × ${quantity}`;
      if (!confirm(`Book this journey (${quantity} adult${quantity === 1 ? "" : "s"})?\n\n${j.legs.map(legFareLine).join("\n")}\n\nTotal ${total}\n\nYou'll then be sent to the payment page.`)) return;

      // Open synchronously from the click so popup blockers allow it; a link is the fallback.
      const payTab = window.open("about:blank", "_blank");
      let confirmed;
      try {
        confirmed = await client.confirmJourney(j, undefined, quantity);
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

  // Ticketed once a non-Walk, non-Taxi leg leaves "Initial"; paymentStatus alone stays PENDING (captured).
  const isTicketed = (info: InitiatedJourney) =>
    info.legs.some((l) => l.travelMode !== "Walk" && l.travelMode !== "Taxi" && l.bookingStatus.tag !== "Initial");

  const legStateText = (info: InitiatedJourney) =>
    info.legs
      .filter((l) => l.travelMode !== "Walk")
      .map((l) => `${l.travelMode} ${typeof l.bookingStatus.contents === "string" ? l.bookingStatus.contents : l.bookingStatus.tag}`)
      .join(", ");

  // Each tick: paymentStatus (explicit failure), then booking/info (ticketing). Stops when ticketed, non-PENDING, or after ~10 min.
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

  // --- ticket purchase ---
  // Fare check is read-only; buying confirms first, then opens the hosted payment page.

  const ticketEl = document.getElementById("ticket-section")!;
  const fromSel = document.getElementById("ticket-from") as HTMLSelectElement;
  const toSel = document.getElementById("ticket-to") as HTMLSelectElement;
  const MAX_TICKETS = 4; // booking cap per purchase
  const qtyInput = document.getElementById("ticket-qty") as HTMLInputElement;
  qtyInput.max = String(MAX_TICKETS);
  let toastTimer: ReturnType<typeof setTimeout> | undefined;
  function showToast(message: string) {
    let el = document.getElementById("toast");
    if (!el) {
      el = document.createElement("div");
      el.id = "toast";
      el.setAttribute("role", "status");
      document.body.append(el);
    }
    el.textContent = message;
    el.classList.add("show");
    if (toastTimer) clearTimeout(toastTimer);
    toastTimer = setTimeout(() => el!.classList.remove("show"), 3000);
  }
  // Clamp as soon as the number is typed or stepped past the cap, and say why.
  qtyInput.addEventListener("input", () => {
    if (Number(qtyInput.value) > MAX_TICKETS) {
      qtyInput.value = String(MAX_TICKETS);
      showToast(`You can book at most ${MAX_TICKETS} tickets at a time.`);
    }
  });
  const quoteEl = document.getElementById("ticket-quote")!;
  const priceEl = document.getElementById("ticket-price")!;
  const ticketStatusEl = document.getElementById("ticket-status")!;
  const buyBtn = document.getElementById("ticket-buy") as HTMLButtonElement;
  let ticketRoute: RouteDetails | undefined;
  let currentQuote: (FrfsQuote & { total: number; wanted: number }) | undefined;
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
    const quantity = Math.min(MAX_TICKETS, Math.max(1, Math.floor(Number(qtyInput.value) || 1)));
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
      // Search may ignore the tier (only Ordinary seen); quote exactly the chosen one.
      const tierName = tierSel.selectedOptions[0]?.textContent ?? tierSel.value;
      const quote = res.quotes.find((q) => q.serviceTierType === tierSel.value);
      if (!quote) {
        const offered = [...new Set(res.quotes.map((q) => q.serviceTierName))];
        ticketStatusEl.textContent = offered.length
          ? `No ${tierName} fare for that stop pair. Offered instead: ${offered.join(", ")} — pick one of those.`
          : `No ${tierName} fare for that stop pair on this route.`;
        return;
      }
      // The search returns the fare per person whatever quantity was asked; multiply it ourselves.
      const total = Math.round(quote.price * quantity * 100) / 100;
      currentQuote = { ...quote, total, wanted: quantity };
      priceEl.textContent = `${quote.serviceTierName}: ${quantity} × ${quote.categories[0]?.categoryName ?? "ticket"} = ₹${total}`;
      buyBtn.textContent = `Pay ₹${total} and book`;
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
    if (!confirm(`Buy ${quote.wanted} ticket(s) on ${ticketRoute.shortName}\n${from} → ${to}\nTotal ₹${quote.total}?\n\nYou'll then be sent to the payment page.`)) return;
    buyBtn.disabled = true;
    // Open synchronously from the click (popup blockers).
    const payTab = window.open("about:blank", "_blank");
    try {
      const booking = await client.confirmQuote(quote, quote.wanted);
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

  // In-memory only; qrData is a credential, never shown as text.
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

  // --- my tickets --- activation is irreversible, so it's explicit and confirmed; QR payloads are never shown or logged.

  const ticketsActiveEl = document.getElementById("tickets-active")!;
  const ticketsInactiveEl = document.getElementById("tickets-inactive")!;
  const inactiveWrapEl = document.getElementById("tickets-inactive-wrap") as HTMLDetailsElement;
  const viewPlan = document.getElementById("view-plan")!;
  const viewTickets = document.getElementById("view-tickets")!;
  const tabPlan = document.getElementById("tab-plan")!;
  const tabTickets = document.getElementById("tab-tickets")!;
  const ticketsBadge = document.getElementById("tickets-badge")!;
  let lastTicketsRefresh = 0;

  const viewNearby = document.getElementById("view-nearby")!;
  const tabNearby = document.getElementById("tab-nearby")!;
  type Tab = "plan" | "nearby" | "tickets";
  let currentTab: Tab = "plan";

  function showTab(tab: Tab) {
    currentTab = tab;
    viewPlan.hidden = tab !== "plan";
    viewNearby.hidden = tab !== "nearby";
    viewTickets.hidden = tab !== "tickets";
    tabPlan.setAttribute("aria-selected", String(tab === "plan"));
    tabNearby.setAttribute("aria-selected", String(tab === "nearby"));
    tabTickets.setAttribute("aria-selected", String(tab === "tickets"));
    panelEl.scrollTop = 0;
    (tab === "plan" ? viewPlan : tab === "nearby" ? viewNearby : viewTickets).scrollTop = 0;
    // Skip if loaded in the last 30s.
    if (tab === "tickets" && Date.now() - lastTicketsRefresh > 30_000) void refreshMyTickets();
    if (tab === "nearby") startNearby();
    else stopNearby();
  }
  // Right after a purchase: force a fresh load.
  function openTicketsTab() {
    lastTicketsRefresh = 0;
    revealResults(); // phones: bring the menus back over a full-screen map
    showTab("tickets");
  }
  tabPlan.addEventListener("click", () => {
    revealResults();
    showTab("plan");
  });
  tabNearby.addEventListener("click", () => {
    revealResults();
    showTab("nearby");
  });
  tabTickets.addEventListener("click", () => {
    revealResults();
    showTab("tickets");
  });

  // --- nearby: buses heading to stops within 500 m, plus stops the rider picks ---
  // One stop-routes call per stop (the closest few only), refreshed while the tab is open and visible.

  const NEARBY_REFRESH_MS = 30_000;
  const nearbyStatusEl = document.getElementById("nearby-status")!;
  const nearbyListEl = document.getElementById("nearby-list")!;
  const nearbyRefreshBtn = document.getElementById("nearby-refresh") as HTMLButtonElement;
  let nearbyTimer: ReturnType<typeof setInterval> | undefined;
  let nearbyAt: { lat: number; lon: number } | undefined;
  let nearbyBusy = false;
  let nearbyBackoffUntil = 0;
  type NearbyResultRow = { near: NearbyStop; arrivals: Arrival[] | null; scheduled: Scheduled[] };
  let lastResults: NearbyResultRow[] = [];
  const nearbyDestSel = document.getElementById("nearby-dest") as HTMLSelectElement;
  const nearbyDestLabel = document.getElementById("nearby-dest-label")!;
  const destOf = (code: string) => destinationOf(routeNameOf(code));

  /** The destinations present in the loaded buses, for the "Going to" choices. */
  function refreshDestinations() {
    const dests = new Set<string>();
    for (const r of lastResults) {
      for (const a of r.arrivals ?? []) if (a.destination) dests.add(a.destination);
      for (const sc of r.scheduled) if (sc.destination) dests.add(sc.destination);
    }
    const keep = nearbyDestSel.value;
    nearbyDestSel.replaceChildren(new Option("Any destination", ""));
    for (const d of [...dests].sort((a, b) => a.localeCompare(b))) nearbyDestSel.append(new Option(d, d)); // route names: Option sets text only
    nearbyDestSel.value = dests.has(keep) ? keep : "";
    nearbyDestLabel.hidden = dests.size === 0;
  }

  // Set from a route search: Nearby then shows only this route's buses (at the stops it serves).
  let nearbyRoute: { code: string; label: string } | null = null;
  const nearbyRouteBar = document.getElementById("nearby-route-filter")!;
  function paintNearbyRoute() {
    nearbyRouteBar.hidden = nearbyRoute === null;
    document.getElementById("nearby-route-text")!.textContent = nearbyRoute ? `Only route ${nearbyRoute.label}` : "";
  }
  document.getElementById("nearby-route-clear")!.addEventListener("click", () => {
    nearbyRoute = null;
    paintNearbyRoute();
    showNearby();
  });

  /** Applies the route and "Going to" filters to what was loaded; stops stay listed, with fewer (or no) buses. */
  function filteredResults(): NearbyResultRow[] {
    const dest = nearbyDestSel.value;
    const route = nearbyRoute?.code;
    if (!dest && !route) return lastResults;
    const keep = (x: { destination: string | null; routeCode: string }) => (!dest || x.destination === dest) && (!route || x.routeCode === route);
    return lastResults.map((r) => ({ near: r.near, arrivals: r.arrivals && r.arrivals.filter(keep), scheduled: r.scheduled.filter(keep) }));
  }

  /**
   * From a route search: switch to Nearby showing only this route. When the search began at a known stop,
   * that stop is watched too (if there's room), so its buses show even if you're not beside it.
   */
  function showRouteInNearby(code: string, label: string, fromStopCode?: string) {
    nearbyRoute = { code, label };
    nearbyDestSel.value = "";
    paintNearbyRoute();
    const from = fromStopCode ? stopByCode.get(fromStopCode) : undefined;
    if (from && from.vt === "BUS" && !pickedStops.some((s) => s.cd === from.cd)) {
      if (pickedStops.length < MAX_PICKED_STOPS) {
        pickedStops = [...pickedStops, from];
        savePickedStops(pickedStops);
      } else {
        nearbySay(`Not watching ${from.nm}: you already watch ${MAX_PICKED_STOPS} stops.`);
      }
    }
    nearbyBackoffUntil = 0;
    revealResults();
    showTab("nearby");
    if (lastResults.length > 0) showNearby(); // show what we have now; the tab then refreshes it
  }

  let nearbyLimited = false;
  let nearbyUpdated = "";
  function nearbySummary(rows: NearbyResultRow[]): string {
    if (nearbyLimited) return "Rate limited by the server; some stops are missing. Retrying in a minute.";
    const count = rows.reduce((n, r) => n + (r.arrivals?.length ?? 0), 0);
    const where = nearbyAt ? ` (within ${NEARBY_RADIUS_M} m of you, or picked)` : "";
    const dest = (nearbyRoute ? ` on route ${nearbyRoute.label}` : "") + (nearbyDestSel.value ? ` going to ${nearbyDestSel.value}` : "");
    return `${count} bus${count === 1 ? "" : "es"}${dest} heading to ${rows.length} stop${rows.length === 1 ? "" : "s"}${where}. Updated ${nearbyUpdated}.`;
  }

  function showNearby() {
    refreshDestinations();
    renderNearby(filteredResults());
    nearbySay(nearbySummary(filteredResults()));
  }
  nearbyDestSel.addEventListener("change", () => {
    renderNearby(filteredResults());
    nearbySay(nearbySummary(filteredResults()));
  });
  let pickedStops = loadPickedStops(stopList);
  const nearbyStopInput = document.getElementById("nearby-stop-input") as HTMLInputElement;
  wireStopAutocomplete(
    nearbyStopInput,
    document.getElementById("nearby-stop-suggestions")!,
    stopList,
    (stop: StopMasterEntry) => {
      nearbyStopInput.value = "";
      if (pickedStops.some((s) => s.cd === stop.cd)) return nearbySay("That stop is already on the list.");
      if (pickedStops.length >= MAX_PICKED_STOPS) return nearbySay(`You can watch up to ${MAX_PICKED_STOPS} stops. Remove one first.`);
      pickedStops = [...pickedStops, stop];
      savePickedStops(pickedStops);
      nearbyBackoffUntil = 0; // an explicit action; don't make it wait out an earlier 429
      void loadNearby();
    },
    (stop) => stop.vt === "BUS",
  );

  function nearbySay(text: string) {
    nearbyStatusEl.textContent = text;
  }

  function renderNearby(results: { near: NearbyStop; arrivals: Arrival[] | null; scheduled: Scheduled[] }[]) {
    nearbyListEl.replaceChildren(
      ...results.map(({ near, arrivals, scheduled }) => {
        const box = document.createElement("div");
        box.className = "nearby-stop";
        const head = document.createElement("div");
        head.className = "nearby-stop-head";
        const name = document.createElement("strong");
        name.textContent = near.stop.pf ? `${near.stop.nm} — ${near.stop.pf}` : near.stop.nm; // stop data: textContent only
        const dist = document.createElement("span");
        dist.className = "hint";
        dist.textContent = near.distanceM === null ? "" : formatDistance(near.distanceM);
        head.append(name, dist);
        if (near.picked) {
          const remove = document.createElement("button");
          remove.type = "button";
          remove.className = "nearby-remove";
          remove.textContent = "Remove";
          remove.setAttribute("aria-label", `Stop watching ${near.stop.nm}`);
          remove.addEventListener("click", () => {
            pickedStops = pickedStops.filter((s) => s.cd !== near.stop.cd);
            savePickedStops(pickedStops);
            void loadNearby();
          });
          head.append(remove);
        }
        box.append(head);
        if (arrivals === null) {
          const d = document.createElement("div");
          d.className = "hint";
          d.textContent = "Couldn't load this stop.";
          box.append(d);
        } else if (arrivals.length === 0) {
          const d = document.createElement("div");
          d.className = "hint";
          d.textContent = nearbyDestSel.value || nearbyRoute ? "No matching live buses right now." : "No live buses heading here right now.";
          box.append(d);
        }
        if (arrivals !== null && arrivals.length > 0) {
          for (const a of arrivals.slice(0, 6)) {
            const row = document.createElement("div");
            row.className = "nearby-row";
            const route = document.createElement("span");
            route.className = "nearby-route";
            route.textContent = a.shortName;
            const info = document.createElement("span");
            info.className = "nearby-info";
            info.textContent = [a.destination ? `to ${a.destination}` : null, a.vehicleNumber, a.tier].filter(Boolean).join(" · ");
            const eta = document.createElement("span");
            eta.className = "nearby-eta";
            eta.textContent = formatEta(a.etaSeconds);
            row.append(route, info, eta);
            box.append(row);
          }
        }
        if (scheduled.length > 0) {
          const sub = document.createElement("div");
          sub.className = "nearby-sub";
          sub.textContent = "Scheduled";
          box.append(sub);
          for (const sc of scheduled.slice(0, 4)) {
            const row = document.createElement("div");
            row.className = "nearby-row";
            const route = document.createElement("span");
            route.className = "nearby-route";
            route.textContent = sc.shortName;
            const info = document.createElement("span");
            info.className = "nearby-info";
            info.textContent = [sc.destination ? `to ${sc.destination}` : null, sc.tier].filter(Boolean).join(" · ");
            const when = document.createElement("span");
            when.className = "nearby-eta";
            const clock = new Date(sc.atMs).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
            when.textContent = `${clock} · ${formatEta(Math.max(0, (sc.atMs - Date.now()) / 1000))}`;
            row.append(route, info, when);
            box.append(row);
          }
        }
        return box;
      }),
    );
  }

  async function loadNearby() {
    if (nearbyBusy || !signedIn) return;
    if (Date.now() < nearbyBackoffUntil) return;
    const near = stopsToQuery(stopList, nearbyAt, pickedStops);
    if (near.length === 0) {
      nearbyListEl.replaceChildren();
      if (nearbyAt) nearbySay(`No bus stops within ${NEARBY_RADIUS_M} m of you. Add a stop above to watch it.`);
      return;
    }
    nearbyBusy = true;
    nearbyRefreshBtn.disabled = true;
    try {
      let authFailed = false;
      let limited = false;
      const results = await Promise.all(
        near.map(async (n) => {
          try {
            const routes = await client.stopRoutes(n.stop.cd);
            return { near: n, arrivals: arrivalsFrom(routes, destOf), scheduled: scheduledFrom(routes, Date.now(), destOf) };
          } catch (err) {
            if (err instanceof ApiError && err.status === 429) limited = true;
            else if (handleIfAuthError(err)) authFailed = true;
            return { near: n, arrivals: null, scheduled: [] as Scheduled[] };
          }
        }),
      );
      if (authFailed) return;
      lastResults = results;
      nearbyLimited = limited;
      nearbyUpdated = new Date().toLocaleTimeString([], { hour: "2-digit", minute: "2-digit", second: "2-digit" });
      if (limited) nearbyBackoffUntil = Date.now() + 60_000;
      showNearby();
    } finally {
      nearbyBusy = false;
      nearbyRefreshBtn.disabled = false;
    }
  }

  /** One browser location fix (the permission prompt appears here), then load. */
  function locateNearby() {
    if (!("geolocation" in navigator)) {
      void loadNearby();
      return nearbySay("This browser can't share your location.");
    }
    nearbySay("Finding your location…");
    navigator.geolocation.getCurrentPosition(
      (pos) => {
        nearbyAt = { lat: pos.coords.latitude, lon: pos.coords.longitude };
        void loadNearby();
      },
      (err) => {
        void loadNearby(); // picked stops don't need a location
        nearbySay(
          err.code === err.PERMISSION_DENIED
            ? "Location is blocked for this site. Allow it in your browser's site settings to see nearby buses."
            : "Couldn't work out where you are. Check that location is turned on for your device.",
        );
      },
      { enableHighAccuracy: true, maximumAge: 15_000, timeout: 20_000 },
    );
  }

  function startNearby() {
    if (nearbyTimer) clearInterval(nearbyTimer);
    nearbyTimer = setInterval(() => {
      if (!document.hidden) void loadNearby();
    }, NEARBY_REFRESH_MS);
    if (nearbyAt) void loadNearby();
    else locateNearby();
  }
  function stopNearby() {
    if (nearbyTimer) clearInterval(nearbyTimer);
    nearbyTimer = undefined;
  }
  // Refresh re-reads the position too: the rider may have walked on.
  nearbyRefreshBtn.addEventListener("click", locateNearby);

  // One block per bus leg (each has its own ticket and activation).
  function legBlock(journey: BookedJourney, leg: BookedLeg, expired: boolean): HTMLElement | null {
    const info = leg.legExtraInfo?.contents;
    if (leg.travelMode !== "Bus" || !info?.routeCode) return null;
    const state = typeof leg.bookingStatus.contents === "string" ? leg.bookingStatus.contents : "";
    // A leg is usable only within its own validity window.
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
    // An activated ticket knows its bus: offer to follow just that one on the map.
    const fleet = info.fleetNo;
    if (leg.bookingStatus.tag === "Feedback" && fleet && !legExpired) {
      const label = document.createElement("label");
      label.className = "check track-bus";
      const box = document.createElement("input");
      box.type = "checkbox";
      box.checked = liveBuses.trackedOnly === fleet;
      label.append(box, document.createTextNode(`Track bus ${fleet} on the map`));
      box.addEventListener("change", () => {
        if (!box.checked) {
          liveBuses.setOnly(null);
          return;
        }
        trackedFocused = false;
        liveBuses.setOnly(fleet);
        void withGeneration((gen) => loadRoute(info.routeCode, gen));
        revealMap(); // the bus is on the map, so show it
      });
      // Keep every tracking checkbox in step with the popup's button.
      const sync = liveBuses.onOnlyChange;
      liveBuses.onOnlyChange = (o) => {
        sync(o);
        if (label.isConnected) box.checked = o === fleet;
      };
      block.appendChild(label);
    }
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
        // One call per click; routeServiceability is rate limited.
        const res = await client.routeServiceability(info.routeCode);
        const vehicles = res.legs.flatMap((l) => l.routeWithLiveVehicles).flatMap((r) => r.liveVehicles);
        if (vehicles.length === 0) {
          busList.textContent = "No live buses on this route right now.";
          return;
        }
        // Matching tier first; others shown since accepted tiers can be wider (ORDINARY also accepts NON AC).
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

  /** Active = not expired, with a bus leg still in its validity window (activated or not). */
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

    // QR = the whole unifiedQR JSON (see STACK.md), one per journey; canvas only, active tickets only.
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
      // Active: needs-activation first, then soonest expiry. Past: most recent first.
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

  onAuthChange = () => {
    updateSearchButtons();
    updatePinButton();
  };
  onAuthChange();
  onSignedIn = async () => {
    statusEl.textContent = "Loading route data...";
    try {
      const master = await loadRouteMaster(client);
      lookupRoute = master.lookup;
      routeNameOf = master.nameOf;
      statusEl.textContent = "";
    } catch (err) {
      if (!handleIfAuthError(err)) statusEl.textContent = `Failed to load route data: ${err instanceof Error ? err.message : String(err)}`;
    }
    void refreshMyTickets(); // also fills the tab badge
  };
  if (signedIn) await onSignedIn();

  // Poll until the booking leaves PAYMENT_PENDING (~10 min cap, 5s cadence, backs off if rate limited).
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
    trackedRoute = { code: routeCode, label: route.shortName };
    trackNearbyBtn.hidden = false;
    showTicketSection(route);
    startPolling(route, routeCode, myGeneration);
  }

  function startPolling(route: RouteDetails, routeCode: string, myGeneration: number) {
    if (pollHandle) clearTimeout(pollHandle);
    liveBuses.clear(); // drop the previous route's markers immediately, don't wait for the next poll
    const poll = async () => {
      try {
        // One routeServiceability call returns all live vehicles on the selected variant (see STACK.md).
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
            tier: v.serviceTierName ?? v.serviceTierType,
            availableSeats: v.availableSeats,
            occupiedSeats: v.occupiedSeats,
            startsLater: v.isUpcomingTrip,
            updatedAt: v.locationUTCTimestamp,
            next: [...(v.eta ?? [])]
              .sort((a, b) => a.eta_seconds - b.eta_seconds)
              .slice(0, 3)
              .map((e) => ({ name: e.stop_name || e.stop_id, minutes: Math.round(e.eta_seconds / 60) })),
          }));
        const firstFix = liveBuses.trackedOnly !== null && !trackedFocused && vehicles.some((v) => v.vehicleNumber === liveBuses.trackedOnly);
        liveBuses.update(vehicles);
        if (firstFix) {
          trackedFocused = true;
          liveBuses.focus(liveBuses.trackedOnly!);
        }
        statusEl.textContent = `${route.shortName}: ${vehicles.length} live bus(es) on this route.`;
      } catch (err) {
        if (myGeneration !== currentGeneration) return;
        if (handleIfAuthError(err)) return; // stop polling, we're logged out
        const message = err instanceof Error ? err.message : String(err);
        const retryAfterSec = parseRetryAfterSeconds(message);
        if (retryAfterSec) {
          // Rate limited: wait out the window it gave us.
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
