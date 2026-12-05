# Phase 3 benchmarks (article-v3-r2)

Run at 2026-12-05T10:53:55.045406

```
CPU      : Apple M3 Max (14 logical cores)
RAM      : 36 GiB
OS       : Mac OS X 15.6.1 aarch64
JVM      : OpenJDK 64-Bit Server VM 26.0.2+10-FR (Amazon.com Inc.)
GC       : G1 Young Generation, G1 Concurrent GC, G1 Old Generation
Flags    : -Dzcbe.threads=1 -Dzcbe.label=v3-r2 -Dzcbe.out=/private/tmp/claude-501/s/558525112074/scratchpad/out-v3-r2
Max heap : 9216 MiB
```

Forked JVM flags: `-Xms4g -Xmx4g -XX:+AlwaysPreTouch` (default GC)  
Profile full: 2 forks, warm-up 5 x 1 s, measurement 5 x 2 s.

## Latency per search, 1 thread (SampleTime)

One search = every hotel of the destination evaluated; cheapest option per hotel.

| hotels | nights | occupancy | mean µs | p50 µs | p99 µs | p99.9 µs | p99.99 µs | ns / hotel | searches/s (1 / mean) |
|---:|---:|:--|---:|---:|---:|---:|---:|---:|---:|
| 10 | 3 | A2 | 4.74 | 4.66 | 12.16 | 64.58 | 214.89 | 473.6 | 211,161 |
| 10 | 7 | A2 | 6.44 | 5.25 | 22.40 | 213.84 | 2400.59 | 643.9 | 155,309 |
| 10 | 14 | A2 | 6.97 | 5.91 | 23.95 | 199.17 | 1840.91 | 697.2 | 143,433 |
| 100 | 3 | A2 | 67.67 | 54.78 | 189.18 | 1865.42 | 21408.73 | 676.7 | 14,777 |
| 100 | 7 | A2 | 98.58 | 60.10 | 258.05 | 8978.43 | 57361.80 | 985.8 | 10,144 |
| 100 | 14 | A2 | 57.67 | 61.12 | 137.22 | 334.34 | 864.59 | 576.7 | 17,341 |
| 1000 | 3 | A2 | 1022.51 | 923.65 | 3388.05 | 8363.97 | 40236.27 | 1022.5 | 978 |
| 1000 | 7 | A2 | 811.77 | 743.42 | 2000.90 | 3205.89 | 5503.60 | 811.8 | 1,232 |
| 1000 | 14 | A2 | 910.78 | 723.97 | 3040.87 | 21299.86 | 69028.41 | 910.8 | 1,098 |
| 100 | 7 | A2C2 | 67.08 | 70.27 | 169.22 | 439.19 | 1756.81 | 670.8 | 14,908 |
| 100 | 7 | A3 | 65.01 | 64.51 | 171.26 | 536.58 | 7091.23 | 650.1 | 15,381 |

