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

**Map**: Google Maps JavaScript API, via `AdvancedMarkerElement` for both the
bus-stop overlay and live vehicle markers. This matches what's actually in
the app — `react-native-maps` on Android backs onto the Google Maps SDK (the
APK has a `com.google.android.geo.API_KEY` entry in its manifest) — so this
keeps the exact same map engine and rendering model, just called directly
instead of through RN's native-module bridge. Get your own browser-restricted
API key; the one embedded in the APK is restricted to that app's package
name + signing certificate and won't function from a web origin.

**The one thing actually worth measuring**: `web/src/map.ts`'s
`LiveBusLayer` keeps one marker per vehicle and moves it (`marker.position =
...`) on each poll instead of clearing and recreating markers. If the
original app's clunkiness turns out to be literally this — thrashing marker
objects on every location update — that's a one-line fix, not a rewrite.

## Open question this prototype will actually answer: does the backend allow it?

`api.moving.tech` has never had a browser client; it may be doing more than
just checking the `token` header — e.g. validating `x-package`/`x-device`
against an allowlist, or relying on the RN app never sending an `Origin`
header the way a browser always will. The dev proxy in `web/vite.config.ts`
works around CORS for local testing, but if the backend starts 403-ing real
requests once you try this against a non-emulator origin, that's the actual
finding: you'd need a thin backend-for-frontend proxying `api.moving.tech`
server-side (trivial — same shape, just not exposed to CORS/origin checks),
not a fundamentally different approach.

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

## Running it

    nix develop .#web
    cd sdk && npm install && npm run build
    cd ../web && npm install
    cp .env.example .env   # fill in your own Google Maps JS API key
    npm run dev

Log in with a real phone number (same OTP flow as the app, same account).
