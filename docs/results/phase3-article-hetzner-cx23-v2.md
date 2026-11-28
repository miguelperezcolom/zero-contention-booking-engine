# Phase 3 benchmarks (article-hetzner-cx23-v2)

Run at 2026-11-28T16:54:12.437043614

```
CPU      : Intel Xeon Processor (Skylake, IBRS, no TSX) (2 logical cores)
RAM      : 2 GiB
OS       : Linux 6.8.0-151-generic amd64
JVM      : OpenJDK 64-Bit Server VM 25.0.5.1+2-LTS (Eclipse Adoptium)
GC       : G1 Young Generation, G1 Concurrent GC, G1 Old Generation
Flags    : -Xmx256m -Dzcbe.heap=1g -Dzcbe.threads=1,2 -Dzcbe.label=hetzner-cx23-v2 -Dzcbe.out=results
Max heap : 256 MiB
```

Forked JVM flags: `-Xms1g -Xmx1g -XX:+AlwaysPreTouch` (default GC)  
Profile full: 2 forks, warm-up 5 x 1 s, measurement 5 x 2 s.

## Latency per search, 1 thread (SampleTime)

One search = every hotel of the destination evaluated; cheapest option per hotel.

| hotels | nights | occupancy | mean µs | p50 µs | p99 µs | p99.9 µs | p99.99 µs | ns / hotel | searches/s (1 / mean) |
|---:|---:|:--|---:|---:|---:|---:|---:|---:|---:|
| 10 | 3 | A2 | 19.14 | 18.66 | 55.62 | 94.21 | 1298.05 | 1914.2 | 52,240 |
| 10 | 7 | A2 | 28.12 | 28.19 | 80.00 | 131.66 | 803.21 | 2812.2 | 35,560 |
| 10 | 14 | A2 | 40.37 | 39.36 | 117.89 | 162.05 | 1063.43 | 4037.0 | 24,771 |
| 100 | 3 | A2 | 268.17 | 268.29 | 680.96 | 1300.90 | 3155.78 | 2681.7 | 3,729 |
| 100 | 7 | A2 | 370.29 | 381.95 | 928.08 | 1394.00 | 3209.57 | 3702.9 | 2,701 |
| 100 | 14 | A2 | 485.01 | 509.44 | 1333.25 | 2290.57 | 4781.35 | 4850.1 | 2,062 |
| 1000 | 3 | A2 | 4788.92 | 4448.26 | 12607.00 | 17178.84 | 22020.10 | 4788.9 | 209 |
| 1000 | 7 | A2 | 5057.38 | 4157.44 | 11862.02 | 17271.49 | 17563.65 | 5057.4 | 198 |
| 1000 | 14 | A2 | 4860.38 | 3334.14 | 13402.11 | 21837.48 | 31948.80 | 4860.4 | 206 |
| 100 | 7 | A2C2 | 336.66 | 351.74 | 894.98 | 1905.54 | 4163.40 | 3366.6 | 2,970 |
| 100 | 7 | A3 | 323.22 | 333.31 | 836.61 | 1485.39 | 3486.57 | 3232.2 | 3,094 |

## Search vs search + valuation grid of the first 10 results (7 nights, A2)

| hotels | search mean µs | search + page mean µs | page cost µs | search + page p99 µs |
|---:|---:|---:|---:|---:|
| 100 | 349.11 | 369.14 | 20.03 | 948.22 |
| 1000 | 4455.00 | 4608.41 | 153.42 | 11199.61 |

## Allocation (`-prof gc`)

`HarnessBaseline.consumeCpu` allocates nothing and lasts a few hundred µs: its B/op is JMH's own
per-iteration allocation spread over few slow operations, the floor any benchmark this slow reports.
If B/op divided by µs/op is the same for the baseline and the search, the search itself allocates nothing.

| benchmark | hotels | nights | occupancy | mean µs | gc.alloc.rate.norm (B/op) | B/op per µs | gc.count |
|:--|---:|---:|:--|---:|---:|---:|---:|
| consumeCpu | - | - | - | 544.0 | 1.8942 | 0.00348 | 0 |
| search | 100 | 7 | A2 | 354.9 | 1.2379 | 0.00349 | 0 |
| search | 1000 | 7 | A2 | 4367.6 | 15.1983 | 0.00348 | 0 |
| searchAndShowPage | 100 | 7 | A2 | 397.8 | 1.3847 | 0.00348 | 0 |
| searchAndShowPage | 1000 | 7 | A2 | 4682.9 | 16.3302 | 0.00349 | 0 |

## Scaling with threads (7 nights, A2), Throughput

Same engine; `readWriteLock` and `synchronized` wrap the search in a lock for contrast.
10 hotels = short searches (lock cost visible); 1000 hotels = long searches (lock cost amortised).

| discipline | hotels | threads | total searches/s | per thread | efficiency vs 1 thread |
|:--|---:|---:|---:|---:|---:|
| lockFree | 10 | 1 | 34,608 | 34,608 | 100 % |
| lockFree | 10 | 2 | 55,039 | 27,519 | 80 % |
| lockFree | 1000 | 1 | 219 | 219 | 100 % |
| lockFree | 1000 | 2 | 400 | 200 | 91 % |
| readWriteLock | 10 | 1 | 33,986 | 33,986 | 100 % |
| readWriteLock | 10 | 2 | 54,492 | 27,246 | 80 % |
| readWriteLock | 1000 | 1 | 221 | 221 | 100 % |
| readWriteLock | 1000 | 2 | 436 | 218 | 99 % |
| synchronized | 10 | 1 | 35,906 | 35,906 | 100 % |
| synchronized | 10 | 2 | 22,311 | 11,155 | 31 % |
| synchronized | 1000 | 1 | 224 | 224 | 100 % |
| synchronized | 1000 | 2 | 218 | 109 | 49 % |

Threads measured: [1, 2]. Keep them within the physical (performance) cores of the machine.

