//! Latency benchmark mirroring engine-bench `SearchBenchmark.search` (JMH SampleTime):
//! one operation = one search over a whole destination, cycling over 4096 requests of the
//! RequestMix (same generator and seeds as Java), one thread, warm-up 5 x 1 s, measurement 5 x 2 s,
//! every operation timed.
//!
//! ```text
//! cargo run --release --bin bench [-- --hotels 10,100,1000 --nights 7 --occupancy A2 --warmup 5 --iterations 5]
//! ```

use std::hint::black_box;
use std::time::{Duration, Instant};

use zcbe::mix::{self, Occupancy};
use zcbe::{golden, search, SearchResult};

const REQUESTS: usize = 4096;

fn arg<'a>(args: &'a [String], name: &str, default: &'a str) -> &'a str {
    args.iter().position(|a| a == name).and_then(|i| args.get(i + 1)).map(String::as_str).unwrap_or(default)
}

fn uptime() -> String {
    std::process::Command::new("uptime").output().map(|o| String::from_utf8_lossy(&o.stdout).trim().to_string())
        .unwrap_or_default()
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let sizes: Vec<usize> = arg(&args, "--hotels", "10,100,1000").split(',').map(|s| s.parse().unwrap()).collect();
    let nights: Vec<i32> = arg(&args, "--nights", "7").split(',').map(|s| s.parse().unwrap()).collect();
    let occupancies: Vec<Occupancy> = arg(&args, "--occupancy", "A2").split(',')
        .map(|s| match s { "A2" => Occupancy::A2, "A2C2" => Occupancy::A2C2, "A3" => Occupancy::A3, _ => panic!("occupancy {s}") })
        .collect();
    let warmup: u32 = arg(&args, "--warmup", "5").parse().unwrap();
    let iterations: u32 = arg(&args, "--iterations", "5").parse().unwrap();

    let dir = golden::dir();
    let t0 = Instant::now();
    let catalog = golden::load_catalog(&dir).expect("golden catalog (see ports/README.md)");
    println!("catalog: {} hotels decoded in {} ms", catalog.size(), t0.elapsed().as_millis());
    println!("target: {} {}, RUSTFLAGS at build: {:?}", std::env::consts::ARCH, std::env::consts::OS,
             option_env!("ZCBE_BUILD_RUSTFLAGS").unwrap_or(""));
    println!("load before: {}", uptime());

    // timer overhead (two Instant::now per op)
    let mut overhead = Duration::ZERO;
    for _ in 0..1_000_000 {
        let a = Instant::now();
        overhead += black_box(Instant::now()) - a;
    }
    println!("timer overhead: {:.1} ns per sample (included in the figures below)\n", overhead.as_nanos() as f64 / 1e6);

    println!("| destination × nights × occupancy | mean µs | p50 µs | p99 µs | p99.9 µs | searches/s | ns/hotel | samples |");
    println!("|---|---:|---:|---:|---:|---:|---:|---:|");
    let mut result = SearchResult::new(catalog.max_hotels_per_destination());
    let mut samples: Vec<u32> = Vec::with_capacity(40_000_000);
    for &size in &sizes {
        let destination = (0..catalog.destinations() as i32).find(|&d| catalog.hotels_in(d) == size)
            .unwrap_or_else(|| panic!("no destination with {size} hotels"));
        for &n in &nights {
            for &occupancy in &occupancies {
                let mut requests = mix::generate(destination, n, occupancy, REQUESTS);
                let mut next = 0usize;
                let mut checksum = 0i64;
                let mut run = |seconds: f64, samples: Option<&mut Vec<u32>>| {
                    let end = Instant::now() + Duration::from_secs_f64(seconds);
                    let mut samples = samples;
                    loop {
                        let req = &mut requests[next & (REQUESTS - 1)];
                        next += 1;
                        let a = Instant::now();
                        let found = search(&catalog, req, &mut result);
                        let b = Instant::now();
                        let mut c = found as i64;
                        for i in 0..found {
                            c += result.total_cents(i);
                        }
                        checksum = checksum.wrapping_add(black_box(c));
                        if let Some(s) = samples.as_deref_mut() {
                            if s.len() < s.capacity() {
                                s.push((b - a).as_nanos() as u32);
                            }
                        }
                        if b >= end {
                            break;
                        }
                    }
                };
                for _ in 0..warmup {
                    run(1.0, None);
                }
                samples.clear();
                for _ in 0..iterations {
                    run(2.0, Some(&mut samples));
                }
                black_box(checksum);
                let total: u64 = samples.iter().map(|&s| s as u64).sum();
                let mean = total as f64 / samples.len() as f64;
                samples.sort_unstable();
                let q = |p: f64| samples[((samples.len() as f64 * p) as usize).min(samples.len() - 1)] as f64 / 1e3;
                println!("| {size} × {n} × {occupancy:?} | {:.2} | {:.2} | {:.2} | {:.2} | {:.0} | {:.0} | {} |",
                         mean / 1e3, q(0.5), q(0.99), q(0.999), 1e9 / mean, mean / size as f64, samples.len());
            }
        }
    }
    println!("\nload after: {}", uptime());
}
