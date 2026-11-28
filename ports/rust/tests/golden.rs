//! Golden test (ports/README.md): load the catalog, run every request (900 RequestMix requests
//! plus the hand-built edge cases), diff against expected.csv line by line. Run with `cargo test --release`.

use std::fs;

use zcbe::golden;
use zcbe::mix::{self, Occupancy};
use zcbe::{search, SearchResult};

#[test]
fn every_request_matches_java() {
    let dir = golden::dir();
    assert!(dir.join("expected.csv").exists(), "no golden data in {}: see ports/README.md", dir.display());
    let catalog = golden::load_catalog(&dir).expect("catalog");
    let mut requests = golden::load_requests(&dir).expect("requests");
    let expected = fs::read_to_string(dir.join("expected.csv")).unwrap();

    // expected lines grouped by request id
    let mut per_request: Vec<String> = vec![String::new(); requests.len()];
    for line in expected.lines().skip(1) {
        let id: usize = line[..line.find(',').unwrap()].parse().unwrap();
        per_request[id].push_str(line);
        per_request[id].push('\n');
    }

    let mut result = SearchResult::new(catalog.max_hotels_per_destination());
    let mut actual = String::new();
    let mut equal = 0;
    let mut first_diffs = Vec::new();
    for (id, req) in requests.iter_mut().enumerate() {
        search(&catalog, req, &mut result);
        actual.clear();
        golden::format_result(id, &result, &mut actual);
        if actual == per_request[id] {
            equal += 1;
        } else if first_diffs.len() < 5 {
            let a: Vec<&str> = actual.lines().collect();
            let e: Vec<&str> = per_request[id].lines().collect();
            let line = a.iter().zip(&e).find(|(x, y)| x != y).map(|(x, y)| format!("got {x}\n  want {y}"))
                .unwrap_or_else(|| format!("got {} lines, want {}", a.len(), e.len()));
            first_diffs.push(format!("request {id}: {line}"));
        }
    }
    println!("golden: {equal}/{} requests equal", requests.len());
    assert!(first_diffs.is_empty(), "{equal}/{} equal; first differences:\n{}", requests.len(), first_diffs.join("\n"));
}

#[test]
fn request_mix_matches_java() {
    let dir = golden::dir();
    let csv = fs::read_to_string(dir.join("requests.csv")).expect("requests.csv");
    let expected: Vec<&str> = csv.lines().skip(1).collect();
    let mut id = 0;
    for destination in 0..3 {
        for nights in [1, 3, 7, 14] {
            for occupancy in Occupancy::ALL {
                for req in mix::generate(destination, nights, occupancy, 25) {
                    assert_eq!(golden::format_request(id, &req), expected[id]);
                    id += 1;
                }
            }
        }
    }
    // the hand-built edge cases follow, in destinations of their own (ports/README.md)
    for line in &expected[id..] {
        let destination: i32 = line.split(',').nth(1).unwrap().parse().unwrap();
        assert!(destination >= 3, "not a RequestMix request but in a synthetic destination: {line}");
    }
    println!("{id} RequestMix requests equal, {} edge cases", expected.len() - id);
}
