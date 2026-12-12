# Chennai One (in.mobility.cumta 3.7.2) API recon

Static reverse engineering only; nothing here was verified against the live service.

    nix develop                      # apkeditor, apktool, jadx, hbc-decompiler (pinned), ...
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

## Live traffic capture (emulator)

    nix develop .#emulator
    emulator -avd chennai-gplay -no-snapshot &   # Play Store image; sign into your own Google account once
    mitmdump --listen-port 8082 -w capture/chennai.flow

The Play-signed APK's own anti-tamper check (Play License Verification,
shipped under `com.pairip.licensecheck`) refuses to run under a re-signed
APK. To capture decrypted traffic without rooting the (deliberately
non-rootable) Play system image:

1. Decompile the installed `base.apk` + the device's native-lib split with
   `apktool d`.
2. Add `res/raw/mitm_ca.pem` (mitmproxy's CA) and a
   `res/xml/network_security_config.xml` trusting it, referenced from
   `AndroidManifest.xml`'s `<application>` tag.
3. Remove the one call site `com.pairip.application.Application
   .attachBaseContext` makes to `LicenseClient.checkLicense(...)` — this is
   the single call that would otherwise close the app. The method was
   `void`, so removing it is a no-op shim, not a behavior change elsewhere.
4. `apktool b`, `apksigner sign` with a throwaway debug key, `adb install -r`.
5. `adb shell settings put global http_proxy 10.0.2.2:<port>`,
   `adb emu geo fix <lon> <lat>` to put the emulator in Chennai.

Then:

    python3 -I scripts/dump_flows.py capture/chennai.flow out/captured_flows.json   # needs mitmproxy's own python env
    python3 -I scripts/merge_captured.py out/captured_flows.json openapi.json openapi.json

`merge_captured.py` only copies field **types**, never literal values, into
the spec — captured flows contain the real account's phone number, OTP,
device IDs and home-area GPS, so `capture/` and `out/captured_flows.json`
must stay gitignored and out of `openapi.json`.
