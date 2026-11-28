# Phase 3 benchmarks (article-pi1-v2)

Run at 2026-11-28T16:54:05.29786

```
CPU      : ARMv6-compatible processor rev 7 (v6l) (1 logical cores)
RAM      : 0 GiB
OS       : Linux 6.18.50+rpt-rpi-v6 arm
JVM      : OpenJDK Client VM 11.0.33.1+1-LTS (Azul Systems, Inc.)
GC       : Copy, MarkSweepCompact
Flags    : -Xmx64m -Dzcbe.heap=192m -Dzcbe.hotels=10,100 -Dzcbe.threads=1 -Dzcbe.label=pi1-v2 -Dzcbe.out=results
Max heap : 61 MiB
```

Forked JVM flags: `-Xms192m -Xmx192m -XX:+AlwaysPreTouch` (default GC)  
Profile full: 2 forks, warm-up 5 x 1 s, measurement 5 x 2 s.

## Latency per search, 1 thread (SampleTime)

One search = every hotel of the destination evaluated; cheapest option per hotel.

| hotels | nights | occupancy | mean µs | p50 µs | p99 µs | p99.9 µs | p99.99 µs | ns / hotel | searches/s (1 / mean) |
|---:|---:|:--|---:|---:|---:|---:|---:|---:|---:|
| 10 | 3 | A2 | 1151.70 | 1177.60 | 11452.42 | 21414.35 | 33419.87 | 115169.5 | 868 |
| 10 | 7 | A2 | 1486.30 | 1533.95 | 11942.13 | 13568.87 | 22456.49 | 148629.9 | 673 |
| 10 | 14 | A2 | 1987.69 | 1980.42 | 12904.20 | 15819.28 | 28163.10 | 198769.5 | 503 |
| 100 | 3 | A2 | 8773.64 | 7770.11 | 30731.47 | 49070.41 | 52166.66 | 87736.4 | 114 |
| 100 | 7 | A2 | 9809.40 | 6692.86 | 35320.63 | 60413.90 | 60882.94 | 98094.0 | 102 |
| 100 | 14 | A2 | 12084.81 | 7372.80 | 48488.12 | 87290.81 | 90046.46 | 120848.1 | 83 |
| 100 | 7 | A2C2 | 9141.60 | 6066.18 | 32593.67 | 61311.81 | 62521.34 | 91416.0 | 109 |
| 100 | 7 | A3 | 8924.95 | 6078.46 | 29588.19 | 62711.14 | 66256.90 | 89249.5 | 112 |

## Search vs search + valuation grid of the first 10 results (7 nights, A2)

| hotels | search mean µs | search + page mean µs | page cost µs | search + page p99 µs |
|---:|---:|---:|---:|---:|
| 100 | 9860.98 | 10449.92 | 588.94 | 37967.63 |

## Allocation (`-prof gc`)

`HarnessBaseline.consumeCpu` allocates nothing and lasts a few hundred µs: its B/op is JMH's own
per-iteration allocation spread over few slow operations, the floor any benchmark this slow reports.
If B/op divided by µs/op is the same for the baseline and the search, the search itself allocates nothing.

| benchmark | hotels | nights | occupancy | mean µs | gc.alloc.rate.norm (B/op) | B/op per µs | gc.count |
|:--|---:|---:|:--|---:|---:|---:|---:|
| consumeCpu | - | - | - | 11901.8 | 31.6749 | 0.00266 | 0 |
| search | 100 | 7 | A2 | 9440.1 | 25.1574 | 0.00266 | 0 |
| searchAndShowPage | 100 | 7 | A2 | 9789.0 | 26.0247 | 0.00266 | 0 |

## Scaling with threads (7 nights, A2), Throughput

Same engine; `readWriteLock` and `synchronized` wrap the search in a lock for contrast.
10 hotels = short searches (lock cost visible); 1000 hotels = long searches (lock cost amortised).

| discipline | hotels | threads | total searches/s | per thread | efficiency vs 1 thread |
|:--|---:|---:|---:|---:|---:|
| lockFree | 10 | 1 | 767 | 767 | 100 % |
| readWriteLock | 10 | 1 | 763 | 763 | 100 % |
| synchronized | 10 | 1 | 767 | 767 | 100 % |

Threads measured: [1]. Keep them within the physical (performance) cores of the machine.

