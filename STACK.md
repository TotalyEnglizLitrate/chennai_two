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

#### CRIS UTS SDK internals (reverse-engineered; reference impl in `scripts/cris_uts.py`)

Decompiling `in.org.cris.utsmasdk` (jadx) and its native backing library,
`lib/*/libutsmasdk.so` (functionally identical on arm64-v8a and x86_64 — same 14 exported JNI
methods, no logic differences), then calling those native methods directly (bypassing the SDK's
own Java-side integrity gates — signature pinning, ADB/emulator/proxy checks — which the native
library itself doesn't enforce: no `JNI_OnLoad`, no `__system_property_get`, no `/proc` reads, no
package/signature introspection) pinned down the whole protocol:

- Public surface (`in.org.cris.utsmasdk.api`): `UMSdk(UMSdkInit, UMClientAppType)` where
  `UMClientAppType` is `DEV | UAT | PROD`; `launchUMSdkForBooking(context, UMClientRequestBooking,
  token, onError, onSuccess)` plus `launchUMSdkForReinitialization`, `launchUMSdkForShowTicket`,
  `launchUMSdkForQRCode`, and `resetSdkIfUnknownError`. The app's React Native bridge
  (`com.mobility.integration.uts.UTSModule`) calls straight into this and passes the OTP-flow
  token through as `accessToken`.
- The real work is in a JNI shim, `internal.core.Click` (`a,b,c,e,f,g,h,i,j,k,l,m,n,stringFromJNI`).
  `UMSdkService` posts an `ApiInput{mobileNo, appCode, data, deviceID}` to a dynamic `@Url`; no
  host or crypto-primitive name is a plain string in the binary — both are reconstructed at
  runtime by the native layer.
- **Endpoints** (`Click.b(appType)`, deobfuscated at runtime): prod
  `https://utsonmobile.indianrail.gov.in/sdkwsa/sdk/{init-sdk,gps-check}/`; uat
  `https://utsonmobiletrng.indianrail.gov.in/offsdkws/sdk/...`; dev same host,
  `/devsdkws/sdk/...`.
- **The "signing" layer is plain XOR, fully cracked, not real cryptography.** `Click.g`
  (`obfuscate(data, key)`) XORs each byte of `data` against a key cyclically; it transforms the
  access token's parts after decryption — its output feeds the init-sdk `Authorization` salt and
  the init request key material (the outgoing `ApiInput.data` itself is AES ciphertext, see the
  flow below). The key is `createSalt()`: `ddMM` (today's date — proven
  clock-derived by shifting the test device's date) + a fixed 5-byte constant (`deobfuscate32`'d
  out of `.rodata`), 9 bytes total, repeating. The mobile/deviceID/appCode arguments are ignored.
  So the request-signing key is guessable per day from public information alone — but see below,
  it doesn't gate anything a caller could reach without a credential.
- **The payload crypto is real AES**, not XOR: `Click.m()` reports `AES/CBC/PKCS5Padding` /
  UTF-8, used (via `P.c`/`P.d`) to encrypt/decrypt the init-sdk and gps-check request/response
  bodies. Key/iv material is derived from the SDK's own access token (see below), not from the
  XOR constant.
- **Token → key material (`Click.h`):** the `/cris/getSDKData` + `/cris/otp/generation` access
  token is a hex blob laid out as `head(4B) || AES-CBC ciphertext || tail(4B)`; it decrypts with
  a key of `mobile + '&' + <16-char .rodata constant> + appCode` (deviceID ignored) and an IV
  built from the head/tail bytes, yielding `part0|part1|part2`. `part1` and `part2` are 48-char
  strings (32-char AES-256 key + 16-char IV) used as the init-sdk request/response key material,
  respectively; `part0` (XOR-encoded via `Click.g`) is the `Authorization` header salt for the
  init-sdk call, and raw `part0` is the salt for the gps-check call.
- **`Click.n(accuracy)`** looks like an anti-mock-location check: `false` under ~3 m reported
  accuracy, `true` from 3 m up — spoofed/exact fixes tend to read near 0.
- **Full flow**, minus obfuscation (`Qd/r.java`, `Qd/M.java`, `Qd/C1166j.java`): decrypt the
  token → split on `|` → `Authorization: mobile|deviceID|appCode|g(part0)`, body =
  AES-encrypt(initRequestJson, `g(part1)[:32]`, `g(part1)[32:]`) → POST init-sdk → response body
  decrypts with raw `part2[:32]/[32:]` into `{req, resp, ...}` → gps-check POST with
  `Authorization: mobile|deviceID|appCode|part0` (raw this time) and body AES-encrypted with
  `req`/decrypted with `resp`. Both responses are gated on an envelope check
  (`respCode == 0 && respMessage == "success"`) before anything else runs, and the init
  response is additionally checked against the locally held credential and the app's own
  package name before the SDK proceeds.

