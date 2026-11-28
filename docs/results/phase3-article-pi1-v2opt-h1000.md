# Phase 3 benchmarks (article-pi1-v2opt-h1000)

Run at 2026-11-28T18:54:16.355336

```
CPU      : ARMv6-compatible processor rev 7 (v6l) (1 logical cores)
RAM      : 0 GiB
OS       : Linux 6.18.50+rpt-rpi-v6 arm
JVM      : OpenJDK Client VM 11.0.33.1+1-LTS (Azul Systems, Inc.)
GC       : Copy, MarkSweepCompact
Flags    : -Xmx64m -Dzcbe.heap=256m -Dzcbe.hotels=1000 -Dzcbe.threads=1 -Dzcbe.label=pi1-v2opt-h1000 -Dzcbe.out=results
Max heap : 61 MiB
```

Forked JVM flags: `-Xms256m -Xmx256m -XX:+AlwaysPreTouch` (default GC)  
Profile full: 2 forks, warm-up 5 x 1 s, measurement 5 x 2 s.

## Latency per search, 1 thread (SampleTime)

One search = every hotel of the destination evaluated; cheapest option per hotel.

| hotels | nights | occupancy | mean µs | p50 µs | p99 µs | p99.9 µs | p99.99 µs | ns / hotel | searches/s (1 / mean) |
|---:|---:|:--|---:|---:|---:|---:|---:|---:|---:|
| 1000 | 3 | A2 | 112112.79 | 119406.59 | 281878.20 | 316145.66 | 316145.66 | 112112.8 | 9 |
| 1000 | 7 | A2 | 108387.79 | 127008.77 | 326505.59 | 397410.30 | 397410.30 | 108387.8 | 9 |
| 1000 | 14 | A2 | 123045.18 | 142868.48 | 266663.36 | 268173.31 | 268173.31 | 123045.2 | 8 |

