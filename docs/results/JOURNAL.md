# Results journal

Every measurement run, in order, so model versions and machines can be compared.
Raw outputs live next to this file (`phase*-*.md`, JMH JSON under `phase3/`).

**Model versions**
- **v1 (simple)**: one rate per room × board × day, per-room pricing with extra adult and child %,
  allotment, min stay / release checked every night, closed to arrival, hotel stop sales, two offer
  kinds (early booking, long stay; best wins, whole stay). Phases 1–3.
- **v2 (complete)**: rate plans, three pricing modes, dictionary-encoded prices and restrictions,
  full restriction set, packages, conditional/combinable offers, markup/commission, taxes,
  cancellation policies, multi-room. Phase 1b (in progress).

**Machines**
| label | CPU | cores used | RAM | JVM |
|---|---|---|---|---|
| `local-m3max` | Apple M3 Max | 1–10 performance cores | 36 GiB | Corretto 26.0.2 (C2) |
| `hetzner-cx23` | Intel Xeon (Skylake), shared vCPU, dedicated node; AMD EPYC-Rome on the `-v2opt` and `-v2base-epyc` runs (Hetzner does not fix the CPU of the type) | 1–2 | 4 GB (2 GiB pod) | Temurin 25.0.5.1 LTS (C2) |
| `pi1` | Raspberry Pi 1 Model B rev 2, ARMv6 700 MHz | 1 | 512 MB (426 usable) | Zulu 11.0.33.1, Client VM (C1 only) |

---

## 2026-11-28 · Phase 2 · v1 · memory footprint · local-m3max
`docs/results/phase2-footprint.md`. 106,060 B per hotel (8 rooms × 4 boards × 365 days);
analytical, JOL and heap delta agree within 0.02 %. 2A × 7 nights: 73.5 % of hotels available.

## 2026-11-28 · Phase 3 · v1 · full matrix (partial) · local-m3max
`docs/results/phase3-full-local-partial.md`. Latency, throughput, page and gc for 45 scenarios;
scaling not run (stopped: superseded by the `article` profile). During ~3 minutes of this run an SD
card was being written on the same machine (latency of 1000 hotels × 14 nights, first throughput
scenarios): treat those rows with care.

Findings:
- Search is memory-bound: 100–180 ns/hotel while the destination fits in CPU caches (10–100 hotels),
  ~430 ns/hotel at 1000 hotels (100 MB).
- Skipping the extra-adult array when nobody pays supplements cut 2A latency 28–37 %.
- `gc.alloc.rate.norm` 2–5 B/op equals the JMH harness floor (control benchmark allocating nothing
  reports the same B/op per µs): the search itself allocates 0 bytes (also asserted by a unit test).

## 2026-11-28 · Phase 3 · v1 · `article` profile · local-m3max, hetzner-cx23, pi1
`docs/results/phase3-article-<label>.md` (raw JMH JSON in `phase3/`). Same benchmark jar logic; the
pi1 jar is built with `-Ppi` (Java 11 bytecode) and only generates the 10- and 100-hotel destinations.

**Latency per search, 1 thread, 2 adults** (mean / p99, µs; searches per second per core = 1 / mean):

| destination × nights | local-m3max | hetzner-cx23 | pi1 |
|---|---|---|---|
| 10 × 3 | 0.94 / 1.46 (1.07 M/s) | 4.85 / 18.3 (206 k/s) | 257 / 583 (3,889/s) |
| 10 × 7 | 1.36 / 2.25 (738 k/s) | 5.47 / 20.0 (183 k/s) | 299 / 648 (3,343/s) |
| 10 × 14 | 1.87 / 3.42 (534 k/s) | 7.08 / 25.8 (141 k/s) | 381 / 823 (2,625/s) |
| 100 × 3 | 9.78 / 16.5 (102 k/s) | 73.8 / 219 (13.5 k/s) | 2,314 / 11,670 (432/s) |
| 100 × 7 | 14.6 / 25.6 (68 k/s) | 93.2 / 278 (10.7 k/s) | 2,518 / 12,741 (397/s) |
| 100 × 14 | 20.2 / 34.9 (50 k/s) | 111 / 290 (9.0 k/s) | 2,826 / 13,928 (354/s) |
| 1000 × 3 | 415 / 837 (2,409/s) | 1,458 / 2,986 (686/s) | — (RAM) |
| 1000 × 7 | 449 / 1,037 (2,229/s) | 1,946 / 4,031 (514/s) | — |
| 1000 × 14 | 506 / 1,378 (1,977/s) | 1,943 / 5,145 (515/s) | — |

Per hotel evaluated: M3 ~100–150 ns (in cache) to ~450 ns (1000 hotels, out of cache); cx23
~0.5–1.9 µs; pi1 ~25–30 µs. Occupancy 2A+2N / 3A is ~15–30 % cheaper than 2A (fewer rooms fit).

**Valuation grid of the first 10 results** adds 0.4 µs (100 hotels) to 9 µs (1000) on the M3: the
breakdown is computed only for what is shown, and it costs ~1 % of the search.

**Allocation (`-prof gc`)**: B/op divided by µs/op is identical for the search and for the control
benchmark that allocates nothing (0.0035 on cx23): the search allocates 0 bytes; `gc.count` = 0.

**Scaling** (throughput, 7 nights, 2A; efficiency = per-thread throughput vs 1 thread):

| | M3, 10 hotels, 10 threads | M3, 1000 hotels, 10 threads | cx23, 10 hotels, 2 threads | cx23, 1000 hotels, 2 threads |
|---|---|---|---|---|
| lock-free | **6.21 M/s, 83 %** | **25.2 k/s, 111 %** | 358 k/s, 93 % | 1,024/s, 91 % |
| read-write lock | 3.31 M/s, 44 % | 25.5 k/s, 113 % | 338 k/s, 80 % | 1,079/s, 107 % |
| synchronized | 0.50 M/s, 7 % | 6.8 k/s, 30 % | 115 k/s, 29 % | 484/s, 49 % |

Reading: lock-free scales with the cores (the super-linear 111 % at 1000 hotels comes from more
aggregate cache and memory-level parallelism). A read-write lock costs nothing while searches are
long, and collapses when they are short (its shared reader counter becomes the bottleneck); a
mutex serialises everything. The thesis in one table.

Caveats: cx23 has shared vCPUs (p99.99 up to 15 ms from neighbour noise); pi1 p99.9 ~10–20 ms
(single core shared with the OS and the JMH harness). In-process numbers: end-to-end HTTP comes in
phase 6.

## 2026-11-28 · Phase 1b · v2 model · correctness
105 core tests green (v1 semantics ported plus rate plans, pricing modes, restrictions, inventory
modes, occupancy rules, packages, offers, markup, tax, cancellation). The randomised grid test checks
net, selling price, tax and offers of the valuation against the search on 300 random hotels mixing
every feature. The zero-allocation guard passes with every v2 feature in play.

## 2026-11-28 · Phase 2 · v2 · memory footprint and plausibility · local-m3max
`docs/results/phase2-footprint-v2.md`.

| hotels | v1 per hotel | **v2 per hotel** | v1 total | **v2 total** |
|---:|---:|---:|---:|---:|
| 1,000 | 106,060 B | **54,188 B** | 101 MiB | **52 MiB** |
| 10,000 | 106,060 B | **55,051 B** | 1,012 MiB | **525 MiB** |
| 50,000 | 106,060 B | **55,281 B** | 5,058 MiB | **2,636 MiB** |

A much richer model (2–4 rate plans per hotel, three pricing modes, restriction sets, packages,
offers, cancellation) takes **half the memory** of v1: prices and restrictions are dictionary-encoded
(a `short` per plan × room × day pointing into small per-plan tariff tables and a hotel-wide table of
restriction sets), because contracts price by season and weekday, not by day. Analytical, JOL and
heap delta agree. Generation is slower (56 s for 50k hotels vs 11.5 s): the builder deduplicates.

Plausibility (city, ski and beach destinations): 62–74 % of hotels with an option depending on the
scenario (2A × 7 nights: 70.9 %, 76 EUR average per night). Discarded (plan, room) options for
2A × 7: occupancy 36 %, no inventory 18 %, plan not sold to the channel/market 13 %, stop sales 4 %,
advance 1.4 %.

## 2026-11-28 · Phase 3 · v2 (complete model) · `article` profile · local-m3max, hetzner-cx23, pi1
`docs/results/phase3-article-<label>-v2.md`. Same harness as v1; the request mix now also varies
channel (web 45 %, mobile 15 %, OTA 30 %, B2B 10 %), market (domestic 30 %) and rooms (2 rooms 10 %).

**Mean latency per search, 1 thread, 7 nights, 2 adults — v1 → v2** (searches/s per core in brackets):

| destination | local-m3max | hetzner-cx23 | pi1 |
|---|---|---|---|
| 10 hotels | 1.36 → **9.46 µs** (106 k/s) | 5.47 → **28.1 µs** (36 k/s) | 299 → **1,486 µs** (673/s) |
| 100 hotels | 14.6 → **95.7 µs** (10.5 k/s) | 93.2 → **370 µs** (2.7 k/s) | 2,518 → **9,809 µs** (102/s) |
| 1000 hotels | 449 → **1,472 µs** (680/s) | 1,946 → **5,057 µs** (198/s) | — |

The complete model costs 3–7× v1 per search: each hotel now has 2–4 rate plans (×2.8 candidates on
average), offers with per-night windows and combinations, packages, markup per channel and a
restriction set per plan, room and night. Per hotel evaluated: ~0.95 µs in cache, ~1.5 µs out of
cache on the M3. **At 1000-hotel destinations the M3 does 680 searches/s per core: below the
1,000/s target**; at 100 hotels it does 10.5 k/s. Not optimised yet (no profiling pass on v2).

**Allocation**: B/op per µs equals the control on every machine (0.00349 M3/cx23, 0.00266 pi1):
still 0 bytes per search with the complete model.

**Scaling (M3, lock-free)**: 10 hotels 84 % efficiency at 10 threads (894 k searches/s),
1000 hotels 117 %. With longer searches the read-write lock costs ~nothing (83 % / 117 %); the mutex
still collapses (8 % at 10 threads). cx23 with 2 threads: lock-free 80–91 %, mutex 31–49 %.

**For the hook**: even with the complete model, the 2012 Raspberry Pi 1 resolves a 100-hotel
destination in ~10 ms (~100 searches/s on its single 700 MHz core, in process), and the cx23 ~2,700/s
per vCPU.

## 2026-11-28 · Optimisation of the v2 search · local-m3max
Method: JMH avgt, 1 fork, 3×1 s warm-up, 5×2 s measurement, 7 nights. Every jar checked to contain
the code under test (see "mistakes").

**Where the time went (JFR, v2 base, 100 hotels).** Not GC (0 B/op). ~51 % pricing nights per
board, ~22 % restriction checks per plan and room, ~12 % packages / weights / rounding / markup,
~3 % allotment bit checks, ~2 % offers. Per hotel ~480 night evaluations at ~2 ns each: compute,
not memory, while the destination fits in cache; memory latency adds ~50 % at 1000 hotels (55 MB).

**Results** (mean µs per search):

| destination | v2 base | A: packed layout + loop micro-optimisations | A + B: lower-bound pruning + cheapest-first order |
|---|---:|---:|---:|
| 10 hotels, 2A | 9.45 | 6.27 (×1.5) | **3.36** (×2.8) |
| 10 hotels, 2A+2N | 8.03 | 5.68 (×1.4) | **3.94** (×2.0) |
| 100 hotels, 2A | 95.9 | 64.5 (×1.5) | **40.1** (×2.4) |
| 100 hotels, 2A+2N | 86.4 | 67.1 (×1.3) | **52.2** (×1.65) |
| 1000 hotels, 2A | 1,497 | 1,067 (×1.4) | **601** (×2.5) → 1,664 searches/s per core |
| 1000 hotels, 2A+2N | 1,190 | 902 (×1.3) | **820** (×1.45) |

Pruning effectiveness (2A, 7 nights, 100-hotel destination, 2,000 requests): only 18 % of boards
pass the lower bound; 3.7 boards fully priced per hotel instead of ~28.

**What each change costs to maintain** (the trade-off the article should discuss):

| change | gain | maintainability cost |
|---|---|---|
| A1. Packed layout: one `int[]` (rooms, plans, restriction sets, tariffs, bounds, orders) + one interleaved `short[]` calendar + `long[]` masks/bitsets, addressed by offset constants | part of ×1.3–1.5 | **High.** Manual memory layout: offsets and strides instead of named arrays; a wrong offset is a silent wrong price. Contained behind accessors and package-private `Rules`; caught by the golden and brute-force tests. Bonus: separates contract from inventory, which makes booking updates cheap (copy-on-write of ~6 KB). |
| A2. Loop micro-optimisations: tariff offsets read once per plan × room, specialised 1/2-slot loop, restriction set checked once per run, range checks on inventory bitsets | part of ×1.3–1.5 | Low–medium: local, readable, commented. |
| B. Lower bounds per 28-day block + cheapest-first order + explicit tie-break | ×1.4–1.9 on top of A | Medium: a correctness argument (the bound never exceeds the real price, even with the best offer) that must hold as the model evolves; protected by `SearchVsBruteForceTest` (>2,000 hotel × request comparisons against valuing every option). |

Reading: the algorithmic change (B, doing less work) gave as much as the low-level work (A, doing the
same work faster), with less damage to readability. A1 is the one to justify; it pays off mainly
out of cache and for cheap inventory updates (phase 4), less for in-cache latency.

**Mistakes, for the record.** Two "no improvement" measurements this session were wrong: the
`maven-shade-plugin` re-shaded the previous shaded jar without `clean`, so the benchmark jar kept
the old core classes and the new code was never measured. Detected by checking the classes inside
the jar. Rule since then: `mvn clean` on the benchmark module, and verify the jar before measuring.

## 2026-11-28 · Phase 4 · searches while the model changes (in process, quick profile) · local-m3max
`docs/results/phase3-quick-local-m3max-updates.md`. A writer thread applies allotment changes
(copy-on-write of one hotel's inventory + catalog swap) at a fixed rate to random hotels of the
searched destination; 1 or 4 threads search (7 nights, 2A). Quick profile (1 fork, short): indicative.

| destination | updates/s | G1 mean / p99 / p99.99 µs (1 thread) | ZGC mean / p99 / p99.99 µs (1 thread) |
|---|---:|---|---|
| 100 hotels | 0 | 41.9 / 70.8 / 154 | 43.9 / 78.5 / 230 |
| 100 hotels | 10,000 | 47.0 / 82.6 / 713 | 47.2 / 77.8 / 248 |
| 100 hotels | 100,000 | 47.8 / 76.4 / 831 | 47.9 / 74.2 / 173 |
| 1000 hotels | 0 | 697 / 1,443 / 2,003 | 712 / 1,495 / 2,034 |
| 1000 hotels | 100,000 | 785 / 1,645 / 2,769 | 883 / 1,988 / 3,576 |

- Readers never block: even 100,000 updates/s (far above any real booking rate) cost the readers
  +12–14 % mean latency; p99 barely moves. The extra comes from cache invalidation (fresh snapshot
  copies) and allocation, not from contention.
- G1 shows tail spikes (p99.99 ×5) from the writer's garbage at ≥10k updates/s on a 100-hotel
  destination; ZGC keeps the tail flat there, at a small cost in throughput at 1000 hotels.

Cost of one update on the search node (1000-hotel catalog): allotment change **0.91 µs, 18 KB**
allocated; inventory event decoded from the wire **0.93 µs, 19 KB**; whole contract published
(binary snapshot decoded) **3.1 µs, 72 KB**. One writer thread could absorb ~1 M inventory updates/s.

Finding: the 18 KB per update is mostly the catalog's reference and version arrays (12 KB for 1000
hotels), copied on every swap: it grows with the catalog (50k hotels -> ~600 KB per update). Fixes:
per-destination catalog chunks (copy only the destination's references) or batching updates per
swap. To do before large nodes.

## 2026-11-28 · Phase 6 (preliminary) · HTTP end to end · local-m3max
Search node on the JDK `HttpServer`, 1 worker thread, `-XX:ActiveProcessorCount=1`, heap 2 GB, full
benchmark catalog (1,660 hotels). Load: vegeta at a constant rate (open model) from the same laptop,
5,000 varied requests per destination (dates, nights, occupancies, channels, markets, lead times),
20 s per rate after warm-up. Script: `docs/results/http/run-preliminary.sh`.
Caveat: "1 worker thread" is not "1 core" (dispatcher thread, GC, kernel and the load generator share
the machine). Per-core figures with pinned cores come in phase 6 proper (Linux, taskset).

First run (all available hotels in the response, unbounded queue): fine up to 4,000 req/s on a
100-hotel destination; at 1,000 req/s on the 1000-hotel destination the ~200 KB responses (~700
hotels) saturated the node, and at 6,000 req/s the unbounded executor queue exhausted the heap
(OutOfMemoryError, threads dying in cascade). Two fixes:
- **pagination**: `limit` (default 50) and `offset`, cheapest first; every hotel is still evaluated;
- **admission control**: bounded queue (128); when full, the dispatcher answers 503 at once.

| destination | offered req/s | 200 | 503 | served/s | p50 ms | p99 ms | KB/response |
|---|---:|---:|---:|---:|---:|---:|---:|
| 100 hotels | 2,000 | 100 % | 0 % | 2,000 | 0.19 | 0.47 | 22.3 |
| 100 hotels | 4,000 | 100 % | 0 % | 4,000 | 0.16 | 0.42 | 22.3 |
| 100 hotels | 6,000 | 100 % | 0 % | 6,000 | 0.19 | 0.86 | 22.3 |
| 100 hotels | 8,000 | 100 % | 0 % | 8,000 | 0.38 | 2.89 | 22.3 |
| 100 hotels | 12,000 | 89.5 % | 10.5 % | 10,732 | 11.2 | 26.8 | 20.0 |
| 1000 hotels | 500 | 100 % | 0 % | 500 | 1.15 | 4.26 | 25.8 |
| 1000 hotels | 1,000 | 100 % | 0 % | 1,000 | 1.65 | 25.0 | 25.8 |
| 1000 hotels | 1,500 | 76.5 % | 23.5 % | 1,141 | 109 | 133 | 19.7 |
| 1000 hotels | 3,000 | 38.0 % | 62.0 % | 1,131 | 0.11 | 129 | 9.8 |
| 100 hotels (after the overload) | 2,000 | 100 % | 0 % | 2,000 | 0.21 | 0.47 | 22.3 |

Saturation ~10,700 req/s (100 hotels) and ~1,140 req/s (1000 hotels): HTTP and JSON add little over
the in-process search. Past saturation the node sheds the excess with 503s, keeps serving at its
capacity and recovers; no OutOfMemoryError.

## 2026-11-28 · Public demo node · observations (not a benchmark) · hetzner-cx23 (shared, 1-CPU limit)

`search-node` 0.1.1 in a pod limited to 1 CPU / 1 GiB (`-Xmx512m`, 2 worker threads), on a cx23 node
it shares only with the cluster daemonsets; see `deploy/demo/README.md`. Catalog build at start-up:
29 s (5.7 s on the M3 Max). Server-side `computeNanos`, 2 adults, 7 nights, after ~200 warm-up
searches, sampled from inside the cluster: 10 hotels ~50-100 µs, 100 hotels ~0.4-0.7 ms, 1000 hotels
~2.3-3.4 ms. From the website's `/rendimiento` page (20 searches per destination, random dates,
JIT still warming): medians 91 µs / 0.74 ms / 6.7 ms. Several times slower per hotel than the JMH
figures for the same machine type: CFS throttling at a 1-CPU limit, a cold-ish JIT and random dates
over the whole year. Demo numbers, not to be quoted as engine performance.

## 2026-11-28 · Phase 4 · events over Kafka: visibility latency · local-m3max
Backoffice (Spring Boot, Postgres 17) -> transactional outbox -> relay -> Kafka 4.1.1 (single node,
KRaft, Docker Desktop) -> search node feed thread -> catalog swap. Seed `10,50,100` (160 hotels);
rounds on the 100-hotel destination, one write every 100 ms after 30 warm-up rounds. Bench:
`io.mateu.zcbe.node.VisibilityBench`, script `docs/results/events/run-visibility.sh`. Everything on
the laptop; Kafka and Postgres in Docker Desktop's VM, backoffice/node/bench on the host.
Build: `mvn clean install` at the start, then incremental `mvn package` after two config-only
changes (shaded jar checked to contain the feed and bench classes); not a clean build per run.

Each round POSTs a change (it commits before answering and returns the new event version) and polls
the node's `/v2/admin/hotel` until it serves that version. "commit -> visible" starts at the
response, so it is an upper bound of commit -> swap plus one poll; "created -> swap" is the node's
own figure (outbox row stamped inside the transaction, epoch µs, -> swap; same machine clock).

