# Phase 3 benchmarks (article-local-m3max-v2opt)

Run at 2026-11-29T09:54:39.254222

```
CPU      : Apple M3 Max (14 logical cores)
RAM      : 36 GiB
OS       : Mac OS X 15.6.1 aarch64
JVM      : OpenJDK 64-Bit Server VM 26.0.2+10-FR (Amazon.com Inc.)
GC       : G1 Young Generation, G1 Concurrent GC, G1 Old Generation
Flags    : -Dzcbe.label=local-m3max-v2opt
Max heap : 9216 MiB
```

Forked JVM flags: `-Xms4g -Xmx4g -XX:+AlwaysPreTouch` (default GC)  
Profile full: 2 forks, warm-up 5 x 1 s, measurement 5 x 2 s.

## Scaling with threads (7 nights, A2), Throughput

Same engine; `readWriteLock` and `synchronized` wrap the search in a lock for contrast.
10 hotels = short searches (lock cost visible); 1000 hotels = long searches (lock cost amortised).

| discipline | hotels | threads | total searches/s | per thread | efficiency vs 1 thread |
|:--|---:|---:|---:|---:|---:|
| lockFree | 10 | 1 | 298,411 | 298,411 | 100 % |
| lockFree | 10 | 2 | 598,855 | 299,428 | 100 % |
| lockFree | 10 | 4 | 1,207,074 | 301,769 | 101 % |
| lockFree | 10 | 8 | 2,059,339 | 257,417 | 86 % |
| lockFree | 10 | 10 | 2,542,280 | 254,228 | 85 % |
| lockFree | 1000 | 1 | 1,722 | 1,722 | 100 % |
| lockFree | 1000 | 2 | 3,595 | 1,798 | 104 % |
| lockFree | 1000 | 4 | 6,617 | 1,654 | 96 % |
| lockFree | 1000 | 8 | 14,058 | 1,757 | 102 % |
| lockFree | 1000 | 10 | 14,670 | 1,467 | 85 % |
| readWriteLock | 10 | 1 | 298,575 | 298,575 | 100 % |
| readWriteLock | 10 | 2 | 583,618 | 291,809 | 98 % |
| readWriteLock | 10 | 4 | 1,163,361 | 290,840 | 97 % |
| readWriteLock | 10 | 8 | 1,844,608 | 230,576 | 77 % |
| readWriteLock | 10 | 10 | 2,313,919 | 231,392 | 77 % |
| readWriteLock | 1000 | 1 | 1,790 | 1,790 | 100 % |
| readWriteLock | 1000 | 2 | 3,648 | 1,824 | 102 % |
| readWriteLock | 1000 | 4 | 6,379 | 1,595 | 89 % |
| readWriteLock | 1000 | 8 | 14,241 | 1,780 | 99 % |
| readWriteLock | 1000 | 10 | 15,341 | 1,534 | 86 % |
| synchronized | 10 | 1 | 302,805 | 302,805 | 100 % |
| synchronized | 10 | 2 | 226,305 | 113,153 | 37 % |
| synchronized | 10 | 4 | 221,996 | 55,499 | 18 % |
| synchronized | 10 | 8 | 221,862 | 27,733 | 9 % |
| synchronized | 10 | 10 | 222,149 | 22,215 | 7 % |
| synchronized | 1000 | 1 | 1,782 | 1,782 | 100 % |
| synchronized | 1000 | 2 | 1,641 | 820 | 46 % |
| synchronized | 1000 | 4 | 1,926 | 481 | 27 % |
| synchronized | 1000 | 8 | 5,181 | 648 | 36 % |
| synchronized | 1000 | 10 | 3,719 | 372 | 21 % |

Threads measured: [1, 2, 4, 8, 10]. Keep them within the physical (performance) cores of the machine.

