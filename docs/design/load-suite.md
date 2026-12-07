# Load suite: stress any booking engine, chart it live

Status: agreed 2026-12-05. As of 2026-12-06 (branch `load-suite-panel`, local only, nothing deployed):
- generator `zcbe-load` (`load/`): `run` and `serve` done, used on Hetzner and the Pi (JOURNAL 2026-12-05);
- `serve`: allow-list, caps, **ownership proof** (HTTP `/.well-known/zcbe-challenge` or DNS TXT, checked
  before every test; off unless `--accept-proven-targets`), cool-down per target, audit log, persisted
  results at `GET /results/{id}`. **No login yet**;
- `GET /health` on the Java search node and router (Rust separately; Go and C not yet);
- **web panel** `/load-test` (live chart from SSE, our references by hotel count from the journal,
  shareable result link, published runs), verified locally end to end;
- not done: login, deploying `serve` on the cluster and pointing the public panel at it (step 3 of
  "Order" below needs the author's OK), the target's claimed catalog shape in the result.
Details and what is left: `load/README.md`.

## Goal
The article ends with a challenge ("what does your booking engine do?"). The load suite turns it
into a tool: a reader points it at their own engine, it runs the same requests at the same rate
ladder as ours, and the web charts their searches/s and p99 live, next to our reference machines
(Pi, Hetzner, M3). The same tool measures our own nodes (Java, Go, Rust, C) over HTTP.

## Pieces
1. **Generator `zcbe-load`** (Go): constant-rate ladder until saturation, open-model (no
   coordinated omission), HDR histogram per step. Two modes:
   - `zcbe-load run --target URL ...`: downloadable binary / `docker run`, runs next to the
     system under test (clean numbers, no WAN);
   - `zcbe-load serve`: hosted service **on the Hetzner cluster** (Cloudfleet), receives tests from
     the web and streams metrics over SSE.
2. **Web panel**: live chart (req/s offered vs served, p50/p99, errors), our references beside it,
   a shareable result (JSON + link).
3. **Comparability**: published request set and catalog shape (hotels, plans, nights,
   occupancies); the result states what the target claims to support.

## Hosted service: rules
- **Target ownership proof** before any load (as ACME): a token served at
  `/.well-known/zcbe-challenge` or a DNS TXT record. No proof, no load. Our own nodes are exempt.
- Login (GitHub or email), caps on rate and duration per test, cool-down per target, audit log.
- Network honesty: measure RTT first and show it apart; the result says where it ran from
  (e.g. "Hetzner, RTT 18 ms").
- Capacity: one small node generates tens of thousands of req/s; above that use the binary or
  several pods.

## Order
1. Generator, used on our nodes: Hetzner, then the Pi over the LAN.
2. Web panel with our data.
3. Hosted public service with ownership proof: opened only with the author's OK.

## Engine behind the public demo (agreed 2026-12-05)
The node that answers searches on Hetzner is the fastest port, **Rust** (C is as fast but its
hand-written HTTP parser faces the internet; Rust gives memory safety where untrusted input is
parsed). Java stays the reference implementation (golden data), the write side and the backoffice.
Before the switch the Rust node needs:
1. v3 parity: exactly the v3 golden results;
2. events: consume snapshots and inventory from Kafka and swap the catalog without locks;
3. the same contract as `search-node`: `/v2/hotel/available`, pagination, 503 on overload, errors.
Both engines can sit behind the router (`?engine=java|rust`) so a reader sees the difference live;
the demo README says why Rust (~1.4× Java per core, not an order of magnitude: Java is still not the
bottleneck).
Status 2026-12-06 (branch `rust-node-events`): 1–3 done and checked against the Java node on a real
Kafka (ports/rust/README.md, `kafka-it.py`); the router takes `-Dzcbe.shards.rust` for `?engine=rust`.
