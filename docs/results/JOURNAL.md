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
