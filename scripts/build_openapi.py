#!/usr/bin/env python3
"""Turn out/endpoints_raw.json into an OpenAPI 3.0 draft (openapi.json)."""
import json, re, sys, collections

raw = json.load(open(sys.argv[1]))
BASE = "https://api.moving.tech/pilot/app/v2"

def flatten(expr):
    if not isinstance(expr, str):
        return None
    s = expr
    for _ in range(4):
        s = re.sub(r"global\.(?:encodeURIComponent|JSON\.stringify)\(([^()]*)\)", r"\1", s)
    out = []
    s = re.sub(r"\?\.(\w+)", r"{\1}", s)
    for lit, prop, arg in re.findall(r"'((?:[^'\\]|\\.)*)'|\{(\w+)\}|\b(ARG\d?)\b", s):
        if prop: out.append("{%s}" % prop)
        elif arg: out.append("{id}")
        else: out.append(lit)
    return "".join(out).replace('"', "")

def camel(s):
    parts = re.split(r"[^A-Za-z0-9]+", s)
    return parts[0][:1].lower() + parts[0][1:] + "".join(p[:1].upper() + p[1:] for p in parts[1:] if p)

paths = collections.OrderedDict()
seen_ids = collections.Counter()
for e in raw:
    full = flatten(e["url"])
    if not full or not full.startswith("/"):
        continue
    path, _, query = full.partition("?")
    path = path.rstrip("/") or "/"
    params = []
    for p in re.findall(r"\{(\w+)\}", path):
        params.append({"name": p, "in": "path", "required": True, "schema": {"type": "string"}})
    seen = set()
    for q in filter(None, query.split("&")):
        mm = re.match(r"([A-Za-z_][\w.]*)=(.*)$", q)
        if not mm or mm.group(1) in seen:
            continue
        seen.add(mm.group(1))
        params.append({"name": mm.group(1), "in": "query", "required": False, "schema": {"type": "string"}})
    # path params that leaked into query (e.g. '{x}' alone) are ignored
    method = e["method"].lower()
    opid = e["endpoint"] or camel(method + "-" + path)
    seen_ids[opid] += 1
    if seen_ids[opid] > 1:
        opid += str(seen_ids[opid])
    op = {"operationId": opid, "tags": [path.strip("/").split("/")[0] or "root"],
          "parameters": params, "responses": {"200": {"description": "OK"}},
          "x-source-line": e["line"]}
    if e.get("decoder"):
        ent = e["decoder"][len("decode"):]
        op["responses"]["200"]["description"] = "Decoded as " + ent
        op["responses"]["200"]["x-decoder"] = e["decoder"]
    b = e.get("body")
    if b is not None:
        if isinstance(b, dict):
            props = {k: {"description": "from %s" % v} if isinstance(v, str) else {} for k, v in b.items() if k != "..."}
            schema = {"type": "object", "properties": props}
            if "..." in b:
                schema["additionalProperties"] = True
        else:
            schema = {"type": "object", "additionalProperties": True,
                      "description": "request body built from: %s" % b}
        op["requestBody"] = {"content": {"application/json": {"schema": schema}}}
    paths.setdefault(path, {})[method] = op

# --- literal / createRoute routes (second extractor) ---
if len(sys.argv) > 3:
    for x in json.load(open(sys.argv[3])):
        url = x["url"]
        if url in ("/", "/generate_204") or x["method"] == "?":
            continue
        path, _, query = url.partition("?")
        path = re.sub(r":(\w+)", r"{\1}", path).rstrip("/") or "/"
        norm = lambda pp: re.sub(r"\{[^}]*\}", "*", pp)
        m = x["method"].lower()
        if any(m == mm and norm(path) == norm(pp) for pp, v in paths.items() for mm in v):
            continue
        params = [{"name": n, "in": "path", "required": True, "schema": {"type": "string"}} for n in re.findall(r"\{(\w+)\}", path)]
        for q in filter(None, query.split("&")):
            k = q.split("=")[0]
            if k:
                params.append({"name": k, "in": "query", "required": False, "schema": {"type": "string"}})
        op = {"operationId": camel(m + "-" + path), "tags": [path.strip("/").split("/")[0] or "root"],
              "parameters": params, "responses": {"200": {"description": "OK"}},
              "x-source": x["source"], "x-source-line": x["line"]}
        if x.get("has_body") or m in ("post", "put"):
            op["requestBody"] = {"content": {"application/json": {"schema": {"type": "object", "additionalProperties": True}}}}
        paths.setdefault(path, {})[m] = op

hdr = lambda n, d: {"name": n, "in": "header", "required": False, "schema": {"type": "string"}, "description": d}
spec = {
    "openapi": "3.0.3",
    "info": {"title": "Chennai One (CUMTA) mobile API - reverse engineered", "version": "app 3.7.2 (704)",
             "description": "Draft recovered statically from the Hermes bundle by scripts/extract_endpoints.py. "
                            "Query params are over-approximated (optional ones appear as always-present), "
                            "param types are not inferred, and bodies/responses are only named, not typed."},
    "servers": [{"url": BASE}],
    "security": [{"token": []}],
    "components": {
        "securitySchemes": {"token": {"type": "apiKey", "in": "header", "name": "token"}},
        "parameters": {
            "xClientVersion": hdr("x-client-version", "native app version"),
            "xBundleVersion": hdr("x-bundle-version", "JS bundle version (semver), only sent if valid"),
            "xConfigVersion": hdr("x-config-version", "remote config version"),
            "xDevice": hdr("x-device", "brand/model/OS vVersion/deviceId/deviceType"),
            "xPackage": hdr("x-package", "bundle id"),
            "xRnVersion": hdr("x-rn-version", "always '--'"),
            "xLanguage": hdr("x-language", "only for rideBookingRideBookingIdCancellationReasonsGet"),
            "sessionId": hdr("session_id", "app session id"),
            "xSdkAuthorization": hdr("x-sdk-authorization", "only for authSignaturePost"),
        }},
    "paths": paths,
}
json.dump(spec, open(sys.argv[2], "w"), indent=2)
print(sum(len(v) for v in paths.values()), "operations on", len(paths), "paths")