- **Transport layer is weaker than the app-level gate suggests** (`Sd/f.java`,
  `defpackage/{a,d}.java`, the app's `network_security_config.xml`): on Android ≥ 11
  (`SDK_INT >= 30`) the CRIS leg runs on a stock `OkHttpClient` — system trust store, **no
  certificate pinning**; only pre-11 devices pin the two bundled certs
  (`res/raw/certificate_new_0{1,2}.der`). uat/dev builds are trust-all with a hostname
  verifier that returns `true` unconditionally. So the practical obstacle to observing a real
  phone→CRIS exchange was never TLS: it is `Qd.C1171o.c()`'s emulator/ADB/signature checks,
  which fire on an emulator (where our capture setup lived) but pass on a stock device — a
  rooted real phone with a system CA installed would see the init-sdk/gps-check POSTs, token
  blob included.
- **Reachability is vantage-dependent.** From the analysis workstation — including through
  Cloudflare WARP in tunnel mode (egress AS13335, colo BOM, loc IN) — TCP connect to both CRIS
  hosts (203.176.112.76/77, RailTel space) times out on 80 *and* 443: SYNs dropped at network
  layer, DNS fine. The same egress reaches IRCTC's TCP+TLS fine and gets WAF-reset at HTTP — a
  two-tier pattern (network-layer drop for RailTel/NIC ranges, app-layer WAF for Akamai-fronted
  hosts) consistent with Indian transit edges rejecting datacenter-AS egress. A URL-based
  firewall rule cannot explain this (nothing is sent before the TCP handshake), but range/ASN
  rules can. The phone→CRIS-direct architecture is confirmed by the app's decompiled JS
  (`out/bundle.js`, hbc-decompiler): real `UTSModule.requestBooking`/`requestReinitialization`/
  `showTicket` call sites, each with its own dev-options anti-tamper guard ("train booking is
  disabled when developer options are enabled"), while moving.tech's `/cris/{getSDKData,
  otp/generation, change/device}` RTK-Query endpoints (`crisApi`) are the credential/
  provisioning leg that feeds the native SDK its `accessToken` — not a proxy for the exchange.
  So train booking succeeding on a phone with WARP on means that device's WARP egress (or its
  split-tunnel config) reaches CRIS; the workstation's blocked path is specific to this
  machine's WARP client/configuration, not a property of WARP or of CRIS generally.

None of this changes the conclusion above. Completing this handshake at all requires an
app-level credential (appCode, agent account ID, password, activation key) that CRIS issues to a
specific integration; calling CRIS's backend with one would mean presenting this client as that
integration, which is out of scope and not attempted. Confirming the client-side "signing" is
just XOR only sharpens that this is an authorization/protocol-compliance problem, not a
cryptographic one — there's still no feasible way to produce a `crisSdkResponse` without being
issued that credential.

A pure-Python, de-obfuscated reference implementation of the whole exchange (endpoints, the XOR
layer, the AES layer, token decoding, request/response builders) lives at `scripts/cris_uts.py`.
It performs no network I/O by default (`send_post` requires `allow_live=True`) and
`python3 scripts/cris_uts.py` runs an offline self-test against values observed from the native
library directly.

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

## Place-name search (OpenStreetMap)

The From/To boxes also take place names ("T Nagar", "Marina Beach"). That is an
explicit step, not autocomplete: a "Search places" row/button (or Enter on the web) makes
one request to the public Nominatim (`nominatim.openstreetmap.org/search`), bounded to a
Chennai-area viewbox and `countrycodes=in`. Its usage policy bans per-keystroke
autocomplete and wants at most one request a second and an identifying User-Agent, so
both clients throttle to ~1.1 s and cache by query; the Android app sends
`chennai-two-android/<version>`. Nominatim sends CORS headers, so the web client calls it
directly rather than through the proxy (the browser can't set a User-Agent). Only the typed text
is sent. A picked place snaps to the nearest stop of the selected mode (within 1.5 km
for bus, 5 km for metro/train) and that stop becomes the origin or destination. See
`web/src/places.ts` and `android/data/.../Places.kt`.
