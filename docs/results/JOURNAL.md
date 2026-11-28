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
| `hetzner-cx23` | Intel Xeon (Skylake), shared vCPU, dedicated node | 1–2 | 4 GB (2 GiB pod) | Temurin 25.0.5.1 LTS (C2) |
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
