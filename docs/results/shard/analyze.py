#!/usr/bin/env python3
"""Summary of a vegeta run of the sharding benchmark (vegeta encode --to json on stdin).

  vegeta encode --to json < run.bin | analyze.py LABEL SIZES DURATION_S

SIZES = destination sizes of the synthetic catalog (zcbe.hotels syntax, e.g. 25,100,400*24).
Prints one JSON line: offered/served rate, status codes, client latency p50/p99 (ms), and per
destination size the server-side computeNanos p50/p99 (µs) and µs per hotel evaluated.
"""
import base64
import json
import re
import sys
from collections import defaultdict

COMPUTE = re.compile(rb'"computeNanos":(\d+)')
EVALUATED = re.compile(rb'"hotelsEvaluated":(\d+)')
DEST = re.compile(r"destination=(\d+)")


def sizes(spec):
    if "*" in spec:
        base, times = spec.split("*")
        return sizes(base) * int(times)
    return [int(x) for x in spec.split(",")]


def pct(xs, p):
    if not xs:
        return None
    xs = sorted(xs)
    return xs[min(len(xs) - 1, int(p / 100.0 * len(xs)))]


def main():
    label, spec, duration = sys.argv[1], sizes(sys.argv[2]), float(sys.argv[3])
    codes = defaultdict(int)
    lat = []
    per = defaultdict(lambda: {"lat": [], "compute": [], "hotels": 0})
    errors = defaultdict(int)
    n = 0
    for line in sys.stdin:
        r = json.loads(line)
        n += 1
        codes[r["code"]] += 1
        if r.get("error"):
            errors[r["error"].split(": ")[-1][:60]] += 1
        if r["code"] != 200:
            continue
        lat.append(r["latency"])
        d = int(DEST.search(r["url"]).group(1))
        body = base64.b64decode(r.get("body") or "")
        c = COMPUTE.search(body)
        e = EVALUATED.search(body)
        k = per[spec[d]]
        k["lat"].append(r["latency"])
        if c and e:
            k["compute"].append(int(c.group(1)))
            k["hotels"] += int(e.group(1))
    out = {
        "label": label,
        "requests": n,
        "offered_per_s": round(n / duration),
        "ok_per_s": round(codes.get(200, 0) / duration),
        "codes": dict(codes),
        "p50_ms": round(pct(lat, 50) / 1e6, 3) if lat else None,
        "p99_ms": round(pct(lat, 99) / 1e6, 3) if lat else None,
        "by_size": {},
        "errors": dict(sorted(errors.items(), key=lambda e: -e[1])[:3]),
    }
    total_compute = total_hotels = 0
    for size in sorted(per):
        k = per[size]
        cs = k["compute"]
        total_compute += sum(cs)
        total_hotels += k["hotels"]
        out["by_size"][size] = {
            "n": len(k["lat"]),
            "p50_ms": round(pct(k["lat"], 50) / 1e6, 3),
            "p99_ms": round(pct(k["lat"], 99) / 1e6, 3),
            "compute_p50_us": round(pct(cs, 50) / 1e3, 1) if cs else None,
            "compute_p99_us": round(pct(cs, 99) / 1e3, 1) if cs else None,
            "us_per_hotel": round(sum(cs) / 1e3 / k["hotels"], 3) if k["hotels"] else None,
        }
    out["us_per_hotel"] = round(total_compute / 1e3 / total_hotels, 3) if total_hotels else None
    print(json.dumps(out))


if __name__ == "__main__":
    main()
