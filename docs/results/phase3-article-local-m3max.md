# Phase 3 benchmarks (article-local-m3max)

Run at 2026-11-28T17:22:16.515137

```
CPU      : Apple M3 Max (14 logical cores)
RAM      : 36 GiB
OS       : Mac OS X 15.6.1 aarch64
JVM      : OpenJDK 64-Bit Server VM 26.0.2+10-FR (Amazon.com Inc.)
GC       : G1 Young Generation, G1 Concurrent GC, G1 Old Generation
Flags    : -Dzcbe.label=local-m3max
Max heap : 9216 MiB
```

Forked JVM flags: `-Xms4g -Xmx4g -XX:+AlwaysPreTouch` (default GC)  
Profile full: 2 forks, warm-up 5 x 1 s, measurement 5 x 2 s.

## Latency per search, 1 thread (SampleTime)

One search = every hotel of the destination evaluated; cheapest option per hotel.

| hotels | nights | occupancy | mean µs | p50 µs | p99 µs | p99.9 µs | p99.99 µs | ns / hotel | searches/s (1 / mean) |
|---:|---:|:--|---:|---:|---:|---:|---:|---:|---:|
| 10 | 3 | A2 | 0.94 | 1.04 | 1.46 | 6.04 | 19.89 | 93.7 | 1,067,658 |
| 10 | 7 | A2 | 1.36 | 1.50 | 2.25 | 10.29 | 25.32 | 135.5 | 738,002 |
| 10 | 14 | A2 | 1.87 | 2.12 | 3.42 | 10.91 | 33.86 | 187.2 | 534,139 |
| 100 | 3 | A2 | 9.78 | 11.66 | 16.48 | 47.49 | 89.94 | 97.8 | 102,252 |
| 100 | 7 | A2 | 14.63 | 17.41 | 25.60 | 64.75 | 112.51 | 146.3 | 68,335 |
| 100 | 14 | A2 | 20.15 | 25.41 | 34.88 | 64.36 | 128.60 | 201.5 | 49,630 |
| 1000 | 3 | A2 | 415.05 | 403.97 | 836.61 | 987.14 | 1135.08 | 415.0 | 2,409 |
| 1000 | 7 | A2 | 448.63 | 424.96 | 1037.31 | 1193.98 | 1404.34 | 448.6 | 2,229 |
| 1000 | 14 | A2 | 505.93 | 443.39 | 1378.30 | 1648.41 | 1872.82 | 505.9 | 1,977 |
| 100 | 7 | A2C2 | 12.40 | 14.00 | 21.34 | 53.51 | 105.35 | 124.0 | 80,653 |
| 100 | 7 | A3 | 10.95 | 13.12 | 18.62 | 44.15 | 87.70 | 109.5 | 91,350 |

## Search vs search + valuation grid of the first 10 results (7 nights, A2)

| hotels | search mean µs | search + page mean µs | page cost µs | search + page p99 µs |
|---:|---:|---:|---:|---:|
| 100 | 14.60 | 14.98 | 0.38 | 25.47 |
| 1000 | 441.00 | 450.24 | 9.24 | 1037.31 |

## Allocation (`-prof gc`)

`HarnessBaseline.consumeCpu` allocates nothing and lasts a few hundred µs: its B/op is JMH's own
per-iteration allocation spread over few slow operations, the floor any benchmark this slow reports.
If B/op divided by µs/op is the same for the baseline and the search, the search itself allocates nothing.

| benchmark | hotels | nights | occupancy | mean µs | gc.alloc.rate.norm (B/op) | B/op per µs | gc.count |
|:--|---:|---:|:--|---:|---:|---:|---:|
| consumeCpu | - | - | - | 324.4 | 1.1297 | 0.00348 | 0 |
| search | 100 | 7 | A2 | 14.5 | 0.0504 | 0.00348 | 0 |
| search | 1000 | 7 | A2 | 443.5 | 1.5440 | 0.00348 | 0 |
| searchAndShowPage | 100 | 7 | A2 | 14.8 | 0.0515 | 0.00348 | 0 |
| searchAndShowPage | 1000 | 7 | A2 | 452.4 | 1.5744 | 0.00348 | 0 |

## Scaling with threads (7 nights, A2), Throughput

Same engine; `readWriteLock` and `synchronized` wrap the search in a lock for contrast.
10 hotels = short searches (lock cost visible); 1000 hotels = long searches (lock cost amortised).

| discipline | hotels | threads | total searches/s | per thread | efficiency vs 1 thread |
|:--|---:|---:|---:|---:|---:|
| lockFree | 10 | 1 | 751,499 | 751,499 | 100 % |
| lockFree | 10 | 2 | 1,511,583 | 755,792 | 101 % |
| lockFree | 10 | 4 | 2,921,398 | 730,349 | 97 % |
| lockFree | 10 | 8 | 5,225,241 | 653,155 | 87 % |
| lockFree | 10 | 10 | 6,210,049 | 621,005 | 83 % |
| lockFree | 1000 | 1 | 2,262 | 2,262 | 100 % |
| lockFree | 1000 | 2 | 4,556 | 2,278 | 101 % |
| lockFree | 1000 | 4 | 9,842 | 2,461 | 109 % |
| lockFree | 1000 | 8 | 20,143 | 2,518 | 111 % |
| lockFree | 1000 | 10 | 25,215 | 2,522 | 111 % |
| readWriteLock | 10 | 1 | 753,486 | 753,486 | 100 % |
| readWriteLock | 10 | 2 | 1,407,237 | 703,618 | 93 % |
| readWriteLock | 10 | 4 | 2,537,901 | 634,475 | 84 % |
| readWriteLock | 10 | 8 | 3,939,764 | 492,471 | 65 % |
| readWriteLock | 10 | 10 | 3,307,545 | 330,755 | 44 % |
| readWriteLock | 1000 | 1 | 2,258 | 2,258 | 100 % |
| readWriteLock | 1000 | 2 | 4,507 | 2,253 | 100 % |
| readWriteLock | 1000 | 4 | 9,419 | 2,355 | 104 % |
| readWriteLock | 1000 | 8 | 20,976 | 2,622 | 116 % |
| readWriteLock | 1000 | 10 | 25,496 | 2,550 | 113 % |
| synchronized | 10 | 1 | 750,420 | 750,420 | 100 % |
| synchronized | 10 | 2 | 503,735 | 251,868 | 34 % |
| synchronized | 10 | 4 | 505,076 | 126,269 | 17 % |
| synchronized | 10 | 8 | 503,555 | 62,944 | 8 % |
| synchronized | 10 | 10 | 504,362 | 50,436 | 7 % |
| synchronized | 1000 | 1 | 2,300 | 2,300 | 100 % |
| synchronized | 1000 | 2 | 2,121 | 1,060 | 46 % |
| synchronized | 1000 | 4 | 2,379 | 595 | 26 % |
| synchronized | 1000 | 8 | 2,723 | 340 | 15 % |
| synchronized | 1000 | 10 | 6,841 | 684 | 30 % |

Threads measured: [1, 2, 4, 8, 10]. Keep them within the physical (performance) cores of the machine.

