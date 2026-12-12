#!/usr/bin/env python3
"""Extract RTK Query endpoints from hermes-dec output.

For each `query` function that builds {'url':..., 'method':...} we run a tiny
straight-line symbolic evaluator over its decompiled body to rebuild the URL
template, and report the body expression and request property names.
Branches are ignored (later assignments win), so optional query params are
over-approximated: treat the output as a spec draft, not gospel.
"""
import json, re, sys

src = open(sys.argv[1], encoding="utf-8", errors="replace").read().split("\n")
URL_RE = re.compile(r"= \{'url': null(?:, 'method': '([A-Z]+)')?(, 'body': null)?(?:, '[a-zA-Z]+': (?:null|[^,}]+))*\};")
QUERY_RE = re.compile(r"// Original name: query\b")
NAME_RE = re.compile(r"^\s*r\d+ = \{'([A-Za-z0-9_]+)': null\};")
NAME2_RE = re.compile(r"^\s*r\d+ = \{'([A-Za-z0-9_]+)': null(?:, '[A-Za-z0-9_]+': null)*\};")

A = re.compile
ASSIGN_ARG = A(r"^\s*(r\d+) = a(\d);")
ASSIGN_PROP = A(r"^\s*(r\d+) = (r\d+)\.([A-Za-z_$][\w$]*);")
ASSIGN_STR = A(r"^\s*(r\d+) = '((?:[^'\\]|\\.)*)';")
ASSIGN_NUM = A(r"^\s*(r\d+) = (-?\d+(?:\.\d+)?);")
ASSIGN_REG = A(r"^\s*(r\d+) = (r\d+);")
ASSIGN_ADD = A(r"^\s*(r\d+) = (r\d+) \+ (r\d+);")
ASSIGN_CALL = A(r"^\s*(r\d+) = (r\d+)\.bind\((r\d+)\)\(([^)]*)\);")
ASSIGN_IDXCALL = A(r"^\s*(r\d+) = (r\d+)\[(r\d+)\]\(([^)]*)\);")
ASSIGN_OBJ = A(r"^\s*(r\d+) = (\{.*\});")
ASSIGN_GLOBAL = A(r"^\s*(r\d+) = global;")
SET_IDX = A(r"^\s*(r\d+)\[(\d+)\] = (r\d+);")
SET_KEY = A(r"^\s*(r\d+)\['([^']+)'\] = (r\d+);")
ASSIGN_SPREAD = A(r"^\s*(r\d+) = copyDataProperties\((r\d+), (r\d+)\);")


def ev(seg, argname="p"):
    R = {}
    objs = {}  # reg -> dict of key/idx -> expr
    url = body = None
    def g(r):
        return R.get(r, r)
    for l in seg:
        m = ASSIGN_ARG.match(l)
        if m:
            R[m.group(1)] = "ARG" if m.group(2) == "0" else "ARG%s" % m.group(2); continue
        m = ASSIGN_GLOBAL.match(l)
        if m: R[m.group(1)] = "global"; continue
        m = ASSIGN_PROP.match(l)
        if m:
            base = g(m.group(2)); prop = m.group(3)
            R[m.group(1)] = "{%s}" % prop if base == "ARG" else "%s.%s" % (base, prop); continue
        m = ASSIGN_STR.match(l)
        if m: R[m.group(1)] = "'%s'" % m.group(2); continue
        m = ASSIGN_NUM.match(l)
        if m: R[m.group(1)] = m.group(2); continue
        m = ASSIGN_ADD.match(l)
        if m:
            a, b = g(m.group(2)), g(m.group(3))
            R[m.group(1)] = "(%s + %s)" % (a, b); continue
        m = ASSIGN_CALL.match(l)
        if m:
            fn = g(m.group(2)); args = [g(x.strip()) for x in m.group(4).split(",") if x.strip()]
            thiz = g(m.group(3))
            if fn.endswith(".concat") and "HermesInternal" in fn:
                R[m.group(1)] = "(" + " + ".join([thiz] + args) + ")"
            else:
                R[m.group(1)] = "%s(%s)" % (fn, ", ".join(args)); continue
            continue
        m = ASSIGN_IDXCALL.match(l)
        if m and g(m.group(3)).endswith(".concat"):
            args = [g(x.strip()) for x in m.group(4).split(",") if x.strip()]
            R[m.group(1)] = "(" + " + ".join(args) + ")"; continue
        m = ASSIGN_SPREAD.match(l)
        if m: objs.setdefault(m.group(2), {})["..."] = g(m.group(3)); continue
        m = ASSIGN_OBJ.match(l)
        if m:
            keys = re.findall(r"'([^']+)': ", m.group(2))
            objs[m.group(1)] = {k: None for k in keys}
            R[m.group(1)] = "obj:" + m.group(1)
            continue
        m = SET_IDX.match(l)
        if m:
            o = m.group(1)
            if o in objs:
                keys = [k for k in objs[o] if k != "..."]
                idx = int(m.group(2))
                if idx < len(keys): objs[o][keys[idx]] = g(m.group(3))
            continue
        m = SET_KEY.match(l)
        if m:
            objs.setdefault(m.group(1), {})[m.group(2)] = g(m.group(3)); continue
        m = ASSIGN_REG.match(l)
        if m: R[m.group(1)] = g(m.group(2)); continue
        m = re.match(r"^\s*(r\d+) = ", l)
        if m: R[m.group(1)] = "?"
    return R, objs


def obj_expr(objs, ref, depth=0):
    if not ref.startswith("obj:") or depth > 3:
        return ref
    d = objs.get(ref[4:], {})
    return {k: obj_expr(objs, v, depth + 1) if isinstance(v, str) else v for k, v in d.items()}

out = []
for i, line in enumerate(src):
    m = URL_RE.search(line)
    if not m or "goBack" in line or "'type'" in line:
        continue
    method = m.group(1) or "GET"
    j = i
    while j > max(0, i - 600) and not QUERY_RE.search(src[j]):
        j -= 1
    if not QUERY_RE.search(src[j]):
        continue
    e = i
    while e < min(len(src) - 1, i + 400) and not re.match(r"^\s*return r\d+;", src[e]):
        e += 1
    seg = src[j + 1:e + 1]
    name = None
    for k in range(j - 1, max(0, j - 15), -1):
        nm = NAME_RE.match(src[k])
        if nm and nm.group(1) not in ("query", "mutation"):
            name = nm.group(1); break
    R, objs = ev(seg)
    ro = re.match(r"^\s*(r\d+) = ", src[i]).group(1)
    o = objs.get(ro, {})
    keys = re.findall(r"'([^']+)': ", re.search(r"\{.*\}", src[i]).group(0))
    url = o.get("url"); body = o.get("body")
    # objects store index->key mapping under keys with None until set; handle idx assignments by position
    url_e = obj_expr(objs, url) if isinstance(url, str) else url
    body_e = obj_expr(objs, body) if isinstance(body, str) else body
    decoder = None
    for k in range(e, min(len(src), e + 120)):
        if QUERY_RE.search(src[k]) or "'endpoints': null" in src[k]:
            break
        dm = re.search(r"= r\d+\.(decode[A-Za-z0-9_]+);", src[k])
        if dm:
            decoder = dm.group(1); break
    out.append({"line": i + 1, "endpoint": name, "method": method,
                "url": url_e, "body": body_e, "decoder": decoder})
json.dump(out, open(sys.argv[2], "w"), indent=1)
print(len(out), "endpoints;", sum(1 for x in out if x["url"]), "with url")
