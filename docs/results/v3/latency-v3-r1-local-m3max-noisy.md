# Phase 3 benchmarks (article-v3-r1)

Run at 2026-12-05T10:40:21.701592

```
CPU      : Apple M3 Max (14 logical cores)
RAM      : 36 GiB
OS       : Mac OS X 15.6.1 aarch64
JVM      : OpenJDK 64-Bit Server VM 26.0.2+10-FR (Amazon.com Inc.)
GC       : G1 Young Generation, G1 Concurrent GC, G1 Old Generation
Flags    : -Dzcbe.threads=1 -Dzcbe.label=v3-r1 -Dzcbe.out=/private/tmp/claude-501/s/558525112074/scratchpad/out-v3-r1
Max heap : 9216 MiB
```

Forked JVM flags: `-Xms4g -Xmx4g -XX:+AlwaysPreTouch` (default GC)  
Profile full: 2 forks, warm-up 5 x 1 s, measurement 5 x 2 s.

## Latency per search, 1 thread (SampleTime)

One search = every hotel of the destination evaluated; cheapest option per hotel.

| hotels | nights | occupancy | mean µs | p50 µs | p99 µs | p99.9 µs | p99.99 µs | ns / hotel | searches/s (1 / mean) |
|---:|---:|:--|---:|---:|---:|---:|---:|---:|---:|
| 10 | 3 | A2 | 4.49 | 4.58 | 9.62 | 31.14 | 74.20 | 449.0 | 222,732 |
| 10 | 7 | A2 | 4.74 | 5.00 | 9.57 | 34.24 | 89.48 | 473.8 | 211,048 |
| 10 | 14 | A2 | 6.45 | 5.58 | 16.37 | 87.94 | 3034.72 | 644.9 | 155,073 |
| 100 | 3 | A2 | 61.93 | 54.21 | 176.90 | 1221.01 | 9880.20 | 619.3 | 16,148 |
| 100 | 7 | A2 | 65.37 | 58.82 | 178.69 | 1315.11 | 12573.64 | 653.7 | 15,297 |
| 100 | 14 | A2 | 56.73 | 61.38 | 129.79 | 279.18 | 503.86 | 567.3 | 17,629 |
| 1000 | 3 | A2 | 814.14 | 709.63 | 2514.94 | 7183.89 | 14932.79 | 814.1 | 1,228 |
| 1000 | 7 | A2 | 987.95 | 907.26 | 2506.75 | 4396.95 | 9823.07 | 987.9 | 1,012 |
| 1000 | 14 | A2 | 920.79 | 783.36 | 2600.96 | 13399.95 | 54126.46 | 920.8 | 1,086 |
| 100 | 7 | A2C2 | 67.96 | 71.17 | 175.87 | 411.14 | 1278.43 | 679.6 | 14,714 |
| 100 | 7 | A3 | 82.28 | 64.90 | 321.89 | 2522.19 | 35224.07 | 822.8 | 12,154 |

