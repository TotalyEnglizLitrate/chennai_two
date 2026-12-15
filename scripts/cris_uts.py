#!/usr/bin/env python3
"""CRIS UTS (utsonmobile) ticketing SDK — pure-Python protocol reference.

Reconstructed from the decompiled `in.org.cris.utsmasdk` SDK and its native
library (see STACK.md, "CRIS UTS SDK internals"). This is the protocol with
the obfuscation layers removed: callers work in plaintext; wire encoding is
applied at the edges.

Completing the real exchange needs an app-level credential (appCode,
agentAccountID, password, activation key) CRIS issues to a specific
integration — using one here would present this client as that integration,
which is out of scope. So no network I/O happens unless you pass
`allow_live=True` to a `send_*` function; the functions otherwise exist as
documentation of the exchange.

Requires pycryptodome for the AES helpers only:
    nix shell 'nixpkgs#(python3.withPackages (ps: [ ps.pycryptodome ]))'
"""

from __future__ import annotations

import datetime as _dt
import json as _json

# ---------------------------------------------------------------- endpoints

# Click.b(app_type) -> [init_sdk_url, gps_check_url].
ENDPOINTS = {
    "prod": (
        "https://utsonmobile.indianrail.gov.in/sdkwsa/sdk/init-sdk/",
        "https://utsonmobile.indianrail.gov.in/sdkwsa/sdk/gps-check/",
    ),
    "uat": (
        "https://utsonmobiletrng.indianrail.gov.in/offsdkws/sdk/init-sdk/",
        "https://utsonmobiletrng.indianrail.gov.in/offsdkws/sdk/gps-check/",
    ),
    "dev": (
        "https://utsonmobiletrng.indianrail.gov.in/devsdkws/sdk/init-sdk/",
        "https://utsonmobiletrng.indianrail.gov.in/devsdkws/sdk/gps-check/",
    ),
}


def endpoints(app_type: str = "prod") -> tuple[str, str]:
    """(init_sdk_url, gps_check_url) for DEV/UAT/PROD — Click.b()."""
    return ENDPOINTS[app_type.lower()]


# ------------------------------------------------------------- XOR layer (g)

XOR_SALT_TAIL = b"!~$^&"          # deobfuscate32(.rodata), fixed
SALT_LENGTH = 9                   # 2 (ddMM) + 5 (tail)


def xor_salt(date: _dt.date | None = None) -> bytes:
    """Click.g's repeating key: 'ddMM' + baked constant, 9 bytes total."""
    d = date or _dt.date.today()
    return d.strftime("%d%m").encode() + XOR_SALT_TAIL


def xor_crypt(data: bytes, key: bytes) -> bytes:
    """obfuscate/deobfuscate — the same XOR both ways (key repeats)."""
    return bytes(b ^ key[i % len(key)] for i, b in enumerate(data))


def lenient_hex_decode(s: str) -> bytes:
    """hexStringToBytes as Click.g uses it: one byte per 2-char pair, strtoul
    semantics — stops at the first non-hex char, so 'er' -> 0x0E, 'da' ->
    0xDA, 'ta'/'gh' -> 0x00."""
    out = bytearray()
    for i in range(0, len(s) - 1, 2):
        pair = s[i : i + 2]
        n = 0
        for c in pair:
            d = int(c, 16) if c in "0123456789abcdefABCDEF" else None
            if d is None:
                break
            n = n * 16 + d
        out.append(n)
    return bytes(out)


def g_encode(data: str, date: _dt.date | None = None) -> str:
    """Click.g: hex(XOR(lenient_hex_decode(data), salt)) — the outgoing
    ApiInput.data encoder. Ignores its mobile/deviceID/appCode args."""
    return xor_crypt(lenient_hex_decode(data), xor_salt(date)).hex().upper()


