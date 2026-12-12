#!/usr/bin/env python3
"""Extract literal-URL requests and createRoute() registrations from out/bundle.js."""
import json, re, sys
src = open(sys.argv[1], encoding="utf-8", errors="replace").read().split("\n")
out = []
LIT = re.compile(r"\{'url': '(/[^']*)'(?:, 'method': '([A-Z]+)')?(, 'body': null)?")
for i, l in enumerate(src):
    m = LIT.search(l)
    if m:
        out.append({"line": i + 1, "source": "literal", "method": m.group(2) or "GET", "url": m.group(1), "has_body": bool(m.group(3))})
CR = re.compile(r"^\s*(r\d+) = '(/[^']*)';")
CALL = re.compile(r"\.bind\(r\d+\)\((r\d+), (r\d+),")
for i, l in enumerate(src):
    m = CR.match(l)
    if not m or i + 1 >= len(src):
        continue
    c = CALL.search(src[i + 1])
    if not c or c.group(2) != m.group(1):
        continue
    meth = None
    for k in range(i, max(0, i - 40), -1):
        mm = re.match(r"^\s*%s = '([A-Z]+)';" % c.group(1), src[k])
        if mm: meth = mm.group(1); break
    out.append({"line": i + 1, "source": "createRoute", "method": meth or "?", "url": m.group(2)})
json.dump(out, open(sys.argv[2], "w"), indent=1)
print(len(out), "literal/createRoute routes")
