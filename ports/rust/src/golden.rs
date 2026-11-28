//! Golden data of ports/README.md: the catalog as binary snapshots, the requests and the expected
//! results (GoldenExport.java). Not on the hot path.

use std::fmt::Write as _;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};
use std::sync::Arc;

use crate::catalog::Catalog;
use crate::codec;
use crate::request::SearchRequest;
use crate::result::SearchResult;

/// `ports/golden`, or `$ZCBE_GOLDEN`.
pub fn dir() -> PathBuf {
    std::env::var_os("ZCBE_GOLDEN")
        .map(PathBuf::from)
        .unwrap_or_else(|| Path::new(env!("CARGO_MANIFEST_DIR")).join("../golden"))
}

fn invalid(msg: String) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, msg)
}

/// Loads `catalog/index.csv` and every snapshot, in catalog order.
pub fn load_catalog(golden: &Path) -> io::Result<Catalog> {
    let dir = golden.join("catalog");
    let index = fs::read_to_string(dir.join("index.csv"))?;
    let mut hotels = Vec::new();
    for (n, line) in index.lines().skip(1).enumerate() {
        let f: Vec<&str> = line.split(',').collect();
        if f.len() != 4 || f[0].parse::<usize>().ok() != Some(n) {
            return Err(invalid(format!("index.csv line {}: {line}", n + 2)));
        }
        let bytes = fs::read(dir.join(f[3]))?;
        let decoded = codec::decode(&bytes).map_err(|e| invalid(format!("{}: {e}", f[3])))?;
        let h = decoded.snapshot;
        if h.hotel_id.to_string() != f[1] || h.destination_id.to_string() != f[2] {
            return Err(invalid(format!("{}: id/destination differ from index.csv", f[3])));
        }
        hotels.push(Arc::new(h));
    }
    Ok(Catalog::new(hotels))
}

/// `requests.csv`: id,destination,checkIn,nights,bookingDay,adults,childAges(;),rooms,channel,market
pub fn load_requests(golden: &Path) -> io::Result<Vec<SearchRequest>> {
    let text = fs::read_to_string(golden.join("requests.csv"))?;
    let mut out = Vec::new();
    for line in text.lines().skip(1) {
        let f: Vec<&str> = line.split(',').collect();
        let num = |i: usize| f[i].parse::<i32>().map_err(|_| invalid(format!("requests.csv: {line}")));
        let mut req = SearchRequest::default();
        req.set(num(1)?, num(2)?, num(3)?, num(4)?, num(5)?).map_err(|e| invalid(format!("{e:?}: {line}")))?;
        for age in f[6].split(';').filter(|a| !a.is_empty()) {
            req.add_child(age.parse().map_err(|_| invalid(line.to_string()))?).map_err(|e| invalid(format!("{e:?}")))?;
        }
        req.set_rooms(num(7)?).map_err(|e| invalid(format!("{e:?}")))?;
        req.set_channel(num(8)?, num(9)?).map_err(|e| invalid(format!("{e:?}")))?;
        out.push(req);
    }
    Ok(out)
}

/// Appends the result lines of one request in the format of `expected.csv`.
pub fn format_result(request_id: usize, r: &SearchResult, out: &mut String) {
    for i in 0..r.size() {
        writeln!(out, "{},{},{},{},{},{},{},{},{},{},{}", request_id, r.hotel_id[i], r.plan[i], r.room[i], r.board[i],
                 r.offers[i], r.net_cents[i], r.selling_cents[i], r.tax_cents[i], r.on_request(i) as u8,
                 r.refundable(i) as u8).unwrap();
    }
}

/// Same fields as `requests.csv`, for comparing generated requests.
pub fn format_request(id: usize, q: &SearchRequest) -> String {
    let ages: Vec<String> = q.children().iter().map(i32::to_string).collect();
    format!("{},{},{},{},{},{},{},{},{},{}", id, q.destination_id, q.check_in, q.nights, q.booking_day, q.adults,
            ages.join(";"), q.rooms, q.channel, q.market)
}
