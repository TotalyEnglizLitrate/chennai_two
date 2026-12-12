# Tech stack: preliminary web client, and the native app after it

Context: the RN app itself feels slow, and specifically the live bus-tracking
map screen was clunky. The goal here is a quick, honest way to find out how
much of that is React Native's bridge/re-render overhead vs. the backend's
own latency, before committing to a native rewrite.

## Why a plain website first

A website needs no app-store packaging, no device/emulator loop, and isolates
the one variable that actually matters for this test: is the UI layer (RN's
JS↔native bridge, its re-render model) the bottleneck, or is it the network
round-trips to `api.moving.tech` themselves? If the web app's map is still
janky, the backend/API shape is the real constraint and a native rewrite
won't fix it by itself.

**Stack**: Vite + TypeScript, no UI framework for this prototype (the
tracking screen is a handful of DOM nodes and a map — React/Solid/Svelte
would all be fine, but none of them are the bottleneck being tested, so
leaving one out keeps the comparison cleaner). If the prototype grows past a
single screen, reach for whichever of those you already know; it won't
change the finding.

**Map**: OpenStreetMap tiles via Leaflet (`web/src/map.ts`) — no API key, no
Google Cloud setup, so there's zero friction to actually running this.
This is a deliberate *departure* from the original app, which uses
`react-native-maps` on top of the Google Maps SDK (confirmed via the
`com.google.android.geo.API_KEY` entry in the APK's manifest) — the
"keep the map the same" requirement applies to the eventual native app, not
necessarily to this quick prototype. Swapping the tile/map provider later is
a small, isolated change (everything else — stop/vehicle data, polling,
marker-reuse logic — is provider-agnostic), so this doesn't lock in anything.

**The one thing actually worth measuring**: `web/src/map.ts`'s
`LiveBusLayer` keeps one marker per vehicle and moves it (`marker.setLatLng`)
on each poll instead of clearing and recreating markers. If the original
app's clunkiness turns out to be literally this — thrashing marker objects on
every location update — that's a one-line fix, not a rewrite.

## What this prototype already found out: the backend is reachable, the request shapes weren't

`api.moving.tech` has never had a browser client, but it turns out it's not
doing anything browser-hostile: no CORS issue beyond the expected missing
header (worked around by `web/vite.config.ts`'s dev proxy), and no
`x-package`/`x-device` allowlist rejection either — requests with made-up
values for those got normal, specific validation errors back, not a blanket
403. The actual bugs found while making login work were in the SDK's request
shapes, not the backend's tolerance for a non-RN client: `/auth` requires a
`merchantId` field (`"ANNA_APP"`) that wasn't in the original capture's
inferred-optional type, and `/auth/{authId}/verify` requires a `deviceToken`
(just a per-install UUID despite the name, not a real push token) that was
also wrongly typed as optional. Both are now required in `sdk/src/types.ts`
and generated/persisted correctly in `web/src/main.ts`.

**Live bus tracking by route: use `routeServiceability`, not `nearbyDrivers`.**
Earlier iterations of this prototype used `nearbyDrivers` (an area-radius
scan around a point) to approximate "live buses on route X" — first one
circle around the route's start point (missed anything further along),
then several non-overlapping circles spread along the route. Both were
workarounds for not knowing the right endpoint existed, and the fan-out
version tripped the backend's burst rate limit. Driving the real app's own
"search by bus route number" screen and inspecting the capture found
`POST /multimodal/routeServiceability` — body
`{"routeCodes":[{"legOrder":0,"routeCodes":["205"]}]}` is sufficient — which
returns **every live vehicle currently on that route** directly, each with
`position`, `bearing`, and a full per-stop `eta` array, in one targeted
call. No scanning, no rate-limit risk. `sdk/src/client.ts`'s
`routeServiceability()` and `web/src/main.ts`'s polling now use this
instead; `web/src/geo.ts`'s sampling code was deleted as a result.

**Bus-number lookup: use the static route master snapshot, not a live
scan.** Some bus numbers (e.g. "515B", "515M") never resolved while others
("7H", "21G", "570ET") worked fine — not a bug, but a symptom of the
previous approach (`resolveRouteCodeByShortName`, scanning live
`nearbyDrivers` data for a matching vehicle): those routes are real, just
without a live vehicle near the fixed test point at the time. The actual
fix: `GET /assetManifest?assetTypes=["PUBLIC_TRANSPORT_DATA"]` points to a
static JSON snapshot (hosted on `ny.assets.juspay.in`, not
`api.moving.tech`, versioned by `sha256`/`publishedAt`) containing the
app's **entire offline route master list** — every bus number mapped to
every route code for it (one per direction/variant; a single number like
"7H" legitimately has several). No live-presence dependency at all.
`web/src/transitData.ts` fetches and caches it (~2.7MB, through
`web/vite.config.ts`'s `/transit-assets` proxy — that CDN has no CORS
headers either); `sdk/src/client.ts`'s `assetManifest()` wraps the one
api.moving.tech call needed to find its current URL.

**A bus number can mean several genuinely different routes — don't guess,
let the user pick.** Stops shown for some bus numbers didn't match the
route being asked for (e.g. "570ET", "19"), while others ("21G", "570",
"515") looked fine. Checked the route master snapshot directly: a bus
number isn't always just a forward/reverse pair of one path — "19" alone
covers **9 distinct endpoint-pairs** (Thiruporur, Kannagi Nagar, Thyagaraya
Nagar, Perumbakkam, Adyar, Kelambakkam, M.G.R.Koyambedu, in various
combinations). Picking the first match (array order, effectively arbitrary)
would silently show the wrong physical route whenever the variants aren't
just direction-reversals of each other. Fixed by showing a "Direction /
branch" picker (`web/index.html`'s `#route-variant` select) whenever a bus
number has more than one match, labeled with each variant's long name;
`web/src/main.ts` loads the first by default but switches cleanly (same
generation-guarding as a route switch) when another is picked. Live
tracking now follows only the one currently-shown variant, not a merge
across all of them — merging would mix vehicles from physically different
paths.

**`/auth` rate limit escalates**: the first violation (retriggering it on
every page reload while testing login) got a **600s (10 min)** cooldown; a
further attempt during/soon after that escalated it to **10 hours**. Treat
it as a backoff that gets much worse on repeat offense, not a flat window —
don't retry `/auth` to "test if it's cleared yet." `web/src/main.ts` now
caches the verified token in `localStorage` specifically to avoid re-hitting
`/auth` on reload; see `cacheToken`/`clearCachedToken` there.

## When/if this becomes a native app

You were clear you want a true native app later, not a WebView wrapper
(Capacitor/Tauri/etc. would just reintroduce a bridge, the same category of
overhead RN already has). The plan for that:

- **`openapi.json`** stays the single source of truth for the API contract.
- **Android**: Kotlin + Jetpack Compose, with Google's **Maps Compose**
  library (`com.google.maps.android:maps-compose`) — the native Maps SDK,
  same provider as above, no WebView involved.
- **iOS**: Swift + SwiftUI, with either the Google Maps iOS SDK (same
  provider, consistent across platforms) or Apple's native MapKit.
- Each platform's API client is **generated from `openapi.json`** (e.g. via
  `openapi-generator`'s Kotlin and Swift5 targets) rather than hand-ported
  from the TypeScript SDK — nothing JS ships inside either native app. The
  TypeScript SDK in `sdk/` is for the web prototype only; once the captured
  schemas stabilize, regenerating the web client from the same spec (instead
  of hand-maintaining it) would remove the last manual-sync step between all
  three clients.

## Point-to-point route search

The route master snapshot's `ss` array (8200+ entries) is every bus stop
city-wide — `{cd, nm, lt, ln, ad, pf, psc, vt}` (stop code, name, lat/lon,
sub-area, "Towards X" platform note, parent-stop code, vehicle type). It's
in the same snapshot already fetched for bus-number lookup, so
`loadRouteMaster()` now caches and returns it alongside `lookup()`.

**Logged-out map.** `/assetManifest` needs a valid token (a bogus one gets
`INVALID_TOKEN`), but the snapshot file it points to is fetchable without
auth. So the site ships the bus stops as `web/public/stops.json`
(`scripts/build_stops.py <snapshot-url-or-file>` regenerates it; the URL is
in the manifest) and the landing page draws them with no login. Bus-number
lookup still comes from the live route master after login.

`POST /multimodal/routeServiceability` — the same endpoint used for live
tracking — also answers a completely different question when called with
`{sourceStopCode, destinationStopCode, allowClusteredStops: true}` and no
`routeCodes` at all: it returns `alternateRouteCodes`, every route code the
backend itself knows connects those two stops. This is a much better
"point to point" search than anything we could compute client-side from
the stop/route data alone (it accounts for clustering, walking links
between nearby stops, etc., that aren't visible in the static snapshot).

The web UI's "Find routes between two stops" section: two stop-name
inputs with a client-side filtered autocomplete (`web/src/stopSearch.ts`
— a native `<datalist>` isn't usable at this stop count), a "Find routes"
button that calls `routesBetweenStops()`, then fetches `frfsRoute()` for
each candidate code (capped at `MAX_OVERLAY_ROUTES` = the color palette
length, so one search can't fire dozens of calls or draw an illegible
map) and draws all of them at once via `map.ts`'s new
`RouteOverlayLayer` — one polyline + colored stop dots per route, with a
matching color legend. Deliberately **static only**: it does not also
live-poll every candidate route (that could mean 10 parallel
`routeServiceability` calls per 5s tick, which is exactly the kind of
fan-out that triggered the earlier `nearbyDrivers` rate-limit problem) —
live tracking is still a separate, single-route action via the bus-number
box above.

## Running it

    nix develop .#web
    cd sdk && npm install && npm run build
    cd ../web && npm install
    npm run dev

Log in with a real phone number (same OTP flow as the app, same account).

### Pin-based start/stop search (how the app does it)

The captured traffic shows the app does **not** snap pins to stops on the
client. For each dropped pin it calls `POST /maps/getPlaceName`
(`{getBy:{tag:"ByLatLong",contents:{lat,lon}}}`) to get an address, then sends
both pins (GPS + address) to `POST /multimodalSearch`. The backend snaps to
stops itself and returns `journeys[]`, each a list of `journeyLegs` (Walk,
Bus, Metro, ...). Bus legs carry `routeCode`, `fromStationCode` /
`toStationCode`, and `alternateRouteIds` (+ parallel `alternateShortNames`)
for other routes serving the same stops.

SDK: `ChennaiOneClient.routesBetweenPins(start, end)` does this and returns
`{journeys, busLegs, routeCodes}`; `placeName()` and `multimodalSearch()` are
the raw calls. Caveats: each search creates server-side journeys
(`journeyId`/`searchId`); it has not been run live (needs a logged-in token),
so the minimal address fields built from `getPlaceName` are a best guess from
the captured request shape — if the backend rejects them, pass full
`addresses` to `routesBetweenPins`.

### Ticket buying (single bus ticket)

From captured traffic: `POST /frfs/search` (from/to stop code + routeCode +
quantity + serviceTier → `quotes[]` with `quoteId`/price) →
`POST /frfs/quote/v2/{quoteId}/confirm` (creates the booking in
`PAYMENT_PENDING` and returns `payment.paymentOrder.payment_links.web`, a
hosted Juspay payment page) → pay there → `GET /frfs/booking/{id}/status`.

SDK: `frfsSearch()`, `confirmQuote()`, `frfsBookingStatus()`. Web: a "Buy a
ticket" section appears when one route is loaded (stop pair + quantity →
"Get fare" → explicit confirm dialog → payment tab → status polling).

Confirmed by one real purchase: `PAYMENT_PENDING` -> `CONFIRMED` (payment
`SUCCESS`), with `tickets[]` of `{ticketNumber, status: "ACTIVE", description,
qrData, validTill (~3h), scannedByVehicleNumber, ...}`. `qrData` is a
comma-separated signed string the app turns into a QR — a credential; the web
debug logger redacts it. Unknown: cancel/refund/expiry states, how/whether
this flow uses vehicle-number activation (`scannedByVehicleNumber` is null
until scanned). The
spec has an `isMockPayment` query flag on confirm; it is intentionally not
exposed. Multimodal (multi-leg) journey booking
(`/multimodal/{id}/initiate` + `/confirm`) and passes are not implemented.

### Viewing and activating tickets

`GET /rideBooking/listV2?limit=N&isPaymentSuccess=true&bookingRequestType="JourneyRequest"`
lists booked journeys; a single bus ticket is a one-leg `isSingleMode`
journey (leg `bookingStatus` `FRFSTicket/ACTIVE` before activation,
`Feedback/FEEDBACK_PENDING` after). Activation is
`setOnboardedVehicleDetails` with `{vehicleNumber}` at
`/multimodal/{journeyId}/order/0/subleg/1/...`. Sub-legs most likely index
the transfer pieces of a multi-mode journey (so `1` = the only one here);
only single-mode journeys have been seen. Unconfirmed: paging params beyond
the first page, and multi-leg activation.

Confirmed live: activating a one-bus journey returns the updated journey with
`result: "Success"` and `journeyStatus: "INPROGRESS"`. Rejected with 400
`VEHICLE_SERVICE_TIER_UNSERVICEABLE` when the vehicle's tier isn't in the
ticket's accepted set (e.g. Executive bus, Ordinary ticket).

The ticket QR: every journey (before and after activation; in booking/info,
listV2, and the activation response) carries `unifiedQR`, a JSON object
`{type, version, txnId, createdAt, CMRL: [], CRIS: [], MTC: [{bookingId,
isRoundTrip, ticketData: [<per-ticket qrData string>]}]}`. The app most
likely renders that whole JSON as the QR (per the owner's recollection; not
verified on a scanner). `unifiedQRV2` has only been null. It is a credential
and the debug logger redacts it.

### Multi-leg journey booking (multimodal)

From captured traffic: `POST /multimodalSearch` -> `journeys[]` ->
`POST /multimodal/{journeyId}/initiate` (empty body; returns per-leg fares and
`legExtraInfo.contents.categories[]`) -> `POST /multimodal/{journeyId}/confirm`
with one `journeyConfirmReqElements` entry per leg (`journeyLegOrder`,
`skipBooking: false`, `categorySelectionReq: [{quoteCategoryId, quantity: 1}]`
for bookable legs, `[]` for Walk) -> a single `orderSdkPayload` payment order
for the whole trip (hosted page in `payment_links.web`) ->
`GET /multimodal/{journeyId}/booking/paymentStatus` (`paymentOrder.status`).

SDK: `initiateJourney()`, `confirmJourney()`, `journeyPaymentStatus()`
(`bookingInfo()` already existed). Web: pin-search and transfer-fallback
results list journeys with a "Book journey" button (prices via initiate,
per-leg confirm dialog, then confirm + payment tab + status polling).

Unconfirmed: only `PENDING` was ever captured, so paid payment-status values,
the resulting leg/ticket states and how Metro (CMRL) tickets look afterwards
are unknown (the UI prints whatever the backend returns). Quantity is fixed at
1 adult. Paid multi-leg journeys are not shown in "My tickets" (that view
only lists single-mode bus journeys). `skipBooking` is always false; its
meaning is a guess.

### Multi-leg activation (verified: order = leg order, sub-leg 1)

Captured two-bus booking: legs are `Walk(0) Bus(1) Walk(2) Bus(3) Walk(4)` —
Walk legs consume leg numbers, each bus leg has its own `FRFSTicket/ACTIVE`
ticket and booking id, and `confirm` carried a category selection only for
legs 1 and 3. Each bus is activated separately.

**Verified live:** `POST /multimodal/{journeyId}/order/{legOrder}/subleg/1/setOnboardedVehicleDetails`
`{vehicleNumber}` activated leg 1 and then leg 3 of that journey (each moved
`FRFSTicket/ACTIVE` -> `Feedback/FEEDBACK_PENDING`, the other leg unchanged),
both with sub-leg `1`; the single-bus journey earlier used order 0, sub-leg 1.
So `order` is the leg's own order and sub-leg was a constant 1 in every case
seen. The real app sent the same two URLs (`order/1/subleg/1`, then
`order/3/subleg/1`) when the tickets were activated again by hand, so the form
is confirmed from the app's own traffic. What a different sub-leg value would
mean is still unknown. The vehicle was only checked against the leg's
route/service tier — any live vehicle on that route of a matching tier was
accepted (no on-board/location check was hit).

**Activation is irreversible.** After it the booking's ticket is
`ticket.status = USED` (via `GET /frfs/booking/{id}/status`), the leg is
`Feedback/FEEDBACK_PENDING` (the "waiting for ride feedback" state, not a
success flag), the vehicle is recorded as the leg's `fleetNo`, and tracking
turns `Ongoing`. The app repeating the same call afterwards also returned
`Success`, but that is idempotence, not a way to undo it. Never-activated
tickets stay `ACTIVE`, then become `EXPIRED`. Caution learned the hard way: a
`result: "Success"` reply and the leg flipping to FEEDBACK_PENDING were not
enough to know the app would show the ticket as activated — one API-made
activation of this kind still showed as unactivated in the app (cause
unknown: stale app screen or client-side state). Prefer activating in the
real app, or confirm in it, rather than trusting the API reply alone.

The journey's `unifiedQR` (the ticket QR) changes on activation — always
render it from a fresh `listJourneys`/`booking/info`, never one captured
before activation.

SDK `activateLeg(journeyId, legOrder, vehicleNumber, subLegOrder = 1)`; the
web "My tickets" card shows one block per bus leg (own live-bus lookup,
vehicle box, Activate).

Also noted: right after paying, `paymentStatus` still returned `PENDING`
(twice) while `booking/info` already showed the tickets `ACTIVE`, so polling
only `paymentStatus` may never see it change; the web poller should also
check `booking/info`.