| event | wire size | rounds | commit -> visible p50 / p90 / p99 / max ms | created -> swap p50 / p99 ms | request -> visible p50 / p99 ms |
|---|---:|---:|---|---|---|
| inventory (allotment period + ZCBI) | 7 KB | 300 | **3.4** / 7.5 / 15.7 / 27.4 | 5.4 / 23.8 | 53.0 / 123 |
| snapshot (whole contract, ZCBS) | 54–135 KB (avg 60) | 200 | **19.7** / 22.4 / 26.6 / 31.5 | 12.2 / 32.7 (window mixed with inventories) | 68.2 / 153 |

- A booking-sized change is searchable **~3–5 ms after commit**; the node applies it with one swap,
  searches never wait.
- "request -> visible" (~50–70 ms) is dominated by the backoffice loading and projecting the whole
  hotel inside the transaction (~45 ms for tens of thousands of period rows), not by the pipeline.
  Republishing all 160 hotels: 12 s (75 ms per hotel). An inventory event should not need the
  whole projection: open issue.
- Snapshots are ~15 ms slower than inventories. Not compression (lz4 vs none: same), not the
  consumer's receive buffer (64 KB vs 1 MB: same). A probe (`docs/results/events/KafkaProbe.java`,
  produce + consume one record) isolated it: from the host through Docker Desktop's port
  forwarding, any record ≥16 KB costs ~13 ms per produce (1 KB / 7 KB: ~1 ms); from a container on
  the compose network the same probe gives 0.7–1.3 ms up to 130 KB. So it is the Docker Desktop
  host<->VM network path, not Kafka nor the engine: with the broker reachable natively a snapshot
  should be visible in a few ms too. To re-measure on Linux (phase 6 machines).
- Bootstrap of a fresh node: 160 hotels from the compacted topics in 0.5–0.9 s (160–902 records; the
  active segment is not compacted yet), before it listens. Search results byte-identical to the
  synthetic node of the same spec (3 searches compared, every hotel of each destination).

Failed / discarded attempts:
- First scripted run: the backoffice could not connect to Postgres ("connection attempt failed")
  right after the previous instance was killed; the rerun started fine.
- Second scripted run: the inventory half completed (table above); the snapshot half died at round
  ~130: Postgres answered `could not extend file ...: Read-only file system` and then the Docker
  daemon went away (host disk at 99 %, 13 GiB free). The snapshot row comes from the interactive run
  just before it (same build and configuration, 200 rounds).

## 2026-11-28 · Ports · Go port of the v2 search · local-m3max
`ports/go` (Go 1.23.5, standard library only). Raw outputs in `docs/results/ports/`. Golden data
from `GoldenExport` (catalog `DatasetSpec.benchmark(10,100,1000)`, 1,110 hotels, 900 requests).

**Correctness: 900/900 requests equal, 212,107/212,107 result lines**, on the first run of the
golden test. Line-by-line port of `SearchEngine` + `Rules` over the same packed arrays (`hdr []int32`,
`cal []int16`, `masks`/`bits []uint64`). Also checked: the Go port of `SplittableRandom` +
`RequestMix` regenerates `requests.csv` exactly (so the benchmark uses the Java requests), 0 allocs
per search (`testing.AllocsPerRun`), a `ZCBI` event applied copy-on-write and swapped through
`atomic.Pointer`. No bugs to debug; the places that needed care: Java masks shift counts (`1L << n`
uses `n & 63`, Go gives 0 for n ≥ 64: `anySet` masks explicitly), `Math.floorMod` for weekdays, Java
`byte` is signed (`int8`), `NOT_SELLABLE` is `Integer.MAX_VALUE`.

**Golden-data coverage (mutation check on the Go code).** Mutations that the golden set catches:
tie-break reversed (201/900 requests differ), release checked on arrival only (2/900). Mutations
it does **not** catch: free-night tie-break (`<=` → `<`), weekday of an epoch day off by one
(weekday packages), percent offer rounding half-up → truncation. Pruning off (both bounds) gives
identical results (as it must) in ~2× the time. Suggestion: add requests to `GoldenExport` that hit
weekday packages, free nights with ties and percent rounding before trusting the Rust/C ports.

**Format ambiguity (not a bug):** the `SnapshotCodec` javadoc says `u16 version`, the code writes a
4-byte int; the Go decoder follows the code. Arrays are `u32` length + elements (also for `boolean[]`,
1 byte each) and the decoder checks for trailing bytes.

**Latency per search, 1 core, 7 nights, 2 adults** (same catalog, same 4,096 requests per destination;
machine loaded by other agents, `uptime` load 5.5–9.4 on 14 cores, so ±30 % at 1000 hotels):

| destination | Go mean / p50 / p99 µs | Go searches/s | Java same run mean / p50 / p99 µs | Java ref. (A+B, earlier, quieter) |
|---|---|---:|---|---:|
| 10 hotels | **3.76** / 4.12 / 6.38 | 263 k | 4.24 / 4.00 / 8.66 | 3.36 |
| 100 hotels | **36.4** / 35.7 / 74.1 | 27.4 k | 40.4 / 39.1 / 111 | 40.1 |
| 1000 hotels | **962** / 903 / 2,039 | 1,040 | 957 / 894 / 2,174 | 601 |

Go: `go run ./cmd/zcbe-bench` (GOMAXPROCS=1, locked OS thread, warm-up 5 s, 2 × 10 s, every search
timed, GC off; load 5.48 → 8.19). Java: JMH SampleTime, 2 forks, 5 × 1 s + 5 × 2 s,
`-Dzcbe.hotels=10,100,1000` so it searches the same catalog (load 9.37 → 8.65, and another agent's
JMH ran at the same time). A quick Go run at load ~4 gave 3.72 / 39.2 / **666** µs. Reading: **Go and
Java are at parity** (within ±10 %, Go slightly ahead in cache with a tighter p99, equal out of
cache, where it is memory-bound); no JIT warm-up in Go. The final comparison must be re-run on a quiet machine.

Go-specific optimisation attempts (quick runs, alternated binaries):
- bounds checks off (`-gcflags=-B`): no measurable change (±3 %, noise). The hot path is branches
  and memory, not index checks: nothing to win with `unsafe`.
- PGO (`-pgo` with a CPU profile of the benchmark): +2–5 % at 10/100 hotels, noise at 1000. Not
  adopted (one more artefact to maintain for a gain below the noise of this machine).
