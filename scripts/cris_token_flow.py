#!/usr/bin/env python3
"""Live provisioning flow for the CRIS UTS token — moving.tech leg only.

What this does (all against the user's OWN Chennai One account):

  1. POST /auth + POST /auth/{authId}/verify   — the repo's known auth
     handshake (merchantId ANNA_APP, per-install deviceToken UUID, SMS OTP).
  2. GET  /cris/otp/generation                  — the UTS access token
     (the JS stores this as `crisSDKToken`; the native SDK requires >= 200
     chars, see STACK.md "CRIS UTS SDK internals").
  3. POST /cris/getSDKData                      — the provisioning response
     ({respCode, respMessage, sdkData} per the decompiled consumer in
     out/bundle.js useShowUTSTicket).
  4. OFFLINE: scripts/cris_uts.py decrypt_token() on the real token blob —
     head/tail split, AES-256-CBC with the h()-derived key, part0|part1|part2
     plaintext. This settles the last unknown of the token layout (what the
     4-byte head/tail actually are) with zero packets to CRIS.

What this deliberately does NOT do: POST to utsonmobile.indianrail.gov.in.
The init-sdk/gps-check exchange presents appCode CUMTA / agentAccountID
3700001 — CRIS's integration identity — and running it from outside the
official app is the line STACK.md draws; network reachability doesn't change
it. The token decryption here is the same math the phone performs anyway,
done on a blob that arrived through the user's own backend session.

Usage:
    python3 scripts/cris_token_flow.py +919xxxxxxxxx
The full raw responses are written to capture/cris_token.json (gitignored);
the console output masks the token body.
"""

from __future__ import annotations

import json
import os
import re
import sys
import urllib.request
import uuid

BASE = "https://api.moving.tech/pilot/app/v2"
MERCHANT_ID = "ANNA_APP"  # per sdk/src/types.ts — required by the backend

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import cris_uts  # noqa: E402

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "capture", "cris_token.json")


def call(method: str, path: str, body=None, token: str | None = None):
    req = urllib.request.Request(
        BASE + path,
        data=json.dumps(body).encode() if body is not None else None,
        method=method,
        headers={"Content-Type": "application/json", **({"token": token} if token else {})},
    )
    with urllib.request.urlopen(req, timeout=30) as r:
        text = r.read().decode()
    try:
        return json.loads(text)
    except json.JSONDecodeError:
        return text


def mask(s: str, keep: int = 24) -> str:
    return s[:keep] + f"…[{len(s)} chars]" if len(s) > keep * 2 else s


def extract_token(resp) -> str:
    """The otp/generation response holds the blob either bare or under a key."""
    if isinstance(resp, str) and len(resp) >= 200:
        return resp.strip()
    if isinstance(resp, dict):
        for k, v in resp.items():
            if isinstance(v, str) and len(v) >= 200:
                return v
        raise SystemExit(f"no >=200-char string in response keys: {list(resp)}")
    raise SystemExit(f"unexpected response type: {type(resp)}")


def main() -> int:
    mobile = sys.argv[1] if len(sys.argv) > 1 else input("mobile number: ").strip()
    digits = re.sub(r"\D", "", mobile)
    cc, rest = (digits[:2], digits[2:]) if digits.startswith("91") and len(digits) == 12 else ("91", digits)

    print(f"[auth] POST /auth as +{cc} {rest}")
    auth = call("POST", "/auth", {
        "mobileNumber": rest, "mobileCountryCode": cc, "merchantId": MERCHANT_ID,
    })
    auth_id = auth.get("authId") or auth.get("id")
    print(f"[auth] authId = {auth_id}")

    otp = input("[auth] OTP from the SMS: ").strip()
    device_token = str(uuid.uuid4())  # per-install UUID; a fresh one is a fresh install
    ver = call("POST", f"/auth/{auth_id}/verify", {"otp": otp, "deviceToken": device_token})
    session = ver["token"]
    print(f"[auth] session token = {mask(session)}")

    print("[cris] GET /cris/otp/generation")
    token_resp = call("GET", "/cris/otp/generation", token=session)
    blob = extract_token(token_resp)
    print(f"[cris] access token = {mask(blob)} ({len(blob)} chars)")

    print("[cris] POST /cris/getSDKData")
    try:
        sdk_data = call("POST", "/cris/getSDKData", {}, token=session)
        print(f"[cris] getSDKData keys = {list(sdk_data) if isinstance(sdk_data, dict) else type(sdk_data)}")
        if isinstance(sdk_data, dict) and "sdkData" in sdk_data:
            print(f"[cris]   respCode={sdk_data.get('respCode')} respMessage={sdk_data.get('respMessage')!r}")
            print(f"[cris]   sdkData keys = {list(sdk_data['sdkData']) if isinstance(sdk_data['sdkData'], dict) else '…'}")
    except Exception as e:
        sdk_data = {"error": repr(e)}
        print(f"[cris] getSDKData failed: {e}")

    # ---- offline: the phone's own decryption math, zero packets to CRIS ----
    print("[offline] decrypt_token() on the real blob")
    head, ct, tail = blob[:8], blob[8:-8], blob[-8:]
    try:
        plaintext = cris_uts.decrypt_token(blob, rest, "CUMTA")
        parts = plaintext.split("|")
        print(f"[offline] SUCCESS — {len(parts)} parts, lengths {[len(p) for p in parts]}")
        print(f"[offline] head={head!r} tail={tail!r} iv={cris_uts.token_split(blob)[1]!r}")
        for i, p in enumerate(parts[:3]):
            print(f"[offline] part{i}[0:32] = {p[:32]!r}")
    except Exception as e:
        plaintext = None
        print(f"[offline] decrypt failed: {e!r}")
        print(f"[offline] (head={head!r} tail={tail!r} — dump saved for analysis)")

    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w") as f:
        json.dump({
            "mobile": f"+{cc}{rest}", "token": blob, "getSDKData": sdk_data,
            "plaintext": plaintext, "parts": plaintext.split("|") if plaintext else None,
        }, f, indent=2)
    print(f"[saved] raw responses + plaintext -> {os.path.normpath(OUT)} (gitignored)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
