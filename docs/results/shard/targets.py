#!/usr/bin/env python3
"""vegeta targets for the sharding benchmark: random searches spread uniformly over destinations.

  targets.py OUT N SEED ROUTE [ROUTE ...]
  ROUTE = <destinations>=<base url>, e.g. 0-17=http://shard-0.zcbe:8080  (one per shard, or one
          route for the router: 0-71=http://router.zcbe:8080)

Each request: a destination drawn uniformly from all routed destinations, check-in uniform over
2027 (so the stay ends inside the horizon), 3/7/14 nights, occupancy 2 / 2-8 / 3 / 2-5-9,
bookingDate 2026-12-01, limit=1 (every hotel is still evaluated; small responses). Deterministic.

MIX=jmh in the environment: the request mix of the JMH SearchBenchmark instead (RequestMix:
7 nights, 2 adults, booking lead 0-180 days on its leisure curve, channel/market mix, 10 % two
rooms), to compare the HTTP path with the in-process figures.
"""
import os
import datetime
import random
import sys


def destinations(spec):
    out = []
    for part in spec.split(","):
        if "-" in part:
            a, b = part.split("-")
            out.extend(range(int(a), int(b) + 1))
        else:
            out.append(int(part))
    return out


def lead(rnd):
    p = rnd.random()
    if p < 0.2:
        return rnd.randrange(8)
    if p < 0.5:
        return 8 + rnd.randrange(23)
    if p < 0.8:
        return 31 + rnd.randrange(60)
    return 91 + rnd.randrange(90)


def jmh_like(rnd, base, d, first):
    checkin = first + datetime.timedelta(days=rnd.randrange(0, 365 - 7 + 1))
    checkout = checkin + datetime.timedelta(days=7)
    booking = checkin - datetime.timedelta(days=lead(rnd))
    ch = rnd.random()
    channel = 0 if ch < 0.45 else 1 if ch < 0.60 else 2 if ch < 0.90 else 3
    market = 1 if rnd.random() < 0.3 else 0
    rooms = 2 if rnd.random() < 0.1 else 1
    return (f"GET {base}/v2/hotel/available?destination={d}&checkin={checkin}&checkout={checkout}"
            f"&occupancy=2&bookingDate={booking}&channel={channel}&market={market}&rooms={rooms}&limit=1\n\n")


def main():
    out, n, seed = sys.argv[1], int(sys.argv[2]), int(sys.argv[3])
    routes = []
    for r in sys.argv[4:]:
        spec, base = r.split("=", 1)
        routes.extend((d, base) for d in destinations(spec))
    rnd = random.Random(seed)
    first = datetime.date(2027, 1, 1)
    occupancies = ["2", "2-8", "3", "2-5-9"]
    with open(out, "w") as f:
        for _ in range(n):
            d, base = rnd.choice(routes)
            if os.environ.get("MIX") == "jmh":
                f.write(jmh_like(rnd, base, d, first))
                continue
            nights = rnd.choice([3, 7, 14])
            checkin = first + datetime.timedelta(days=rnd.randrange(0, 365 - nights))
            checkout = checkin + datetime.timedelta(days=nights)
            f.write(f"GET {base}/v2/hotel/available?destination={d}&checkin={checkin}&checkout={checkout}"
                    f"&occupancy={rnd.choice(occupancies)}&bookingDate=2026-12-01&limit=1\n\n")


if __name__ == "__main__":
    main()