- Profile (pprof): `searchHotel` 42 % flat (night pricing and bounds), `weights` 11 % (not
  inlined: over Go's inlining budget), `inventory` + `anySet` 20 %, `restrictionsOk` 7 %.

**Lines of code** (non-blank, non-comment):

| part | Java | Go |
|---|---:|---:|
| hot path (`SearchEngine` + `Rules` + `Bits` / `search.go` + `rules.go`) | 686 | 625 |
| snapshot + codec (`HotelSnapshot` + `SnapshotCodec` / `snapshot.go` + `codec.go`) | 978 | 395 |
| request + result + catalog + limits | 330 | 213 |
| request mix (`SplittableRandom` port) / golden loader + tests / bench harness / HTTP node | — | 114 / 321 / 150 / 339 |

(Java's `Rules` also serves the valuator and `HotelSnapshot` carries accessors and introspection
the port does not need, so the snapshot difference is not a language effect.)

**Maintainability observations.**
- The packed layout ported mechanically: offsets and strides read the same in both languages. Go
  sub-slices (`hdr[o : o+planStride]`) name a block and let the compiler drop bounds checks;
  otherwise the hot path is almost a transliteration.
- Easier in Go: value types. `Request` holds its working arrays inline (one struct, no objects),
  `Result` is a slice of small structs instead of 10 parallel arrays, the catalog swap is
  `atomic.Pointer[Catalog]`, `WithInventory` is a struct copy (`c := *h`). No warm-up, no heap flags,
  0 allocations checked by the test tooling itself; startup (load 1,110 snapshots) 250 ms.
- Harder in Go: integer semantics must be spelled out (shift counts, signed bytes, `floorMod`);
  the inliner budget is small (`weights` and `restrictionsOk` stay calls; Java's C2 inlines more);
  no `switch` on enums with exhaustiveness. The rule code reads the same.

**HTTP (`cmd/zcbe-node`, net/http, vegeta from the same laptop, 15 s per rate).** Responses carry no
names (StaticInfo not ported): 14.9 KB vs 22.3 KB per 50 hotels.

| destination | offered req/s | 200 | 503 | served/s | p50 ms | p99 ms |
|---|---:|---:|---:|---:|---:|---:|
| 100 hotels | 2,000 | 100 % | 0 % | 2,000 | 0.19 | 0.79 |
| 100 hotels | 6,000 | 99.1 % | 0.9 % | 5,949 | 0.19 | 24.4 |
| 100 hotels | 10,000 | 93.1 % | 6.9 % | 9,311 | 1.86 | 39.6 |
| 100 hotels | 14,000 | 91.4 % | 8.6 % | 12,790 | 9.80 | 12.5 |
| 100 hotels | 20,000 | 57.7 % | 42.3 % | 11,532 | 9.98 | 33.0 |
| 1000 hotels | 500 | 100 % | 0 % | 500 | 1.27 | 2.66 |
| 1000 hotels | 1,000 | 94.0 % | 6.0 % | 931 | 122 | 176 |
| 1000 hotels | 1,500 | 54.0 % | 46.0 % | 802 | 128 | 273 |
| 1000 hotels | 3,000 | 30.8 % | 69.2 % | 917 | 0.08 | 164 |
| 100 hotels (after the overload) | 2,000 | 100 % | 0 % | 2,000 | 0.19 | 4.56 |

`-procs 2 -workers 1 -queue 128` (one search at a time, like Java's 1 worker thread; the second P
serves the network). Saturation ~12,800 req/s at 100 hotels (Java ~10,700) and ~900 req/s at 1000
hotels (Java ~1,140; load 12 at that point); sheds with 503 and recovers.

**Failed attempt, for the record:** first HTTP run with `GOMAXPROCS=1`. Up to the search capacity it
is fine, but past it the node does not shed: the accept/read goroutines wait behind the searches on
the single P, no request reaches the admission check (0 % 503) and clients time out (5 s, 53–100 %
errors at 10,000 req/s on 100 hotels, 1,500 req/s on 1000 hotels); it recovers once the load stops.
Java's "1 worker thread" never had this problem because its dispatcher is another OS thread on
another core. Lesson for the article: "one core" for an HTTP node means pinning the whole process
(taskset on Linux), not one worker thread. A second run was cut by a full disk (another
process); the remaining rates were re-run.

Events (phase 4) not ported: the catalog is an immutable value behind `atomic.Pointer`, so a Kafka
consumer only has to decode, `WithHotel`/`WithInventory` and `Store`.

## 2026-11-28 · Ports · Rust · golden, latency, HTTP, WebAssembly · local-m3max
`ports/rust` (README there). rustc 1.100.1 (Homebrew), release profile with fat LTO, 1 codegen
unit. Safe Rust: no `unsafe` in the engine, node or wasm build (the only `unsafe` is the counting
allocator of the zero-allocation test).

**Golden: 900/900 requests equal** (212,107 result lines) on the first run that compiled, plus
`mix.rs` (a bit-exact port of `java.util.SplittableRandom` + RequestMix) regenerates all 900
requests of `requests.csv`, so the benchmark uses the same 4096 requests per scenario as
engine-bench. To check the golden test is not vacuous: flipping the tie-break (`key < best_key`)
gives 699/900. Coverage gap found: removing the half-up rounding of PERCENT offers per night
(`(x*bp + BP/2)/BP` -> `x*bp/BP`) still gives 900/900 (sub-cent, absorbed by the final rounding to
cents); a dedicated test would be needed to pin it. 0 allocations in 900 searches (counting
global allocator).

Format note (not a bug in the code): the SnapshotCodec javadoc says `u16 version`, the code writes
a 4-byte int (`writeInt(FORMAT_VERSION)`); the port reads 4 bytes. Worth fixing the comment.

**Latency per search, 1 thread, 7 nights, 2 adults** — golden catalog (destinations 10/100/1000),
same request mix, Rust harness and Java JMH (`SearchBenchmark.search`, SampleTime, 1 fork) run
back to back on the **same busy machine** (other agents benchmarking; `uptime` load 8.3–8.7 during
both). Mean / p50 / p99 µs (searches/s):

| destination | Java (JMH, same load) | Rust, target-cpu=native | Rust, target-cpu=generic | Java, quiet machine (journal above) |
|---|---|---|---|---|
| 10 hotels | 3.90 / 3.92 / 7.62 (256 k/s) | **2.53** / 2.75 / 5.58 (395 k/s) | 2.59 / 2.83 / 4.58 (386 k/s) | 3.36 |
| 100 hotels | 41.5 / 40.6 / 112.5 (24.1 k/s) | **28.2** / 28.3 / 61.1 (35.5 k/s) | 29.8 / 30.4 / 66.5 (33.5 k/s) | 40.1 |
| 1000 hotels | 748 / 714 / 1,684 (1,336/s) | **694** / 624 / 1,720 (1,442/s) | 670 / 612 / 1,612 (1,492/s) | 601 |

A first Rust run a minute earlier (load 7.8–8.6) gave 2.46 / 28.95 / 790 µs. Reading: Rust is
~1.5× faster while the destination fits in cache (compute-bound: 250–290 ns per hotel vs
~400 ns), and about the same at 1000 hotels (55 MB, memory-bound: ~700 ns per hotel in both;
the 1000-hotel rows are the noisiest under load). `target-cpu=native` changes nothing measurable
on the M3 (aarch64-apple already targets apple-m1). The safe-Rust bounds checks were left in; no
`get_unchecked` experiment yet. **To re-run on a quiet machine: `ports/rust/bench.sh`** and the
JMH command in `ports/rust/README.md`.

**HTTP (quick vegeta run, 1 search thread, queue 128)** — `ports/rust/http-bench.sh`. hyper +
tokio current-thread IO thread, fixed pool of search threads behind a bounded `sync_channel`, 503
when full. Load 6.6 → 14 during the run (not comparable with the Java preliminary run).

| destination | offered req/s | 200 | 503 | served/s | p50 ms | p99 ms | KB/resp |
|---|---:|---:|---:|---:|---:|---:|---:|
| 100 hotels | 2,000 | 100 % | 0 % | 2,000 | 0.22 | 1.08 | 19.9 |
| 100 hotels | 8,000 | 100 % | 0 % | 7,996 | 0.27 | 6.58 | 19.9 |
| 1000 hotels | 500 | 100 % | 0 % | 500 | 1.22 | 2.46 | 24.9 |
| 1000 hotels | 1,000 | 88.7 % | 11.3 % | 874 | 100 | 332 | 22.1 |
| 1000 hotels | 1,500 | 65.9 % | 34.1 % | 976 | 122 | 162 | 16.5 |
| 1000 hotels | 3,000 | 28.6 % | 71.3 % | 846 | 0.20 | 214 | 7.2 |
| 100 hotels (after the overload) | 2,000 | 100 % | 0 % | 2,000 | 0.20 | 0.48 | 19.9 |

Failed attempts, for the record: (1) the first ladder ran the rates back to back; from 12,000
req/s on, most errors were the **client's** ephemeral ports (`bind: can't assign requested
address`, TIME_WAIT pile-up), which also wrecked the 1000-hotel rows that followed; the script now
pauses 20 s between rates. (2) Probing 10,000 req/s alone, vegeta only managed to send 3,450 req/s
while the node's threads were mostly idle: on this loaded laptop the load generator, not the node,
is the limit above ~8,000 req/s, so the 100-hotel saturation point is not measured here. (3) vegeta
result files with response bodies took 4.8 GB and **filled the disk** (shared by every agent);
the script now uses `-max-body=0` and deletes them. Saturation at 1000 hotels ~900–1,000 req/s
with 503 shedding and full recovery, in line with the in-process figure (~700 µs per search).

**WebAssembly** (`ports/rust/wasm`, wasm32-unknown-unknown via rustup; Homebrew's rust has no
wasm std). No wasm-bindgen: a few C-ABI exports over numbers, bytes through two module-owned
buffers, so no `unsafe` and no glue version to pin; a 90-line ES module (`zcbe.js`) gives
`createEngine / loadCatalog / search / bench`. `zcbe.wasm` 156 KB; destination 1 as one `ZCBB`
bundle: 5.6 MB raw, **657 KB gzipped** (×8.6). Golden through the wasm build (Node 23, query-string
API, ISO dates): **300/300 requests of destination 1 equal**. Node/V8: **42.5 µs per search**
(425 ns per hotel) for 100 hotels, vs 28 µs native and 41.5 µs Java at the same load. Demo page
`ports/rust/wasm/demo/index.html` checked in headless Chrome (renders 94/100 available).

**Lines of code** (non-blank, non-comment, tests excluded):

| part | Java | Rust |
|---|---:|---:|
| hot path: SearchEngine + Rules + Bits / engine.rs + rules.rs | 686 | 628 |
| model: HotelSnapshot, SnapshotCodec, request, result, catalog, limits | 1,342 | 623 |
| HTTP node: SearchNode, Query, JsonWriter, StaticInfo / api.rs + bin/node.rs | 746 | 376 |

(Java's HotelSnapshot also has the builder-side accessors, footprint and content hash, and its node
has the valuation endpoint: the model and node rows are not like for like. The hot path is.)

**Maintainability observations.**
- The hot path ported almost line by line; it is not shorter because the logic is the same.
  Iterators replaced a few index loops (block bounds, plain allotment check, restriction runs over
  `chunks_exact(2)` of the calendar) without cost.
- Borrow checker friction, once, and instructive: Java keeps the per-hotel scratch inside the
  request, so `planSellable(h, p, req)` reads the request while the loop mutates its buffers. In
  Rust that is a shared borrow of `req` while `&mut req.scratch` is alive: rejected. Fix: split the
  scratch into its own struct and pass the three scalars the rule needs. The result is clearer
  (the rule's inputs are explicit) but it is the kind of refactor Java never asks for.
- Casts are the main noise: the packed `int[]` stores offsets that become indices (`as usize`
  everywhere), and Java's implicit widening (`(long) a * b`) becomes explicit `as i64`. Shifts that
  Java masks silently (`1L << i` with i ≥ 64) had to be audited one by one (`1u64 << (i & 63)`);
  in debug builds Rust panics on them instead of computing garbage.
- Safety for free: a corrupt snapshot panics on a bounds check instead of reading another hotel's
  data; the decoder checks array lengths against the bytes left (Java checks element counts only).
- One macro generates both the snapshot struct and its decoder from the field list, so the wire
  order cannot drift (the Java side generates write/read from the field list for the same reason).
- `Arc<[T]>` per array keeps one indirection (like a Java array reference) and makes inventory
  copy-on-write share the whole contract, as in Java.

## 2026-11-28 · Ports · C (C11) · golden, latency, HTTP · local-m3max (shared, noisy)
`ports/c` (README there). Apple clang 15, `-O3 -march=native`, no dependencies beyond libc and
pthreads. **Caveat: other agents were building and benchmarking (Go, Rust, JMH) on the same Mac
during every measurement**; load averages are given per run. The cross-language comparison must be
re-run on a quiet machine with `cd ports/c && make bench`.

**Correctness.** `make test`: golden **900/900 requests equal** (212,107 result lines, byte for byte)
on the first run; the same binary built with `-fsanitize=address,undefined` is clean, and the
reclamation stress test is clean under ASan and TSan. Sanity check that the diff has teeth: inverting
the (plan, room, board) tie-break drops it to 699/900. A blind spot of the golden data: changing the
free-nights tie rule ("ties → the latest night", `<=` → `<`) still gives 900/900; worth a case.
Decoder fuzz (bit flips, edge-value ints, truncation, extra bytes; 25,000 mutated snapshots and
inventory events per `make test`): every input is rejected with a status or decodes into a snapshot
that searches cleanly under the sanitizers.

**Latency, 1 thread, 7 nights, 2 adults** (same requests as engine-bench: `SplittableRandom` and
`RequestMix` ported bit for bit, checked against requests.csv at start-up; 5×1 s warm-up, 5×2 s
measurement, every search timed). Java = `SearchBenchmark.search` run minutes earlier on the same
shared machine (JMH SampleTime, 1 fork, catalog spec 10,100,1000 = the golden hotels); journal Java
= "A + B" of the optimisation entry (quiet machine).

| destination | C mean / p50 / p99 µs | C searches/s | Java same session mean / p50 / p99 µs | Java journal mean |
|---|---|---:|---|---:|
| 10 hotels | **2.22** / 2.46 / 5.88 | 447 k | 3.57 / 3.92 / 6.70 | 3.36 |
| 100 hotels | **24.4** / 24.5 / 45.7 | 41.0 k | 40.2 / 40.1 / 102 | 40.1 |
| 1000 hotels | **780** / 621 / 1,657 | 1,281 | 871 / 812 / 1,993 | 601 |

Loads: C run 3.85 → 11.0 (rose during the run), Java run 7.3 → 7.1. Two earlier C runs at load 8.7
and 7.9 → 14.4 gave 2.28 / 27.8 / 797 and 4.47 / 54.8 / 864 µs: the noise is larger than the
difference at 1000 hotels. Reading for now: C is ~1.6× faster while the destination fits in cache
(10–100 hotels, compute-bound: no bounds checks, `int64` arithmetic straight on pointers into one
block per hotel) and about the same at 1000 hotels (55 MB, memory-bound: same packed layout, same
bytes touched). 2A+2C: 5.04 (noisy) / 32.4 / 748 µs. Allocations during the measurement: 0 heap
blocks (macOS `malloc_zone_statistics`).

**HTTP** (`ports/c/http/run-vegeta.sh`, the Java run's target files remapped to the golden
destinations; 1 worker thread + event loop, queue 128; load 9.0 → 3.9, partly overlapping my own
`make test` for ~1 min during the 100-hotel steps). Responses carry no hotel/plan names (not in the
snapshots): 16 KB vs Java's 22 KB at 100 hotels.

| destination | offered req/s | 200 | 503 | served/s | p50 ms | p99 ms |
|---|---:|---:|---:|---:|---:|---:|
| 100 hotels | 8,000 | 100 % | 0 % | 8,000 | 0.15 | 0.45 |
| 100 hotels | 12,000 | 99.9 % | 0.1 % | 11,993 | 0.21 | 1.87 |
| 100 hotels | 16,000 | 96.5 % | 3.5 % | 15,436 | 6.55 | 13.2 |
| 1000 hotels | 1,000 | 100 % | 0 % | 1,000 | 1.27 | 5.12 |
| 1000 hotels | 1,500 | 78.6 % | 21.4 % | 1,172 | 107 | 127 |
| 1000 hotels | 3,000 | 39.3 % | 60.7 % | 1,173 | 0.08 | 122 |
| 100 hotels (after the overload) | 2,000 | 100 % | 0 % | 2,000 | 0.19 | 1.57 |

Saturation ~15,400 req/s at 100 hotels (Java ~10,700) and ~1,170 req/s at 1000 hotels (Java ~1,140,
both search-bound); sheds with 503 past saturation and recovers.

**Failed attempts and bugs, for the record.**
- HTTP v1 used `poll()` over every idle connection plus a wake-up pipe to hand connections back:
  O(connections) per wake-up; it saturated at ~9,000 req/s (100 hotels) with p99 of 165–300 ms at
  1000 hotels. Rewritten on kqueue/epoll with one-shot arming (the worker re-arms the connection):
  15,400 req/s. Also: responses formatted with `snprintf` per number (~600 calls per page) replaced
  by a digit writer, and worker threads given the macOS user-interactive QoS (performance cores).
- Probing the sanitized server found `offset + limit` overflowing `int` (`offset=2147483647`): UB in
  C; Java wraps and happens to return an empty page. Fixed with a 64-bit comparison.
- vegeta results saved to files hold every body: 2.9 GB in 2 minutes filled the disk mid-run (run
  discarded). The script now streams `attack | report`.
- First JMH invocations failed (the jar's main class is `BenchMain`, not JMH; another agent held the
  JMH lock: `-Djmh.ignoreLock=true`). Benchmark jar built with `mvn clean install` first.
- No search bug: the Java hot path is already C-shaped (packed `int[]`, offsets, no objects), so the
  translation was nearly line for line.

**Java bugs and format ambiguities found** (Java not modified):
- `SnapshotCodec` javadoc says `"ZCBS" u16 version`, the code writes a 4-byte int.
- The Java decoder validates only array lengths: a snapshot with out-of-range dictionary indexes,
  offsets or `offStay = 0` decodes and then throws (AIOOBE / ArithmeticException) inside a search;
  trailing bytes are ignored. The C decoder rejects all of these (`validate()`, ~100 lines).
- `HotelSnapshotBuilder.price` has no lower bound: negative supplements are accepted, and
  `Rules.toCents` is half-up only for non-negative amounts.
- `Query.parseOccupancy` accumulates digits in an `int` that wraps: `occupancy=2-4294967298` is
  accepted as a 2-year-old child. `SearchNode`'s sort key `(total << 20) | i` assumes
  0 ≤ total < 2⁴³ and `offset + limit` can wrap (harmless today).

**Lines of code** (non-blank, non-comment): hot path `search.c` (engine + rules + bits) **648** vs
Java `SearchEngine` + `Rules` + `Bits` **686**; decoder + validation 465 vs `SnapshotCodec` +
snapshot read 187 + ~50; catalog + epoch reclamation 180 vs `Catalog` + `CatalogRef` 118; HTTP node
768 vs 746 (`SearchNode`, `Query`, `JsonWriter`, `StaticInfo`). Tests 320, bench 204.

**Maintainability.** The hot path reads about as well as the Java (pointers to a plan block instead
of `hdr[planAt + PL_X]` even help a little). What C costs is everywhere around it: (1) memory safety
is a decode-time proof instead of a runtime check — every new field the search reads needs a
matching line in `validate()`, and forgetting one is silent memory corruption, not an exception;
(2) signed overflow is UB, so the "Limits keep every amount inside a long" argument had to be
redone with explicit bounds (and enforced on input), where Java would just wrap; (3) the GC's job —
knowing when an old catalog is unreachable — becomes an epoch scheme plus reference counts, the
code that most needs stress tests under ASan/TSan; (4) an HTTP server and JSON writer from scratch.
What C made easy: exact control of layout (one 64-byte aligned block per contract, the inventory
apart for copy-on-write), decode by `memcpy` (1,110 hotels, 75 MB, decoded and validated in 17 ms),
zero allocation that is trivially visible in the code, no warm-up and no GC in the tail.

## 2026-11-28 · Phase 3 · v2 optimised (packing + 28-day-block pruning) · `article` latency · hetzner-cx23, pi1
Re-run of the in-process figures with the current engine (commit `df1b2cd`) on the two machines that
only had pre-optimisation v2 numbers. Every jar verified before measuring (see the build rule):
`mvn clean package -pl engine-bench -am`, then SHA-1 of `core/HotelSnapshot.class` and
`core/SearchEngine.class` inside the shaded jar equal to the freshly compiled classes, and the jar
contains `SnapshotCodec` and the `boundBlocks` field (the pre-optimisation jar contains neither).

**hetzner-cx23** — fresh on-demand cx23 node (`deploy/bench/hetzner-cx23.yaml`, Temurin 25.0.5.1,
2 vCPU, 2 GiB pod; namespace deleted afterwards). Commands:
```
java -Xmx256m -Dzcbe.heap=1g -Dzcbe.threads=1,2 -Dzcbe.hotels=10,100,1000 \
     -Dzcbe.label=hetzner-cx23-v2opt -Dzcbe.out=results -jar benchmarks.jar article latency throughput
# same node, pre-optimisation jar (commit 5bff426), to separate code from hardware:
java -Xmx256m -Dzcbe.heap=1g -Dzcbe.hotels=10,100,1000 \
     -Dzcbe.label=hetzner-cx23-v2base-epyc -Dzcbe.out=results -jar benchmarks-v2base.jar article latency
```
`docs/results/phase3-article-hetzner-cx23-v2opt.md`, `phase3-article-hetzner-cx23-v2base-epyc.md`.

**Caveat: the cx23 instance type gave a different CPU this time** — AMD EPYC-Rome instead of the
Intel Skylake of the earlier runs. The old v2 jar alone is 1.1–2.4× faster on the EPYC node, so the
clean before/after comparison is the same-node pair (base-epyc → v2opt), not the old journal figure.

**pi1** — Raspberry Pi 1 B, Zulu 11 Client VM, jar built with `-Ppi` (contents verified as above).
```
java -Xmx64m -Dzcbe.heap=192m -Dzcbe.hotels=10,100 -Dzcbe.threads=1 -Dzcbe.label=pi1-v2opt \
     -Dzcbe.out=results -jar benchmarks-v2opt.jar article latency
java -Xmx64m -Dzcbe.heap=256m -Dzcbe.hotels=1000 -Dzcbe.threads=1 -Dzcbe.label=pi1-v2opt-h1000 \
     -Dzcbe.out=results -jar benchmarks-v2opt.jar article latency
```
`docs/results/phase3-article-pi1-v2opt.md`, `phase3-article-pi1-v2opt-h1000.md`.

**Latency per search, 1 thread, 2 adults** (mean / p50 / p99 µs; searches/s per core = 1 / mean):

| destination × nights | hetzner-cx23 (EPYC) v2opt | pi1 v2opt |
|---|---|---|
| 10 × 3 | 7.45 / 7.28 / 20.2 (134 k/s) | 1,060 / 1,047 / 10,992 (943/s) |
| 10 × 7 | 7.54 / 7.68 / 20.3 (133 k/s) | 1,058 / 1,065 / 11,159 (946/s) |
| 10 × 14 | 7.69 / 8.00 / 20.9 (130 k/s) | 1,121 / 1,110 / 11,352 (892/s) |
| 100 × 3 | 87.1 / 85.0 / 180 (11.5 k/s) | 8,110 / 7,971 / 24,622 (123/s) |
| 100 × 7 | 81.4 / 78.6 / 181 (12.3 k/s) | 7,636 / 5,964 / 27,349 (131/s) |
| 100 × 14 | 79.4 / 69.3 / 187 (12.6 k/s) | 7,608 / 5,710 / 27,082 (131/s) |
| 1000 × 3 | 1,880 / 1,794 / 3,820 (532/s) | 112,113 / 119,407 / 281,878 (9/s) |
| 1000 × 7 | 1,861 / 1,784 / 3,894 (537/s) | 108,388 / 127,009 / 326,506 (9/s) |
| 1000 × 14 | 2,031 / 2,058 / 4,039 (492/s) | 123,045 / 142,868 / 266,663 (8/s) |
| 100 × 7, 2A+2N | 103 / 90.5 / 245 | 8,353 / 6,095 / 28,981 |
| 100 × 7, 3A | 93.6 / 84.6 / 224 | 7,934 / 5,890 / 26,846 |

Per hotel evaluated (7 nights, 2A): cx23 0.75 µs (10), 0.81 µs (100), 1.86 µs (1000);
pi1 106 µs (10), 76 µs (100), 108 µs (1000).

**Before → after, 7 nights, 2A, mean µs** (M3 = optimisation entry above, JMH avgt):

| destination | cx23 Skylake v2 (old run) | cx23 EPYC v2 base (same node) | **cx23 EPYC v2opt** | gain, same node | pi1 v2 → **v2opt** | M3 base → opt |
|---|---:|---:|---:|---:|---:|---:|
| 10 hotels | 28.1 | 16.7 | **7.54** | ×2.2 | 1,486 → **1,058** (×1.4) | 9.45 → 3.36 (×2.8) |
| 100 hotels | 370 | 155 | **81.4** | ×1.9 | 9,809 → **7,636** (×1.3) | 95.9 → 40.1 (×2.4) |
| 1000 hotels | 5,057 | 4,466 | **1,861** | ×2.4 | — → **108,388** | 1,497 → 601 (×2.5) |

Ratio to the M3 after optimisation: cx23 ×2.2 (10), ×2.0 (100), ×3.1 (1000: smaller caches,
memory-bound); pi1 ×315 (10), ×190 (100), ×180 (1000).

Throughput section on cx23 (1 thread; `phase3-article-hetzner-cx23-v2opt.md`) agrees with 1 / mean:
10 hotels 108–135 k searches/s, 100 hotels 9.6–12.4 k/s, 1000 hotels 398–618/s depending on nights
and occupancy (2A+2N is the slowest occupancy, as on the M3 after pruning).

Reading:
- On x86 the optimisation gives about what it gave on the M3 (×1.9–2.4 same node). The cx23 now does
  **~12,000 searches/s per vCPU on a 100-hotel destination** and ~540/s at 1000 hotels (the M3 1,664/s).
- On the Pi the gain is smaller (×1.3–1.4): probably because the C1-only Client VM does not exploit the packed loops
  the way C2 does; only the algorithmic part (pruning) pays off fully.
- **1000 hotels fits on the Pi 1 (512 MB, 426 usable)**: forked JVM with a 256 MB heap plus a 64 MB
  parent; ~365 MB used during the run and up to ~60 MB swap touched while the catalog was generated,
  no OOM. ~110 ms per search, ~9 searches/s. Tight: no room for anything else on the board.

Caveats: cx23 shared vCPUs (p99.99 up to 8 ms); pi1 has a bimodal distribution at 1000 hotels
(p50 above the mean; JIT/GC on the single core) and p99 ~10 ms even at 10 hotels (OS and JMH share
the core). The cx23 1000-hotel latency rows for v2opt vs base-epyc are from two separate JVM runs on
the same node a few minutes apart.

Not done / attempts: cx23 `page`, `gc` and `scaling` sections not re-run (latency and throughput
only). On the Pi only latency (no throughput, page, gc). First attempt to watch the cx23 run used the
wrong completion check (the Markdown file is only written at the end of each section) and was
stopped; no measurement was affected.

## 2026-11-28 · Ports · golden edge cases · local-m3max
`ports/README.md` (Edge cases), `engine-bench/.../GoldenEdgeCases.java`. The port authors broke
three rules on purpose and still matched 900/900: free-nights tie-break, `WEEKDAYS` packages,
half-up rounding of per-night percents. 10 hand-built hotels (destinations 100-109) and 143
targeted requests appended after the 900 `RequestMix` ones (those and their 212,107 expected lines
byte-identical): 1,043 requests, 212,241 lines.

**Mutations of the Java engine** (regenerated, then reverted): free nights to the earliest night →
9 requests change; weekday +1 / −1 → 12 / 13; per-night percent truncated → 10 (+1 cent each). The
synthetic part never changes. The same three mutations in the Go port: 9, 12 and 10 requests fail.

**Ports on the new data**: search results already equal in Go, Rust and C (1,043/1,043; C also
under ASan/UBSan and the fuzz/reclaim/TSan runs of `make test`). Only harness bugs: the Go and
Rust request-mix tests assumed every request of `requests.csv` comes from `RequestMix` (Go iterated
all destination ids up to the highest one and compared request 900 with a generated one; Rust
asserted 900 = file length). Fixed: they check the `RequestMix` requests of the synthetic
destinations and that the rest are in destinations of their own.

## 2026-11-28 · Phase 4 · per-destination catalog chunks · local-m3max
Fix for the finding above: the update cost grew with the catalog because `Catalog.withHotel` copied
the whole reference and version arrays.

**Design.** `Catalog` holds one immutable `Chunk` per destination id (`HotelSnapshot[]`, `long[]`
versions, `int[]` catalog index of each slot, ascending). Replacing a hotel within its destination
clones that chunk's two arrays and the top-level `Chunk[]` (one reference per destination id);
every other chunk, every snapshot and the index maps (`chunkOf`/`slotOf` per catalog index, sorted
ids for `indexOf`) are shared. The hotel index stays dense and stable (`0..size()-1`, new hotels
appended), so `SearchResult.hotelIndex`, `Valuator`, `Diagnostics`, `StaticInfo` arrays and rate ids
in the search node are unchanged. Search: one volatile read, then `cat.chunk(dest)` and a walk over
the chunk's contiguous arrays (one indirection less than `byDestination[d][k]` → `hotels[hi]`).
Adding a hotel, or moving one to another destination, rebuilds the catalog (O(hotels), indexes and
versions kept): rare events. Stale/duplicate versions are ignored as before (also for moves).
Tests: `ChunkedCatalogTest` (sharing of untouched chunks, per-hotel version rules, add, move between
destinations, 200 random swaps equal to a full rebuild). `-Ppi` (release 11) compiles.

**Method.** `UpdateCostBenchmark` now takes `hotels` = catalog size in destinations of up to 500
(`DatasetSpec.large`): 1000 = 2×500, 5000 = 10×500, 20000 = 40×500 (the phase 4 figure used one
1000-hotel destination). JMH avgt, 2 forks, 5×1 s warm-up, 5×2 s, `-prof gc`, `-Xms4g -Xmx4g`.
Jars: `mvn clean install -DskipTests -pl engine-core,engine-datagen,engine-bench`, copied aside as
`before.jar` / `after.jar`; checked that `after.jar` contains `Catalog$Chunk` and that its
`SearchEngine` references it, and that `before.jar` does not.
```
java -cp before.jar org.openjdk.jmh.Main UpdateCostBenchmark -prof gc
java -cp after.jar  org.openjdk.jmh.Main UpdateCostBenchmark -prof gc
java -cp {before,after}.jar org.openjdk.jmh.Main 'SearchBenchmark.search$' -p hotels=10,100,1000 \
     -p nights=7 -p occupancy=A2 -bm avgt -tu us -f 1 -wi 3 -w 1 -i 5 -r 2
```
Load: other agents were using the machine (load average 3.5–9 on 14 cores during the runs).

**Cost of one update** (µs and bytes allocated per update, mean ± 99.9 % CI):

| catalog | allotment change before → after | inventory event before → after | contract published before → after |
|---|---|---|---|
| 1,000 (2×500) | 0.89 µs, 18.2 KB → **0.77 µs, 12.3 KB** | 0.95 µs, 19.4 KB → **0.66 µs, 13.5 KB** | 3.13 µs, 68 KB → **3.03 µs, 63 KB** |
| 5,000 (10×500) | 2.69 µs, 66 KB → **1.19 ± 0.35 µs, 12.3 KB** | 2.73 µs, 67 KB → **0.64 µs, 13.5 KB** | 4.83 µs, 122 KB → **3.20 µs, 67 KB** |
| 20,000 (40×500) | 7.44 µs, 246 KB → **1.05 µs, 12.4 KB** | 6.82 µs, 247 KB → **0.59 µs, 13.6 KB** | 8.80 µs, 300 KB → **3.24 µs, 65 KB** |

The cost no longer depends on the catalog size: it depends on the size of the touched destination
(500 refs + 500 versions ≈ 6 KB, plus ~6 KB of copied inventory) and, marginally, on the number of
destinations (top-level array). ×7 faster and ×20 less garbage at 20,000 hotels; one writer thread
absorbs ~1.5 M inventory events/s whatever the catalog size.

**Search latency** (µs, 7 nights, 2A, full benchmark catalog; runs interleaved
before/after/before/after/before to spread the load):

| destination | before (3 runs) | after (2 runs) |
|---|---|---|
| 10 hotels | 3.39 / 3.42 / 3.50 | 3.38 / 3.32 |
| 100 hotels | 44.4 / 42.8 / 41.5 | 42.4 / 42.0 |
| 1000 hotels | 763 / 753 / 771 (±160–700) | 724 / 650 (±110–220) |

No regression; at 1000 hotels possibly slightly faster (contiguous chunk walk) but within the noise
of the loaded machine. Allocation on the search path still 0 (`ZeroAllocationTest` green).

**Failed attempt, for the record.** The first "after" run hung on its last combination
(`inventoryEvent`, 20,000): the forked JVM disappeared during warm-up and the JMH parent waited for
~80 min (probably killed by the concurrent activity on the machine; not reproduced). Killed it and
re-ran only that combination (0.59 µs, 13.6 KB); the other eight results come from the first run.

**Maintainability cost: low.** `Catalog` grows from ~140 to ~210 lines: a nested immutable `Chunk`,
two index maps and a `flatten` for the rebuild paths. The hotel index is now an indirection
(`chunks[chunkOf[i]].hotels[slotOf[i]]`) instead of a plain array position: `hotel(i)` and
`version(i)` cost two more loads (only valuation and diagnostics use them; the search does not).
The invariants to keep (slots ascending by catalog index, maps shared only when nothing moves) are
covered by `ChunkedCatalogTest`. Not done: chunking inside a large destination (a 1000-hotel
destination still copies ~12 KB per update) and batching several updates per swap.

## 2026-11-28 · Public demo node · why computeNanos is above JMH · hetzner-cx23 (Skylake, shared vCPU)
Question: the demo (`search-node` 0.1.2, 1-CPU limit, 2 workers, JDK 25, G1) reported `computeNanos`
0.6–3.4 ms (100 hotels) and 6–10 ms (1000 hotels) warm, 34–49 ms for the first search after minutes
idle, while JMH on a cx23 said 81 µs / 1.9 ms. `computeNanos` brackets only `engine.search` (no
parsing, sorting or JSON), so the gap had to be in the machine or in how the search is called.
All probes ran on the demo's own node (`adapted-pipefish…`, Intel Xeon Skylake IBRS, 2 vCPU),
pinned with `nodeName` in a throw-away namespace (deleted afterwards); jar built with `mvn clean`
and SHA-checked (core `SearchEngine.class` in the shaded jar = freshly compiled). Probe programs
(`Gap`, `Rep`, an HTTP `Client`) lived in the session scratchpad, not in the repository.

**1. Hardware/JDK: JMH on the demo's node** (quick profile, 1 thread, `-Xms700m -Xmx700m
-XX:+AlwaysPreTouch`, `phase3-quick-demo-node-skylake-jdk25.md`):

| 7 nights, A2, mean / p50 µs | JDK 25.0.5.1 | JDK 21.0.13.1 | earlier JMH, cx23 **EPYC** (v2opt entry) |
|---|---:|---:|---:|
| 100 hotels | 179 / 158 | 164 / 152 | 81 / 79 |
| 1000 hotels | 3,532 / 3,387 | 4,018 / 3,908 | 1,861 / 1,784 |

JDK 25 vs 21: no difference (within noise). **The comparison baseline was the wrong CPU**: this
cx23 is a Skylake, ×2 slower than the EPYC the 81 µs figure came from (Hetzner does not fix the CPU
of the type; already seen in the v2opt entry). Ratio demo/JMH on the same node: ×4 (100) / ×2 (1000).

**2. Same code, in process, with an idle gap between searches** (`Gap`: demo-like requests,
booking = today, channel 0, 2A, 7 nights; time around `engine.search` only, as `computeNanos`;
G1, `-Xmx512m`, 100 samples):

| gap between searches | 100 hotels p50 µs | 1000 hotels p50 µs |
|---|---:|---:|
| 0 (back to back) | 176 | 3,289 |
| 200 ms `Thread.sleep` | 740 | 6,387 |
| 200 ms busy spin (`onSpinWait`) | 617 | 4,952 |
| 2,000 ms sleep | 798 | 7,288 |

This reproduces the demo's numbers **without HTTP**. A lone search on a shared-vCPU host finds the
L1/L2/L3 caches, TLB and branch predictors full of other tenants' work and reads the destination's
data from DRAM again; JMH (and back-to-back loops) measures the hot case. Busy-spinning the core
does not help much, so it is not C-states or frequency: it is eviction by the rest of the host.
Request shape ruled out on the M3 (RequestMix vs demo-like lead times/channel: ≤ 10 %).
Same experiment on the M3 Max: 48 → 473 µs (100) and 632 µs → 4.0 ms (1000) with a 200 ms sleep, so
this is not Hetzner-specific (on macOS, partly also E-core scheduling after sleep).

**3. Is the HTTP path slower than the in-process search? No.** `Rep` in process with the demo's
flags (mixed JIT warm-up over every destination/nights/occupancy, as the node's warm-up), then:
back-to-back stream of different requests 147 µs (100) / 2,964 µs (1000), i.e. a mixed JIT profile
is not slower than JMH's per-configuration forks (hypothesis "megamorphic/deopt in the node" fails).
Demo protocol after a 1 s gap: first run 671 / 6,120 µs, median of 4 immediate repeats
336 / 3,979 µs. Through the real node over HTTP (`&repeat=5`, below): 247–356 / 3,949–4,576 µs.
Same figures: the HTTP path adds nothing to the search. Four repeats after a cold start do not fully
re-warm the caches, hence warm ≈ ×1.5 (100) / ×1.2 (1000) JMH.

**4. Variables tried on the node** (one at a time, 100 samples, cold = 200 ms gap):

| change | hot 100 / 1000 µs | cold 100 / 1000 µs | verdict |
|---|---|---|---|
| default (`-Xmx512m`, 4 KB pages), 3 runs | 176–194 / 2,857–3,289 | 676–766 / 5,123–6,387 | baseline |
| `-Xms512m -XX:+AlwaysPreTouch -XX:+UseTransparentHugePages` (2 MB pages, checked with `-Xlog:pagesize`), 3 runs | 157–174 / 2,545–3,259 | 547–573 / 4,466–6,022 | **cold −20 % at 100 hotels**, 1000 within noise; kept |
| CPU limit removed (demo pod, via HTTP, `repeat=5`, 30 samples, 1 s gap) | warm 356 / 3,949 | 751 / 6,714 | no gain (limit 1: 247 / 4,576 warm, 777 / 7,326 cold); CFS throttling is not the cause; limit restored |
| JDK 21 instead of 25 | 189 / 3,526 | 672 / 5,116 | same |

**5. First search after minutes idle** (0.1.3, THP; 3 × 3 min idle, then 1000 hotels, then 100):
1000 hotels 17.5–19.3 ms (warm repeats 1.4–3.2 ms); the 100-hotel search right after it
1.6–4.6 ms. The reported 34–49 ms was on 0.1.2 (4 KB pages; not re-measured under identical
conditions, so the halving is indicative only). After minutes idle even the page tables and the
JVM's own code are out of cache; nothing in our code can keep them in without spending CPU.

**6. Where the time of one `/v2/hotel/available` goes on the node** (temporary `nanoTime`
instrumentation, not committed; node in a probe pod with the demo's flags and a 1-CPU limit, a Java
`HttpClient` in a second container of the same pod calling `localhost`, page of 20 hotels,
~11 KB of JSON; p50 µs over 200 requests; "parse" = query string + request setup, "send" =
`sendResponseHeaders` + body write + close; the JDK server's own header parsing before the handler
is not included):

| | parse | search | sort page | JSON (20 hotels) | send | total |
|---|---:|---:|---:|---:|---:|---:|
| 100 hotels, back to back | 60 | 581 | 32 | 101 | 595 | 1,478 |
| 100 hotels, 200 ms gap | 34 | 629 | 13 | 76 | 443 | 1,248 |
| 1000 hotels, back to back | 48 | 5,167 | 75 | 92 | 476 | 5,990 |
| 1000 hotels, 200 ms gap | 33 | 5,591 | 76 | 100 | 450 | 6,292 |

Even "back to back" over HTTP the search is cold (581 µs, not 176): the client JVM, the HTTP server
and the kernel run between two searches on the same 2 vCPUs. JSON writing of a 20-hotel page is
75–100 µs (6–8 % of the request at 100 hotels, < 2 % at 1000); the send (JDK `HttpServer` + loopback
TCP, whose receive side also runs on the sender's CPU) is ~0.45 ms. A binary protocol (gRPC,
protobuf) could only shave part of the 75–100 µs of JSON; the search dominates from 100 hotels up,
and the transport cost is the server and kernel, which gRPC does not remove.

**Changes (image `miguelperezcolom/zcbe-search-node:0.1.3`, site redeployed)**
- `deploy/demo/search-node.yaml`: `-Xms512m -XX:+AlwaysPreTouch -XX:+UseTransparentHugePages`
  (RSS 581 MiB of the 1 GiB limit), `-Dzcbe.warmup=5`, `-Dzcbe.maxRepeat=5`.
- `SearchNode`: `zcbe.warmup` (seconds of RequestMix searches over every destination before
  listening: 2,496 searches in 5.2 s on the demo), so the first visitor after a deploy does not pay
  for the interpreter/C1; `&repeat=N` (capped by `zcbe.maxRepeat`, default 1 = off) adds
  `meta.repeat` and `meta.warmComputeNanos` (median of N−1 immediate repeats). `computeNanos` keeps
  its meaning (first run). Cost: ~30 lines; repeat multiplies the CPU of a request by ≤ 5 (rate limit
  and queue still apply).
- Website `/performance`: requests `repeat=5` and shows a "Back to back (median)" column next to
  the cold compute, with an explanation.

**Before → after via the Netlify proxy** (30 searches per destination, 1 s apart, 2A, 7 nights):

| | 0.1.2 computeNanos p50 | 0.1.3 computeNanos p50 | 0.1.3 warmComputeNanos p50 | JMH same node mean / p50 |
|---|---:|---:|---:|---:|
| 100 hotels | 781 µs | 777 µs | 247 µs | 179 / 158 µs |
| 1000 hotels | 7,840 µs | 7,326 µs | 4,576 µs | 3,532 / 3,387 µs |

Reading: the engine on the demo is as fast as JMH says **for this CPU** (Skylake, not EPYC); a lone
search pays ×4 (100) / ×2 (1000) for cold caches on a shared host, which our code cannot change
(THP trims ~20 % of it in process; via the proxy at a 1 s gap the change is within noise). The
honest way to show it is both numbers, which the demo now does. Failed hypotheses: JDK version, CFS
throttling, request shape (lead time, channel), JIT profile of mixed traffic, a slower code path
under HTTP.

## 2026-11-28 · Phase 5 · pre-booking, booking saga, cancellation (TEST bookings) · local-m3max
Write side only: the search is untouched (still eventual and lock-free). Apple M3 Max, OpenJDK 26,
everything on the laptop, which was **not idle** (other agents' builds and containers; load average
4–13 during the runs, noted per run in the raw files). Stack (`deploy/local/docker-compose.yml`,
second project `zcbe-p5` on ports 5434 / 9095 / 8115): Postgres 17 and Kafka 4.1.1 in Docker
Desktop, **EventConductor orchestrator 2.42.1** (`miguelperezcolom/orchestrator-standalone-app`,
kafka + jpa mode, its own Postgres) — an **amd64-only image running under Rosetta emulation** —,
backoffice jar (Hikari 10 connections, booking workers = 3 Kafka consumers inside it) and a
Kafka-fed search node on the host. Seed: 10 hotels (destination 0). Raw outputs and the load tool:
`docs/results/phase5/` (`BookingLoad.java`, `run-load.sh`). Build: `mvn -pl backoffice -am install`
(the shared `~/.m2` once served an engine-core from another worktree without the new classes: the
first build failed to compile; rebuilt with `-am`, jar checked to contain `CancellationPenalty`).

Design in one paragraph: `POST /v2/hotel/prebook {rateId}` revalidates the option with the same
`Valuator` on a projection of the hotel cached per `write_rev` (bumped by every contract/inventory
change), then in one transaction locks the stay's `inventory_usage` rows `FOR UPDATE` in night order,
checks `sold + held + rooms ≤ allotment` on allotment nights, adds the hold and writes the inventory
event (allotment − sold − held) to the outbox. Snapshots and inventory events now always subtract the
usage; with no bookings the bytes are the old ones (golden/engine-bench unchanged, they never touch
the DB). `book` starts the EventConductor saga `zcbe-booking` (confirm-hold → charge (simulated) →
send-confirmation (stored), compensations release-booking / refund); `zcbe-booking-on-request` waits
for the hotel's message; `zcbe-hold-expiry` (TIMER per hold) and `zcbe-hold-sweep` (cron every 15 s)
release holds. `cancel` applies the plan's tiers (`CancellationPenalty`, engine-core).

**No overselling** (`BookingConcurrencyPgIT`, real PostgreSQL row locks, service level, no HTTP):

| test | result |
|---|---|
| 50 threads race for the last k = 5 units, 3 overlapping stays all crossing one night | exactly **5 won, 45 sold out**, in all 3 runs; race latency p50 30–42 ms, p99 44–58 ms, wall 46–60 ms |
| 50 threads × 20 prebooks with releases (churn), k = 3 | max usage per night = 3 in every run; 9–17 holds granted over time |
| expiry / declined charge (compensation) / cancellation | every path back to 0 used units, inventory event = allotment again |

Plus 10 H2 tests (`BookingServiceTest`) and `CancellationPenaltyTest` (engine-core). First attempt
of the race test failed **by test design**: the three stays did not share a night, so 9 holds were
legitimately possible (A + B ≤ 5 on one night, B + C ≤ 5 on the next); fixed to stays that all cross
the same night.

**Prebook over HTTP** (`BookingLoad mode=prebook`, random best deals of destination 0, 1–7 nights;
release=true = every held prebook is released right away, i.e. two write transactions):

| run | held p50 / p90 / p99 | sold out (409) p50 / p99 | throughput |
|---|---|---|---|
| 1 thread, release | **3.9 / 4.7 / 6.1 ms** | — | 122 prebooks/s (+122 releases/s) |
| 50 threads, release | 85 / 207 / 518 ms | 65 / 376 ms | **230 held prebooks/s** (+230 releases/s) |
| 50 threads, no release (inventory drains) | 35 / 128 / 558 ms | 7.3 / 36 ms | 288 held/s, 3,547 answered/s |
| 50 threads, release, **per-hold EC timers on** | 82 / 204 / 510 ms | 69 / 442 ms | 235 held/s (orchestrator at 590 % CPU starting timers) |

- Where the time goes under concurrency: **the per-hotel event sequence**. Every committed hold bumps
  `hotel.event_seq` (phase 4: per-hotel order = commit order), so commits of one hotel serialise on
  that row; with only 10 hotels, 50 clients queue ~5 deep per hotel. Refusals (409) stop at the night
  rows and never reach the hotel row: 7 ms p50 at 3.5 k/s. The night locks are not the bottleneck;
  the event ordering is. More hotels spread it (not measured here: the PG run had 10 hotels).
- **Contrast, same client, same 50 threads, same stays, on the search node**: p50 **0.64 ms**,
  p99 1.4 ms, **70,213 searches/s** (10-hotel destination). Searching is ~300× the write throughput
  and ~100× faster at p50: this is exactly where locks and the database belong — on the 1 request in
  hundreds that books, not on the searches.

**Book and saga** (`BookingLoad mode=book`: prebook + book + poll `GET /v2/hotel/booking` every 20 ms):

| run | prebook p50 / p99 | `POST /book` answer p50 / p99 | book → CONFIRMED (saga) p50 / p90 / p99 | rate |
|---|---|---|---|---|
| 1 thread, 20 bookings | 6.6 / 33 ms | 3.0 / 20 ms | **0.40 s** / 1.9 s / 3.0 s | — |
| 20 threads, 200 bookings | 21 / 160 ms | 7.3 / 38 ms | 1.8 s / 6.3 s / 9.3 s | **1.2 confirmed/s** |

- `POST /book` only flips the hold to BOOKING and commits (3–7 ms); the saga runs after it.
- The saga is ~6 engine transitions plus 3 worker round trips over Kafka; the orchestrator runs
  emulated (amd64 on arm64) and becomes the bottleneck at ~1.2 sagas/s with 800 % CPU. Two sagas
  of the 1-thread run took over 120 s (the client gave up; both confirmed later) while the orchestrator
  was still catching up with ~5,400 hold-timer starts queued by the earlier load run. Native images /
  the phase 6-7 machines are needed before quoting saga throughput; the write side itself is not the
  limit (workers spend ~25 ms per step).

**Hold expiry** (holds of 20 s, per-hold timers): released **7.6–7.9 s after expiry** (10 holds,
`local-m3max-hold-expiry.txt`). Decomposition from the orchestrator's step records: the TIMER fired
1.9 s after its deadline (timer scan every 1 s), the `expire-hold` task reached the worker 5.7 s
later (orchestrator outbox → Kafka, emulated), the worker took 25 ms.
- First attempt: holds released ~8–10 s late with the timer scan left at its default (10 s): the
  compose file set `WORKFLOW_TIMEOUTSCANINTERVALMS`, which a `@Value("${workflow.timeout-scan-interval-ms}")`
  does not bind; the right variable is `WORKFLOW_TIMEOUT_SCAN_INTERVAL_MS`.
- **Per-hold timers do not scale here**: one orchestrator process per prebook, started at ~10–12/s
  by this emulated orchestrator, against 230 prebooks/s. A 20 s load run left ~5,400 timer starts
  queued (most for holds already released). Changes: a start is skipped if the hold is no longer
  HELD when its turn comes, `zcbe.booking.hold-timers=false` turns them off, and the scheduled
  `zcbe-hold-sweep` (one process every 15 s, whatever the rate) releases every overdue hold — the
  safety net, and the mechanism to use under load (expiry then within ≤15 s + dispatch).

**Visibility** (`BookingLoad mode=visibility`, 60 rounds, 2-night stays): the backoffice makes a room
the hotel's last unit (allotment 1), the client waits until the node serves that event version,
prebooks the room and polls the node's search until the hotel's best deal is no longer that room.

| | n | p50 | p90 | p99 |
|---|---:|---:|---:|---:|
| hold commit (prebook answer) → room gone from the node's search | 42 | **1.2 ms** | 2.0 ms | 2.8 ms |
| prebook request → gone | 42 | 53 ms | 62 ms | 66 ms |

- The ~50 ms between request and answer is a cache miss by construction of the test (each round
  changes the allotment through the backoffice, which bumps `write_rev`, so the prebook re-projects the
  hotel); steady-state prebooks are the 4 ms above. 6 rounds never saw the room disappear (the hold
  took a unit on free-sale / on-request nights, where availability is not reduced) and 31 of 60 rounds of
  the first attempt were refused: that attempt looked at the node before it had applied the
  allotment event (fixed by waiting for the node's hotel version first).
- Inventory events are now cheap (cached projection minus usage, no contract reload): the phase 4
  open issue ("an inventory event should not need the whole projection") is solved for bookings.

Not measured / limitations: the orchestrator's own throughput natively (amd64 image only);
prebooks on more hotels (the PG used 10); Testcontainers not used (Docker Desktop shared and the
disk nearly full): the concurrency IT runs against a Postgres given with `-Dzcbe.pg.url`.

## 2026-11-28 · Public demo write side · prepared, not yet deployed · local-m3max
Goal: TEST bookings on the public demo (`deploy/demo/write-side.yaml`, namespace `zcbe-write`:
Postgres, single-node KRaft Kafka, EventConductor 2.42.1 native on amd64, backoffice image
`miguelperezcolom/zcbe-backoffice:0.1.0`; search node `0.1.4` switched to the Kafka feed). Images are
pushed, the Secret and the workflow ConfigMap exist, the web (banner + `/api/booking/*` proxy) is in
production. **Not applied**: the cluster was at its NodePool CPU limit (20) with the phase 7 sharding
benchmark (`zcbe-shard`) on 5 extra nodes; waited 45 min (22:35–23:20 CET) without it finishing.
No end-to-end figures yet.

Nightly reset (`POST /api/admin/reset`), checked against a scratch Postgres 17 on the laptop with the
full seed (1660 hotels, 10/50/100/500/1000):

| run | seed (delete + re-insert, one transaction) | republish 1660 snapshots | total |
|---|---:|---:|---:|
| default JDBC batches | 142.7 s | 55.4 s | 198 s |
| `reWriteBatchedInserts=true` (kept in the manifest) | **95.2 s** | 56.2 s | 151 s |

- First start's seed (same code path): 131.7 s. The time is the seed's many small batches per hotel,
  not the delete; a cx23 will be slower — the CronJob allows 15 min.
- Rate limit, same run: 7 back-to-back `POST /v2/hotel/release` from one client with writes = 1/s,
  burst 5 → `404 ×5, 429 ×2`, as designed.

## 2026-11-28 · Phase 7 · sharding by destination · hetzner-cx23 (cluster, one pod per node)
Design: `docs/design/sharding.md`. Search node with `-Dzcbe.destinations` (generates, or keeps from
the Kafka feed, only its destinations; 421 for the others; the `rateId` now carries the hotel id),
a Java router (`io.mateu.zcbe.node.Router`, JDK `HttpServer` + `java.net.http` client, shard map
file) and, from the same map, a generated nginx configuration. engine-core untouched. Tests:
`DestinationFilterTest`, `RouterTest` (two shards, one with two replicas, behind the router:
searches, valuations and `/v2/destinations` byte-identical to a node with the whole catalog).

**Setup.** Namespace `zcbe-shard` on the cluster (`deploy/shard/zcbe-shard.yaml`): every pod on its
own freshly provisioned cx23 (required anti-affinity; never with the demo pod), no CPU limits,
memory 2 GiB per pod, Temurin 25.0.5.1, search node `-Xms1400m -Xmx1400m -XX:+AlwaysPreTouch`
G1, 2 worker threads, queue 128 (same JVM flags for every share). Jars built with
`mvn clean install -DskipTests -pl engine-core,engine-datagen,engine-bench,search-node`; the
shaded `search-node.jar` and `benchmarks.jar` contain the same `SearchEngine.class` (SHA-1
`4f4f2858a011`) as `engine-core/target/classes`, and the SHA-1 of the jar in every pod equals the
local one. Load: vegeta 12.12.0 at a constant rate (open model) from a `loadgen` pod on its own
node, scripts in `docs/results/shard/` (`targets.py`, `attack.sh`, `analyze.py`, `node.sh`,
`run-b.sh`, `switch-map.sh`); raw results summarised in the pod and deleted (disk).

**Catalogue.** `zcbe.hotels=25,100,400*24`: 72 destinations (sizes 25, 100, 400 repeated),
**12,600 hotels**, ~800 MB of live heap after GC (~64 KB/hotel, measured on the M3) — far larger
than the 16 MB L3 of the cx23 (lscpu). Shares are contiguous destination ranges (every share has
the same mix of sizes): 1/2 = 0-35, 1/3 = 0-23, 1/4 = 0-17, 1/8 = 0-8, 1/24 = 0-2.
Requests (`targets.py`): destination uniform over the node's (or the cluster's) destinations,
check-in uniform over 2027, 3/7/14 nights, occupancy 2 / 2-8 / 3 / 2-5-9, bookingDate 2026-12-01,
`limit=1` (every hotel is still evaluated; small responses so the client does not dominate).
`MIX=jmh`: the JMH `RequestMix` instead (7 nights, 2 adults, booking lead 0-180 days, channels,
markets, 10 % two rooms). "compute" = the node's own `computeNanos` (the engine call only);
latency = vegeta, client side.

**Machines.** cx23 again comes with different CPUs: shard-0 and shard-2 Intel Xeon Skylake,
shard-1 AMD EPYC-Rome, router and loadgen EPYC-Rome. Experiment a ran entirely on shard-0
(Skylake), so only the share changes.

**a. One node with the whole catalogue vs one node with 1/N of it** (shard-0, Skylake; latency at
500 req/s, 60 s after 30 s warm-up; compute p50 per destination size; µs/hotel = Σ compute /
Σ hotels evaluated; max served = best 200/s of 15 s steps at 800–3200 req/s offered):

| share (N) | hotels on the node | build | p50 / p99 ms | compute p50 µs (25 / 100 / 400 hotels) | µs/hotel | max served/s |
|---|---:|---:|---|---|---:|---:|
| 1 | 12,600 | 114 s | 2.54 / 14.0 | 178 / 593 / 3,014 | 8.43 | 1,327 |
| 1/2 | 6,300 | 57 s | 2.38 / 12.6 | 178 / 577 / 2,851 | 7.93 | 1,324 |
| 1/3 | 4,200 | 38 s | 2.40 / 13.9 | 179 / 584 / 2,943 | 8.03 | 1,278 |
| 1/4 | 3,150 | 30 s | 2.56 / 13.3 | 183 / 597 / 3,142 | 8.55 | 1,152 |
| 1/8 | 1,575 | 17 s | 2.53 / 13.5 | 178 / 594 / 3,044 | 8.28 | 1,256 |
| 1/24 | 525 | 6.7 s | 2.36 / 11.2 | 148 / 504 / 2,624 | 7.16 | 1,405 |
| one destination, 200 req/s | 25 / 100 / 400 | 1–6 s | 2.18 / 2.58 / 4.52 | 180 / 569 / 2,560 | 7.98 / 6.35 / 6.94 | — |

Same with the JMH request mix (`MIX=jmh`): whole catalogue 8.64 µs/hotel, 1/24 7.06, one
destination 7.87 / 6.39 / 6.87: the request mix is not the difference.

**Anchors on the same node type** (Skylake cx23, idle, one thread):
- JMH `SearchBenchmark.search`, 7 nights, 2A, `-Dzcbe.hotels=25,100,400`, `-f 1 -wi 3 -i 5`
  (`docs/results/shard/jmh-hetzner-cx23-skylake.txt`): mean / p50 / p99 = 36.7 / 33.3 / 84.1 µs
  (25 hotels, 1.47 µs/hotel), 131 / 121 / 306 µs (100, 1.31), 888 / 853 / 1,976 µs (400, 2.22).
- `CacheProbe` (new, engine-bench; same search and RequestMix in process, whole 12,600-hotel
  catalogue in the heap, shard-2, `docs/results/shard/cacheprobe-hetzner-cx23-skylake.txt`):

| searched destinations | back to back: µs/hotel | 1 ms idle after each search | 4 ms idle |
|---|---:|---:|---:|
| one of 25 hotels (1.4 MB) | **1.52** (p50 35 µs) | 5.19 | 6.89 (p50 159 µs) |
| one of 100 | 1.47 | — | 5.47 |
| one of 400 (22 MB) | 2.53 | — | — |
| 3 (1/24 share, 29 MB) | 2.90 | — | — |
| all 72 (whole catalogue) | **3.36** | 5.69 | 6.42 |

Reading (the article's claim "a node whose share fits in its cache answers every search in the
fast regime"):
- **In process, back to back, the cache effect is real but moderate**: from 1.5 µs/hotel (one small
  destination, resident) to 3.4 µs/hotel when searches roam over the whole 690 MB catalogue
  (×2.2). A 1/24 share (29 MB, still ~2× the L3) only gets to 2.9. "Fits in the cache" means
  a few MB per node here, i.e. one or two destinations, not 1/2–1/4 of a catalogue.
- **Behind HTTP at realistic load the fast regime is not reached by shrinking the share.** From
  12,600 hotels down to 525, and even a node holding a single 25-hotel destination, cost 6–9
  µs/hotel and the same ~1,300 searches/s per node. The in-process probe reproduces this with idle
  gaps alone: one resident 25-hotel destination costs 6.9 µs/hotel if the thread idles 4 ms between
  searches (a node at 500 req/s on 2 workers idles ~4 ms per thread). On the M3 the same probe
  goes 0.38 → 2.8 µs/hotel with a 2 ms gap. What is lost while idle (caches refilled by other
  work and tenants on shared vCPUs, branch predictors, clock/power state) costs more than the
  working-set size. Near saturation the gap shrinks and cost falls only to ~6–7 µs/hotel (the
  HTTP stack and the dispatcher share the two vCPUs).
- So the HTTP-path figure is ~4–5× the JMH one on the same machine, whatever the share; the JMH
  number is the "hot, resident" bound. Sharding does not buy per-hotel speed here; it buys
  capacity (b) and memory/start-up time (build 114 s → 6.7 s).

**b. Aggregate throughput behind a router** (`run-b.sh`; the same destination sequence sent
directly to the right shard — client-side routing —, through the Java router, and through nginx
with the configuration the Router writes from the same shard map; router pod on its own EPYC
node; 30 s warm-up per path, latency 60 s, saturation steps 15 s):

| N | shards (CPU) | latency rate | p50 / p99 ms direct | Java router | nginx | max served/s direct | Java router | nginx |
|---|---|---:|---|---|---|---:|---:|---:|
| 1 | Skylake | 500 | 2.58 / 13.3 | 3.52 / 14.1 | 3.24 / 13.2 | 1,311 | 1,315 | 1,339 |
| 2 | Skylake + EPYC | 1,000 | 2.11 / 12.9 | 3.25 / 13.8 | 2.82 / 12.6 | 2,780 | 2,779 | 2,782 |
| 3 | Skylake + EPYC + Skylake | 1,500 | 2.51 / 14.7 | 4.31 / 22.4 | 3.24 / 15.8 | 3,803 | 3,488 | 3,917 |

- Throughput scales with N: 1,311 → 2,780 (×2.1) → 3,803 (×2.9). Not superlinear (a shows no
  per-node gain from the smaller share); N=2 slightly above ×2 because shard-1 is an EPYC.
  With uniform demand the slowest shard sets the aggregate (≈ N × its own capacity).
- **Router overhead**: +0.9–1.8 ms p50 for the Java router (JDK `HttpClient`), +0.6–0.7 ms for
  nginx; p99 equal within noise except the Java router at N=3 (22 vs 15 ms). The Java router
  saturates its 2 EPYC vCPUs at ~3,500 forwarded req/s; nginx forwarded 3,917/s (the shards'
  limit) with CPU to spare.
- Past saturation nginx and the Java router both turned overload into client timeouts at 5,000
  req/s offered (direct: the shards shed with 503 and keep serving 3,800/s). Not tuned.

Not done (stopped to free cluster capacity, see below): **N=4** (needs 4 shards + router +
load generator = 6 nodes; the NodePool CPU limit of 20 left 5 for this namespace) and
**c. bootstrap from Kafka**. Bootstrap from the synthetic catalogue, from the start-up logs of
experiment a (catalog build in parallel on 2 vCPUs, before the node listens): 12,600 hotels 114 s
(Skylake), 6,300 57 s (Skylake) / 36 s (EPYC), 4,200 38–47 s (Skylake) / 26–27 s (EPYC),
3,150 30 s, 1,575 17 s, 525 6.7 s: linear in the share (~9 ms/hotel Skylake, ~6 ms EPYC). From
Kafka a shard would still read every record of the topics (keyed by hotel, not partitioned by
destination) and drop the foreign ones, so its bootstrap would not shrink with the share; the
`SyntheticPublisher` tool and a `kafka` pod in the manifest are ready for that measurement.

**Failed attempts / incidents, for the record.**
- First JMH launch used `-jar benchmarks.jar` (its main is `BenchMain`, "unknown section"); rerun
  with `org.openjdk.jmh.Main`.
- The first Java router had no admission control: at 3,600 req/s offered (N=2) it collapsed
  (7,515 × 502 and 38,064 client timeouts, 487 ok/s) and recovered afterwards. Added
  `zcbe.router.maxInFlight` (503 past 256 in flight); the N=2 and N=1 rows above are re-runs
  with it. It does not protect the accept stage: at 4,200 req/s (N=3) the router still went to
  timeouts (1,138 ok/s).
- First nginx run at N=3 came right after that router collapse and was erratic (2,654 ok/s at
  3,000 offered, timeouts at 3,600, 3,824 at 4,200); re-run 2 min later, clean
  (3,000 / 3,578 / 3,917 ok/s): the table uses the re-run.
- `router.sh` used `pkill -f Router`, which also matched the `kubectl exec` shell that generated
  the nginx file (exit 143); the router was running anyway; fixed to the full class name.
- YAML anchors across `---` documents are not allowed: the manifest repeats each pod spec.

**Cleanup.** `kubectl delete namespace zcbe-shard` at the end (namespace Terminating at the time of
writing); the five cx23 nodes it held (loadgen, router, shard-0/1/2) are left to the autoscaler.
Raw per-run summaries: `docs/results/shard/results.jsonl` (one JSON line per vegeta run, labels
`<experiment>-<config>@<rate>`).

**Maintainability cost: low.** search-node: `DestinationFilter` (~110 lines), ~40 changed lines in
`SearchNode`/`CatalogFeed`, `ShardMap` (~230 with the nginx writer), `Router` (~270),
`SyntheticPublisher` (bench tool, ~110). engine-core untouched. One API-visible change: the
`rateId` carries the hotel id (equal to the old index for the full synthetic catalogue).

## 2026-11-28 · Public demo with test bookings · deployed (Hetzner cx23, Cloudfleet)
Write side applied once the sharding benchmark freed the nodes: `deploy/demo/write-side.yaml`
(Postgres, Kafka, EventConductor orchestrator 2.42.1 running natively on amd64, backoffice
0.1.0) and the search node 0.1.4 fed by Kafka (`deploy/demo/search-node.yaml`).

- First backoffice start failed (Flyway before Postgres was ready); Kubernetes restarted it.
- Seed of 1,660 hotels on a cx23: **421 s**; republish of all snapshots: **141 s**. The nightly reset
  CronJob allows 15 minutes: it fits, with less margin than the local estimate suggested.
- Search node bootstrap from the compacted topics: **1,660 hotels from 1,660 records in 5.3 s**
  (ready in 6.8 s), no database involved.

End to end through the public URLs (from the laptop, one run each): search → prebook (HELD, `"test":
true`, notice) 748 ms round trip → book `TEST-MRFXRW` → **CONFIRMED within 1 s** (saga on the native
orchestrator, versus 0.4 s to 9 s under emulation on the laptop) → cancel → CANCELLED with the
non-refundable fee. Second run `TEST-9TK3KQ`: same. From the internet, `/`, `/api/events/*`,
`/api/admin/reset`, `/actuator/health` and the backoffice UI on the booking host return 404.

Observed once, not reproduced: the response body of the first cancel of `TEST-MRFXRW` failed JSON
parsing (a control character around offset 1,130); the same booking read again, the idempotent
second cancel and a full second run were all valid JSON. Kept here in case it shows up again.

## 2026-11-28 · Compaction settings of the event topics (bootstrap bounded in time)
Question from review: does a node's bootstrap need every event since the beginning? By design no:
both topics are compacted by hotel, and inventory events carry the hotel's whole inventory (not
deltas), so the latest record per hotel is enough. But the topics used Kafka's defaults, and
Kafka never compacts the active segment, which only rolls at **1 GB or 7 days**: until then every
inventory event (~7 KB) stays, so a busy system could make a node read 100,000+ records at start.
Fix: `segment.ms=3600000`, `segment.bytes=67108864`, `min.cleanable.dirty.ratio=0.1`,
`max.compaction.lag.ms=3600000` on both topics (live cluster altered with kafka-configs; manifests,
local compose, OutboxRelay and SyntheticPublisher topic creation). Bootstrap now reads about one
record per hotel per topic plus at most about an hour of changes.

## 2026-11-28 · Event topics partitioned by destination · bootstrap of a shard · local-m3max, then the public demo
Design: `docs/design/sharding.md` ("Event topics partitioned by destination"). Key = hotel id (as
before), partition = destination id mod P chosen by the producer (`EventPartitions`, engine-core),
P = 16 read from topic metadata; the outbox row carries the destination (Flyway V5); a hotel that
moves gets tombstones in its old partition (version between its last old and first new event) and
the node removes it only if what it holds is older (`CatalogFeed.tombstone`, `Catalog.without`).
`KafkaFeed` assigns only `{d mod P}` for `-Dzcbe.destinations`; `-Dzcbe.kafka.all-partitions=true`
reads everything as before (used below as the "before" figure). Tests: `EventPartitionsTest`,
`ChunkedCatalogTest.without…`, `DestinationFilterTest.assignedPartitions…`, three tombstone /
move-out tests in `CatalogFeedTest`, `ContractEventsTest.rowsCarryTheDestination…` (tombstones +
snapshot in the outbox after a move).

**Setup.** Local single Kafka 4.1.1 (`deploy/local/docker-compose.yml`, project `zcbe-part`, port
9097, only `kafka` + `kafka-topics`; removed with its volume afterwards), topics 16 partitions with
the compaction settings. Catalogue published with `SyntheticPublisher` (both sizes; no backoffice
or Postgres). Node: shaded `search-node.jar` built with `mvn clean install -pl
engine-core,engine-datagen,search-node` (checked: holds `EventPartitions` and the new `KafkaFeed`),
Corretto 26.0.2, `-Xms3g -Xmx3g` G1, 2 worker threads; figures = the node's own bootstrap line
(records, key + value bytes delivered, bytes fetched from the consumer's metric, time from assign to
caught up; "ready" adds the catalog swap). Two runs each, both shown.

**Demo-sized catalogue** (`10,50,100,500,1000`, 1,660 hotels, 98.6 MB of snapshots; one destination
per partition):

| node | partitions read | records | MB | bootstrap ms | ready ms |
|---|---:|---:|---:|---|---|
| all destinations | 32/32 | 1,660 | 98.6 | 722 / 654 | 879 / 809 |
| destination 0 (10 hotels) | 2/32 | 10 | 0.5 | 393 / 395 | 546 / 548 |
| destination 0, all partitions (before) | 32/32 | 1,660 | 98.6 | 659 / 651 | 804 / 802 |
| destination 4 (1,000 hotels) | 2/32 | 1,000 | 60.9 | 566 / 579 | 726 / 737 |
| destination 4, all partitions (before) | 32/32 | 1,660 | 98.6 | 701 / 646 | 857 / 803 |

**Large synthetic catalogue** (`25,100,400*24`: 72 destinations, 12,600 hotels, 774 MB; publish
44 s; partitions hold 550–1,025 hotels):

| node | partitions read | records | MB | bootstrap ms | ready ms |
|---|---:|---:|---:|---|---|
| all destinations | 32/32 | 12,600 | 774.4 | 1,925 / 1,800 | 2,085 / 1,957 |
| destination 0 (25 hotels; partition 0 = destinations 0,16,32,48,64) | 2/32 | 650 | 39.4 | 517 / 530 | 671 / 687 |
| destination 0, all partitions (before) | 32/32 | 12,600 | 774.4 | 1,704 / 1,785 | 1,854 / 1,939 |
| destination 2 (400 hotels) | 2/32 | 950 | 57.6 | 583 / 548 | 743 / 703 |
| 1/4 contiguous `0-17` (3,150 hotels) | 32/32 | 12,600 | 774.4 | 1,728 / 1,770 | 1,882 / 1,924 |
| 1/4 partition-aligned `0-3,16-19,32-35,48-51,64-67` (3,275 hotels) | 8/32 | 3,275 | 199.9 | 834 / 951 | 987 / 1,111 |
| same, all partitions (before) | 32/32 | 12,600 | 774.4 | 1,838 / 2,544 | 1,990 / 2,865 |

Reading:
- Records and bytes read now follow the share of partitions: one destination of the large catalogue
  reads 650 records / 39 MB instead of 12,600 / 774 MB (×19 less), a partition-aligned quarter
  exactly a quarter. Fetched bytes ≈ delivered bytes (the binary snapshots barely compress with lz4).
- Time on a laptop with the broker local is dominated by a ~0.4 s fixed cost (consumer start,
  metadata, first fetch): one destination 0.4–0.6 s vs 1.7–1.9 s for everything (×3–3.5), a quarter
  0.8–0.95 s (×2). Over a network the byte count matters more (on the demo cluster the full 168 MB
  bootstrap takes 8 s, below).
- **Contiguous shard ranges defeat mod partitioning**: `0-17` with P=16 reads every partition.
  Shards must be partition-aligned (sets of `d mod P`); the shard maps of phase 7 used ranges.
- Bytes are still the whole hotel per record: the floor is the shard's own snapshots plus the
  other destinations sharing its partitions (destination 0: 25 hotels, 650 records read).

**Deployment to the public demo** (Hetzner, `zcbe-write` / `zcbe-demo`): backoffice 0.1.0 → 0.1.1 →
**0.1.2** (0.1.2 also carries a CORS fix, below), search node 0.1.4 → **0.1.5**, multi-arch buildx.
Steps: backoffice scaled to 0; `zcbe.snapshots` / `zcbe.inventory` (1 partition) deleted;
`kafka-topics` job deleted and `write-side.yaml` applied (job + backoffice 0.1.1, which created
`zcbe.inventory` itself before the job got there: same 16 partitions and configs); Flyway V5 applied;
relay log `partitions {zcbe.inventory=16, zcbe.snapshots=16}`. Rolled to 0.1.2 during the first
republish; **republished 1660 hotels in 156 s**. Partition end offsets: 20 / 100 / 200 / 1,000 /
1,514 on partitions 0–4, 0 on 5–15 (one destination per partition; duplicates from the interrupted
first republish, compacted later). Search node 0.1.5: **bootstrapped 1660 hotels from 2,834 records
(167.8 MB, 168.4 MB fetched) of 32/32 partitions in 8.1 s**, ready in 9.4 s, then 5 s warm-up.

Verification through https://zcbe-demo.netlify.app (with `Origin: https://zcbe-demo.netlify.app`):
`/api/v2/destinations` lists the 5 destinations; search destination 1 → prebook (200,
`access-control-allow-origin` = the site, HELD) → book `TEST-TK3D99` → **CONFIRMED** within the
first poll → cancel → CANCELLED; same on destination 4 (`TEST-GWXBUM`). The holds' inventory events
went to partitions 1 and 4 of `zcbe.inventory` and the node applied them (`/v2/admin/status`:
4 inventories, visibility p50 39 ms). Prebook with `Origin: https://evil.example.com`: 403.

**CORS bug found on the demo (fixed in 0.1.2).** Test bookings failed from every browser with
`403 Invalid CORS request`: the booking controller allowed only localhost origins
(`@CrossOrigin`), and Netlify's proxy forwards the browser's `Origin`. Now `BookingCors`
(`zcbe.booking.allowed-origins`, default localhost, 127.0.0.1, `https://zcbe-demo.netlify.app` and
`https://*--zcbe-demo.netlify.app`); `BookingCorsTest` (MockMvc: the site, a preview and localhost
accepted, preflight OK, four foreign origins 403). Verified with curl and the Origin header, not in a
real browser.

**Failed attempts / incidents.**
- `kubectl diff -f write-side.yaml` fails on the existing `kafka-topics` Job (template immutable);
  the job has to be deleted before re-applying (now in the README).
- Brief demo degradation (~6 min, 23:01–23:07 UTC): while the topics were recreated and republished
  the old node kept serving its catalog but no booking changes reached it, and bookings were down
  while the backoffice was scaled to 0 (~1 min).

**Maintainability cost: low-moderate.** `EventPartitions` (~40 lines), `Catalog.without` (~30),
`KafkaFeed` assignment and counters (~60 changed), `CatalogFeed` tombstones and move-out (~60),
`ContractEvents` move detection and tombstones (~40), V5 migration (3 statements), `BookingCors` (~40).
One operational rule: shard sets must be partition-aligned, and P cannot change without recreating
the topics.

## 2026-11-29 — Narrated video (English) published on YouTube

https://youtu.be/I3mZAJbY_do (1:45, public; English and Spanish subtitles). Master rendered by
`media/video/render.sh en`; uploaded as an HEVC two-pass re-encode of 9.5 MB (SSIM 0.995 against the
21.7 MB H.264 master), because the browser upload path takes at most 10 MB per file. ASR check of the
master (faster-whisper small.en): the narration matches the script; figures on screen (76 µs/hotel and
~130 searches/s on the Pi; 0.4 µs laptop core; 0.81 µs cloud vCPU) match the latest runs in this journal.
The booking scene is filmed live on the public demo: a last-unit offer (present for 1 room, absent for
2) is held, booked (TEST-899WBH, a test booking, wiped at the nightly reset) and is gone when searching again.

**Failed attempts / incidents.**
- Booking scene, part B on a paused page clock: the hold page never became ready (two hangs). Switched
  part B to the real clock.
- An inline `//` comment placed inside an argument list swallowed the rest of the call (SyntaxError).
- Real clock, then "The hold has expired": the "Confirm" button was below the fold, the scripted mouse
  moved outside the viewport and every frame then took ~30 s, so ~6 s of video took ~15 real minutes
  and the hold really expired. Fix: a filmed wheel scroll brings the button into view before the click.
- Orphan headless Chromium processes from 22 Nov were still running; killed.

## 2026-11-29 · Cross-language comparison and thread scaling, optimised engine · local-m3max

Laptop not idle but quiet for single-thread work: load average 3.2–5.3 on 16 cores (Docker Desktop
and a browser running), recorded before and after every run in the raw files. Java jar built clean
and checked (class checksums inside `benchmarks.jar` equal the freshly compiled classes).

**Latency per search, 1 thread, golden catalog (`DatasetSpec.benchmark(10,100,1000)`), same requests,
7 nights, A2** — raw: `docs/results/ports/*-local-m3max-quiet.*`

| destination | Java (JMH, Corretto 26) | Go 1.23 | Rust 1.100 | C (clang -O3) |
|---|---:|---:|---:|---:|
| 10 hotels | 3.40 µs | 3.52 µs | 2.42 µs | 2.23 µs |
| 100 hotels | 33.97 µs | 34.85 µs | 24.33 µs | 23.81 µs |
| 1000 hotels | 620.7 µs | 574.7 µs | 424.9 µs | 454.8 µs |
| searches/s, 1000 hotels | 1,611 | 1,740 | 2,353 | 2,198 |

Go ≈ Java; Rust and C ≈ 1.4× Java. All four 0 allocations per search. (The earlier noisy runs of
2026-11-28 gave Java 956 µs and Go 962 µs at 1000 hotels: noise, not language.)

**Thread scaling, optimised engine** (`benchmarks.jar article scaling`, label `local-m3max-v2opt`,
raw `phase3/scaling-t*-article-local-m3max-v2opt.json.gz`, summary `phase3-article-local-m3max-v2opt.md`):
10 hotels, 10 threads: lock-free 2,542,280/s (85 %), read-write lock 2,313,919/s (77 %), synchronized
222,149/s (below 1 thread's 302,805: lock handoff costs more than a 3.4 µs search). 1000 hotels,
10 threads: lock-free 14,670/s, read-write 15,341/s (same within noise), synchronized 3,719/s.
Before the optimisation pass (v2) the read-write lock was indistinguishable from lock-free at 10 hotels;
with searches 2.6× shorter its shared counter now shows.

**Failed attempts / incidents.**
- `make bench` of the C port did not compile on macOS: the `-D_POSIX_C_SOURCE=200809L` added for the
  Linux CI hides Darwin's `clock_gettime_nsec_np` and QoS classes. Fixed with `-D_DARWIN_C_SOURCE` on
  Darwin only; `make test` (golden, fuzz, ASan/UBSan, TSan) passes again.

## 2026-11-29 · Number audit of the article · corrections

An independent pass checked ~115 numeric claims of the article against this journal and the raw
files; 13 needed fixing. Corrections that also apply to entries above:
- Optimisation pass, family B (pruning) over A: **×1.6–1.9 for 2 adults** (×1.1–1.4 with 2 children),
  not "×1.4–1.9" as written in the optimisation entry.
- First complete version at 1000 hotels: 1,497 µs ≈ **670 searches/s** in the optimisation run
  (680/s came from the earlier phase-3 run at 1,472 µs).
- Footprint: 54,188 B/hotel on the snapshot model → ~54 MB per 1,000 hotels, ~2.7 GB per 50,000
  (live heap of a running node ~64 KB/hotel). On the wire a node bootstraps ~60 KB of snapshot per hotel.
- Public demo node 0.1.5 bootstrap: 2,834 records, 167.8 MB, 8.1 s (5.3 s was node 0.1.4, before
  partitioned topics); warm-up 2,496 searches in 5.2 s.
- The "70,000 searches/s" beside the pre-bookings was a separate run (same 50 clients, 10 hotels),
  not concurrent load.
- Unpaged responses (~200 KB): the node could not keep up with 1,000 req/s offered; no "690 req/s" record.

**WebAssembly in the browser (record for the article's screenshot).** `try-in-your-browser`, Chrome on
local-m3max, destination 100 hotels, 7 nights, 2 adults, 1,000 searches: **34.1 µs per search** in the
screenshot `docs/article/images/demo-wasm.jpg` (2026-11-28), **29.7 µs** in the run filmed for the video
(2026-11-29). Node/V8 for comparison: 42.5 µs (Rust port entry). Browser runs vary with tab state.

## 2026-11-29 · Experiment (discarded): top-k page with a lower-bound index · local-m3max

Idea: a page of the k cheapest hotels without pricing every hotel. Phase 1: a lower bound of each
hotel's total from the cheap checks (stay open, occupancy, inventory, plan sellable) and the per-block
price bounds, no night priced. Phase 2: price hotels in bound order, each with the k-th best total as
its ceiling; stop when the next bound cannot beat the k-th best. Implemented in `SearchEngine.searchPage`
(Java only). Equivalence test: 63,078 ranks equal to "search everything, sort, take k" (k = 1, 5, 20,
50, 2000; destinations 10/100/1000; 2/7/14 nights; all occupancies); 0 bytes allocated. With k = 20 it
priced 22 % of the available hotels.

JMH (`TopPageBenchmark`, 7 nights, A2; raw `topk-local-m3max.txt`, `phase3/topk-local-m3max.json`):

| hotels | search all + sort + take k | top-k, k = 20 | top-k, k = 50 |
|---|---:|---:|---:|
| 10 | 3.40 µs | 5.39 µs (slower) | 5.30 µs (slower) |
| 100 | 35.1 µs | 37.5 µs (slower) | 48.0 µs (slower) |
| 1000 | 685 µs | 362 µs (×1.9) | 420 µs (×1.6) |

**Discarded.** Phase 1 costs nearly as much as pricing (weights per plan and room, classification
done twice), and the bounds are too loose to stop early on small destinations; the gain appears only
at 1000 hotels. And it gives up exactness the API promises: the number of available hotels (only an
upper bound) and the most expensive total. The full search stays; the code was not committed.

Also clarified in the article: a 1,000-hotel search takes 15× a 100-hotel one on the laptop
(601 vs 40 µs) = 10× the hotels × ~1.5 per hotel (main memory instead of cache); same logic, more hotels.

## 2026-12-01 · Pending · HTTP capacity of a whole machine and of the Pi (not measured yet)
Two gaps found while clarifying the HTTP figures (article and README now say the load generator ran
on the same laptop, over loopback). Planned for the weekend of 2026-12-05/06.

1. **Raspberry Pi over HTTP.** The "~130 searches per second" in the article title, summary and
   conclusions and in the README is derived from JMH in process (76 µs/hotel × 100 hotels ≈ 7.6 ms
   → ~131/s); the Pi has never served requests over HTTP. To do: run `search-node` on the Pi
   (check it builds for Java 11, like the `-Ppi` bench jar), vegeta from the laptop over the LAN
   (real network), 100-hotel destination, constant-rate ladder up to saturation. If the figure
   holds, keep the headline; if not, reword it as in-process capacity (article title, summary,
   conclusions, README, and the published dev.to post).
2. **Whole M3 Max over HTTP.** Only one worker thread has been measured (saturation ~10,700 req/s at
   100 hotels, ~1,140 at 1,000; dispatcher, GC, kernel and vegeta on other cores). Estimate, not
   measured: ~50,000–100,000 req/s at 100 hotels and ~10,000 at 1,000 with 10 worker threads. To
   do: node with 10 worker threads, vegeta from another machine so it does not compete for CPU.
   Watch the JDK `HttpServer` single dispatcher thread: it may saturate before the workers.

## 2026-12-02 · Pending · more points for when the work resumes
In addition to the two HTTP measurements of the 2026-12-01 entry (its point 1, real HTTP requests
against the Raspberry Pi, stays on the list). Nothing here is started.

3. **What would Claude have proposed unprompted?** Check which solution it proposes for the same
   problem without the author's design directions.
4. **Compare with solutions from other models.**
5. **Use this project for an EventConductor workshop.**
6. **Add a JMeter chart.** To settle: the HTTP figures so far come from vegeta and the in-process
   ones from JMH, so this is either a new JMeter run or a chart of one of those.

## 2026-12-05 · Model v3 · cost of v3 on v2-style requests · local-m3max (noisy)

Question: does the v3 engine (branch `model-v3`, `3b2cd2c`, all six phases) answer v2-style
requests (no client, promo, extras or mixed rooms) as fast as v2 (`main`, `4d7e2c3`)? Design target
(model-v3.md §17): stay within the v2 per-hotel cost.

Both `benchmarks.jar` built with `mvn clean install` (v2 in a worktree of `origin/main`), checked
(the v3 jar holds `mixed`/`extraRooms` symbols, the v2 jar none). Same catalog
(`DatasetSpec.benchmark`, the data generator did not change), `BenchMain article latency`,
1 thread, Corretto 26.0.2, 2 forks × 5 × 2 s. **Laptop noisy**: load average 9–14 on 16 cores (other
Maven builds and headless Chrome running), so runs were interleaved v2, v3, v2, v3 and the table
uses the median (p50), which the noise moves least; absolute values are ~40 % above the quiet
2026-11-29 figures (v2 100 hotels: 49 µs here vs 34 µs quiet). Raw: `docs/results/v3/latency-*`.

| hotels | nights | occupancy | p50 v2 (run 1, 2) µs | p50 v3 (run 1, 2) µs | v3 vs v2 |
|---:|---:|:--|---:|---:|---:|
| 10 | 3 | A2 | 3.66, 3.75 | 4.58, 4.66 | +25 % |
| 10 | 7 | A2 | 3.87, 3.92 | 5.00, 5.25 | +32 % |
| 10 | 14 | A2 | 4.21, 4.37 | 5.58, 5.91 | +34 % |
| 100 | 3 | A2 | 43.8, 49.0 | 54.2, 54.8 | +17 % |
| 100 | 7 | A2 | 48.1, 49.6 | 58.8, 60.1 | +22 % |
| 100 | 7 | A2C2 | 62.3, 67.7 | 71.2, 70.3 | +9 % |
| 100 | 7 | A3 | 54.7, 57.4 | 64.9, 64.5 | +15 % |
| 100 | 14 | A2 | 51.8, 52.6 | 61.4, 61.1 | +17 % |
| 1000 | 3 | A2 | 730, 829 | 710, 924 | +5 % |
| 1000 | 7 | A2 | 702, 678 | 907, 743 | +20 % |
| 1000 | 14 | A2 | 939, 642 | 783, 724 | −5 % |

**Reading.** v3 costs ~100–130 ns more per hotel in cache (10–100 hotels: +15–34 %); at 1000 hotels
(memory-bound) the difference is inside the noise. The target "within the v2 per-hotel cost" is
**not met** yet.

**Where** (async-profiler, cpu, 100 hotels, 7 nights, A2; `docs/results/v3/profile-*`): new frames
in v3 are `offerConditions` (4.5 %: ~20 v3 conditions per offer, checked for every offer even when
the hotel's offers use none), `matchingLine` (3.6 %: the use lookup per (pool, room), where v2 read
the room's line directly) and `lineInventory` (shares, fallbacks); `restrictionsOk` and
`occupancyFits` also weigh more. Next: fast paths that keep v2-shaped data on v2 cost (a per-offer
"has v3 conditions" flag, a direct line when a room has one line and no use mask), measured the
same way.

### Same day · first fast paths for v2-shaped data

Two arrays derived when a snapshot is built or decoded (not serialized: the wire format and the
ports' golden data do not change; `expected.csv` regenerated and byte-identical):
- `offPlain[o]`: the offer has no v3 condition; `offerConditions` checks the v2 conditions first and
  stops there for plain offers;
- `poolRoomDirect[pool·rooms + room]`: the first line in matching order takes any occupancy, so
  `matchingLine` returns it with one load instead of walking the uses.

Interleaved v2 / v3 / v3+fast, ×2, JMH SampleTime 1 fork 5 × 2 s, 7 nights A2, load average up to
23 (the three port agents were compiling): p50 µs

| hotels | v2 | v3 | v3 + fast paths |
|---:|---:|---:|---:|
| 10 | 3.96, 4.00 | 5.12, 5.50 | 5.08, 5.33 |
| 100 | 47.2, 50.7 | 60.5, 61.1 | 54.5, 54.7 |

At 100 hotels the gap goes from +24 % to +11 %. At 10 hotels nothing changes (+30 %): a profile
there (`docs/results/v3/profile-*-10h-*`) shows the inventory checks (`poolRoomLine`,
`lineInventory`, `Bits.anySet`: ~18 % of samples vs ~8 % for v2's `inventory` + `anySet`) and
`planSellable` (audience: 4.5 % vs 1.9 %). Part of it may be inlining: `searchHotel` grew and its
callees are no longer inlined. Next suspects, not tried yet: per-line "has any free sale / on
request" flags kept with the inventory (they change with inventory events), and a per-plan
"audience is any" flag. Maintainability cost so far: two derived arrays (≈60 lines) and two early
returns; the rules themselves are unchanged.

### Same day · the same idea measured on another machine · local-i9-14900 (noisy)

An equivalent implementation was written in parallel (an offer flag and a direct line when a
(pool, room) has a single any-use line) and dropped for the one above; it was measured before that,
on an i9-14900 (32 threads, Linux): JMH SampleTime, 1 thread pinned to 4 cores (`taskset`), 1 fork
× 5 × 1 s, jars interleaved v2 → v3 → v3 + fast paths, twice; round 2's p50 (µs), round 1 ran
while the ports were compiling.

| hotels | nights | occupancy | v2 (`main`) | v3 | v3 + fast paths |
|---:|---:|:--|---:|---:|---:|
| 10 | 7 | A2 | 4.01 | 4.56 | 4.41 |
| 10 | 7 | A2C2 | 4.54 | 5.51 | 5.30 |
| 100 | 7 | A2 | 42.8 | 49.0 | 49.2 |
| 100 | 7 | A2C2 | 58.9 | 65.5 | 65.1 |

**Reading.** Here v3 is +14 % (10 hotels) and +11-15 % (100) above v2, and the fast paths win
3-4 % at 10 hotels and nothing at 100: the two machines disagree on where the gain is, so the effect
is within what noise moves; it needs quiet runs. On both, the §17 target is **not met**.

### Same day · a third fast path, discarded

Plan money without a call: `searchHotel` read the plan's exchange rate and VAT once per plan and
skipped `Rules.netCents` / `Rules.vat` when the plan is in the hotel's currency with taxes included
(the JIT does not inline either in v3). Golden identical. Interleaved ×3 (v2 / v3+fast /
v3+fast+money), p50 µs: 10 hotels 3.96, 4.00, 3.83 / 5.62, 5.16, 4.95 / 5.74, 4.95, 4.87; 100 hotels
52.7, 48.6, 45.2 / 62.5, 53.0, 54.7 / 62.5, 53.6, 53.2. No difference beyond the noise: reverted
(not worth three conditionals in the hot loop). The office session measured the first two fast paths
on its i9 (+3-4 % at 10 hotels, its own entry): both machines agree v3 is still 10-15 % above v2.

## 2026-12-05 · Load suite · first run of `zcbe-load` · laptop → public demo (internet)

`zcbe-load run --target https://zcbe.ec1.mateu.io --destination 1 --rates 10,25,50,100,200 --step 10s
--warmup 5s` from the laptop on home Wi-Fi. RTT (one search, sequential) 125 ms median.

| offered/s | served/s | 2xx | 429 | p50 ms | p99 ms |
|---:|---:|---:|---:|---:|---:|
| 10 | 10 | 100 % | 0 | 122 | 191 |
| 25 | 24.8 | 100 % | 0 | 123 | 179 |
| 50 | 47.8 | 96.4 % | 3.6 % | 121 | 187 |

Not a capacity figure: the public node limits each client to 20 requests/s (`-Dzcbe.rateLimit=20`,
deploy/demo/search-node.yaml; the burst lets 25/s through), and latency is the network (p50 ≈ RTT).
What it shows: the generator works end to end, and capacity on Hetzner must be measured from inside
the cluster (a `zcbe-load` pod, rate limit off or the pod allow-listed) — which also fixes where the
hosted service of the load suite has to run. Raw: `docs/results/load/2026-12-05-laptop-to-public-demo-d1.json`.
Cluster access from the laptop failed (Cloudfleet token expired; renewing it needs the user's login).

### Same day · fourth fast path: plain inventory lines

Two more derived arrays, recomputed when the inventory changes (copy-on-write constructor,
lines × words words scanned per inventory event): `lineSpecial[line]` (the line has a free-sale or
on-request night somewhere in the horizon) and `roomStops[room]` (a stop-sale night somewhere).
`lineInventory` and `poolRoomLine` skip their `Bits.anySet` calls when the flag is clear. Golden
identical. Interleaved ×3, quieter laptop (load 8 → 4), p50 µs:

| hotels | v2 | v3 + 2 fast paths | v3 + inventory flags |
|---:|---:|---:|---:|
| 10 | 3.75, 3.79, 3.92 | 4.74, 4.91, 4.79 (+26 %) | 4.37, 4.37, 4.37 (+14 %) |
| 100 | 45.7, 45.3, 45.3 | 52.7, 52.1, 52.0 (+15 %) | 50.7, 52.5, 49.6 (+12 %) |

Kept. v3 is now +12–14 % over v2 on v2-shaped requests (was +22–32 %).

## 2026-12-05 · HTTP on Hetzner · v2 vs v3 search node, zcbe-load · hetzner-cx23 (dedicated node)

Setup (`deploy/bench/http-cx23.yaml`): search node (`search-node.jar`, v2 = `main` 4d7e2c3, v3 =
`v3-laptop` with the fast paths up to the inventory flags) on a freshly provisioned cx23 (2 shared
vCPU Skylake, nbg1, nothing else but daemonsets), Temurin 25, `-Xms1g -Xmx1g -XX:+AlwaysPreTouch`,
2 worker threads, queue 128, benchmark catalog (1,660 hotels), 20 s warm-up, no rate limit, no
Kafka. Generator `zcbe-load` (open model, `load/`), 15 s per rate, 10 s warm-up, benchmark mix of
destination 1 (100 hotels) and 2 (1000 hotels), in two places. **Correction (2026-12-06):** this node
had no `-Dzcbe.hotels`, so it held the default benchmark catalog (10/50/100/500/1000 hotels, ids from 0):
destination 1 is **50 hotels** and 2 is **100 hotels**. Read "100 hotels" / "1000 hotels" below as 50 / 100.
The later runs (Rust vs Java, requests per CPU-second) used `-Dzcbe.hotels=10,100,1000` or the golden
catalog, where 1 and 2 are 100 and 1000 as labelled.
- **cross-node**: another cx23 in nbg1 (idle, but shared with two small pods: the NodePool was at its
  20-CPU limit, so only the node under test got a new node), through the cluster network (Cilium
  VXLAN over Cloudfleet's node mesh; sequential RTT of one search 3–5 ms);
- **loopback**: in the node's own pod (it shares the 2 vCPU with the node).
Raw JSON: `docs/results/load/2026-12-05-hetzner/`.

**Finding 1 — TCP_NODELAY.** First loopback run: p50 **42 ms at any rate**, even 100 req/s. The JDK
`HttpServer` leaves Nagle on, writes headers and body separately, and on Linux the second segment
waits for the client's delayed ACK (~40 ms). macOS loopback never showed it (laptop runs). The Rust
and C nodes set TCP_NODELAY; the Java node did not. With `-Dsun.net.httpserver.nodelay=true`: p50
42 → 1.4 ms at 1,000 req/s. Cross-node p50 did not change (3.3 ms). **Fixed in code**: `SearchNode`
and `Router` now set the property at start-up unless given. The public demo node runs the old image
and may pay this on some paths: to check when it is redeployed.

**Finding 2 — on this box HTTP, not the engine, is the limit.** All with nodelay:

| path | destination | v2 max sustained (p50 / p99 there) | v3 max sustained (p50 / p99 there) |
|---|---|---|---|
| loopback | 100 hotels | 2,000/s (1.45 / 25 ms); 3,000 → 2 % 503 | 2,000/s (1.24 / 21 ms); 3,000 → 1.3 % 503 |
| loopback | 1000 hotels | ≥ 1,000/s (1.92 / 13.5 ms), ladder ended | ≥ 1,000/s (1.92 / 15.6 ms), ladder ended |
| cross-node | 100 hotels | ~1,000/s (8.5 / 171 ms); 1,500 collapses | ~1,000/s (7.3 / 210 ms); 1,500 collapses |
| cross-node | 1000 hotels | ~800/s (43 / 1,795 ms, 0.3 % 503) | ~800/s (10.6 / 85 ms) |

v2 and v3 are indistinguishable over HTTP: the 10–15 % in-process gap (a few µs per search) is
lost in a request that costs ~1–2 ms of HTTP, JSON and kernel on a shared 2-vCPU box. During a
1,200 req/s cross-node step the node spent 32 % in the kernel and 14 % in softirq against ~36 %
in the two search threads: per-request network cost of the overlay. Odd but consistent: the
1000-hotel destination is not much below the 100-hotel one cross-node, because both are bound by
requests per second through the network, not by search work.

**Failed attempts, for the record.**
- First cross-node ladder started cold at 1,000 req/s: hundreds of timeouts and p50 461 ms (a
  connection storm before the keep-alive pool fills). Ladders now start at 250 req/s.
- A diagnostic run overlapped another (two generators at once): discarded.

Cleanup: namespace `zcbe-bench` deleted (the autoscaler reclaims the extra node).

## 2026-12-05 · Public demo · search node 0.1.6 (TCP_NODELAY) · hetzner demo node

Redeployed `miguelperezcolom/zcbe-search-node:0.1.6` (multi-arch): `main` plus only the TCP_NODELAY
change (branch `demo-nodelay`; the demo stays on the v2 engine, the write side and the browser demo
are v2). Same 10 req/s (under the per-client limit), destination 1, 20 s:

| from | 0.1.5 p50 / p99 | 0.1.6 p50 / p99 |
|---|---|---|
| a pod in `zcbe-demo` (cluster network, other node) | 3.93 / 9.4 ms | 4.95 / 12.0 ms (JIT still warming), then 4.16 / 12.5 ms |
| laptop over the internet (ingress) | 120.6 / 185.6 ms (RTT 124 ms) | 102.8–104.9 / 190–197 ms (RTT 105 ms) |

No measurable change: the demo never paid the 40 ms, because its clients are on other hosts (the
ingress, other pods) and the cross-node runs on the bench node did not pay it either; the delayed
ACK bit on loopback only. The internet p50 fell by as much as the RTT did (route, not the node). The
fix stays: it removes the trap for any client on the same host (sidecars, a load generator next to
the node, the Pi tests with the generator on the Pi).

## 2026-12-05 · Ports · Rust lost its lead with v3 · local-m3max (busy: load 18–21, IntelliJ indexing)

Prompted by the Hetzner HTTP runs (below): the Rust node did not beat the Java node. In process,
`ports/rust/bench.sh` (target-cpu=native), interleaved, p50 µs, 7 nights, A2:

| build (golden data) | 10 hotels | 100 hotels | 1000 hotels |
|---|---|---|---|
| Rust v2 (`main`, its golden) | 2.54 / 2.54 / 2.58 | 24.7 / 24.4 / 24.4 | 396 / 402 / 415 |
| Rust v3 (`model-v3`) | 4.08 / 4.04 / 4.08 | 36.0 / 35.6 / 36.2 | 608 / 592 / 625 |
| + Java's four fast paths | 3.96 / 3.92 / 3.92 | 35.1 / 34.6 / 34.6 | 593 / 645 / 569 |
| + `#[inline(always)]` on 8 hot rules | **3.67 / 3.71 / 3.67** | 32.4 / 33.4 / 36.9 | 551 / 578 / 625 |
| Java v3 (JMH, same hour, golden-sized catalog) | 4.50 | 37.4 | 626 |

- Rust v3 was **+58 %** over Rust v2 (Java: +12 %): Rust went from 1.4× Java to ~1.1×.
- Why, from `sample` profiles: in v2 LLVM inlined every rule into `engine::search` (all samples in
  `search`); in v3 `search` grew and `weights`, `selling`, `line_inventory`, `restrictions_ok`,
  `pool_room_line`, `plan_sellable` became calls (25 % of samples outside `search`). Forcing them
  inline: −7 % at 10 hotels. The four Java fast paths (plain offers, direct line, free-sale/on-request
  and stop-sale flags): −3 %. Both kept (golden tests pass). Still +42 % over Rust v2.
- Not explained yet: the rest of the gap. The port follows Java line by line; the v3 golden catalog
  is not the v2 one (the generator adds v3 features), so part is more work per hotel, as in Java.

## 2026-12-05 · HTTP on Hetzner · Rust node vs Java node, same catalog · hetzner-cx23 (EPYC-Rome this time)

Same pods as the morning (`deploy/bench/http-cx23.yaml`), now with the generator on a node of its
own (NodePool limit raised to 24 CPU). Both nodes on the same cx23 (this one an **AMD EPYC-Rome**,
the morning's a Skylake), 2 search threads, queue 128, the golden catalog (10/100/1000 hotels; Java
with `-Dzcbe.hotels=10,100,1000`, Rust reading `ports/golden`). Rust built on a `rust:1-bookworm`
pod (generic x86-64; cross-building under qemu on the Mac segfaults). Raw:
`docs/results/load/2026-12-05-hetzner-rust-java/`.

**Cross-node is unusable between this pair of nodes**: one search round trip 5–10 ms (loopback
0.4 ms; morning pair 3 ms). Java saturated at 500/s (100 hotels) and 100–200/s (1000 hotels), Rust
at 500/s and 200/s: the overlay path between these two fresh nodes, not the nodes. So the
comparison is on **loopback** (generator on the same 2 vCPU, equally for both):

| node | 100 hotels | 1000 hotels: max sustained (p50 / p99 at 500/s) |
|---|---|---|
| Java v3 | ≥ 4,000/s (ladder end; p99 15 ms at 4,000) | 600/s (—; 400/s: 3.9 / 17.8 ms) |
| Rust v3 (`model-v3`) | ≥ 4,000/s (p99 12.6 ms at 4,000) | 600/s ×2 runs (5.05 / 48.2 and 3.90 / 29.1 ms) |
| Rust v3 + fast paths + inline | — | **700/s ×2 runs** (4.19 / 26.0 and 3.80 / 21.4 ms) |

Reading: at 100 hotels both outrun a 2-vCPU box's HTTP stack (≥ 4,000/s with the generator
sharing the CPU); at 1000 hotels the engine is the limit and Rust with today's changes gives
+17 % over Java. For the public demo (behind the ingress and the cluster network, 20 req/s per
client) the network will bind long before either engine.

## 2026-12-05 · Requests per CPU-second · Java and Rust nodes · hetzner-cx23 (Skylake) and local-m3max

New: nodes answer `GET /v2/admin/cpu` (process CPU time) and `zcbe-load` reports, per step, the
node's cores busy and its **2xx answers per CPU-second** (load/README.md, "Requests per
CPU-second"). Comparable across machines and engines, without saturating the node and without the
generator's CPU. Golden-sized catalog (10/100/1000 hotels), the load mix (all nights and
occupancies of the benchmark mix, heavier than JMH's 7 nights A2). Raw:
`docs/results/load/2026-12-05-hetzner-cpu/`.

| node, machine | 100 hotels: req/CPU-s (cores busy) | 1000 hotels: req/CPU-s (cores busy) |
|---|---|---|
| Java, cx23 Skylake, loopback | 683 (0.73) · 1,136 (0.88) · 1,678 (1.18, 2,000/s) | 143 (0.70) · 151 (1.32) · 196 (1.64, saturated) |
| Java, cx23 Skylake, from another node | 721 (0.35) · 984 (0.51) | 141 (0.71) · 157 (1.27) |
| Rust, cx23 Skylake, loopback | 1,087 (0.46) · 1,295 (0.77) · 1,937 (1.03, 2,000/s) | 117 (0.85) · 167 (1.20) · 179 (1.64, saturated) |
| Rust, cx23 Skylake, from another node | 817 (0.31) · 1,244 (0.40) | 130 (0.77) · 167 (1.20) |
| Java, M3 Max (laptop, busy), loopback | — | 483 (0.41) · 613 (0.65) |

Reading:
- The figure grows with load: fixed per-second costs (GC, JIT, timers, the event loop) spread over
  more requests. Compare at similar cores busy, ideally near saturation.
- 100 hotels: Rust ~1.2–1.6× Java per CPU-second. 1000 hotels: **equal** on this Skylake (memory
  bound: ~55 MB per destination against a small shared L3), ~6 ms of CPU per request, about 4× the
  M3 (~1.6 ms).
- The load mix costs more than JMH's 7-night A2 case (M3: 1.6 ms of CPU per HTTP request at 1000
  hotels against 0.63 ms per JMH search). The Java profile under HTTP load is almost all engine
  (searchHotel, restrictionsOk, weights, inventory); the HTTP stack is a few %.

## 2026-12-05 · Engine · two attempts discarded · local-m3max (very busy: load 10–46, Docker at 690 %)

- **No-winner skip of the lower-bound pricing** (while a hotel has no winner yet, `selling`,
  `netCents` and `vat` of the bounds cannot prune: skip them). Golden identical in Java and Rust.
  Rust 10 h 3.67–3.75 vs 3.71–3.88 µs, 1000 h worse in all three rounds (668–736 vs 609–701);
  Java noise of ±40 % at 1000 h. Reverted in both: no evidence of a gain.
- **Function-level v2 vs v3 profile of the Rust port** (every rule `#[inline(never)]` in both
  builds, same 8 s sample): what v3 adds is spread out — the bound pricing chain (`net_cents`,
  `selling`, `vat`: ~1,150 samples against ~1,000 for `selling`+`to_cents` in v2), `price_classes`,
  `pool_room_line`, `offer_conditions`, `package_on_night`; v2 and v3 golden catalogs are the same
  size (+2 %). No single culprit.
- The laptop is too loaded for sub-10 % comparisons right now. Next: data compactness for the
  1000-hotel case (memory bound on cloud CPUs), measured with req/CPU-s on Hetzner.

## 2026-12-05 · Engine · data layout for 1000-hotel destinations · hetzner-cx23 (Skylake, dedicated pod)

Measured where it matters: JMH on the bench pod (`SearchBenchmark.search`, 7 nights A2, golden-sized
catalog) and requests per CPU-second over HTTP with the full load mix (zcbe-load, 1000 hotels,
150 req/s for 30 s, loopback), alternating builds, three rounds. Every variant golden-identical.

Where a hotel's bytes are (golden catalog, 1000-hotel destination, 62.6 KB per hotel): `cal` 52 %
(plan × room × day: tariff and restriction indexes), `hdr` 35 % (tariff tables, headers, bounds),
`allotment` 9 %, `bits` 2 %.

Per hotel the Skylake is ~4.3× the M3 at 10 and 100 hotels (CPU), but at 1000 hotels it costs
3.8–4.3 µs per hotel against 1.6 (M3: 0.63 against 0.37): memory. JFR under HTTP load: `searchHotel`
46 %, `restrictionsOk` 11 %, `classify` 7.7 % (0.2 % on the M3: it is the first touch of each
hotel and takes its misses), `lineInventory` 7.4 %.

| variant (derived arrays, wire format unchanged) | JMH 1000 h p50 ms (3 rounds) | HTTP req/CPU-s |
|---|---|---|
| base | 3.83 / 4.25 / 4.24 · 4.32 / 4.22 / 4.10 · 4.15 / 5.28 / 4.30 | 140 / 133 / 134 |
| `cal` day-major (a stay's nights for every plan×room contiguous) | 4.33 / 4.48 / 4.26 (worse) | — |
| + price bounds block-major (one block of a plan in 2–4 lines, not one per room×board) | 3.60 / 3.97 / 3.90 | — |
| bounds only | 5.01 / 3.91 / 4.16 | — |
| bounds + `allotment` day-major | 4.15 / 3.88 / 3.84 (≈ −10 %) | 143 / 135 / 132 (= base) |

Discarded: the JMH gain (7-night A2 only) does not show in the full mix over HTTP, and the copies
cost +11 KB per hotel. Lesson: the misses are not in the big arrays' layout but in the number of
distinct objects a hotel search touches (the snapshot object, ~80 separate arrays: bands, masks,
bits, offers, packages, markups…), each a cold line on a 1000-hotel destination.

**Warm-ahead reads** (while hotel k is searched, read the snapshot object of hotel k+2 and one word
of each array hotel k+1 starts with: independent misses that overlap; a software prefetch, Java has
none). HTTP req/CPU-s, 1000 hotels: base 125 / 132 / 135, warm 137 / 137 / 128 (+2.5 % on average,
inside the ±5 % of a shared vCPU). Golden-identical; reverted for lack of evidence.

Where this leaves the 1000-hotel case: ~7 ms of CPU per request of the full mix on a cx23 Skylake
(~130–140 req/CPU-s), ~1.6 ms on the M3. A real gain needs fewer distinct objects per hotel (one
contiguous block with the hot data of a hotel: header, bands, masks, bits, offers, packages,
markups), which touches every reader in the engine and the four ports' snapshot layout: a project,
not a tweak. Not started.

## 2026-12-05 · Engine · where a 1000-hotel search spends its misses (before a "contiguous block per hotel") · hetzner-cx23 EPYC-Rome

Before packing each hotel's ~80 small arrays into one block, a diagnostic: `searchHotel` cut after each
phase (temporary `-Dzcbe.phase`), JMH 7 nights A2, two rounds, per hotel of the destination:

| phase reached | 100 hotels | 1000 hotels |
|---|---|---|
| open days + age classes | 0.01 µs | 0.014 µs |
| + occupancy and house inventory (lines, allotment, bits) | 0.15 | 0.33–0.39 |
| + offers and packages prepared | 0.20 | 0.51–0.55 |
| full search (pricing loop) | 1.03 | 3.37–3.60 |

Work per hotel that reaches pricing (golden-sized catalog, counted locally, 7 nights A2, 1000 hotels):
1.9 plans, 8.0 room checks, 6.2 (room, board) bounds, 4.25 (room, board) priced, all to the end.

Reading: the small arrays a block would merge cost at most ~0.3 µs of the ~2.5 µs that the 1000-hotel
destination adds per hotel (≈13 %), an upper bound. The rest is the pricing loop, whose data is
already in two arrays (`hdr`: plan headers, rooms, bounds, tariff tables; `cal`): what costs is the
number of distinct lines read inside them (bounds [room][board][block] put each (room, board) on its
own line; one `cal` line per (plan, room); tariff rows). The block per hotel was not started.

## 2026-12-05 · HTTP · the Raspberry Pi 1 serving real requests over the LAN (pending item of 2026-12-01)

`search-node` now compiles for Java 11 (switch rules and a pattern `instanceof` rewritten; the
router's virtual threads looked up by reflection, a cached pool on Java 11), built with
`mvn -Ppi,server package -pl search-node -am` (class files version 55, verified). Pi 1 Model B
(ARMv6 700 MHz, 1 core, Zulu 11 Client VM), `-Xms256m -Xmx256m -Dzcbe.hotels=10,100
-Dzcbe.threads=1 -Dzcbe.queue=64`; catalog of 110 hotels generated on the Pi in 121 s. zcbe-load on
the laptop over Wi-Fi (RTT 58–98 ms with one search), destination 1 (100 hotels), the full v3 request
mix, 30 s per step. Files: `docs/results/load/2026-12-05-pi-http/`.

| offered/s | served/s | p50 ms | p99 ms | node cores | req/CPU-s |
|---:|---:|---:|---:|---:|---:|
| 10 | 10 | 26.9 | 48.5 | 0.26 | 38 |
| 20 | 20 | 24.5 | 55.6 | 0.48 | 42 |
| 40 | 38 | 165.7 | 1,745 | 0.95 | 40 |
| 60 | 42 (26.6 % 503) | 1,460 | 1,678 | 0.98 | 43 — saturated |

**The Pi serves ~40 requests/s over HTTP** (100 hotels, full mix, JSON responses of ~15 KB),
≈ 25 ms of CPU per request. The "~130 searches per second" of the article and README comes from
JMH in process (model v2, 7 nights A2 only, no HTTP, no JSON); with model v3, the full mix and the
HTTP stack the real figure is about a third. Per the 2026-12-01 plan the headline should be reworded
(in-process capacity) or replaced by this figure; that change to the published article is the
user's call: not done.

## 2026-12-05 · Correctness · an oracle for the fast path, differential tests, mutation testing — and a bug

The user's position: the hot path may stop being maintainable by a person ("ese código es
inmantenible por un humano") as long as an automatic net keeps it right ("con una cobertura
perfecta para asegurarnos de que no lo rompes"). The net, built today:

1. **Oracle** (`engine-core/src/test/.../ReferenceRules`, `ReferenceValuator`, `ReferenceSearch`):
   frozen copies of `Rules` and `Valuator` without the fast path's derived shortcut arrays
   (`lineSpecial`, `roomStops`, `poolRoomDirect`, `offPlain`), plus a search with no pruning and
   no memo: every (plan, room, board) valued one by one; mixed occupancies by enumerating every
   assignment of room types and checking the inventory together. Tie rules written out. It reads
   only the canonical arrays (the ones on the wire) and changes only when the model changes.
2. **Differential test** (`FastPathAgainstOracleTest`): 200 random catalogs (1-10 hotels in a
   destination plus another destination shuffled in), 24 requests each searched twice (stale
   scratch), on the built snapshots, after random inventory updates (copy-on-write path) and after
   a wire round trip (decode path); every field of every result, the returned count, and the full
   valuation of every option (nights, units, offers, packages, points, markup, taxes) must be
   equal. The memo stamp is made to wrap. Generator (`RandomHotels`, now in engine-core main):
   every feature (audiences, markets, sell windows to the minute, all restriction kinds, pools with
   uses and fallbacks, shares of the house, free sale / on request, stop sales, tourist tax,
   cancellation, packages with rhythms and extras, offers of every effect and condition), horizons
   of 60 and 180 days, stays across the edges and up to 14 nights, lead 0 and negative, 5-7 adults,
   flat-price hotels (ties), one unit per line (collisions). 28,800 searches, ~21,000 options and
   ~27,000 valuations compared, in 0.6 s.
3. **Mutation testing** (PIT 1.16.1, `mvn -Pmutation -pl engine-core test-compile
   org.pitest:pitest-maven:mutationCoverage`, ~2 min): small bugs planted in `SearchEngine` and
   `Rules`. Score of the oracle test alone, as it grew: first version 849 / 1,124 killed (76 %),
   richer generator 970 (86 %), with edges, ties and valuations **1,027 / 1,122 (91.5 %), 0
   without coverage**. The 94 survivors, read one by one: almost all *equivalent* (looser pruning
   bounds only cost speed; `o + 0` offsets; comparisons with values that cannot occur, e.g. ≥ 8
   adults in an occupancy bit; a loop that goes one past and hits a range check; markup limits at
   equality). Real but rare, still open: child-band ordering with position-dependent factors,
   lead exactly equal to max advance, fallback chains longer than 4 hops, the memo stamp wrapping
   onto a different hotel, the bookkeeping of lines released in 3-room mixed searches.
   `Rules.inventory` (no caller) was deleted.

**The bug it found.** Fast path vs oracle, on a flat-price hotel: three boards at the same price,
the oracle returns board 0 (the tie rule), the fast path board 1. Cause: the lower bound used to
prune options with offers was not always a lower bound. `apply` rounds each night's percentage
discount half up, while the bound applies the percentage to the total and truncates; free nights
truncated their share (`free × BP / window`). The bound could end a few 10⁻⁴ cents above the true
price and skip an option that ties, or one cheaper by less than that, which would return a dearer
price by up to a cent. Fix (Java, Go, Rust, C): free-night share rounded up, and one unit
(10⁻⁴ cent) per night and eligible offer of slack in `boundFixed`. The old golden data never
reached the case (expected.csv unchanged by the fix), so:

4. **Golden data gets a random section** (`GoldenExport`: 110 `RandomHotels` hotels, 2,000
   requests, destinations 900/901, after the edge cases; the 212,349 lines before stay
   byte-identical; 235,076 in all). With the fix reverted, 81 lines of the new section change;
   Go without the fix fails on them, with it passes; Rust and C pass (3,169/3,169 requests). The
   ports are now checked on the scenarios the oracle certifies.

Also: `search-node` builds for Java 11 (the Pi), see the Pi entry. `RouterTest.valuationsFollowTheHotel`
failed once in a full build with a non-HTTP answer from another local service on the port it uses
(a database driver's version message): pre-existing flakiness, passed 3/3 when rerun.

## 2026-12-05 · Public demo · switched to model v3 (backoffice 0.2.0, search node 0.2.0, wasm v3)

At the user's request the public demo now runs model v3 (it was `main` = v2 plus TCP_NODELAY), which
also brings the offer-bound fix of the entry above. Images built from `model-v3` (`e5f9baa`, full
suite green), multi-arch: `miguelperezcolom/zcbe-backoffice:0.2.0`, `miguelperezcolom/zcbe-search-node:0.2.0`.

- **Write side**: backoffice 0.2.0 applied migration V6 (contract v3) on start. Then `demo-reset` by
  hand (`job demo-reset-v3`): 1660 hotels re-seeded in 474 s (v2: ~2 min; the v3 seed writes the new
  terms) and republished in 192 s, every snapshot with a newer version in the v3 wire format.
  The startup republish thread (`republish-on-startup`) was still running when the reset deleted the
  contracts and died with `unknown hotel 105`: a race of the manual reset with the startup bootstrap,
  harmless here (the reset republishes everything), but the startup thread should not run into a reset.
- **Search node** 0.2.0: bootstrapped 1660 hotels from 3441 records in 8.9 s, **1676 rejected**: the
  v2 snapshots still in the compacted topics (not yet compacted away), which the v3 codec refuses;
  each has a newer v3 record. Warm-up 2176 searches in 5.3 s.
- **Checks through the Netlify proxy**: destinations, availability on 10/100/1000-hotel destinations
  (100 hotels: 0.48 ms compute), valuation, a TEST prebook + release; the site's search page in a
  browser (100 hotels in 5.15 ms of compute on the first visit, cold).
- **Browser demo** (`/try-in-your-browser`): the wasm package rebuilt from the v3 Rust port and the v3
  golden bundle of destination 1 (wasm golden 300/300), site redeployed. Fixed on the way: the Rust
  API wrote the hotel's *position* in the catalog in `rateId` (`h24` for hotel 34; also in v2), the Java
  node writes the hotel id; nothing parses it in Rust, so it was only visible. Rust golden 3169/3169.

## 2026-12-06 · Article review · consistency with model v3 and a mislabelled run

Review of `docs/article/devto.md` against this journal. Found and fixed:
- **Mislabelled Hetzner run** (2026-12-05, v2 vs v3 over HTTP): destinations 1 and 2 of the default
  benchmark catalog are 50 and 100 hotels, not 100 and 1000 (correction noted in that entry). The
  article's "€5.50 server" table used them for 100/1000 hotels. Rebuilt from the runs that did use
  100/1000 (Java v3): Skylake 100 hotels ~2,000/s (1,975 served at 2,000 offered, first 503s), 1000
  hotels 200/s clean and 321/s at saturation; EPYC 100 hotels ≥ 4,000/s (p50 0.7 ms), 1000 hotels
  600/s. Cross-node: ~1,000/s on 50 hotels, ~800/s on 100 (network-bound). TL;DR now "2,000 to
  4,000 a second on a 100-hotel destination" (was "1,000 to 2,000").
- v3's initial in-process cost given as "22 to 32 %": the first measurement was +15–34 % in cache and
  noise at 1000 hotels; text now says so. The fast-path list named three of the four.
- Requests per CPU-second ranges trimmed the low-load points; now the full measured ranges.
- Sections measured on v2 (model table, cross-language table, wasm screenshot, memory) now say so;
  v3 memory (~63 KB/hotel with its features), golden size (3,169 requests) and wasm download
  (~730 KB: 67 KB wasm + 666 KB destination, gzipped) added. Under Node the v3 wasm takes 41.8–47.6 µs
  per search (2,000 searches, 100 hotels), like v2's 42.5.
- Stray bold markers in two image captions removed.

## 2026-12-06 · Load suite · `/health`, ownership proof, persisted results, web panel · local-m3max (functional, not a measurement)

Branch `load-suite-panel` (from `v3-laptop`). What was built, all checked locally, nothing deployed:

- **`GET /health`** on the Java `search-node` (`{"status":"ok","engine":"java"}`, 503 `starting` while a
  fed node bootstraps) and on the `Router` (its own, nothing forwarded): constant body, no search, no
  rate limit. zcbe-load's RTT baseline no longer includes a search on Java nodes (checked: `rtt.url`
  ends in `/health`, no `fallback`). Go and C ports still lack it; Rust is being done separately.
- **`zcbe-load serve`**, default closed: targets outside `--allow-target` get 403 unless the service runs
  with `--accept-proven-targets`, and then only after an ACME-like proof checked before every test: a
  token (HMAC of the origin under `--secret-file`) as the body of `/.well-known/zcbe-challenge` (no
  redirects) or a TXT record `_zcbe-challenge.<host>`. Proven targets cannot be private, loopback,
  link-local or CGNAT addresses (checked at dial time, so DNS rebinding does not get in) unless
  `--allow-private-targets`; redirects are never followed for any target. One test per origin, a
  cool-down per origin (`--cooldown`, 1 min), an audit log in JSON lines (challenges, refusals with
  code and reason, tests started and finished). Still no login: keep it inside the cluster.
- **Persisted results**: `--results-dir` writes `<id>.json` atomically (request, proof, result and the
  per-second ticks); `GET /results/{id}` serves it from memory or disk. New `GET /config`,
  `POST /challenges`, optional `--cors-origin`. The request may state the destination's hotel count
  (`hotels`), which goes into the result.
- **Web panel** `/load-test` (`web/src/pages/load-test.astro`, hand-written SVG in
  `web/src/scripts/loadchart.ts`, no new dependency): connects to a serve (`PUBLIC_LOAD_API`, the URL
  typed in, or `/load-api` proxied by `npm run dev` to `ZCBE_LOAD`), starts a test, draws offered vs
  served req/s, p50/p99 (log scale) and errors live from the SSE stream, a step table, a shareable link
  (`?result=<id>`), and published runs (`?json=/load-results/...`: the Pi run and the EPYC Java runs of
  2026-12-05 copied from `docs/results/load/`). Reference machines by **hotel count** (not destination
  id), every figure from this journal with its entry named (`web/src/data/load-references.ts`). The
  Skylake loopback row says 1,000/s sustained by the tool's criteria (2,000 offered → 1,975 served with
  1.2 % 503), the M3 rows say model v2, one worker thread, vegeta.

Checks: `go test ./...` in `load/` (new tests: default closed, HTTP proof, DNS proof, private addresses
and redirects refused, cool-down, persisted results read by a second instance, CORS); `SearchNodeTest`,
`RouterTest`; `npm run build`. End to end on the laptop: Java node (`-Dzcbe.hotels=10,100,1000`,
2 threads) + `zcbe-load serve` + `astro dev`, in Chrome: a live run streamed and charted, its shared
link reopened from disk, the published Pi and EPYC runs, and the proof flow against a local static
server (403 → token shown → token published → test admitted with `proof: http`); audit lines as
expected. The laptop run's numbers (cold JVM, busy laptop, generator on the same machine: saturated at
600/s) are a smoke test, not a measurement, and are not recorded anywhere.

Also corrected in `load/README.md` and `zcbe-load run -h`: destination 1/2 are 100/1000 hotels only
with `-Dzcbe.hotels=10,100,1000` or the golden catalog (50/100 in the default catalog).

Left: login and per-user caps, a daily budget per origin, deploying serve (manifest, PVC for results,
NetworkPolicy) and pointing the public panel at it (needs the author's OK), `/health` on the Go and C
ports, the target's claimed catalog shape in the result.

## 2026-12-06 · Backoffice UX · price simulator, single-group grids, startup republish vs reset

Branch `backoffice-ux` (from `v3-laptop`). Fixes for the browser review of 2026-12-05
(`docs/results/v3/LAPTOP-SESSION.md`, "Price simulator") and for the startup race of the demo reset.
- **Mixed occupancies** (`2; 2+5,9`): "Available options" says `1 (mixed rooms)` (was 0); "Room and
  board" shows every room (`DBL SA + FAM SA`); "Every option" shows a notice (the per-option list is
  per tariff, room and board, so it does not exist for rooms of different occupancies) and the answer
  room by room plus the booking; "Night by night" has one group per room, each valued with
  `Valuator.valuateRoom` (exact: each room's nights add up to its net; tested).
- **Simulate** is in the page header (primary) and runs on Enter (`@Action(shortcut = "enter")`).
- **Single-group matrix grids** (simulator, contract terms, hotel overview): the one section is
  untitled, so the rows are at the top level instead of inside a group.
- **Startup race**: `CatalogRepublisher` runs one full republish at a time, skips a hotel deleted
  meanwhile (was: `unknown hotel 105`, thread dead), and `exclusively(...)` stops a running republish
  after its current hotel. `DemoReset` runs inside it. Running it locally showed a second race: Spring
  logs "Started" before the runners, so the reset endpoint is up while the startup **seed** is still
  inserting (100 s locally); a reset then failed on the destination foreign key. The seed now runs
  inside `exclusively` too and the reset waits for it. Tests: a deleted hotel is skipped, a reset stops
  a 100,000-hotel republish after 1 and republishes itself, a reset waits for the seed.
- **Verified**: `mvn -pl backoffice -am verify` (47 backoffice tests). Locally (own Postgres container,
  no Kafka) with `republish-on-startup=true`, two resets sent during the startup seed: the first
  waited for the seed, the startup republish then stopped ("after 0 of 160 hotels"), the second reset
  ran after; no error. In Chrome, hotel 0, arrival 2027-01-31, 7 nights, booked 2026-12-05: `2+5` →
  NRF DBL SA, net 533.40 + taxes 21.00 = 554.40 EUR, 56 options, nights 69.00 + 7.20; `2; 2+5,9` →
  1,433.60 EUR, DBL SA 483.00 + FAM SA 908.60 (nights 69.00 and 107.00 + 22.80), net 1,391.60, taxes
  42.00. Same prices as the review. Contract terms and hotel overview show their rows without a group.
- Left: the Notes column of "Every option" is still past the right edge on a laptop-width window
  (the grid scrolls horizontally; it was so before).

## 2026-12-06 · Rust node ready to replace search-node (events from Kafka, same contract)

Branch `rust-node-events` (from `v3-laptop`), following docs/design/load-suite.md, "Engine behind
the public demo". Laptop (M-series, Docker Desktop); nothing deployed, Hetzner untouched.

- **Events** (`ports/rust/src/feed.rs`, `src/kafka.rs`): port of `CatalogFeed` + `KafkaFeed`. Same
  versions, parking of inventories that overtake their snapshot, tombstones, shard filtering,
  labels from the headers (now in the Rust `Catalog`, by hotel index, so one atomic load gives the
  hotels and their names); one `Catalog::with_changes` + one `ArcSwap` store per fetched batch,
  bootstrap before listening. Kafka client **rskafka** (pure Rust; the only C is lz4 via `cc`) behind
  the default feature `kafka`, not used by the wasm build. Decoder now as strict as Java on trailing
  bytes and negative allotments; the model v2 wire format (format 1) is rejected and counted.
  rskafka does not expose a batch's last offset: a batch emptied by compaction is stepped over
  offset by offset (otherwise a fetch loop could spin on it).
- **Contract** compared endpoint by endpoint with `SearchNode.java`; fixed in the Rust API: hotel
  names, stars and plan names (from labels; Java's placeholders otherwise, `Plan <p+1>` instead of
  `Plan <p>`), destination names (engine-datagen's), `rateId` built on the **priced** room/board (it
  used the sold one: wrong after an upgrade offer) plus the v3 `~` conditions suffix, `pricedRoomId` /
  `pricedBoardId`, `rooms[]` and no `rateId` for mixed occupancies, `extraRooms` / `extras` in Java's
  syntax (`2-5;1`, `code:qty,...`; the golden syntax still accepted), `rooms` must count every room,
  Java's error messages (`<name> must be an integer`, `<name> required` also for an empty value,
  occupancy rules), `repeat` / `warmComputeNanos`, `maxLimit`, 421 for foreign destinations, 429 per
  client (`rateLimit`), `/v2/admin/status`, `/v2/admin/hotel`; **valuation ported** (`valuation.rs`,
  Valuator + grid, `apply_offers` keeps the best nights only in a const-generic copy, so the search
  path is unchanged). New `GET /health` (no search, no queue). Remaining differences listed in
  ports/rust/README.md (JSON 404 for unknown paths, admin on the IO thread, no `warmup`, ...).
- **Router**: `-Dzcbe.shards.rust=<file>` adds a second shard map; `?engine=rust` uses it,
  `engine=java` / none the default one, 404 for an unknown engine (RouterTest +1 test).
- `SyntheticChange` (search-node, test tool): one live change of a published synthetic hotel: a
  hotel-wide stop sale as an inventory event, a re-priced snapshot (other seed), or a v2-format record.

**Verified**
- `cargo test --release`: golden 3169/3169, zero allocations, 13 unit tests, `tests/feed.rs` (the six
  `CatalogFeedTest` scenarios on golden snapshots + the whole golden catalog fed through the feed
  searches like the file catalog). Wasm rebuilt: wasm golden 300/300 (package not committed).
- `mvn -q verify -pl search-node`: 30 tests green.
- `ports/rust/kafka-it.py` (own `apache/kafka:4.1.1` container, removed at the end; Java
  SyntheticPublisher, lz4): Java node and Rust node fed by the same Kafka.
  - 160 hotels (10,50,100): **1254 requests equal byte for byte** (timings aside): availability ×
    dates × occupancies × rooms / mixed rooms / channels / buyer / pages / repeat, ~400 valuations,
    destinations, 24 error cases, feed counters (1 v2 record rejected by both).
  - 1660 hotels (demo catalog, 100 MB of snapshots): **1604 requests equal**. Bootstrap from Kafka:
    Rust 4.5 s, Java 10.5 s in the same run (9.3 s feed + JVM); Rust alone on a quiet run 2.4 s
    (32 partitions + offsets 120 ms; the 1000-hotel partition is the tail).
  - Live: stop sale (inventory) and new price snapshot visible in the Rust search 2–5 ms after the
    publisher returned (hotel 23: 313.00 → 788.20 EUR); both nodes equal afterwards, both serve v2/v3.
    Created→swap ~0.6 s on both nodes: the stamp is taken before the producer's first send
    (idempotent producer init), so it measures the publisher, not the nodes.
- Image: `docker build ports/rust` (arm64, native) builds; 68 MB (distroless cc); with an unreachable
  broker it logs the connection error and exits after `ZCBE_KAFKA_WAIT`. Image removed afterwards.
- First bootstrap attempt took 4.9 s for 160 hotels: the 32 partition clients and offsets were
  set up one after another; done concurrently: 0.69 s.

**Left**: port `HotelSnapshot.validate` (a snapshot with out-of-range indexes would decode and then
panic inside a search; the worker now survives, 500 for that request); multi-arch image built only
for the local arch; demo Deployment for the Rust image not written (env vars and `/health` probes
documented); `firstDate`/`lastDate` come from the catalog, not a `DatasetSpec`.

## 2026-12-06 · Public demo · backoffice and search node 0.3.0, Rust node, load-test panel

At the user's request the three merged lines went to the demo (images built from `v3-laptop`, full build
and `cargo test --release` green):
- **Backoffice 0.3.0** (simulator fixes, republish/reset guard) and **Java search node 0.3.0** (`/health`):
  rolled out; Postgres and Kafka untouched.
- **Rust search node** `miguelperezcolom/zcbe-search-node-rust:0.3.0` (`deploy/demo/search-node-rust.yaml`,
  https://zcbe-rust.ec1.mateu.io, site `/api/rust/*`): bootstrapped 1660 hotels from the demo's topics,
  feed `following`; its first answer on the 100-hotel destination (id 2 of the demo catalog) matched the
  Java node's byte for byte in the first hotel (same `rateId`, 328.00 EUR). The search page shows the engine
  and a "try it on Rust / Java" link (`?engine=rust`). Java stays the default.
- **Load-test service** (`deploy/demo/load.yaml`): `zcbe-load serve` 0.1.0 + two dedicated targets
  (Java 0.3.0, Rust 0.3.0) on a cx23 of their own (Karpenter added it; required anti-affinity against every
  other workload namespace of the cluster, other projects share it). Allow-list only, ≤ 5,000 req/s,
  ≤ 20 s/step, ≤ 2 min/test, 1 min cool-down, results on a 10 Gi volume. The panel `/load-test` calls
  https://zcbe-load.ec1.mateu.io directly (CORS for the site only). Smoke test through the public
  service on the Rust target, 100 hotels, 5 s steps: 500/1,000/2,000 req/s all served, p50 0.8–1.2 ms
  (a smoke test, not a measurement).
- Image builds: rustc and Go crashed (SIGSEGV) compiling amd64 under QEMU on the arm64 laptop; both
  Dockerfiles now cross-compile from the build platform (`--platform=$BUILDPLATFORM`).
- Extra cost: one more cx23 while the load stack runs, plus a 10 Gi volume.

**Load test 0.1.1** (same evening, `a79199c`): a running test can be stopped, only by the browser that
started it (stop key kept in `sessionStorage`); one test at a time, and every open panel sees the running
one (`/config` → `running`); the Start button looks disabled while a test runs or during the cool-down;
destination 2 (100 hotels) by default. `zcbe-load:0.1.1` rolled out, site redeployed. Checked on
2026-12-07 after a laptop restart: the five `zcbe-demo` pods running, `/config` answers with no test
running, the public page includes the Stop button.

## 2026-12-07 · Java vs Rust from the public panel, Rust snapshot validation, load machine on demand

**Measurement through the public load service** (same API as the panel, `zcbe-load` 0.1.1, both nodes
0.3.0 on one cx23 with the generator, each node 1 CPU limit / 2 worker threads / queue 64, demo
catalog; ladders of 20 s steps, two runs per engine alternated, 95 % served and ≤ 1 % errors):

| destination | Java: max sustained (req/s) | Rust: max sustained | requests per CPU-second, at saturation |
|---|---|---|---|
| 2 (100 hotels) | 2,000 · (run 1: 0, cold JVM) | 3,000 · 3,000 (serves 3,530–3,615 saturated) | Java ~3,040 · Rust ~3,540 (+16 %) |
| 3 (500 hotels) | 600 · 400 | 600 · 600 (serves ~675 saturated) | Java ~610 · Rust ~670 (+10 %) |
| 4 (1,000 hotels) | 300 · 300 | 300 · 300 | Java ~310 · Rust ~325 (+5 %) |

Both saturate at 1.00 core: throughput here is CPU per request, and the gap closes with the catalog
size (memory bound at 1,000 hotels, as on 2026-12-06). Latency below saturation is the same (p50
1–5 ms); Rust's p99 is lower at 500 hotels (5.6–7.9 vs 12–19 ms at 200–400 req/s).
**Cold start**: the Java target's first test after it started (no load before) failed at 500 req/s:
12.8 % 503 with only 0.49 cores busy, p99 428 ms (JIT compiling; `-Dzcbe.warmup=5` warms the engine,
not the HTTP/JSON path). Second run: 2,000 req/s clean. Hence the warm-up below.

**Rust: `HotelSnapshot.validate` ported** (`ports/rust/src/validate.rs`, called by `codec::decode`,
`DecodeError::Corrupt(check)` with Java's check names). `ports/rust/validate-parity.py`: random
corruptions of the golden snapshots decoded by Java and Rust (accepted ones also searched in Rust):
100,000 cases, 5 seeds, 49 different checks hit, same accept/reject and same check name, no panic.
It found, fixed in every port:
- `pool index order` did not bound the middle entries of `poolRoomStart` by `lines` (Java AIOOBE,
  Rust panic, C out-of-bounds read).
- Java's bit fast paths (`anyWord`) overflowed an int on a huge `words`: AIOOBE instead of
  IllegalArgumentException (the feed catches RuntimeException, so it was rejected anyway).
- A currency string with bad UTF-8 is decoded lossily, as Java does (Rust rejected the hotel).
- C `test_fuzz`: a second "extra bytes" mutation on a full buffer wrote a byte past it (ASan abort;
  it was failing before these changes).
Images `zcbe-search-node:0.3.1` and `zcbe-search-node-rust:0.3.1` (amd64 + arm64; 0.3.0 already was
multi-arch: yesterday's "only the local arch" note was outdated) on the demo and the load targets;
a check through both public nodes: identical answer.

**Load machine on demand** (`zcbe-load` 0.2.0): `zcbe-load gate` is the public API now, always on, on
the shared nodes (required anti-affinity with the machine). `GET /config` adds `machine`
(off/starting/warming/on); `POST /machine/start` scales the generator and both targets to 1; after
20 min without a test it scales them to 0 and the autoscaler removes the cx23. The generator warms
both targets up (`--warmup=45s`, unrecorded, destinations 1–4) before it accepts a test, and hands
results and audit lines to the gate (`--sink`), which keeps them on the volume: result links work with
the machine off. RBAC: get/patch on the scale of those three deployments only. Panel: "Start the
test machine" button and progress.

## 2026-12-07 · Public demo switched off to save costs

The public demo ran from 2026-11-28 to 2026-12-07 and worked as designed: the Java search node
(1,660 hotels, bootstrapped from Kafka in about 8 s, model v3 from 2026-12-05), the Rust node beside
it, TEST bookings through the write side (holds, sagas, nightly reset), the server-timings page and
the public load test with its machine on demand. Every figure it gave is in the entries above.

It has been switched off for cost reasons, not because anything failed: every deployment and
statefulset in `zcbe-demo` (search nodes, load targets, generator, gate) and `zcbe-write` (Postgres,
Kafka, orchestrator, backoffice) is at 0 replicas, and the `demo-reset` CronJob is suspended. Kept:
the three 10 Gi volumes (write-side Postgres and Kafka, load results), so it can come back with its
data; how is in `deploy/demo/README.md`. The Netlify site stays up with a notice on every page
(`web/src/components/OfflineNotice.astro`); the in-browser WASM page needs no server and still works.
The article (`docs/article/devto.md`) and the README now describe the live demo in the past tense.
