# Phase 3 benchmarks (article-v2-r2)

Run at 2026-12-05T10:47:00.847502

```
CPU      : Apple M3 Max (14 logical cores)
RAM      : 36 GiB
OS       : Mac OS X 15.6.1 aarch64
JVM      : OpenJDK 64-Bit Server VM 26.0.2+10-FR (Amazon.com Inc.)
GC       : G1 Young Generation, G1 Concurrent GC, G1 Old Generation
Flags    : -Dzcbe.threads=1 -Dzcbe.label=v2-r2 -Dzcbe.out=/private/tmp/claude-501/s/558525112074/scratchpad/out-v2-r2
Max heap : 9216 MiB
```

Forked JVM flags: `-Xms4g -Xmx4g -XX:+AlwaysPreTouch` (default GC)  
Profile full: 2 forks, warm-up 5 x 1 s, measurement 5 x 2 s.

## Latency per search, 1 thread (SampleTime)

One search = every hotel of the destination evaluated; cheapest option per hotel.

| hotels | nights | occupancy | mean µs | p50 µs | p99 µs | p99.9 µs | p99.99 µs | ns / hotel | searches/s (1 / mean) |
|---:|---:|:--|---:|---:|---:|---:|---:|---:|---:|
| 10 | 3 | A2 | 7.45 | 3.75 | 10.37 | 284.55 | 9936.26 | 745.3 | 134,171 |
| 10 | 7 | A2 | 4.11 | 3.92 | 10.29 | 72.58 | 477.49 | 411.3 | 243,156 |
| 10 | 14 | A2 | 7.22 | 4.37 | 15.46 | 293.37 | 6898.45 | 721.9 | 138,524 |
| 100 | 3 | A2 | 72.29 | 49.02 | 222.46 | 5906.51 | 23570.29 | 722.9 | 13,833 |
| 100 | 7 | A2 | 55.24 | 49.60 | 197.89 | 899.02 | 8117.89 | 552.4 | 18,102 |
| 100 | 14 | A2 | 54.04 | 52.61 | 195.33 | 630.02 | 8995.02 | 540.4 | 18,506 |
| 1000 | 3 | A2 | 939.35 | 829.44 | 4026.37 | 8506.57 | 21152.07 | 939.3 | 1,065 |
| 1000 | 7 | A2 | 753.33 | 677.89 | 1999.42 | 4002.96 | 7502.69 | 753.3 | 1,327 |
| 1000 | 14 | A2 | 742.98 | 642.05 | 1869.82 | 3675.01 | 9782.48 | 743.0 | 1,346 |
| 100 | 7 | A2C2 | 73.44 | 67.71 | 299.87 | 1396.41 | 7835.98 | 734.4 | 13,617 |
| 100 | 7 | A3 | 63.59 | 57.41 | 270.23 | 1004.69 | 6650.61 | 635.9 | 15,726 |

