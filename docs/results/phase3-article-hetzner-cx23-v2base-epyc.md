# Phase 3 benchmarks (article-hetzner-cx23-v2base-epyc)

Run at 2026-11-28T19:20:46.189807855

```
CPU      : AMD EPYC-Rome Processor (2 logical cores)
RAM      : 2 GiB
OS       : Linux 6.8.0-151-generic amd64
JVM      : OpenJDK 64-Bit Server VM 25.0.5.1+2-LTS (Eclipse Adoptium)
GC       : G1 Young Generation, G1 Concurrent GC, G1 Old Generation
Flags    : -Xmx256m -Dzcbe.heap=1g -Dzcbe.hotels=10,100,1000 -Dzcbe.label=hetzner-cx23-v2base-epyc -Dzcbe.out=results
Max heap : 256 MiB
```

Forked JVM flags: `-Xms1g -Xmx1g -XX:+AlwaysPreTouch` (default GC)  
Profile full: 2 forks, warm-up 5 x 1 s, measurement 5 x 2 s.

## Latency per search, 1 thread (SampleTime)

One search = every hotel of the destination evaluated; cheapest option per hotel.

| hotels | nights | occupancy | mean µs | p50 µs | p99 µs | p99.9 µs | p99.99 µs | ns / hotel | searches/s (1 / mean) |
|---:|---:|:--|---:|---:|---:|---:|---:|---:|---:|
| 10 | 3 | A2 | 11.61 | 12.88 | 31.33 | 60.99 | 184.87 | 1160.7 | 86,151 |
| 10 | 7 | A2 | 16.66 | 18.14 | 43.07 | 70.66 | 175.84 | 1666.4 | 60,008 |
| 10 | 14 | A2 | 23.48 | 24.51 | 63.04 | 90.88 | 511.87 | 2347.8 | 42,594 |
| 100 | 3 | A2 | 150.33 | 143.36 | 414.72 | 611.33 | 1732.59 | 1503.3 | 6,652 |
| 100 | 7 | A2 | 155.27 | 122.88 | 433.66 | 593.24 | 1289.29 | 1552.7 | 6,440 |
| 100 | 14 | A2 | 185.63 | 114.82 | 608.26 | 875.63 | 1426.92 | 1856.3 | 5,387 |
| 1000 | 3 | A2 | 4219.21 | 4845.57 | 8368.70 | 9648.26 | 12238.85 | 4219.2 | 237 |
| 1000 | 7 | A2 | 4466.24 | 4845.57 | 9289.73 | 10994.78 | 14958.59 | 4466.2 | 224 |
| 1000 | 14 | A2 | 5088.95 | 5767.17 | 11118.67 | 13031.47 | 14041.09 | 5089.0 | 197 |
| 100 | 7 | A2C2 | 137.42 | 102.27 | 382.46 | 518.95 | 1036.47 | 1374.2 | 7,277 |
| 100 | 7 | A3 | 143.66 | 111.10 | 417.79 | 565.25 | 1055.39 | 1436.6 | 6,961 |

