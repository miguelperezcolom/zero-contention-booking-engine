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

/// `requests.csv`: id,destination,checkIn,nights,bookingDay,adults,childAges(;),rooms,channel,market,
/// bookingMinute,client,clientGroup,agentType,saleScope,promo,loyalty,extras(code:qty;),extraRooms(adults/age.age;)
pub fn load_requests(golden: &Path) -> io::Result<Vec<SearchRequest>> {
    let text = fs::read_to_string(golden.join("requests.csv"))?;
    let mut out = Vec::new();
    for line in text.lines().skip(1) {
        let f: Vec<&str> = line.split(',').collect();
        let bad = || invalid(format!("requests.csv: {line}"));
        if f.len() != 19 {
            return Err(bad());
        }
        let num = |i: usize| f[i].parse::<i32>().map_err(|_| bad());
        let parse = |v: &str| v.parse::<i32>().map_err(|_| bad());
        let err = |e: crate::request::RequestError| invalid(format!("{e:?}: {line}"));
        let mut req = SearchRequest::default();
        req.set(num(1)?, num(2)?, num(3)?, num(4)?, num(5)?).map_err(err)?;
        for age in f[6].split(';').filter(|a| !a.is_empty()) {
            req.add_child(parse(age)?).map_err(err)?;
        }
        if f[18].is_empty() {
            req.set_rooms(num(7)?).map_err(err)?;
        } else {
            let mut ages = Vec::new();
            for room in f[18].split(';') {
                let (adults, children) = room.split_once('/').ok_or_else(bad)?;
                ages.clear();
                for age in children.split('.').filter(|a| !a.is_empty()) {
                    ages.push(parse(age)?);
                }
                req.room(parse(adults)?, &ages).map_err(err)?;
            }
            if req.rooms != num(7)? {
                return Err(bad());
            }
        }
        req.set_channel(num(8)?, num(9)?).map_err(err)?;
        req.booking_time(num(10)?);
        req.buyer(num(11)?, num(12)?, num(13)?, num(14)?).map_err(err)?;
        req.set_promo(num(15)?).map_err(err)?;
        req.set_loyalty(num(16)?).map_err(err)?;
        for extra in f[17].split(';').filter(|e| !e.is_empty()) {
            let (code, qty) = extra.split_once(':').ok_or_else(bad)?;
            req.extra(parse(code)?, parse(qty)?).map_err(err)?;
        }
        if req.booking_day != num(4)? {
            return Err(bad());
        }
        out.push(req);
    }
    Ok(out)
}

/// Appends the result lines of one request in the format of `expected.csv`.
pub fn format_result(request_id: usize, r: &SearchResult, out: &mut String) {
    for i in 0..r.size() {
        write!(out, "{},{},{},{},{},{},{},{},{},{},{},{},{},{},", request_id, r.hotel_id[i], r.plan[i], r.room[i],
               r.board[i], r.offers[i], r.net_cents[i], r.selling_cents[i], r.tax_cents[i], r.on_request(i) as u8,
               r.refundable(i) as u8, r.line[i], r.priced_room[i], r.priced_board[i]).unwrap();
        for k in 0..r.mixed_rooms(i) {
            write!(out, "{}{}/{}/{}/{}", if k == 0 { "" } else { ";" }, r.room_of(i, k), r.priced_room_of(i, k),
                   r.board_of(i, k), r.line_of(i, k)).unwrap();
        }
        out.push('\n');
    }
}

/// Same fields as `requests.csv`, for comparing generated requests.
pub fn format_request(id: usize, q: &SearchRequest) -> String {
    let join = |v: &[i32], sep: &str| v.iter().map(i32::to_string).collect::<Vec<_>>().join(sep);
    let extras: Vec<String> = (0..q.extra_count).map(|i| format!("{}:{}", q.extra_codes[i], q.extra_quantities[i])).collect();
    let rooms: Vec<String> = (1..=q.extra_room_count)
        .map(|k| format!("{}/{}", q.room_adults(k), join(q.room_children(k), "."))).collect();
    format!("{},{},{},{},{},{},{},{},{},{},{},{},{},{},{},{},{},{},{}", id, q.destination_id, q.check_in, q.nights,
            q.booking_day, q.adults, join(q.children(), ";"), q.rooms, q.channel, q.market, q.booking_minute, q.client,
            q.client_group, q.agent_type, q.sale_scope, q.promo, q.loyalty_tier, extras.join(";"), rooms.join(";"))
}
