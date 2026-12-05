# Phase 3 benchmarks (article-v2-r1)

Run at 2026-12-05T10:33:34.470206

```
CPU      : Apple M3 Max (14 logical cores)
RAM      : 36 GiB
OS       : Mac OS X 15.6.1 aarch64
JVM      : OpenJDK 64-Bit Server VM 26.0.2+10-FR (Amazon.com Inc.)
GC       : G1 Young Generation, G1 Concurrent GC, G1 Old Generation
Flags    : -Dzcbe.threads=1 -Dzcbe.label=v2-r1 -Dzcbe.out=/private/tmp/claude-501/s/558525112074/scratchpad/out-v2-r1
Max heap : 9216 MiB
```

Forked JVM flags: `-Xms4g -Xmx4g -XX:+AlwaysPreTouch` (default GC)  
Profile full: 2 forks, warm-up 5 x 1 s, measurement 5 x 2 s.

## Latency per search, 1 thread (SampleTime)

One search = every hotel of the destination evaluated; cheapest option per hotel.

| hotels | nights | occupancy | mean µs | p50 µs | p99 µs | p99.9 µs | p99.99 µs | ns / hotel | searches/s (1 / mean) |
|---:|---:|:--|---:|---:|---:|---:|---:|---:|---:|
| 10 | 3 | A2 | 3.57 | 3.66 | 8.42 | 37.50 | 133.95 | 357.4 | 279,789 |
| 10 | 7 | A2 | 3.59 | 3.87 | 8.16 | 33.41 | 100.08 | 359.1 | 278,436 |
| 10 | 14 | A2 | 9.36 | 4.21 | 15.70 | 421.70 | 13314.01 | 935.8 | 106,864 |
| 100 | 3 | A2 | 45.03 | 43.78 | 135.94 | 339.85 | 1017.13 | 450.3 | 22,207 |
| 100 | 7 | A2 | 60.98 | 48.06 | 230.91 | 1323.30 | 17281.14 | 609.8 | 16,399 |
| 100 | 14 | A2 | 51.35 | 51.78 | 189.18 | 451.14 | 1093.50 | 513.5 | 19,473 |
| 1000 | 3 | A2 | 794.23 | 730.11 | 1894.40 | 3251.96 | 6190.24 | 794.2 | 1,259 |
| 1000 | 7 | A2 | 773.45 | 702.46 | 1968.82 | 3863.08 | 18492.54 | 773.4 | 1,293 |
| 1000 | 14 | A2 | 2265.83 | 939.01 | 32452.77 | 76392.43 | 97255.42 | 2265.8 | 441 |
| 100 | 7 | A2C2 | 57.51 | 62.27 | 140.29 | 344.06 | 1008.71 | 575.1 | 17,389 |
| 100 | 7 | A3 | 60.63 | 54.72 | 197.89 | 1062.07 | 17530.88 | 606.3 | 16,494 |