def g_decode(encoded: str, date: _dt.date | None = None) -> str:
    """Inverse of g_encode: back to the hex-string form of the plaintext."""
    raw = xor_crypt(bytes.fromhex(encoded), xor_salt(date))
    return raw.hex()


# ---------------------------------------------------------------- AES layer

def _aes():
    from Crypto.Cipher import AES  # pycryptodome
    return AES


def _pkcs7_pad(data: bytes, block: int = 16) -> bytes:
    n = block - len(data) % block
    return data + bytes([n]) * n


def _pkcs7_unpad(data: bytes, block: int = 16) -> bytes:
    return data[: -data[-1]]


def p_encrypt(text: str, key: str, iv: str) -> str:
    """P.d: AES-CBC-PKCS5 encrypt, uppercase hex out. key/iv are raw
    UTF-8/ASCII bytes; key must be 16/24/32 chars, iv exactly 16."""
    aes = _aes()
    ct = aes.new(key.encode(), aes.MODE_CBC, iv.encode()).encrypt(
        _pkcs7_pad(text.encode())
    )
    return ct.hex().upper()


def p_decrypt(hex_text: str, key: str, iv: str) -> str:
    """P.c: AES-CBC-PKCS5 decrypt of a hex string, UTF-8 out."""
    aes = _aes()
    ct = bytes.fromhex(hex_text)
    pt = aes.new(key.encode(), aes.MODE_CBC, iv.encode()).decrypt(ct)
    return _pkcs7_unpad(pt).decode()


# ------------------------------------------------------- token blob (Click.h)

H_KEY_CONST = "3C51%~#*$36EDVsd"  # 16 chars, baked in .rodata


def h_derive_key(mobile: str, app_code: str) -> str:
    """Click.h's AES key for the token blob: mobile + '&' + constant +
    appCode. deviceID is ignored."""
    return f"{mobile}&{H_KEY_CONST}{app_code}"


def token_split(token_hex: str) -> tuple[bytes, str]:
    """Click.h's blob layout: token = hex(head4 || ciphertext || tail4).
    Returns (ciphertext, iv_string); the AES IV is iv_string's ASCII bytes
    (per P.c)."""
    blob = bytes.fromhex(token_hex)
    ct = blob[4:-4]
    iv_hex_str = (blob[-4:] + blob[:4]).hex()
    return ct, iv_hex_str


def decrypt_token(token_hex: str, mobile: str, app_code: str) -> str:
    """The native h()+P.c chain offline: the access token decrypts to
    'part0|part1|part2'. part0 (g-encoded) is the init Authorization salt
    (raw part0 is the gps-check salt); part1 (g-encoded) splits into
    AES key/iv for the init request; part2 (raw) for the init response."""
    ct, iv = token_split(token_hex)
    aes = _aes()
    pt = aes.new(h_derive_key(mobile, app_code).encode(), aes.MODE_CBC, iv.encode()).decrypt(ct)
    return _pkcs7_unpad(pt).decode()


def forge_token(plaintext: str, mobile: str, app_code: str, iv_hex_str: str) -> str:
    """Inverse of decrypt_token (test helper): wraps AES-CBC ciphertext in
    the blob layout so decrypt_token() round-trips."""
    aes = _aes()
    ct = aes.new(h_derive_key(mobile, app_code).encode(), aes.MODE_CBC, iv_hex_str.encode()).encrypt(
        _pkcs7_pad(plaintext.encode())
    )
    head = bytes.fromhex(iv_hex_str[8:16])
    tail = bytes.fromhex(iv_hex_str[0:8])
    return (head + ct + tail).hex()


# -------------------------------------------------------- Click.j / headers

SALT_DELIMETER = "|"


def authorization(mobile: str, device_id: str, app_code: str, salt_part: str) -> str:
    """Click.j: the Authorization header value, mobile|deviceID|appCode|salt."""
    return SALT_DELIMETER.join((mobile, device_id, app_code, salt_part))


