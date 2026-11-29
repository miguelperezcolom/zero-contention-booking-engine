uptime before:  9:51  up 25 days,  5:55, 1 user, load averages: 3.94 4.61 9.71
   Compiling libc v0.2.191
   Compiling bytes v1.12.2
   Compiling itoa v1.0.19
   Compiling httparse v1.10.1
   Compiling pin-project-lite v0.2.18
   Compiling futures-core v0.3.34
   Compiling rustversion v1.0.23
   Compiling atomic-waker v1.1.2
   Compiling smallvec v1.16.6
   Compiling httpdate v1.0.3
   Compiling http v1.5.0
   Compiling http-body v1.1.0
   Compiling http-body-util v0.1.5
   Compiling arc-swap v1.9.5
   Compiling socket2 v0.6.5
   Compiling mio v1.2.5
   Compiling tokio v1.54.1
   Compiling hyper v1.13.0
   Compiling hyper-util v0.1.21
   Compiling zcbe v0.1.0 (/Users/mguel/IdeaProjects/zero-contention-booking-engine/ports/rust)
    Finished `release` profile [optimized + debuginfo] target(s) in 6.05s
rustc 1.100.1 (20ddd0171 2026-11-25) (Homebrew)
Apple M3 Max
catalog: 1110 hotels decoded in 32 ms
target: aarch64 macos, RUSTFLAGS at build: "-C target-cpu=native"
load before: 9:51  up 25 days,  5:55, 1 user, load averages: 3.72 4.54 9.62
timer overhead: 16.6 ns per sample (included in the figures below)

| destination × nights × occupancy | mean µs | p50 µs | p99 µs | p99.9 µs | searches/s | ns/hotel | samples |
|---|---:|---:|---:|---:|---:|---:|---:|
| 10 × 7 × A2 | 2.42 | 2.62 | 6.33 | 8.21 | 412990 | 242 | 4088811 |
| 100 × 7 × A2 | 24.33 | 24.38 | 43.75 | 55.54 | 41095 | 243 | 410403 |
| 1000 × 7 × A2 | 424.93 | 389.96 | 1059.04 | 1507.04 | 2353 | 425 | 23528 |

load after: 9:52  up 25 days,  5:56, 1 user, load averages: 3.74 4.47 9.33
uptime after:  9:52  up 25 days,  5:56, 1 user, load averages: 3.74 4.47 9.33
