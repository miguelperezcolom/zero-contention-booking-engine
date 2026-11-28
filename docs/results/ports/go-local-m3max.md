# Go search benchmark

```
go1.23.5, darwin/arm64, GOMAXPROCS=1
uptime: 20:03  up 24 days, 16:07, 1 user, load averages: 5.48 5.02 4.61
catalog: 1110 hotels loaded in 239 ms, heap 72 MB
```

warm-up 5s, 2 rounds x 10s measurement, every search timed

| hotels | nights | occupancy | mean µs | p50 µs | p99 µs | p99.9 µs | ns / hotel | searches/s | allocs/search |
|---:|---:|:--|---:|---:|---:|---:|---:|---:|---:|
| 10 | 7 | A2 | 3.76 | 4.12 | 6.38 | 15.50 | 376.4 | 263,123 | 0.000 |
| 100 | 7 | A2 | 36.42 | 35.71 | 74.12 | 113.25 | 364.2 | 27,421 | 0.000 |
| 1000 | 7 | A2 | 961.60 | 903.08 | 2039.04 | 4130.33 | 961.6 | 1,040 | 0.000 |

uptime after: 20:04  up 24 days, 16:08, 1 user, load averages: 8.19 5.99 5.01
