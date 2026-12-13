# Stack and findings

Vite + TypeScript, no UI framework. The map is Leaflet with OpenFreeMap vector tiles (MapLibre GL via maplibre-gl-leaflet; OpenStreetMap data)
(no API key). `LiveBusLayer` keeps one marker per vehicle and moves it on each
poll instead of recreating markers. `sdk/` is the typed client, `web/` the UI.

## Backend findings

**Reachable from a non-RN client.** The only browser obstacle is the missing
CORS headers (see `deploy/`). There is no `x-package` / `x-device`
allowlist: made-up values got normal validation errors. The real bugs were in
the request shapes: `/auth` requires `merchantId` (`"ANNA_APP"`) and
`/auth/{authId}/verify` requires `deviceToken` (a per-install UUID despite the
name, not a push token). Both are required in `sdk/src/types.ts`.

**Live buses on a route: `routeServiceability`, not `nearbyDrivers`.**
`POST /multimodal/routeServiceability` with
`{"routeCodes":[{"legOrder":0,"routeCodes":["205"]}]}` returns every live
vehicle on the route in one call (`position`, `bearing`, per-stop `eta`). The
`nearbyDrivers` area scans it replaced missed vehicles and tripped the burst
rate limit.

**Bus-number lookup: the static route master snapshot.** Scanning live
`nearbyDrivers` data failed for routes with no vehicle nearby (e.g. "515B").
`GET /assetManifest?assetTypes=["PUBLIC_TRANSPORT_DATA"]` points to a snapshot
on `ny.assets.juspay.in` (versioned by `sha256`/`publishedAt`) with every bus
number mapped to every route code, one per direction/variant. The manifest
needs a login token; the snapshot file itself doesn't. The CDN sends no CORS
headers either. See `web/src/transitData.ts`.

**One bus number can be several different routes.** "19" alone has 9 distinct
endpoint pairs, not just a forward/reverse pair, so the first match can be the
wrong route. When a number has more than one variant the UI shows a
"Direction / branch" picker (`#route-variant`), and live tracking follows only
the selected variant (merging would mix vehicles from different paths).

**`/auth` rate limit escalates.** Retriggering it on page reloads got a 600 s
cooldown; a further attempt soon after escalated to 10 hours. Never retry
`/auth` to see if it has cleared. The verified token is cached in
`localStorage` (`cacheToken` / `clearCachedToken` in `web/src/main.ts`) so
reloads don't hit it.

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

Log in with a real phone number (same OTP flow and account as the app). To
host it, see `deploy/` (nginx).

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
only lists single-mode bus journeys). `skipBooking` is always false in every bus/metro leg captured; its
meaning there is a guess, but static analysis of the decompiled app (not traffic — see
below) shows it does get set `true` deliberately for one case: Subway/MRTS legs this
client can't book (next paragraph).

### Subway (MRTS/suburban) legs: not bookable from this client

A Subway leg's `confirm` element needs an extra field, `crisSdkResponse` — found by
decompiling the app's bundled JS and its native `in.org.cris.utsmasdk` module (CRIS's own
"UTS" ticketing SDK), not from captured traffic; this call couldn't be captured because the
CRIS SDK talks to CRIS's backend directly, over its own connection, not through api.moving.tech,
so mitmproxy on the device's HTTP proxy setting doesn't see it. The app gets that token by
calling the native SDK's `requestBooking()` with the rider's phone number plus a device
registration (`deviceID`/`zone`/`agentAccountID`/`sdkActivationKey`) the app holds from an
earlier `/cris/getSDKData` + `/cris/otp/generation` handshake; the SDK then does its own
signed exchange with CRIS's backend and returns an opaque, device-bound token.

There's no HTTP equivalent for this client to call, and reproducing CRIS's device-registration
and signing scheme to request one ourselves would mean impersonating a different, credentialed
integration against a government ticketing backend — out of scope here, not attempted. So
`confirmJourney()` sends Subway legs with `skipBooking: true` by default (the rest of a mixed
journey still books); buy a standalone train ticket in the official app instead. The route/stop
data for Subway (station codes, line colours, `frfs/route/<code>?vehicleType="SUBWAY"`) is
otherwise fully supported — only the purchase step is blocked.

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
