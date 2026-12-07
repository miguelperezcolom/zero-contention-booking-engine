//! For validate-parity.py: decodes each snapshot file given and prints one line per file:
//! `ok`, `corrupt <check>`, `other` (any other decode error) or `panic`. An accepted snapshot is
//! also searched (up to 40 golden requests of its destination, with the hotel's destination id):
//! a panic there prints `panic search`. Java's CorruptSnapshotsTest does the same.

use std::panic::{self, AssertUnwindSafe};
use std::sync::Arc;

use zcbe::codec::{self, DecodeError};
use zcbe::{golden, search, Catalog, SearchResult};

fn main() {
    panic::set_hook(Box::new(|_| {}));
    let mut requests = golden::load_requests(&golden::dir()).expect("golden requests");
    for path in std::env::args().skip(1) {
        let bytes = std::fs::read(&path).expect("readable file");
        let line = match panic::catch_unwind(|| codec::decode(&bytes)) {
            Ok(Ok(d)) => {
                let hotel = Arc::new(d.snapshot);
                let searched = panic::catch_unwind(AssertUnwindSafe(|| {
                    let destination = hotel.destination_id;
                    let catalog = Catalog::new(vec![hotel.clone()]);
                    let mut result = SearchResult::new(1);
                    for req in requests.iter_mut().filter(|r| r.destination_id % 5 == destination % 5).take(40) {
                        let original = req.destination_id;
                        req.destination_id = destination;
                        search(&catalog, req, &mut result);
                        req.destination_id = original;
                    }
                }));
                if searched.is_ok() { "ok".to_string() } else { "panic search".to_string() }
            }
            Ok(Err(DecodeError::Corrupt(what))) => format!("corrupt {what}"),
            Ok(Err(_)) => "other".to_string(),
            Err(_) => "panic".to_string(),
        };
        println!("{line}");
    }
}
