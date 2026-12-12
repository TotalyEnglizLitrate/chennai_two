#!/usr/bin/env python3
"""Merge real captured request/response bodies (out/captured_flows.json) into
openapi.json as inferred JSON Schemas. Only structure/types are kept -- no
literal values from the capture (which contains the operator's real phone
number, OTP, device IDs and home-area GPS) are copied into the spec.
"""
import json, re, sys
from urllib.parse import urlparse

def schema_of(v, depth=0):
    if depth > 6:
        return {}
    if v is None:
        return {"nullable": True}
    if isinstance(v, bool):
        return {"type": "boolean"}
    if isinstance(v, int):
        return {"type": "integer"}
    if isinstance(v, float):
        return {"type": "number"}
    if isinstance(v, str):
        return {"type": "string"}
    if isinstance(v, list):
        if not v:
            return {"type": "array", "items": {}}
        return {"type": "array", "items": schema_of(v[0], depth + 1)}
    if isinstance(v, dict):
        return {"type": "object", "properties": {k: schema_of(vv, depth + 1) for k, vv in v.items()}}
    return {}

flows = json.load(open(sys.argv[1]))
spec = json.load(open(sys.argv[2]))
BASE = spec["servers"][0]["url"]

merged_req = merged_resp = 0
for f in flows:
    if f.get("error") or not f["url"].startswith(BASE):
        continue
    path = urlparse(f["url"]).path[len(urlparse(BASE).path):]
    path_segs = [s for s in path.split("/") if s]

    def segs_match(spec_path):
        spec_segs = [s for s in spec_path.split("/") if s]
        if len(spec_segs) != len(path_segs):
            return False
        return all(ss.startswith("{") or ss == ps for ss, ps in zip(spec_segs, path_segs))

    op = None
    for sp, methods in spec["paths"].items():
        if segs_match(sp):
            op = methods.get(f["method"].lower())
            if op:
                break
    if not op:
        continue
    if f.get("req_body"):
        try:
            body = json.loads(f["req_body"])
        except Exception:
            continue
        op.setdefault("requestBody", {"content": {"application/json": {"schema": {}}}})
        op["requestBody"]["content"]["application/json"]["schema"] = schema_of(body)
        op["requestBody"]["x-source"] = "captured traffic (types only, values redacted)"
        merged_req += 1
    if f.get("status") and f.get("resp_body"):
        try:
            body = json.loads(f["resp_body"])
        except Exception:
            continue
        code = str(f["status"])
        op["responses"].setdefault(code, {"description": "captured"})
        op["responses"][code]["content"] = {"application/json": {"schema": schema_of(body)}}
        op["responses"][code]["x-source"] = "captured traffic (types only, values redacted)"
        merged_resp += 1

json.dump(spec, open(sys.argv[3], "w"), indent=2)
print(f"merged {merged_req} request bodies, {merged_resp} response bodies")
