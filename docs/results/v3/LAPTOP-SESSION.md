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
