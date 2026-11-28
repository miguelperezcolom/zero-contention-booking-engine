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
