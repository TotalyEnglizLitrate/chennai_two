"""mitmdump addon-free script: run as `mitmdump -r file -s this.py` is wrong (we want to read, not record live).
Instead use: mitmdump -nr capture/chennai.flow --set flow_detail=... is lossy; this script reads flows directly."""
import sys, json
from mitmproxy import io as mio

def run():
    path_in, path_out = sys.argv[-2], sys.argv[-1]
    out = []
    with open(path_in, "rb") as f:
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
    json.dump(out, open(path_out, "w"), indent=2)
    print(len(out), "flows written", file=sys.stderr)

run()