def headers(mobile: str, device_id: str, app_code: str, salt_part: str) -> dict:
    """UMSdkService's headers: Authorization via Click.j, Content-Type via
    Click.k() ('application/json')."""
    return {
        "Authorization": authorization(mobile, device_id, app_code, salt_part),
        "Content-Type": "application/json",  # Click.k()
    }


# ------------------------------------------------------------ request bodies

def api_input(mobile_no: str, app_code: str, data: str, device_id: str) -> dict:
    """ApiInput as Gson serializes it (field names = JSON keys)."""
    return {"mobileNo": mobile_no, "appCode": app_code, "data": data, "deviceID": device_id}


def init_request_json(agent_account_id: str, device_id: str, zone: str,
                      session_id: int = 10, os_type: str = "ANDROID") -> str:
    """UMSdkInitRequest.toJson() — sessionID=10 and osType=ANDROID are
    hardcoded in the decompiled callers (Qd/C1166j.java:134)."""
    return _json.dumps({
        "agentAccountID": agent_account_id,
        "deviceID": device_id,
        "sessionID": session_id,
        "zone": zone,
        "osType": os_type,
    })


def gps_check_request_json(*, agent_account_id: str, device_id: str, zone: str,
                           source: str, destination: str, latitude: float,
                           longitude: float, accuracy: float, speed: float,
                           registration_id: str, mobile_make: str, mobile_model: str,
                           tkt_type: str, route_id: str, session_id: int = 10,
                           os_type: str = "ANDROID") -> str:
    """UMSdkGpsCheckRequest.toJson() — field order per the Kotlin data class."""
    return _json.dumps({
        "agentAccountID": agent_account_id,
        "destination": destination,
        "deviceAccuracy": accuracy,
        "deviceID": device_id,
        "latitude": latitude,
        "longitude": longitude,
        "mobileMake": mobile_make,
        "mobileModel": mobile_model,
        "osType": os_type,
        "passengerSpeed": speed,
        "registrationID": registration_id,
        "routeID": route_id,
        "sessionID": session_id,
        "source": source,
        "tktType": tkt_type,
        "zone": zone,
    })


# ------------------------------------------------------------- flow builders
#
# Full flow, minus obfuscation:
#   parts = decrypt_token(token, mobile, app_code).split('|')   # part1/part2: 48 chars (32-char AES key + 16-char IV)
#   init-sdk POST:  Authorization = mobile|deviceID|appCode|g(parts[0])
#                   body = AES-encrypt(init_request_json(...), g(parts[1])[:32], g(parts[1])[32:])
#   init response:  AES-decrypt(data, parts[2][:32], parts[2][32:]) -> {req, resp, ...}
#                   (checked against the local credential + package name before use)
#   gps-check POST: Authorization = mobile|deviceID|appCode|parts[0]   (raw this time)
#                   body = AES-encrypt(gps_check_request_json(...), req[:32], req[32:])
#   gps-check resp: AES-decrypt(data, resp[:32], resp[32:]), handed to the caller as-is
#   Both responses gated on an envelope check: respCode == 0 and respMessage == 'success'.

def prepare_init_exchange(token_hex: str, mobile: str, app_code: str,
                          agent_account_id: str, device_id: str, zone: str,
                          app_type: str = "prod"):
    """Everything needed for the init-sdk POST, computed offline. AES key/iv
    and the Authorization salt come from the g-encoded token parts, not the
    raw ones."""
    plaintext = decrypt_token(token_hex, mobile, app_code)
    parts = plaintext.split(SALT_DELIMETER)
    enc0, enc1 = g_encode(parts[0]), g_encode(parts[1])
    req_data = p_encrypt(init_request_json(agent_account_id, device_id, zone),
                         enc1[:32], enc1[32:])
    return {
        "token_parts": parts,
        "url": endpoints(app_type)[0],
        "headers": headers(mobile, device_id, app_code, enc0),
        "body": api_input(mobile, app_code, req_data, device_id),
    }


