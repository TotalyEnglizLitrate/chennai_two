#!/usr/bin/env python3
"""Dump mitmproxy flows touching api.moving.tech to JSON (request+response bodies)."""
import sys, json
from mitmproxy import io as mio

out = []
with open(sys.argv[1], "rb") as f:
    reader = mio.FlowReader(f)
    for flow in reader.stream():
        try:
            req = flow.request
            if "api.moving.tech" not in req.pretty_host:
                continue
            resp = flow.response
            out.append({
                "method": req.method,
                "url": req.pretty_url,
                "req_headers": dict(req.headers),
                "req_body": req.get_text(strict=False) if req.raw_content else None,
                "status": resp.status_code if resp else None,
                "resp_headers": dict(resp.headers) if resp else None,
                "resp_body": resp.get_text(strict=False) if resp and resp.raw_content else None,
            })
        except Exception as e:
            out.append({"error": str(e)})
json.dump(out, open(sys.argv[2], "w"), indent=2)
print(len(out), "flows written")
