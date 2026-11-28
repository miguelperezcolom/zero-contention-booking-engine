# Phase 3 benchmarks (article-pi1-v2opt)

Run at 2026-11-28T18:19:11.183707

```
CPU      : ARMv6-compatible processor rev 7 (v6l) (1 logical cores)
RAM      : 0 GiB
OS       : Linux 6.18.50+rpt-rpi-v6 arm
JVM      : OpenJDK Client VM 11.0.33.1+1-LTS (Azul Systems, Inc.)
GC       : Copy, MarkSweepCompact
Flags    : -Xmx64m -Dzcbe.heap=192m -Dzcbe.hotels=10,100 -Dzcbe.threads=1 -Dzcbe.label=pi1-v2opt -Dzcbe.out=results
Max heap : 61 MiB
```

Forked JVM flags: `-Xms192m -Xmx192m -XX:+AlwaysPreTouch` (default GC)  
Profile full: 2 forks, warm-up 5 x 1 s, measurement 5 x 2 s.

## Latency per search, 1 thread (SampleTime)

One search = every hotel of the destination evaluated; cheapest option per hotel.

| hotels | nights | occupancy | mean µs | p50 µs | p99 µs | p99.9 µs | p99.99 µs | ns / hotel | searches/s (1 / mean) |
|---:|---:|:--|---:|---:|---:|---:|---:|---:|---:|
| 10 | 3 | A2 | 1060.11 | 1047.04 | 10991.53 | 21321.71 | 31457.28 | 106010.5 | 943 |
| 10 | 7 | A2 | 1057.50 | 1064.96 | 11158.81 | 12405.96 | 22138.82 | 105750.2 | 946 |
| 10 | 14 | A2 | 1120.99 | 1110.02 | 11352.15 | 12243.57 | 25606.70 | 112098.5 | 892 |
| 100 | 3 | A2 | 8109.60 | 7970.82 | 24621.55 | 43422.91 | 53149.70 | 81096.0 | 123 |
| 100 | 7 | A2 | 7635.90 | 5963.78 | 27349.48 | 43127.80 | 50987.01 | 76359.0 | 131 |
| 100 | 14 | A2 | 7608.25 | 5709.82 | 27082.10 | 40688.81 | 52166.66 | 76082.5 | 131 |
| 100 | 7 | A2C2 | 8352.54 | 6094.85 | 28981.33 | 42672.59 | 53084.16 | 83525.4 | 120 |
| 100 | 7 | A3 | 7933.95 | 5890.05 | 26845.51 | 53229.26 | 56360.96 | 79339.5 | 126 |

