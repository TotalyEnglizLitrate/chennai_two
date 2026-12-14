# Chennai Two

An unofficial, fast client for the Chennai One (CUMTA/MTC) transit app, built on
a reverse-engineered API. It comes as a web app and a native Android app with the same
features and look. The Android app is the recommended way to use it; the web app is an
easy proof of concept and demo. The landing page is a map of every bus, metro and train
stop; logging in unlocks the rest.

- **Live buses**: track a bus number on the map, with a direction/branch picker
  when one number covers several routes. Hover (web) or tap (Android) a bus for its
  type, seats, how fresh its position is and its next stops, and track just that bus.
- **Search**: stop-to-stop (with autocomplete over ~8,000 stops) and draggable
  A/B pins. Every candidate route is overlaid at once, and pin search falls back
  to journeys with transfers.
- **Booking**: single bus tickets (Ordinary/Delux/AC, up to 4 per booking) and
  multi-leg journeys (bus + metro, metro capped at 5 tickets) priced per leg, then paid on the hosted
  payment page.
- **My tickets**: active and past tickets, one QR per journey, and per-bus-leg
  activation from a list of the live buses that fit the ticket (on Android; the web
  takes a typed bus number). Once a leg is activated, a switch tracks that bus alone
  on the map.
- **UI**: Tokyo Night light/dark themes, an optional map theme follow/pin button,
  and a draggable bottom sheet on phones. The basemap is
  [OpenFreeMap](https://openfreemap.org/) vector tiles (MapLibre GL inside Leaflet).

**Not supported:** Subway/MRTS train legs. Booking them needs the CRIS UTS SDK
and passes a "developer settings" check this client can't satisfy, so such legs
are skipped rather than sent half-formed. See `STACK.md`.

| Path | What |
| --- | --- |
| `sdk/` | TypeScript API client |
| `web/` | The web app (Vite + Leaflet + MapLibre) |
| `android/` | The native Android app (Kotlin, Jetpack Compose, MapLibre Native, Ktor): `:api` client, `:data` logic, `:app` UI |
| `deploy/` | Self-hosting: nginx config and notes |
| `nix/` | NixOS module and package for serving the site behind nginx |
| `openapi.json`, `scripts/` | The recovered API spec and the tooling that builds it (including `build_stops.py`, which bundles `web/public/stops.json`) |
| `STACK.md` | Findings about how the backend behaves |

    nix develop .#web
    cd sdk && npm install && npm run build && cd ../web && npm install && npm run dev

### Android

Native Kotlin, minSdk 23 (Android 6.0), always on the latest library versions. The
`:api` and `:data` modules are plain JVM with offline tests (no live API calls). The map is
cached for offline use around Chennai. Payment opens the hosted page in a Chrome Custom Tab;
train legs are skipped, as on the web.

    nix develop .#android
    cd android
    gradle :api:test :data:test      # offline tests
    gradle :app:assembleDebug        # debug APK
    gradle :app:assembleRelease      # one signed APK per architecture

Release builds are one APK per CPU architecture (`arm64-v8a` for nearly every phone,
`armeabi-v7a`, `x86_64`), signed with a private key from `android/keystore.properties`
(git-ignored, along with `release.keystore`; without them the build falls back to the debug
key). Android won't update an app across different signing keys, so keep the key backed up.

**Releases:** pushing a `v*` tag from `master` runs `.github/workflows/release.yml`,
which tests, builds the signed APKs and publishes them as a GitHub release. It needs the
repo secrets `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` and
`ANDROID_KEY_PASSWORD`.

Booking charges real money to your Chennai One account. A first-visit notice
explains that the site is a demo instance; everyone's token and OTP pass
through whichever server hosts it, so see `deploy/README.md` before exposing one.

# API recon: Chennai One (in.mobility.cumta 3.7.2)

Reverse engineering of the CUMTA/MTC "Chennai One" app's API, combining static
analysis of the decompiled Hermes bundle with real traffic captured from a
patched build running on an emulator. `openapi.json` is the result: 215
operations across 210 paths, of which 50 now carry real, captured
request/response schemas (types only, redacted — see "Live traffic capture"
below), including 8 with a documented non-2xx error case.

    nix develop                      # apkeditor, apktool, jadx, hermes-dec (pinned), ...
    apkeditor m -i apk/splits -o apk/chennai_one_merged.apk
    apktool d apk/chennai_one_merged.apk -o out/apktool
    hbc-decompiler out/apktool/assets/index.android.bundle out/bundle.js
    python3 -I scripts/extract_endpoints.py out/bundle.js out/endpoints_raw.json
    python3 -I scripts/extract_literal_routes.py out/bundle.js out/literal_routes.json
    python3 -I scripts/build_openapi.py out/endpoints_raw.json openapi.json out/literal_routes.json

`openapi.json` is the draft spec. Base URL `https://api.moving.tech/pilot/app/v2`
(`BuildConfig.BASE_URL`). Auth: `token` header. Also sent: `x-client-version`,
`x-bundle-version`, `x-config-version`, `x-device`, `x-package`, `x-rn-version`,
`session_id`; `x-language` and `x-sdk-authorization` on specific endpoints.
Branches are ignored by the extractor, so optional query params show as present.

## Architecture: four backend providers behind one API

The app is built on a Beckn/ONDC-style open multimodal layer
(`multimodalSearch` / `rideSearch` / `multimodal/{journeyId}/...`) that
federates several independent, unrelated backend providers rather than
running its own single ticketing system:

- **Bus** — `providerName: "Direct Multimodal Services"`, CUMTA/MTC's own
  direct FRFS (Fixed Route Fare System) integration. This is what the
  Bus OTP / ticket-activation flow below talks to.
- **Metro** and **Suburban rail (MRTS/"Subway")** — each `vehicleType` gets
  its own distinct `integratedBppConfigId` in `frfs/route/{routeCode}`
  responses (a different Beckn Provider Platform id per mode), i.e. CMRL and
  MRTS are each separately integrated, not the same backend as the bus.
- **Cab/auto** — `agencyName: "Namma Yatri"`. Only this part of the API
  (`POST /rideSearch?enableSyncSearch=true`, a standalone endpoint distinct
  from the journey-planner's own `estimates`) is backed by the open-source
  Namma Yatri ride-hailing network. Its responses include a `quotes` array
  that only fills in once a real nearby driver accepts the search, so without
  driver supply (e.g. in an emulator) `quotes` and `paymentMethods` stay empty
  and a ride can't be booked.

## Live traffic capture (emulator)

    nix develop .#emulator
    emulator -avd chennai -no-snapshot &   # non-gplay AVD — used to patch around Play restrictions
    mitmdump --listen-port 8082 -w capture/chennai.flow

The Play-signed APK's own anti-tamper check (Play License Verification,
shipped under `com.pairip.licensecheck`) refuses to run under a re-signed
APK. To capture decrypted traffic:

1. Decompile the installed `base.apk` + the device's native-lib split with
   `apktool d`.
2. Add `res/raw/mitm_ca.pem` (mitmproxy's CA) and a
   `res/xml/network_security_config.xml` trusting it, referenced from
   `AndroidManifest.xml`'s `<application>` tag.
3. Remove the one call site `com.pairip.application.Application
   .attachBaseContext` makes to `LicenseClient.checkLicense(...)` — this is
   the single call that would otherwise close the app. The method returns
   `void`, so removing it changes nothing else.
4. Optionally, to screenshot otherwise-protected screens (payment, ticket
   activation), neutralize the 4 `addFlags(0x2000)` (`FLAG_SECURE`) call
   sites in `com/screenguard/o.smali` (a bundled `react-native-screen-guard`),
   turning them into no-ops. Leave the sibling `clearFlags(0x2000)` method
   alone.
5. `apktool b`, `apksigner sign` with a throwaway debug key, `adb install -r`.
6. `adb shell settings put global http_proxy 10.0.2.2:<port>`,
   `adb emu geo fix <lon> <lat>` to put the emulator in Chennai.

Then, after each capture session:

    python3 -I scripts/dump_flows_addon.py capture/chennai.flow out/captured_flows.json   # needs mitmproxy's own python env
    python3 -I scripts/merge_captured.py out/captured_flows.json openapi.json openapi.json

`merge_captured.py` only copies field **types**, never literal values, into
the spec — captured flows contain the real account's phone number, OTP,
device IDs and home-area GPS, so `capture/` and `out/captured_flows.json`
must stay gitignored and out of `openapi.json`. After every merge, grep
`openapi.json` for the real literals seen in the capture (phone number, OTP,
token, GPS, vehicle/ticket codes) to confirm none leaked through before
committing.

## Bus OTP / ticket activation

The "Bus OTP" shown on the active-ticket screen ("look for it inside the bus
or ask the conductor") is **not** a secret or a rotating code — it is simply
the bus's own vehicle/fleet number (a static plate-style code, letter
followed by digits, e.g. `J1181`), which the app already exposes to any user
via its live vehicle-tracking responses (`nearbyDrivers`, `identifyNearByBus`,
etc., field `vehicleNumber`). Activation is:

    POST /multimodal/{journeyId}/order/{legOrder}/subleg/{subLegOrder}/setOnboardedVehicleDetails
    {"vehicleNumber": "J1181"}

The server validates the vehicle actually belongs to the ticket's route and
service tier — e.g. submitting an AC-tier vehicle's number against an
Ordinary-tier ticket returns `400 VEHICLE_SERVICE_TIER_UNSERVICEABLE`. A
success response returns the full updated journey object (fare, stops,
ticket QR payload, etc.) with `bookingStatus` moving to `FEEDBACK_PENDING`.

## License

MIT for the source code (see `LICENSE`). Bundled data, the API spec and branding are
excluded; see `NOTICE`. Unofficial; not affiliated with CUMTA or MTC.
