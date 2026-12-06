//! `GET /v2/hotel/available` of search-node (SearchNode.java): query parsing and the JSON page
//! (cheapest first, `limit`/`offset`, every hotel evaluated). Shared by the HTTP node and the
//! WebAssembly build, so both answer the same.
//!
//! Differences with the Java node: descriptive data that is not in the snapshots (hotel names,
//! stars, plan names) is replaced by generic labels; `/v2/hotel/valuation` is not ported.

use std::io::Write as _;

use crate::catalog::Catalog;
use crate::limits::MAX_NIGHTS;
use crate::request::SearchRequest;
use crate::result::SearchResult;

pub const ROOM_NAMES: [(&str, &str); 8] = [
    ("SGL", "Single"), ("DBL", "Double"), ("DBS", "Superior double"), ("TPL", "Triple"),
    ("FAM", "Family"), ("JSU", "Junior suite"), ("SUI", "Suite"), ("QUA", "Quadruple"),
];
pub const BOARD_NAMES: [(&str, &str); 4] = [
    ("SA", "Room only"), ("AD", "Bed and breakfast"), ("MP", "Half board"), ("PC", "Full board"),
];

/// An API error: HTTP status and message.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ApiError {
    pub status: u16,
    pub message: String,
}

fn bad(message: impl Into<String>) -> ApiError {
    ApiError { status: 400, message: message.into() }
}

/// Parsed query string (borrowing the raw query; values percent-decoded on demand).
pub struct Query<'a> {
    pairs: Vec<(&'a str, &'a str)>,
}

