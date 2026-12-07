# Laptop session, 2026-12-05 (parallel to the office session)

Two Claude sessions worked on model v3 on 2026-12-05 without being able to talk to each other: the
**office** session (ports Go/C/Rust/Wasm on v3, write model and projection v3, then backoffice v3,
API) and this **laptop** session. To avoid conflicts the laptop session works on branch
`v3-laptop` (from `model-v3` at `16af67d`) and only on what the office plan did not list:

1. performance of v3 against v2 (measurement, profile, fast paths);
2. the load suite generator `zcbe-load` (docs/design/load-suite.md);
3. HTTP tests on Hetzner.

This file is the log to compare with the office session's work. Every measurement also goes to
docs/results/JOURNAL.md.

## Log

| time | what | result |
|---|---|---|
| 10:33–11:00 | v2 (`main` 4d7e2c3) vs v3 (3b2cd2c) latency, interleaved ×2, noisy laptop | v3 +15–34 % p50 in cache (10–100 hotels), noise at 1000 |
| 11:05 | async-profiler v2 vs v3, 100 hotels | new costs: offerConditions, matchingLine, lineInventory |
| 11:10 | fast paths (offPlain, poolRoomDirect), golden byte-identical | 100 hotels +24 % → +11 %; 10 hotels unchanged (+30 %) |
| 11:15 | port agents (Go/Rust/C) started, then stopped: the office had pushed the three ports | nothing kept |
| 11:20 | fast paths pushed to `model-v3` (16af67d) on top of the office commits | |
| 11:25 | office email #8 read: ports v3 done, projection v3, price simulator; it leaves engine performance to this session | |
| 11:18–11:25 | 3rd fast path (plan money without calls), interleaved ×3 | no gain: reverted, logged as failed attempt |
| 11:00–11:25 | `zcbe-load` generator (agent, `load/`, Go, no deps): run ladder (open model), live ticks, hosted `serve` with allow-list | tests pass (race), cherry-picked as bed64c5 |
| 11:26 | first real run: laptop → public demo over the internet | 25/s OK, 50/s → 429: the demo's 20 req/s per-client limit; RTT 125 ms |
| 11:27 | Hetzner cluster | blocked: Cloudfleet token expired, needs the user's login |
| 11:28–11:33 | 4th fast path: per-line free-sale/on-request and per-room stop flags | 10 hotels +26 % → +14 %, 100 hotels +15 % → +12 %: kept |
| 11:30 | Hetzner: bench namespace `zcbe-bench`, search node on a dedicated cx23, zcbe-load pod on another node (NodePool at its 20-CPU limit: only one new node) | |
| 11:36–11:41 | 5th fast path: per-plan "open audience" flag in planSellable | no gain beyond noise: reverted |
| 11:35–11:50 | Hetzner HTTP, v2 node (cx23 dedicated, 2 threads): see JOURNAL | **TCP_NODELAY missing in the Java node** (+40 ms per request on Linux loopback) |
| 11:51–11:58 | browser review of the office's backoffice screens (local backoffice on :8095, seed data) | notes below |

## Review of the office's v3 screens (11:55, Chrome, backoffice from `model-v3` 4b0c0ae, seed data)

The office session could not open them in a browser (its Chrome could not reach its localhost).

