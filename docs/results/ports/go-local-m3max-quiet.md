uptime before:  9:50  up 25 days,  5:54, 1 user, load averages: 4.28 4.68 10.19
# Go search benchmark

```
go1.23.5, darwin/arm64, GOMAXPROCS=1
uptime: 9:50  up 25 days,  5:54, 1 user, load averages: 4.28 4.68 10.19
catalog: 1110 hotels loaded in 258 ms, heap 72 MB
```

warm-up 5s, 2 rounds x 10s measurement, every search timed

| hotels | nights | occupancy | mean µs | p50 µs | p99 µs | p99.9 µs | ns / hotel | searches/s | allocs/search |
|---:|---:|:--|---:|---:|---:|---:|---:|---:|---:|
| 10 | 7 | A2 | 3.52 | 3.92 | 7.21 | 9.67 | 351.5 | 281,767 | 0.000 |
| 100 | 7 | A2 | 34.85 | 34.12 | 65.88 | 100.62 | 348.5 | 28,663 | 0.000 |
| 1000 | 7 | A2 | 574.66 | 537.38 | 1367.88 | 1882.04 | 574.7 | 1,740 | 0.000 |

uptime after: 9:51  up 25 days,  5:55, 1 user, load averages: 3.94 4.61 9.71
uptime after:  9:51  up 25 days,  5:55, 1 user, load averages: 3.94 4.61 9.71
