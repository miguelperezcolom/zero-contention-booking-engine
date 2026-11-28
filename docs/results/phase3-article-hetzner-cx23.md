# Phase 3 benchmarks (article-hetzner-cx23)

Run at 2026-11-28T16:19:42.420998873

```
CPU      : Intel Xeon Processor (Skylake, IBRS, no TSX) (2 logical cores)
RAM      : 2 GiB
OS       : Linux 6.8.0-151-generic amd64
JVM      : OpenJDK 64-Bit Server VM 25.0.5.1+2-LTS (Eclipse Adoptium)
GC       : G1 Young Generation, G1 Concurrent GC, G1 Old Generation
Flags    : -Xmx256m -Dzcbe.heap=1g -Dzcbe.threads=1,2 -Dzcbe.label=hetzner-cx23 -Dzcbe.out=results
Max heap : 256 MiB
```

Forked JVM flags: `-Xms1g -Xmx1g -XX:+AlwaysPreTouch` (default GC)  
Profile full: 2 forks, warm-up 5 x 1 s, measurement 5 x 2 s.

## Latency per search, 1 thread (SampleTime)

One search = every hotel of the destination evaluated; cheapest option per hotel.

| hotels | nights | occupancy | mean µs | p50 µs | p99 µs | p99.9 µs | p99.99 µs | ns / hotel | searches/s (1 / mean) |
|---:|---:|:--|---:|---:|---:|---:|---:|---:|---:|
| 10 | 3 | A2 | 4.85 | 3.80 | 18.34 | 60.84 | 2039.81 | 485.3 | 206,043 |
| 10 | 7 | A2 | 5.47 | 4.73 | 20.00 | 42.53 | 197.42 | 546.8 | 182,896 |
| 10 | 14 | A2 | 7.08 | 6.37 | 25.82 | 62.35 | 1074.62 | 707.5 | 141,342 |
| 100 | 3 | A2 | 73.81 | 62.40 | 218.62 | 328.19 | 1812.40 | 738.1 | 13,548 |
| 100 | 7 | A2 | 93.21 | 85.12 | 277.50 | 468.42 | 2337.93 | 932.1 | 10,728 |
| 100 | 14 | A2 | 110.96 | 111.49 | 290.30 | 470.64 | 1589.42 | 1109.6 | 9,013 |
| 1000 | 3 | A2 | 1458.05 | 1521.66 | 2985.98 | 4351.59 | 7397.70 | 1458.1 | 686 |
| 1000 | 7 | A2 | 1945.64 | 1961.98 | 4031.49 | 6426.83 | 13632.47 | 1945.6 | 514 |
| 1000 | 14 | A2 | 1942.68 | 1730.56 | 5144.58 | 7063.80 | 15167.75 | 1942.7 | 515 |
| 100 | 7 | A2C2 | 65.01 | 62.02 | 164.35 | 286.86 | 1534.40 | 650.1 | 15,381 |
| 100 | 7 | A3 | 65.12 | 61.57 | 176.61 | 245.70 | 1174.41 | 651.2 | 15,357 |

## Search vs search + valuation grid of the first 10 results (7 nights, A2)

| hotels | search mean µs | search + page mean µs | page cost µs | search + page p99 µs |
|---:|---:|---:|---:|---:|
| 100 | 88.18 | 101.72 | 13.54 | 280.06 |
| 1000 | 1724.30 | 1680.58 | -43.73 | 3707.17 |

## Allocation (`-prof gc`)

`HarnessBaseline.consumeCpu` allocates nothing and lasts a few hundred µs: its B/op is JMH's own
per-iteration allocation spread over few slow operations, the floor any benchmark this slow reports.
If B/op divided by µs/op is the same for the baseline and the search, the search itself allocates nothing.

| benchmark | hotels | nights | occupancy | mean µs | gc.alloc.rate.norm (B/op) | B/op per µs | gc.count |
|:--|---:|---:|:--|---:|---:|---:|---:|
| consumeCpu | - | - | - | 541.9 | 1.8900 | 0.00349 | 0 |
| search | 100 | 7 | A2 | 95.0 | 0.3328 | 0.00350 | 0 |
| search | 1000 | 7 | A2 | 1818.2 | 6.3767 | 0.00351 | 0 |
| searchAndShowPage | 100 | 7 | A2 | 105.0 | 0.3680 | 0.00351 | 0 |
| searchAndShowPage | 1000 | 7 | A2 | 1763.5 | 6.1715 | 0.00350 | 0 |

## Scaling with threads (7 nights, A2), Throughput

Same engine; `readWriteLock` and `synchronized` wrap the search in a lock for contrast.
10 hotels = short searches (lock cost visible); 1000 hotels = long searches (lock cost amortised).

| discipline | hotels | threads | total searches/s | per thread | efficiency vs 1 thread |
|:--|---:|---:|---:|---:|---:|
| lockFree | 10 | 1 | 193,310 | 193,310 | 100 % |
| lockFree | 10 | 2 | 358,156 | 179,078 | 93 % |
| lockFree | 1000 | 1 | 561 | 561 | 100 % |
| lockFree | 1000 | 2 | 1,024 | 512 | 91 % |
| readWriteLock | 10 | 1 | 211,918 | 211,918 | 100 % |
| readWriteLock | 10 | 2 | 337,643 | 168,822 | 80 % |
| readWriteLock | 1000 | 1 | 505 | 505 | 100 % |
| readWriteLock | 1000 | 2 | 1,079 | 540 | 107 % |
| synchronized | 10 | 1 | 198,022 | 198,022 | 100 % |
| synchronized | 10 | 2 | 115,011 | 57,505 | 29 % |
| synchronized | 1000 | 1 | 499 | 499 | 100 % |
| synchronized | 1000 | 2 | 484 | 242 | 49 % |

Threads measured: [1, 2]. Keep them within the physical (performance) cores of the machine.

