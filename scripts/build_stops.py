#!/usr/bin/env python3
"""Slim the route-master snapshot (public CDN file) down to bus stops for the
logged-out map: web/public/stops.json.

The snapshot URL comes from `GET /assetManifest` (needs a login token) -- pass
it as the first argument, or a local copy of the file.
usage: build_stops.py <snapshot-url-or-file>
"""
import json, sys, urllib.request

src = sys.argv[1]
raw = urllib.request.urlopen(src, timeout=60).read() if src.startswith("http") else open(src, "rb").read()
stops = [
    {k: s[k] for k in ("cd", "nm", "lt", "ln", "pf", "vt") if k in s}
    for s in json.loads(raw)["ss"]
    if s["vt"] == "BUS"
]
out = "web/public/stops.json"
json.dump(stops, open(out, "w", encoding="utf-8"), separators=(",", ":"), ensure_ascii=False)
print(f"{len(stops)} bus stops -> {out}")
