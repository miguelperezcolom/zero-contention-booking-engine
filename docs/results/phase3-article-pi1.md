# Phase 3 benchmarks (article-pi1)

Run at 2026-11-28T16:20:33.915419

```
CPU      : ARMv6-compatible processor rev 7 (v6l) (1 logical cores)
RAM      : 0 GiB
OS       : Linux 6.18.50+rpt-rpi-v6 arm
JVM      : OpenJDK Client VM 11.0.33.1+1-LTS (Azul Systems, Inc.)
GC       : Copy, MarkSweepCompact
Flags    : -Xmx64m -Dzcbe.heap=192m -Dzcbe.hotels=10,100 -Dzcbe.threads=1 -Dzcbe.label=pi1 -Dzcbe.out=results
Max heap : 61 MiB
```

Forked JVM flags: `-Xms192m -Xmx192m -XX:+AlwaysPreTouch` (default GC)  
Profile full: 2 forks, warm-up 5 x 1 s, measurement 5 x 2 s.

## Latency per search, 1 thread (SampleTime)

One search = every hotel of the destination evaluated; cheapest option per hotel.

| hotels | nights | occupancy | mean µs | p50 µs | p99 µs | p99.9 µs | p99.99 µs | ns / hotel | searches/s (1 / mean) |
|---:|---:|:--|---:|---:|---:|---:|---:|---:|---:|
| 10 | 3 | A2 | 257.12 | 235.78 | 582.66 | 10944.51 | 30474.24 | 25712.4 | 3,889 |
| 10 | 7 | A2 | 299.17 | 293.89 | 648.14 | 10534.91 | 13340.77 | 29916.5 | 3,343 |
| 10 | 14 | A2 | 380.99 | 382.98 | 823.30 | 10720.13 | 14031.92 | 38098.8 | 2,625 |
| 100 | 3 | A2 | 2314.24 | 2355.20 | 11670.00 | 16908.42 | 32899.07 | 23142.4 | 432 |
| 100 | 7 | A2 | 2518.43 | 2441.22 | 12741.18 | 21486.83 | 23789.57 | 25184.3 | 397 |
| 100 | 14 | A2 | 2825.65 | 2433.02 | 13928.37 | 23360.70 | 25133.06 | 28256.5 | 354 |
| 100 | 7 | A2C2 | 2203.09 | 2058.24 | 12535.40 | 15796.31 | 32800.77 | 22030.9 | 454 |
| 100 | 7 | A3 | 2211.04 | 2076.67 | 12938.28 | 15917.01 | 23429.12 | 22110.4 | 452 |

## Search vs search + valuation grid of the first 10 results (7 nights, A2)

| hotels | search mean µs | search + page mean µs | page cost µs | search + page p99 µs |
|---:|---:|---:|---:|---:|
| 100 | 2513.73 | 2613.19 | 99.46 | 12121.37 |

## Allocation (`-prof gc`)

`HarnessBaseline.consumeCpu` allocates nothing and lasts a few hundred µs: its B/op is JMH's own
per-iteration allocation spread over few slow operations, the floor any benchmark this slow reports.
If B/op divided by µs/op is the same for the baseline and the search, the search itself allocates nothing.

| benchmark | hotels | nights | occupancy | mean µs | gc.alloc.rate.norm (B/op) | B/op per µs | gc.count |
|:--|---:|---:|:--|---:|---:|---:|---:|
| consumeCpu | - | - | - | 11901.3 | 31.6376 | 0.00266 | 0 |
| search | 100 | 7 | A2 | 2355.8 | 6.2835 | 0.00267 | 0 |
| searchAndShowPage | 100 | 7 | A2 | 2443.1 | 6.5364 | 0.00268 | 0 |

## Scaling with threads (7 nights, A2), Throughput

Same engine; `readWriteLock` and `synchronized` wrap the search in a lock for contrast.
10 hotels = short searches (lock cost visible); 1000 hotels = long searches (lock cost amortised).

| discipline | hotels | threads | total searches/s | per thread | efficiency vs 1 thread |
|:--|---:|---:|---:|---:|---:|
| lockFree | 10 | 1 | 3,826 | 3,826 | 100 % |
| readWriteLock | 10 | 1 | 3,758 | 3,758 | 100 % |
| synchronized | 10 | 1 | 3,816 | 3,816 | 100 % |

Threads measured: [1]. Keep them within the physical (performance) cores of the machine.