def parse_init_response(response_data_hex: str, token_parts: list[str]) -> dict:
    """AES-decrypt the init-sdk response. Key/iv come from token part 2,
    raw (not g-encoded)."""
    plaintext = p_decrypt(response_data_hex, token_parts[2][:32], token_parts[2][32:])
    return _json.loads(plaintext)


def prepare_gps_exchange(init_response: dict, token_parts: list[str],
                         mobile: str, app_code: str, device_id: str,
                         app_type: str = "prod", **kwargs):
    """Everything needed for the gps-check POST. AES key/iv come from the
    init response's `req` field; the Authorization salt is the raw token
    part0, unlike the init exchange's g-encoded salt."""
    kwargs.setdefault("device_id", device_id)
    gps_json = gps_check_request_json(**kwargs)
    gps_data = p_encrypt(gps_json, init_response["req"][:32], init_response["req"][32:])
    return {
        "url": endpoints(app_type)[1],
        "headers": headers(mobile, device_id, app_code, token_parts[0]),
        "body": api_input(mobile, app_code, gps_data, device_id),
    }


def parse_gps_response(response_data_hex: str, init_response: dict) -> str:
    """gps-check response: decrypts with the init response's `resp` field
    and is handed to the caller as plaintext, with no further parsing."""
    return p_decrypt(response_data_hex,
                     init_response["resp"][:32], init_response["resp"][32:])


# ------------------------------------------------------------------- send_*


def _refuse(name: str):
    raise NotImplementedError(
        f"{name}: this needs a credential CRIS issues to a specific "
        "integration; calling the live backend would present this client "
        "as that integration. Out of scope — see STACK.md. Pass "
        "allow_live=True if you have independently decided otherwise."
    )


def send_post(url: str, headers_: dict, body: dict, *, allow_live: bool = False, timeout: float = 30.0) -> dict:
    """The one network primitive the flows need (Retrofit POST of ApiInput).
    Gated: raises unless allow_live=True."""
    if not allow_live:
        _refuse("send_post")
    import urllib.request
    req = urllib.request.Request(
        url, data=_json.dumps(body).encode(),
        headers={**headers_, "Accept": "application/json"}, method="POST")
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return _json.loads(r.read().decode())


# ---------------------------------------------------------------- self-test