impl<'a> Query<'a> {
    pub fn parse(raw: &'a str) -> Query<'a> {
        let pairs = raw.split('&').filter_map(|kv| kv.split_once('=')).filter(|(k, _)| !k.is_empty()).take(32).collect();
        Query { pairs }
    }

    pub fn get(&self, name: &str) -> Option<String> {
        self.pairs.iter().find(|(k, _)| *k == name).map(|(_, v)| percent_decode(v)).filter(|v| !v.is_empty())
    }

    fn require(&self, name: &str) -> Result<String, ApiError> {
        self.get(name).ok_or_else(|| bad(format!("{name} required")))
    }

    pub fn int(&self, name: &str) -> Result<i32, ApiError> {
        self.require(name)?.parse().map_err(|_| bad("bad request"))
    }

    pub fn int_or(&self, name: &str, default: i32) -> Result<i32, ApiError> {
        if self.get(name).is_some() { self.int(name) } else { Ok(default) }
    }

    /// ISO date yyyy-mm-dd as epoch day.
    pub fn date(&self, name: &str) -> Result<i32, ApiError> {
        let v = self.require(name)?;
        let b = v.as_bytes();
        if b.len() != 10 || b[4] != b'-' || b[7] != b'-' {
            return Err(bad(format!("{name} must be yyyy-mm-dd")));
        }
        let num = |s: &str| s.parse::<i32>().map_err(|_| bad("bad request"));
        let (y, m, d) = (num(&v[0..4])?, num(&v[5..7])?, num(&v[8..10])?);
        if !(1..=12).contains(&m) || !(1..=31).contains(&d) {
            return Err(bad(format!("{name} is not a valid date")));
        }
        Ok(epoch_day(y, m, d))
    }
}

fn percent_decode(v: &str) -> String {
    let b = v.as_bytes();
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        match b[i] {
            b'+' => out.push(b' '),
            b'%' if i + 2 < b.len() => {
                let hex = |c: u8| (c as char).to_digit(16);
                match (hex(b[i + 1]), hex(b[i + 2])) {
                    (Some(hi), Some(lo)) => {
                        out.push((hi * 16 + lo) as u8);
                        i += 2;
                    }
                    _ => out.push(b'%'),
                }
            }
            c => out.push(c),
        }
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

/// Days since 1970-01-01 (H. Hinnant's days_from_civil), as Query.epochDay.
pub fn epoch_day(y: i32, m: i32, d: i32) -> i32 {
    let y = if m <= 2 { y - 1 } else { y };
    let era = if y >= 0 { y } else { y - 399 } / 400;
    let yoe = y - era * 400;
    let doy = (153 * (m + if m > 2 { -3 } else { 9 }) + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146_097 + doe - 719_468
}

/// Civil date of an epoch day (inverse of [`epoch_day`]).
pub fn civil(z: i32) -> (i32, i32, i32) {
    let z = z + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    (yoe + era * 400 + if m <= 2 { 1 } else { 0 }, m, d)
}

/// Page parameters of an availability query.
#[derive(Debug, Clone, Copy)]
pub struct Page {
    pub limit: usize,
    pub offset: usize,
}

/// Fills `req` from `destination, checkin, checkout, occupancy=adults[-age]*, rooms, channel,
/// market, bookingDate` (default `today`) and the optional model-v3 fields `extraRooms, bookingMinute,
/// client, clientGroup, agentType, saleScope, promo, loyalty, extras`; returns the page (`limit`
/// 1..1000, default 50).
pub fn parse_available(q: &Query<'_>, today: i32, req: &mut SearchRequest) -> Result<Page, ApiError> {
    let destination = q.int("destination")?;
    let check_in = q.date("checkin")?;
    let check_out = q.date("checkout")?;
    let booking_day = if q.get("bookingDate").is_some() { q.date("bookingDate")? } else { today };
    let nights = check_out - check_in;
    if nights < 1 || nights > MAX_NIGHTS as i32 {
        return Err(bad(format!("checkout must be 1..{MAX_NIGHTS} nights after checkin")));
    }
    let occupancy = q.require("occupancy")?;
    let mut parts = occupancy.split('-').map(|p| {
        if p.is_empty() || !p.bytes().all(|c| c.is_ascii_digit()) {
            Err(bad("occupancy must be adults[-childAge]*"))
        } else {
            p.parse::<i32>().map_err(|_| bad("occupancy must be adults[-childAge]*"))
        }
    });
    let adults = parts.next().unwrap()?;
    req.set(destination, check_in, nights, booking_day, adults).map_err(|_| bad("bad request"))?;
    for age in parts {
        req.add_child(age?).map_err(|_| bad("bad request"))?;
    }
    // model v3 (optional): mixed rooms "adults/age.age;adults/" after the first room, else `rooms`
    // identical rooms; buyer, promo code index, loyalty tier, extras "code:qty;...", booking minute
    match q.get("extraRooms") {
        Some(extra_rooms) => {
            let mut ages = Vec::new();
            for room in extra_rooms.split(';') {
                let (adults, children) = room.split_once('/').ok_or_else(|| bad("extraRooms must be adults/age.age;..."))?;
                ages.clear();
                for age in children.split('.').filter(|a| !a.is_empty()) {
                    ages.push(age.parse().map_err(|_| bad("bad request"))?);
                }
                req.room(adults.parse().map_err(|_| bad("bad request"))?, &ages).map_err(|_| bad("bad request"))?;
            }
        }
        None => {
            req.set_rooms(q.int_or("rooms", 1)?).map_err(|_| bad("bad request"))?;
        }
    }
    req.set_channel(q.int_or("channel", 0)?, q.int_or("market", 0)?).map_err(|_| bad("bad request"))?;
    if q.get("bookingMinute").is_some() {
        req.booking_time(q.int("bookingMinute")?);
    }
    req.buyer(q.int_or("client", 0)?, q.int_or("clientGroup", 0)?, q.int_or("agentType", 0)?, q.int_or("saleScope", 0)?)
        .map_err(|_| bad("bad request"))?;
    req.set_promo(q.int_or("promo", 0)?).map_err(|_| bad("bad request"))?;
    req.set_loyalty(q.int_or("loyalty", 0)?).map_err(|_| bad("bad request"))?;
    if let Some(extras) = q.get("extras") {
        for extra in extras.split(';').filter(|e| !e.is_empty()) {
            let (code, qty) = extra.split_once(':').ok_or_else(|| bad("extras must be code:quantity;..."))?;
            let num = |v: &str| v.parse::<i32>().map_err(|_| bad("bad request"));
            req.extra(num(code)?, num(qty)?).map_err(|_| bad("bad request"))?;
        }
    }
    let limit = q.int_or("limit", 50)?.clamp(1, 1000) as usize;
    let offset = q.int_or("offset", 0)?.max(0) as usize;
    Ok(Page { limit, offset })
}

// ------------------------------------------------------------------ JSON

fn money(out: &mut Vec<u8>, field: &str, cents: i64) {
    let sign = if cents < 0 { "-" } else { "" };
    let c = cents.unsigned_abs();
    write!(out, "\"{field}\":{{\"cents\":{cents},\"amount\":{sign}{}.{:02},\"currency\":\"EUR\"}}", c / 100, c % 100).unwrap();
}

fn rate_id(out: &mut Vec<u8>, hotel_id: i32, p: u8, r: u8, b: u8, q: &SearchRequest) {
    write!(out, "\"h{hotel_id}.p{p}.r{r}.b{b}.{}.{}.{}.{}.{}.{}.{}", q.check_in, q.nights, q.booking_day, q.rooms, q.channel,
           q.market, q.adults).unwrap();
    for a in q.children() {
        write!(out, ".{a}").unwrap();
    }
    out.push(b'"');
}

/// Writes the JSON page of a search: hotels sorted by total (selling + tax), ties by position.
/// `order` is caller-owned scratch of the result's capacity.
pub fn render_available(cat: &Catalog, q: &SearchRequest, r: &SearchResult, page: Page, compute_nanos: u64,
                        order: &mut Vec<u64>, out: &mut Vec<u8>) {
    let found = r.size();
    order.clear();
    let (mut min, mut max) = (i64::MAX, i64::MIN);
    for i in 0..found {
        let total = r.total_cents(i);
        min = min.min(total);
        max = max.max(total);
        order.push(((total as u64) << 20) | i as u64); // sort by total, then by position
    }
    order.sort_unstable();
    let to = found.min(page.offset.saturating_add(page.limit));
    out.extend_from_slice(b"{\"hotels\":[");
    for (n, &key) in order.iter().enumerate().take(to).skip(page.offset) {
        let i = (key & 0xF_FFFF) as usize;
        let hi = r.hotel_index[i];
        let h = &cat.hotels[hi as usize];
        let (plan, room, board) = (r.plan[i], r.room[i], r.board[i]);
        if n > page.offset {
            out.push(b',');
        }
        let (room_id, room_name) = ROOM_NAMES[room as usize % ROOM_NAMES.len()];
        let (board_id, board_name) = BOARD_NAMES[board as usize % BOARD_NAMES.len()];
        write!(out, "{{\"hotelId\":{},\"hotelName\":\"Hotel {}\",\"bestDeal\":{{\"rateId\":", r.hotel_id[i], r.hotel_id[i]).unwrap();
        rate_id(out, r.hotel_id[i], plan, room, board, q); // the hotel id, as the Java node does
        write!(out, ",\"planId\":{plan},\"planName\":\"Plan {plan}\",\"roomId\":\"{room_id}\",\"roomName\":\"{room_name}\",\
                     \"boardId\":\"{board_id}\",\"boardName\":\"{board_name}\",").unwrap();
        money(out, "net", r.net_cents[i]);
        out.push(b',');
        money(out, "selling", r.selling_cents[i]);
        out.push(b',');
        money(out, "tax", r.tax_cents[i]);
        out.push(b',');
        money(out, "total", r.total_cents(i));
        write!(out, ",\"refundable\":{},\"onRequest\":{},\"offers\":[", r.refundable(i), r.on_request(i)).unwrap();
        let mut m = r.offers[i] as u64;
        let mut first = true;
        while m != 0 {
            let o = m.trailing_zeros() as usize;
            m &= m - 1;
            if !first {
                out.push(b',');
            }
            first = false;
            write!(out, "{{\"type\":\"{}\",\"effect\":\"{}\",\"value\":{}}}", h.offer_type(o), h.offer_effect(o), h.off_value[o]).unwrap();
        }
        out.extend_from_slice(b"]}}");
    }
    out.push(b']');
    if found > 0 {
        out.push(b',');
        money(out, "minPrice", min);
        out.push(b',');
        money(out, "maxPrice", max);
    }
    write!(out, ",\"meta\":{{\"hotelsEvaluated\":{},\"hotelsAvailable\":{found},\"offset\":{},\"returned\":{},\"computeNanos\":{compute_nanos}}}}}",
           cat.hotels_in(q.destination_id), page.offset, to.saturating_sub(page.offset)).unwrap();
}

pub fn render_error(e: &ApiError, out: &mut Vec<u8>) {
    out.extend_from_slice(b"{\"error\":\"");
    for c in e.message.chars() {
        match c {
            '"' | '\\' => {
                out.push(b'\\');
                out.push(c as u8);
            }
            c if c.is_ascii() && !c.is_ascii_control() => out.push(c as u8),
            _ => out.push(b'?'),
        }
    }
    out.extend_from_slice(b"\"}");
}

/// `GET /v2/destinations`.
pub fn render_destinations(cat: &Catalog, out: &mut Vec<u8>) {
    out.extend_from_slice(b"{\"destinations\":[");
    for d in 0..cat.destinations() {
        if d > 0 {
            out.push(b',');
        }
        write!(out, "{{\"id\":{d},\"name\":\"Destination {d}\",\"hotels\":{}}}", cat.hotels_in(d as i32)).unwrap();
    }
    out.push(b']');
    if let Some(h) = cat.hotels.first() {
        let (y0, m0, d0) = civil(h.first_day);
        let (y1, m1, d1) = civil(h.first_day + h.days - 1);
        write!(out, ",\"firstDate\":\"{y0:04}-{m0:02}-{d0:02}\",\"lastDate\":\"{y1:04}-{m1:02}-{d1:02}\"").unwrap();
    }
    out.push(b'}');
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dates_round_trip() {
        assert_eq!(epoch_day(2027, 1, 1), 20_819);
        for z in [-800_000, -1, 0, 20_819, 60_000] {
            let (y, m, d) = civil(z);
            assert_eq!(epoch_day(y, m, d), z);
        }
    }

    #[test]
    fn percent_decoding() {
        assert_eq!(percent_decode("2-5%2D9"), "2-5-9");
        assert_eq!(percent_decode("a+b%"), "a b%");
        assert_eq!(percent_decode("%zz"), "%zz");
    }

    #[test]
    fn parses_like_java() {
        let q = Query::parse("destination=1&checkin=2027-03-01&checkout=2027-03-08&occupancy=2-5-9&bookingDate=2027-02-01&limit=5");
        let mut req = SearchRequest::default();
        let page = parse_available(&q, 0, &mut req).unwrap();
        assert_eq!((req.nights, req.adults, req.children(), page.limit, page.offset), (7, 2, &[5, 9][..], 5, 0));
        let q = Query::parse("destination=1&checkin=2027-03-01&checkout=2027-03-01&occupancy=2");
        assert_eq!(parse_available(&q, 0, &mut req).unwrap_err().status, 400);
    }
}
