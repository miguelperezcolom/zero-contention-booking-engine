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
