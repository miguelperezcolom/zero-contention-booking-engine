# Phase 3 benchmarks (article-local-m3max-v2)

Run at 2026-11-28T17:54:50.373727

```
CPU      : Apple M3 Max (14 logical cores)
RAM      : 36 GiB
OS       : Mac OS X 15.6.1 aarch64
JVM      : OpenJDK 64-Bit Server VM 26.0.2+10-FR (Amazon.com Inc.)
GC       : G1 Young Generation, G1 Concurrent GC, G1 Old Generation
Flags    : -Dzcbe.label=local-m3max-v2
Max heap : 9216 MiB
```

Forked JVM flags: `-Xms4g -Xmx4g -XX:+AlwaysPreTouch` (default GC)  
Profile full: 2 forks, warm-up 5 x 1 s, measurement 5 x 2 s.

## Latency per search, 1 thread (SampleTime)

One search = every hotel of the destination evaluated; cheapest option per hotel.

| hotels | nights | occupancy | mean µs | p50 µs | p99 µs | p99.9 µs | p99.99 µs | ns / hotel | searches/s (1 / mean) |
|---:|---:|:--|---:|---:|---:|---:|---:|---:|---:|
| 10 | 3 | A2 | 6.40 | 7.70 | 12.50 | 23.74 | 55.47 | 639.6 | 156,341 |
| 10 | 7 | A2 | 9.46 | 10.86 | 18.43 | 28.51 | 62.09 | 946.3 | 105,676 |
| 10 | 14 | A2 | 13.19 | 14.24 | 27.62 | 42.86 | 96.65 | 1319.4 | 75,794 |
| 100 | 3 | A2 | 67.19 | 82.43 | 124.93 | 182.27 | 328.92 | 671.9 | 14,883 |
| 100 | 7 | A2 | 95.67 | 110.98 | 183.55 | 244.74 | 371.25 | 956.7 | 10,453 |
| 100 | 14 | A2 | 135.15 | 148.22 | 279.04 | 357.47 | 513.57 | 1351.5 | 7,399 |
| 1000 | 3 | A2 | 1401.61 | 1247.23 | 3543.53 | 4016.93 | 4569.94 | 1401.6 | 713 |
| 1000 | 7 | A2 | 1471.60 | 1134.59 | 4120.08 | 4738.15 | 5717.09 | 1471.6 | 680 |
| 1000 | 14 | A2 | 1579.24 | 1024.00 | 4849.66 | 5539.04 | 7720.49 | 1579.2 | 633 |
| 100 | 7 | A2C2 | 89.55 | 105.98 | 181.76 | 306.18 | 638.97 | 895.5 | 11,167 |
| 100 | 7 | A3 | 83.76 | 100.35 | 162.30 | 234.50 | 410.96 | 837.6 | 11,939 |

## Search vs search + valuation grid of the first 10 results (7 nights, A2)

| hotels | search mean µs | search + page mean µs | page cost µs | search + page p99 µs |
|---:|---:|---:|---:|---:|
| 100 | 97.45 | 96.68 | -0.78 | 188.16 |
| 1000 | 1461.52 | 1494.16 | 32.63 | 4173.25 |

## Allocation (`-prof gc`)

`HarnessBaseline.consumeCpu` allocates nothing and lasts a few hundred µs: its B/op is JMH's own
per-iteration allocation spread over few slow operations, the floor any benchmark this slow reports.
If B/op divided by µs/op is the same for the baseline and the search, the search itself allocates nothing.

| benchmark | hotels | nights | occupancy | mean µs | gc.alloc.rate.norm (B/op) | B/op per µs | gc.count |
|:--|---:|---:|:--|---:|---:|---:|---:|
| consumeCpu | - | - | - | 308.3 | 1.0729 | 0.00348 | 0 |
| search | 100 | 7 | A2 | 94.9 | 0.3312 | 0.00349 | 0 |
| search | 1000 | 7 | A2 | 1364.8 | 4.7683 | 0.00349 | 0 |
| searchAndShowPage | 100 | 7 | A2 | 94.6 | 0.3304 | 0.00349 | 0 |
| searchAndShowPage | 1000 | 7 | A2 | 1354.8 | 4.7323 | 0.00349 | 0 |

## Scaling with threads (7 nights, A2), Throughput

Same engine; `readWriteLock` and `synchronized` wrap the search in a lock for contrast.
10 hotels = short searches (lock cost visible); 1000 hotels = long searches (lock cost amortised).

| discipline | hotels | threads | total searches/s | per thread | efficiency vs 1 thread |
|:--|---:|---:|---:|---:|---:|
| lockFree | 10 | 1 | 105,891 | 105,891 | 100 % |
| lockFree | 10 | 2 | 208,971 | 104,486 | 99 % |
| lockFree | 10 | 4 | 412,268 | 103,067 | 97 % |
| lockFree | 10 | 8 | 778,735 | 97,342 | 92 % |
| lockFree | 10 | 10 | 893,718 | 89,372 | 84 % |
| lockFree | 1000 | 1 | 737 | 737 | 100 % |
| lockFree | 1000 | 2 | 1,596 | 798 | 108 % |
| lockFree | 1000 | 4 | 3,154 | 789 | 107 % |
| lockFree | 1000 | 8 | 6,493 | 812 | 110 % |
| lockFree | 1000 | 10 | 8,651 | 865 | 117 % |
| readWriteLock | 10 | 1 | 106,225 | 106,225 | 100 % |
| readWriteLock | 10 | 2 | 207,974 | 103,987 | 98 % |
| readWriteLock | 10 | 4 | 406,585 | 101,646 | 96 % |
| readWriteLock | 10 | 8 | 777,840 | 97,230 | 92 % |
| readWriteLock | 10 | 10 | 878,721 | 87,872 | 83 % |
| readWriteLock | 1000 | 1 | 744 | 744 | 100 % |
| readWriteLock | 1000 | 2 | 1,602 | 801 | 108 % |
| readWriteLock | 1000 | 4 | 3,153 | 788 | 106 % |
| readWriteLock | 1000 | 8 | 5,927 | 741 | 100 % |
| readWriteLock | 1000 | 10 | 8,684 | 868 | 117 % |
| synchronized | 10 | 1 | 105,115 | 105,115 | 100 % |
| synchronized | 10 | 2 | 81,889 | 40,945 | 39 % |
| synchronized | 10 | 4 | 84,727 | 21,182 | 20 % |
| synchronized | 10 | 8 | 87,537 | 10,942 | 10 % |
| synchronized | 10 | 10 | 87,455 | 8,746 | 8 % |
| synchronized | 1000 | 1 | 733 | 733 | 100 % |
| synchronized | 1000 | 2 | 685 | 343 | 47 % |
| synchronized | 1000 | 4 | 911 | 228 | 31 % |
| synchronized | 1000 | 8 | 2,140 | 268 | 37 % |
| synchronized | 1000 | 10 | 5,040 | 504 | 69 % |

Threads measured: [1, 2, 4, 8, 10]. Keep them within the physical (performance) cores of the machine.