**Price simulator** (`/simulator/0`, from the hotel page's "…" menu): renders; validated the engine's
answers on hotel 0, arrival 2027-01-31, 7 nights, booked 2026-12-05:
- `2+5`: NRF DBL SA, net 533.40 + taxes 21.00 = 554.40 EUR; night by night 69.00 + child 7.20 = 76.20 × 7 ✓;
  "Every option" lists 56 options cheapest first (FLEX DBL SA 623.70, NRF DBL AD 632.80, …) ✓.
- `2; 2+5,9` (mixed): 2 adults → DBL SA 483.00 | 2 adults + 5, 9 → FAM SA 908.60, net 1,391.60,
  taxes 42.00, header total 1,433.60 ✓.

Findings (UX, none blocks):
1. Mixed request: header says **"Available options 0"** while there is an answer, and "Every option"
   and "Night by night" stay empty without saying why (valuate refuses mixed options by design):
   show "per-room breakdown not available for mixed occupancies" or value each room with
   `valuateRoom`.
2. Header "Room and board" shows only the first room for a mixed answer (DBL SA).
3. The **Simulate** button is at the very bottom, below the answer tables: after the first run the
   user scrolls past the results to re-run. Put it next to the request (or run on Enter).
4. "Every option" opens collapsed in a single "Options" group (one click to see anything); the
   grouping adds nothing with one group.

**Contract terms (v3)** (`/terms/0`): renders; with the seed data every section is empty
("Every tariff is sold to anyone", "No v3 offers"), counters 0. Same single-group pattern in each
table. Not tried: Validate / Publish (they write to the local database only, but there was no v3
document to publish).
| 11:45–12:05 | Hetzner HTTP v2 vs v3 with nodelay, loopback and cross-node | same capacity: HTTP/network bound (2,000/s loopback, ~1,000/s cross-node at 100 hotels) |
| 12:05 | `SearchNode`/`Router` set `sun.net.httpserver.nodelay=true` by default | built, tests pass |
| 12:06 | `zcbe-bench` namespace deleted | |
| 12:20 | merged `v3-laptop` into `model-v3` (user's OK), full build + Go tests, pushed; PR #1 CI green on it | |
| 12:40 | public demo search node 0.1.6 (main + TCP_NODELAY only), user's OK | no measurable change for the demo's clients (see JOURNAL) |
| 13:00 | local `ports/golden` was stale (gitignored, format 1): regenerated from the merged build | anyone running ports locally must regenerate it |
| 13:10– | Hetzner: Rust vs Java node, same golden catalog, generator on its own cx23 (NodePool limit now 24) | running |
| 14:00–14:50 | Hetzner Rust vs Java node (golden catalog), loopback and cross-node | equal at 100 hotels (≥ 4,000/s); 1000 hotels Java 600/s, Rust 600 → 700/s with today's changes; cross-node between this node pair broken (5–10 ms RTT) |
| 14:15–14:40 | Rust in process: v3 is +58 % over Rust v2 (Java +12 %) | ported Java's 4 fast paths (−3 %) + `#[inline(always)]` on 8 hot rules (−7 %); golden tests pass |
| 14:50 | `zcbe-bench` deleted | |
| 15:00–16:30 | requests per CPU-second (`/v2/admin/cpu` in Java and Rust nodes, columns in zcbe-load); Hetzner Skylake run | 100 h: Rust 1.2–1.6× Java; 1000 h: equal, ~6 ms CPU per request (memory bound) |
| 16:00–16:25 | no-winner skip of bound pricing, Java + Rust | no gain on a very busy laptop: reverted |
| 16:40–18:10 | data layout on Hetzner Skylake: day-major cal, block-major bounds, day-major allotment, warm-ahead reads (JMH + HTTP req/CPU-s, A/B ×3) | JMH up to −10 % (7n A2), HTTP full mix ±0: all reverted; misses are in the many small objects per hotel |
| 18:10–19:30 | diagnostic before a "contiguous block per hotel": phases of a 1000-hotel search (EPYC) | small arrays ≤ 13 % of the misses; block not started (user agreed) |
| 19:30–21:20 | oracle (frozen ReferenceRules/Valuator/Search), FastPathAgainstOracleTest, PIT (76 % → 91.5 %), random golden section; Pi 1 over HTTP (search-node for Java 11) | found and fixed an offer-bound rounding bug in Java, Go, Rust, C; Pi ~40 req/s over HTTP |
| 21:20–22:00 | public demo to v3: backoffice + search node 0.2.0, V6 migration, reset/republish, wasm v3 on Netlify; Rust `rateId` used the catalog position | demo live on v3 with the bound fix; checks through the proxy and in a browser |
| 2026-12-06 17:00–17:40 | load suite (branch `load-suite-panel`): `GET /health` on Java node + router; `zcbe-load serve` ownership proof (HTTP/DNS token, default closed), cool-down, audit log, persisted results `GET /results/{id}`; web panel `/load-test` (live SVG charts from SSE, references from the journal, shareable result) | Go/Java tests pass; end to end locally (Java node + serve + `astro dev`, Chrome): live run, shared result, published Pi/EPYC runs, proof flow 403 → token → test; nothing deployed |
| 2026-12-06 | backoffice UX (branch `backoffice-ux`): price simulator mixed rooms (count, every room, per-room nights with valuateRoom, notice), Simulate in the header + Enter, single-group grids untitled; startup republish/seed vs demo reset made safe | 47 backoffice tests; checked in Chrome on a local backoffice, prices unchanged (554.40 / 1,433.60 EUR) |
| 2026-12-06 16:30–18:30 | Rust node ready to replace search-node (branch `rust-node-events`): Kafka feed (rskafka), contract parity incl. valuation, `/health`, router `?engine=`, Dockerfile, `kafka-it.py` vs the Java node | golden 3169/3169; 1254 (160 hotels) and 1604 (1660 hotels) requests equal to Java byte for byte; live stop sale / price visible in 2–5 ms; bootstrap 1660 hotels Rust 2.4–4.5 s vs Java 10.5 s |
| 2026-12-06 18:00–18:45 | demo: backoffice + Java node 0.3.0, Rust node (zcbe-rust, `?engine=rust`), load-test service + targets on their own cx23, site redeployed | Rust = Java on first check; public smoke test 2,000 req/s served on Rust target (100 hotels) |
| 2026-12-06 18:30 | load test 0.1.1: stop a running test (only its starter), one test at a time visible to every panel; deployed | checked live on 2026-12-07 |
| 2026-12-07 07:40–08:30 | Java vs Rust through the public panel API (3 destinations × 2 runs); Rust `validate` ported + Java/Rust parity fuzz; nodes 0.3.1; load machine on demand (`zcbe-load gate` 0.2.0, warm-up) | Rust +16 % req/CPU-s at 100 hotels, +10 % at 500, +5 % at 1000; cold Java failed its first test at 500 req/s, warmed 2,000 clean; 100k corruptions equal; 3 decode bugs fixed in Java/Rust/C |