def _selftest() -> None:
    # --- g() vectors (all observed live through the wrapper) ---
    vectors = {
        "0000000000000000000000000000000000000000": "31353132217E245E2631353132217E245E263135",
        "aabbccdd": "9B8EFDEF",
        "0123456789ABCDEFabcdef": "30167455A8D5E9B18DFCDA",
        "AB00FF10": "9A35CE22",
        "0123": "3016",
        "test": "3135",
        "abcdefghij": "9AF8DE3221",
        "testlongerdata": "313531322FA424",
    }
    for data, expected in vectors.items():
        got = g_encode(data, _dt.date(2026, 12, 15))
        assert got == expected, f"g({data!r}) = {got}, expected {expected}"

    # date-shift proof: 1 Jun 2026 -> salt "0106!~$^&"
    assert g_encode("0" * 40, _dt.date(2026, 6, 1)) == "30313036217E245E2630313036217E245E263031"
    # g/g_decode round-trips
    assert g_decode(g_encode("aabbccdd", _dt.date(2026, 12, 15)), _dt.date(2026, 12, 15)) == "aabbccdd"

    # --- h() split + key formula (observed live) ---
    token32 = "00112233445566778899aabbccddeeff"
    ct, iv = token_split(token32)
    assert ct.hex() == "445566778899aabb" and iv == "ccddeeff00112233"
    assert h_derive_key("9900000000", "CUMTA") == "9900000000&3C51%~#*$36EDVsdCUMTA"
    assert h_derive_key("1234567890", "CUMTA") == "1234567890&3C51%~#*$36EDVsdCUMTA"
    assert h_derive_key("9900000000", "CUMTB") == "9900000000&3C51%~#*$36EDVsdCUMTB"

    # --- token roundtrip (offline; same AES the native P.c performs) ---
    plaintext = "part0|part1|part2"
    iv_hex_str = "f2474575ccddeeff"  # 16-char IV-string, as P.c consumes it
    forged = forge_token(plaintext, "9900000000", "CUMTA", iv_hex_str)
    assert decrypt_token(forged, "9900000000", "CUMTA") == plaintext

    # observed live: h() on this forged token returns the same pieces
    # [00112233f5f9…1159, f2474575ccddeeff, 9900000000&…CUMTA] — matches
    # token_split + h_derive_key exactly.

    # --- request builders ---
    assert _json.loads(init_request_json("3700001", "dev-1", "CUMTA")) == {
        "agentAccountID": "3700001", "deviceID": "dev-1", "sessionID": 10,
        "zone": "CUMTA", "osType": "ANDROID"}
    assert authorization("9900000000", "dev-1", "CUMTA", "salt0") == \
        "9900000000|dev-1|CUMTA|salt0"

    # --- full plumbing over a forged token (structure per Qd/r.java + M.java)
    # Shape constraint from the [:32]/[32:] splits: g(part1), part2 (raw),
    # init.req and init.resp must all be exactly 48 chars -> 32-char AES-256
    # key + 16-char IV. So part1 and part2 are 48 chars each.
    part0 = "a1b2c3d4e5f60718"
    part1 = "00112233445566778899aabbccddeefffedcba9876543210"  # 48 chars
    part2 = ("f0e1d2c3b4a5968778695a4b3c2d1e0f" * 2)[:48]
    token = forge_token(SALT_DELIMETER.join((part0, part1, part2)),
                        "9900000000", "CUMTA", "0f1e2d3c4b5a6978")
    prep = prepare_init_exchange(token, "9900000000", "CUMTA",
                                 "3700001", "dev-1", "CUMTA")
    enc1 = g_encode(part1, _dt.date(2026, 12, 15))
    assert prep["headers"]["Authorization"] == \
        f"9900000000|dev-1|CUMTA|{g_encode(part0, _dt.date(2026, 12, 15))}"
    assert p_decrypt(prep["body"]["data"], enc1[:32], enc1[32:]) == \
        init_request_json("3700001", "dev-1", "CUMTA")

    # init response decrypt uses RAW part2; gps exchange uses req key/iv and
    # the RAW part0 salt; gps response decrypts with resp key/iv.
    init_resp = {"req": part1, "resp": part2}
    assert parse_init_response(
        p_encrypt("{}", part2[:32], part2[32:]), prep["token_parts"]) == {}
    gps = prepare_gps_exchange(init_resp, prep["token_parts"],
                               "9900000000", "CUMTA", "dev-1",
                               agent_account_id="3700001",
                               zone="CUMTA", source="MAS", destination="SBI",
                               latitude=13.08, longitude=80.27, accuracy=5.0,
                               speed=1.2, registration_id="reg-1",
                               mobile_make="Google", mobile_model="Pixel 6",
                               tkt_type="1", route_id="route-1")
    assert gps["headers"]["Authorization"] == "9900000000|dev-1|CUMTA|" + part0
    assert p_decrypt(gps["body"]["data"], part1[:32], part1[32:]) == \
        gps_check_request_json(
            agent_account_id="3700001", device_id="dev-1", zone="CUMTA",
            source="MAS", destination="SBI", latitude=13.08, longitude=80.27,
            accuracy=5.0, speed=1.2, registration_id="reg-1",
            mobile_make="Google", mobile_model="Pixel 6", tkt_type="1",
            route_id="route-1")
    assert parse_gps_response(
        p_encrypt("ok", part2[:32], part2[32:]), init_resp) == "ok"

    print("selftest: all vectors pass")


if __name__ == "__main__":
    _selftest()
