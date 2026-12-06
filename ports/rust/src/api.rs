//! The HTTP contract of search-node (SearchNode.java, Query.java, JsonWriter.java, StaticInfo.java):
//! query parsing and the JSON of `GET /v2/hotel/available` (cheapest first, `limit`/`offset`,
//! every hotel evaluated), `GET /v2/hotel/valuation` and `GET /v2/destinations`. Shared by the HTTP
//! node and the WebAssembly build, so both answer the same.
//!
//! Names: a catalog fed by events carries the labels the write side sends (hotel name, stars, plan
//! names, see [`Labels`]); hotels without labels get the placeholders of the Java node
//! (`Hotel <id>`, 0 stars, `Plan <p+1>`). Room, board and destination names are the synthetic ones
//! of engine-datagen, as in Java.

use std::io::Write as _;

use crate::catalog::{json_string, Catalog, Labels};
use crate::limits::MAX_NIGHTS;
use crate::request::SearchRequest;
use crate::result::SearchResult;
use crate::snapshot::{HotelSnapshot, OFFER_EFFECTS, OFFER_TYPES};
use crate::valuation::ValuationGrid;

pub const ROOM_NAMES: [(&str, &str); 8] = [
    ("SGL", "Single"), ("DBL", "Double"), ("DBS", "Superior double"), ("TPL", "Triple"),
    ("FAM", "Family"), ("JSU", "Junior suite"), ("SUI", "Suite"), ("QUA", "Quadruple"),
];
pub const BOARD_NAMES: [(&str, &str); 4] = [
    ("SA", "Room only"), ("AD", "Bed and breakfast"), ("MP", "Half board"), ("PC", "Full board"),
];
/// Cancellation tiers (DeadlineFrom, CancellationBasis).
const DEADLINES: [&str; 3] = ["ARRIVAL", "BOOKING", "ABSOLUTE"];
const BASES: [&str; 4] = ["NIGHTS", "PERCENT", "FLAT", "FULL"];

/// Destination names of engine-datagen (SyntheticNames.destinationName): profile BEACH, CITY, SKI
/// by `destination mod 3`, then the list again with a number.
pub fn destination_name(destination: usize) -> String {
    const BEACH: [&str; 5] = ["Bahía Lumen", "Cala Serena", "Puerto Arena", "Costa Brava Azul", "Isla Marea"];
    const CITY: [&str; 5] = ["Ciudad Alta", "Villa Mercado", "Puerta Norte", "Plaza Mayor Nueva", "Barrio Lumbre"];
    const SKI: [&str; 5] = ["Valle Blanco", "Pico Escarcha", "Collado Nevero", "Sierra Albor", "Cumbre Helada"];
    let names = match destination % 3 {
        0 => &BEACH,
        1 => &CITY,
        _ => &SKI,
    };
    let round = destination / 3;
    let base = names[round % names.len()];
    if round < names.len() { base.to_string() } else { format!("{base} {}", round / names.len() + 1) }
}

/// An API error: HTTP status and message.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ApiError {
    pub status: u16,
    pub message: String,
}

fn bad(message: impl Into<String>) -> ApiError {
    ApiError { status: 400, message: message.into() }
}

/// What Java answers for an unexpected RuntimeException (a NumberFormatException, an argument the
/// request refuses): `400 {"error":"bad request"}`.
fn bad_request<E>(_: E) -> ApiError {
    bad("bad request")
}

/// Parsed query string (borrowing the raw query; values percent-decoded on demand). As Query.java:
/// at most 32 parameters, only `name=value` pairs with a name, the first occurrence wins.
pub struct Query<'a> {
    pairs: Vec<(&'a str, &'a str)>,
}

impl<'a> Query<'a> {
    pub fn parse(raw: &'a str) -> Query<'a> {
        let pairs = raw.split('&').filter_map(|kv| kv.split_once('=')).filter(|(k, _)| !k.is_empty()).take(32).collect();
        Query { pairs }
    }

    /// The decoded value, also when empty (Java's `has` is true for `limit=`).
    pub fn get(&self, name: &str) -> Option<String> {
        self.pairs.iter().find(|(k, _)| *k == name).map(|(_, v)| percent_decode(v))
    }

    pub fn has(&self, name: &str) -> bool {
        self.pairs.iter().any(|(k, _)| *k == name)
    }

    /// The value, or `400 "<name> required"` if missing or empty.
    pub fn require(&self, name: &str) -> Result<String, ApiError> {
        self.get(name).filter(|v| !v.is_empty()).ok_or_else(|| bad(format!("{name} required")))
    }

    pub fn int(&self, name: &str) -> Result<i32, ApiError> {
        self.require(name)?.parse().map_err(|_| bad(format!("{name} must be an integer")))
    }

    /// `default` if the parameter is absent; an error if present but not an integer (Java's
    /// `q.has(name) ? q.intParam(name) : default`).
    pub fn int_or(&self, name: &str, default: i32) -> Result<i32, ApiError> {
        if self.has(name) { self.int(name) } else { Ok(default) }
    }

    /// ISO date yyyy-mm-dd as epoch day.
    pub fn date(&self, name: &str) -> Result<i32, ApiError> {
        let v = self.require(name)?;
        let b = v.as_bytes();
        if b.len() != 10 || b[4] != b'-' || b[7] != b'-' {
            return Err(bad(format!("{name} must be yyyy-mm-dd")));
        }
        let num = |s: &str| {
            if s.bytes().all(|c| c.is_ascii_digit()) { s.parse::<i32>().ok() } else { None }
        };
        let (Some(y), Some(m), Some(d)) = (num(&v[0..4]), num(&v[5..7]), num(&v[8..10])) else {
            return Err(bad(format!("{name} must be yyyy-mm-dd")));
        };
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

/// Node settings that shape the answers (SearchNode's `zcbe.maxLimit`, `zcbe.maxRepeat`).
#[derive(Debug, Clone, Copy)]
pub struct ApiLimits {
    /// Largest page (`limit`), default 1000; the default page is `min(50, max_limit)`.
    pub max_limit: i32,
    /// Most searches one request may run with `repeat` (1 = off).
    pub max_repeat: i32,
}

impl Default for ApiLimits {
    fn default() -> Self {
        ApiLimits { max_limit: 1000, max_repeat: 1 }
    }
}

/// Page parameters of an availability query, and how many times to run it (`repeat`).
#[derive(Debug, Clone, Copy)]
pub struct Page {
    pub limit: usize,
    pub offset: usize,
    pub repeat: usize,
}

/// [`parse_available_with`] for a node serving every destination, with the default limits.
pub fn parse_available(q: &Query<'_>, today: i32, req: &mut SearchRequest) -> Result<Page, ApiError> {
    parse_available_with(q, today, req, &ApiLimits::default(), |d| d >= 0)
}

/// Fills `req` from `destination, checkin, checkout, occupancy=adults[-age]*, rooms, channel,
/// market, bookingDate` (default `today`) and the model-v3 fields `extraRooms, bookingMinute,
/// client, clientGroup, agentType, saleScope, promo, loyalty, extras`, in the order and with the
/// messages of SearchNode.available; returns the page. A destination `served` refuses gets 421.
///
/// `extraRooms` (rooms after the first): Java's `2-5;1` (each `adults[-childAge]*`), or the golden
/// files' `2/5;1/` (`adults/age.age`). `extras`: `code[:qty]` separated by `,` (Java) or `;` (golden).
pub fn parse_available_with(q: &Query<'_>, today: i32, req: &mut SearchRequest, limits: &ApiLimits,
                            served: impl Fn(i32) -> bool) -> Result<Page, ApiError> {
    let destination = q.int("destination")?;
    if !served(destination) {
        return Err(ApiError { status: 421, message: "destination not served by this node".into() });
    }
    let check_in = q.date("checkin")?;
    let check_out = q.date("checkout")?;
    let booking_day = if q.has("bookingDate") { q.date("bookingDate")? } else { today };
    let nights = check_out - check_in;
    if nights < 1 || nights > MAX_NIGHTS as i32 {
        return Err(bad(format!("checkout must be 1..{MAX_NIGHTS} nights after checkin")));
    }
    let (adults, ages, children) = occupancy(&q.require("occupancy")?)?;
    req.set(destination, check_in, nights, booking_day, adults).map_err(bad_request)?;
    for &age in &ages[..children] {
        req.add_child(age).map_err(bad_request)?;
    }
    rooms_and_conditions(q, req)?;
    let max_limit = limits.max_limit.max(1);
    let limit = if q.has("limit") { q.int("limit")?.clamp(1, max_limit) } else { 50.min(max_limit) } as usize;
    let offset = if q.has("offset") { q.int("offset")?.max(0) } else { 0 } as usize;
    let repeat = if q.has("repeat") { q.int("repeat")?.min(limits.max_repeat).max(1) } else { 1 } as usize;
    Ok(Page { limit, offset, repeat })
}

/// `occupancy = adults[-childAge]*` (Query.parseOccupancy): digits only, each number below 1000,
/// at most 1 + MAX_CHILDREN numbers.
fn occupancy(v: &str) -> Result<(i32, [i32; crate::limits::MAX_CHILDREN], usize), ApiError> {
    let err = || bad("occupancy must be adults[-childAge]*");
    let mut numbers = [0i32; 1 + crate::limits::MAX_CHILDREN];
    let mut n = 0;
    let mut acc = -1i32;
    for c in v.bytes().chain(std::iter::once(b'-')) {
        match c {
            b'0'..=b'9' => {
                acc = if acc < 0 { 0 } else { acc * 10 } + (c - b'0') as i32;
                if acc > 999 {
                    return Err(err());
                }
            }
            b'-' => {
                if acc < 0 || n == numbers.len() {
                    return Err(err());
                }
                numbers[n] = acc;
                n += 1;
                acc = -1;
            }
            _ => return Err(err()),
        }
    }
    let mut ages = [0i32; crate::limits::MAX_CHILDREN];
    ages[..n - 1].copy_from_slice(&numbers[1..n]);
    Ok((numbers[0], ages, n - 1))
}

/// Rooms (identical: `rooms=n`; different: `extraRooms`), channel and market, buyer, promo,
/// loyalty, extras (SearchNode.roomsAndConditions) and the port's `bookingMinute`.
fn rooms_and_conditions(q: &Query<'_>, req: &mut SearchRequest) -> Result<(), ApiError> {
    match q.get("extraRooms").filter(|v| !v.is_empty()) {
        None => {
            let rooms = q.int_or("rooms", 1)?;
            req.set_rooms(rooms).map_err(bad_request)?;
        }
        Some(extra_rooms) => {
            let mut ages = Vec::new();
            let num = |v: &str| v.trim().parse::<i32>().map_err(bad_request);
            for room in extra_rooms.split(';') {
                ages.clear();
                let adults = if let Some((adults, children)) = room.split_once('/') {
                    // golden files: adults/age.age
                    for age in children.split('.').filter(|a| !a.is_empty()) {
                        ages.push(num(age)?);
                    }
                    num(adults)?
                } else {
                    // Java: adults[-age]*
                    let mut parts = room.trim().split('-');
                    let adults = num(parts.next().unwrap_or(""))?;
                    for age in parts {
                        ages.push(num(age)?);
                    }
                    adults
                };
                req.room(adults, &ages).map_err(bad_request)?;
            }
            if q.has("rooms") && q.int("rooms")? != req.rooms {
                return Err(bad("rooms must count every room: the first one and extraRooms"));
            }
        }
    }
    req.set_channel(q.int_or("channel", 0)?, q.int_or("market", 0)?).map_err(bad_request)?;
    req.buyer(q.int_or("client", 0)?, q.int_or("clientGroup", 0)?, q.int_or("agentType", 0)?, q.int_or("saleScope", 0)?)
        .map_err(bad_request)?;
    if q.has("promo") {
        req.set_promo(q.int("promo")?).map_err(bad_request)?;
    }
    if q.has("loyalty") {
        req.set_loyalty(q.int("loyalty")?).map_err(bad_request)?;
    }
    if let Some(extras) = q.get("extras") {
        for extra in extras.split([',', ';']).filter(|e| !e.trim().is_empty()) {
            let num = |v: &str| v.trim().parse::<i32>().map_err(bad_request);
            let (code, qty) = match extra.split_once(':') {
                Some((code, qty)) => (num(code)?, num(qty)?),
                None => (num(extra)?, 1),
            };
            req.extra(code, qty).map_err(bad_request)?;
        }
    }
    if q.has("bookingMinute") {
        req.booking_time(q.int("bookingMinute")?);
    }
    Ok(())
}

// ------------------------------------------------------------------ JSON

fn money(out: &mut Vec<u8>, field: &str, cents: i64) {
    let sign = if cents < 0 { "-" } else { "" };
    let c = cents.unsigned_abs();
    write!(out, "\"{field}\":{{\"cents\":{cents},\"amount\":{sign}{}.{:02},\"currency\":\"EUR\"}}", c / 100, c % 100).unwrap();
}

fn date(out: &mut Vec<u8>, epoch_day: i32) {
    let (y, m, d) = civil(epoch_day);
    write!(out, "\"{y:04}-{m:02}-{d:02}\"").unwrap();
}

/// The v3 conditions of a request as the rate id suffix (RateConditions.append):
/// `~c<client>.g<group>.t<agentType>.s<saleScope>.p<promo>.l<loyalty>.x<code>-<qty>...`, only the
/// non-zero parts, nothing for a v2-style request.
pub fn rate_conditions(out: &mut Vec<u8>, q: &SearchRequest) {
    if q.client == 0 && q.client_group == 0 && q.agent_type == 0 && q.sale_scope == 0 && q.promo == 0
        && q.loyalty_tier == 0 && q.extra_count == 0 {
        return;
    }
    out.push(b'~');
    let start = out.len();
    for (key, value) in [('c', q.client), ('g', q.client_group), ('t', q.agent_type), ('s', q.sale_scope), ('p', q.promo),
                         ('l', q.loyalty_tier)] {
        if value != 0 {
            if out.len() > start {
                out.push(b'.');
            }
            write!(out, "{key}{value}").unwrap();
        }
    }
    for i in 0..q.extra_count {
        if out.len() > start {
            out.push(b'.');
        }
        write!(out, "x{}-{}", q.extra_codes[i], q.extra_quantities[i]).unwrap();
    }
}

/// `h<hotelId>.p<plan>.r<room>.b<board>.<checkin>.<nights>.<booking>.<rooms>.<channel>.<market>.<adults>[.<age>]*[~conditions]`
/// (SearchNode.rateId): the hotel id, never the node-local catalog index; room and board priced.
fn rate_id(out: &mut Vec<u8>, hotel_id: i32, p: u8, r: u8, b: u8, q: &SearchRequest) {
    write!(out, "\"h{hotel_id}.p{p}.r{r}.b{b}.{}.{}.{}.{}.{}.{}.{}", q.check_in, q.nights, q.booking_day, q.rooms, q.channel,
           q.market, q.adults).unwrap();
    for a in q.children() {
        write!(out, ".{a}").unwrap();
    }
    rate_conditions(out, q);
    out.push(b'"');
}

fn room_code(room: usize) -> (&'static str, &'static str) {
    ROOM_NAMES[room % ROOM_NAMES.len()]
}

fn board_code(board: usize) -> (&'static str, &'static str) {
    BOARD_NAMES[board % BOARD_NAMES.len()]
}

/// Hotel name (JSON string) and stars: the labels, else Java's placeholder.
fn hotel_name(out: &mut Vec<u8>, labels: Option<&Labels>, hotel_id: i32) {
    match labels {
        Some(l) => out.extend_from_slice(&l.name),
        None => write!(out, "\"Hotel {hotel_id}\"").unwrap(),
    }
}

fn plan_name(out: &mut Vec<u8>, labels: Option<&Labels>, plan: usize) {
    match labels.and_then(|l| l.plans.get(plan)) {
        Some(name) => out.extend_from_slice(name),
        None => write!(out, "\"Plan {}\"", plan + 1).unwrap(),
    }
}

fn offers(out: &mut Vec<u8>, h: &HotelSnapshot, mask: i64) {
    out.extend_from_slice(b"\"offers\":[");
    let mut m = mask as u64;
    let mut first = true;
    while m != 0 {
        let o = m.trailing_zeros() as usize;
        m &= m - 1;
        if !first {
            out.push(b',');
        }
        first = false;
        let kind = OFFER_TYPES.get(h.off_type[o] as usize).copied().unwrap_or("OTHER");
        let effect = OFFER_EFFECTS.get(h.off_effect[o] as usize).copied().unwrap_or("PERCENT");
        write!(out, "{{\"type\":\"{kind}\",\"effect\":\"{effect}\",\"value\":{}}}", h.off_value[o]).unwrap();
    }
    out.push(b']');
}

/// [`render_available_repeat`] of a request run once.
pub fn render_available(cat: &Catalog, q: &SearchRequest, r: &SearchResult, page: Page, compute_nanos: u64,
                        order: &mut Vec<u64>, out: &mut Vec<u8>) {
    render_available_repeat(cat, q, r, page, compute_nanos, 0, order, out)
}

/// Writes the JSON page of a search: hotels sorted by total (selling + tax), ties by position
/// (SearchNode.available). `order` is caller-owned scratch. With `page.repeat > 1`, meta also
/// carries `repeat` and `warmComputeNanos` (the median of the runs after the first).
#[allow(clippy::too_many_arguments)]
pub fn render_available_repeat(cat: &Catalog, q: &SearchRequest, r: &SearchResult, page: Page, compute_nanos: u64,
                               warm_nanos: u64, order: &mut Vec<u64>, out: &mut Vec<u8>) {
    let found = r.size();
    order.clear();
    let (mut min, mut max) = (i64::MAX, i64::MIN);
    for i in 0..found {
        let total = r.total_cents(i);
        min = min.min(total);
        max = max.max(total);
        order.push(((total.max(0) as u64) << 20) | i as u64); // sort by total, then by position
    }
    order.sort_unstable();
    let to = found.min(page.offset.saturating_add(page.limit));
    out.extend_from_slice(b"{\"hotels\":[");
    for (n, &key) in order.iter().enumerate().take(to).skip(page.offset) {
        let i = (key & 0xF_FFFF) as usize;
        let hi = r.hotel_index[i] as usize;
        let h = &cat.hotels[hi];
        let labels = cat.labels.get(hi).and_then(|l| l.as_deref());
        let plan = r.plan[i];
        if n > page.offset {
            out.push(b',');
        }
        write!(out, "{{\"hotelId\":{},\"hotelName\":", r.hotel_id[i]).unwrap();
        hotel_name(out, labels, r.hotel_id[i]);
        write!(out, ",\"stars\":{},\"bestDeal\":{{", labels.map_or(0, |l| l.stars)).unwrap();
        let mixed = r.mixed_rooms(i);
        if mixed == 0 {
            // a mixed booking is not re-valuated by rate id (yet), as in Java
            out.extend_from_slice(b"\"rateId\":");
            rate_id(out, r.hotel_id[i], plan, r.priced_room[i], r.priced_board[i], q);
            out.push(b',');
        }
        write!(out, "\"planId\":{plan},\"planName\":").unwrap();
        plan_name(out, labels, plan as usize);
        let (room_id, room_name) = room_code(r.room[i] as usize);
        let (board_id, board_name) = board_code(r.board[i] as usize);
        write!(out, ",\"roomId\":\"{room_id}\",\"roomName\":\"{room_name}\",\"boardId\":\"{board_id}\",\"boardName\":\"{board_name}\",")
            .unwrap();
        if r.priced_room[i] != r.room[i] || r.priced_board[i] != r.board[i] {
            // an upgrade offer
            write!(out, "\"pricedRoomId\":\"{}\",\"pricedBoardId\":\"{}\",", room_code(r.priced_room[i] as usize).0,
                   board_code(r.priced_board[i] as usize).0).unwrap();
        }
        if mixed > 0 {
            out.extend_from_slice(b"\"rooms\":[");
            for m in 0..mixed {
                if m > 0 {
                    out.push(b',');
                }
                let (room_id, room_name) = room_code(r.room_of(i, m) as usize);
                write!(out, "{{\"roomId\":\"{room_id}\",\"roomName\":\"{room_name}\",\"boardId\":\"{}\",\"pricedRoomId\":\"{}\"}}",
                       board_code(r.board_of(i, m) as usize).0, room_code(r.priced_room_of(i, m) as usize).0).unwrap();
            }
            out.extend_from_slice(b"],");
        }
        money(out, "net", r.net_cents[i]);
        out.push(b',');
        money(out, "selling", r.selling_cents[i]);
        out.push(b',');
        money(out, "tax", r.tax_cents[i]);
        out.push(b',');
        money(out, "total", r.total_cents(i));
        write!(out, ",\"refundable\":{},\"onRequest\":{},", r.refundable(i), r.on_request(i)).unwrap();
        offers(out, h, r.offers[i]);
        out.extend_from_slice(b"}}");
    }
    out.push(b']');
    if found > 0 {
        out.push(b',');
        money(out, "minPrice", min);
        out.push(b',');
        money(out, "maxPrice", max);
    }
    write!(out, ",\"meta\":{{\"hotelsEvaluated\":{},\"hotelsAvailable\":{found},\"offset\":{},\"returned\":{},\"computeNanos\":{compute_nanos}",
           cat.hotels_in(q.destination_id), page.offset, to.saturating_sub(page.offset)).unwrap();
    if page.repeat > 1 {
        write!(out, ",\"repeat\":{},\"warmComputeNanos\":{warm_nanos}", page.repeat).unwrap();
    }
    out.extend_from_slice(b"}}");
}

/// A valuation request parsed from its rate id (SearchNode.valuation).
pub struct RateOption {
    pub rate_id: String,
    pub hotel_index: usize,
    pub plan: usize,
    pub room: usize,
    pub board: usize,
}

/// Parses `rateId=h<hotelId>.p<plan>.r<room>.b<board>.<checkin>.<nights>.<booking>.<rooms>.<channel>.<market>.<adults>[.<age>]*[~conditions]`
/// and fills `req` for [`crate::valuation::valuate`]. 400 if malformed, 404 if the hotel is not in the catalog.
pub fn parse_valuation(q: &Query<'_>, cat: &Catalog, req: &mut SearchRequest) -> Result<RateOption, ApiError> {
    let Some(id) = q.get("rateId") else { return Err(bad("rateId required")) };
    let (base, conditions) = match id.split_once('~') {
        Some((base, conditions)) => (base, Some(conditions)),
        None => (id.as_str(), None),
    };
    let p: Vec<&str> = base.split('.').collect();
    if p.len() < 11 || p[..4].iter().any(|s| s.is_empty()) {
        return Err(if p.len() < 11 { bad("malformed rateId") } else { bad("bad request") });
    }
    if !(p[0].starts_with('h') && p[1].starts_with('p') && p[2].starts_with('r') && p[3].starts_with('b')) {
        return Err(bad("malformed rateId"));
    }
    let int = |s: &str| s.parse::<i32>().map_err(bad_request);
    let plan = int(&p[1][1..])?;
    let room = int(&p[2][1..])?;
    let board = int(&p[3][1..])?;
    let Some(hotel_index) = cat.index_of(int(&p[0][1..])?) else {
        return Err(ApiError { status: 404, message: "unknown hotel".into() });
    };
    req.set(cat.hotels[hotel_index].destination_id, int(p[4])?, int(p[5])?, int(p[6])?, int(p[10])?).map_err(bad_request)?;
    req.set_rooms(int(p[7])?).map_err(bad_request)?;
    req.set_channel(int(p[8])?, int(p[9])?).map_err(bad_request)?;
    for age in &p[11..] {
        req.add_child(int(age)?).map_err(bad_request)?;
    }
    if let Some(conditions) = conditions {
        apply_rate_conditions(conditions, req)?;
    }
    let index = |v: i32| if v < 0 { usize::MAX } else { v as usize }; // out of range: not available (409)
    Ok(RateOption { rate_id: id.clone(), hotel_index, plan: index(plan), room: index(room), board: index(board) })
}

/// RateConditions.apply: the suffix after `~` back onto the request.
fn apply_rate_conditions(conditions: &str, req: &mut SearchRequest) -> Result<(), ApiError> {
    let (mut client, mut group, mut agent_type, mut sale_scope) = (0, 0, 0, 0);
    let int = |s: &str| s.parse::<i32>().map_err(bad_request);
    for part in conditions.split('.') {
        if part.len() < 2 || !part.is_char_boundary(1) {
            return Err(bad("bad request"));
        }
        let v = &part[1..];
        match part.as_bytes()[0] {
            b'c' => client = int(v)?,
            b'g' => group = int(v)?,
            b't' => agent_type = int(v)?,
            b's' => sale_scope = int(v)?,
            b'p' => {
                req.set_promo(int(v)?).map_err(bad_request)?;
            }
            b'l' => {
                req.set_loyalty(int(v)?).map_err(bad_request)?;
            }
            b'x' => {
                let Some((code, qty)) = v.split_once('-').filter(|(c, _)| !c.is_empty()) else { return Err(bad("bad request")) };
                req.extra(int(code)?, int(qty)?).map_err(bad_request)?;
            }
            _ => return Err(bad("bad request")),
        }
    }
    req.buyer(client, group, agent_type, sale_scope).map_err(bad_request)?;
    Ok(())
}

/// The JSON of `GET /v2/hotel/valuation` (SearchNode.valuation).
pub fn render_valuation(cat: &Catalog, option: &RateOption, g: &ValuationGrid, out: &mut Vec<u8>) {
    let hi = option.hotel_index;
    let h = &cat.hotels[hi];
    let labels = cat.labels.get(hi).and_then(|l| l.as_deref());
    out.extend_from_slice(b"{\"rateId\":");
    out.extend_from_slice(&json_string(&option.rate_id));
    write!(out, ",\"hotelId\":{},\"hotelName\":", h.hotel_id).unwrap();
    hotel_name(out, labels, h.hotel_id);
    write!(out, ",\"planId\":{},\"planName\":", g.plan).unwrap();
    plan_name(out, labels, g.plan);
    let (room_id, room_name) = room_code(g.room);
    let (board_id, board_name) = board_code(g.board);
    write!(out, ",\"roomId\":\"{room_id}\",\"roomName\":\"{room_name}\",\"boardId\":\"{board_id}\",\"boardName\":\"{board_name}\",\
                 \"rooms\":{},\"extraAdults\":{},\"refundable\":{},\"onRequest\":{},",
           g.rooms, g.extra_adult_count, g.refundable, g.on_request).unwrap();
    offers(out, h, g.offers);
    out.extend_from_slice(b",\"nights\":[");
    for n in 0..g.nights {
        if n > 0 {
            out.push(b',');
        }
        out.extend_from_slice(b"{\"date\":");
        date(out, g.day[n]);
        out.push(b',');
        money(out, "base", ValuationGrid::cents(g.base[n]));
        out.push(b',');
        money(out, "extraAdultsAmount", ValuationGrid::cents(g.extra_adults[n]));
        out.push(b',');
        money(out, "children", ValuationGrid::cents(g.children[n]));
        out.push(b',');
        money(out, "offer", ValuationGrid::cents(g.offer[n]));
        out.push(b',');
        money(out, "packages", ValuationGrid::cents(g.packages[n]));
        out.push(b',');
        money(out, "nightTotal", ValuationGrid::cents(g.night_units(n)));
        out.push(b'}');
    }
    out.extend_from_slice(b"],");
    money(out, "stayOffer", ValuationGrid::cents(g.stay_offer));
    out.push(b',');
    money(out, "stayPackages", ValuationGrid::cents(g.stay_packages));
    out.push(b',');
    money(out, "net", g.net_cents);
    out.push(b',');
    money(out, "markup", g.markup_cents);
    out.push(b',');
    money(out, "selling", g.selling_cents);
    out.push(b',');
    money(out, "tax", g.tax_cents);
    out.push(b',');
    money(out, "total", g.total_cents());
    out.extend_from_slice(b",\"cancellation\":[");
    let p = g.plan;
    if p + 1 < h.cx_plan_start.len() {
        let (from, to) = (h.cx_plan_start[p].max(0) as usize, h.cx_plan_start[p + 1].max(0) as usize);
        for i in from..to.min(h.cx_from.len()) {
            if i > from {
                out.push(b',');
            }
            write!(out, "{{\"deadlineFrom\":\"{}\",\"days\":{},\"basis\":\"{}\",\"value\":{}}}",
                   DEADLINES.get(h.cx_from[i] as usize).copied().unwrap_or("ARRIVAL"), h.cx_days[i],
                   BASES.get(h.cx_basis[i] as usize).copied().unwrap_or("FULL"), h.cx_value[i]).unwrap();
        }
    }
    out.extend_from_slice(b"]}");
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

/// [`render_destinations_served`] for a node serving every destination.
pub fn render_destinations(cat: &Catalog, out: &mut Vec<u8>) {
    render_destinations_served(cat, |_| true, out)
}

/// `GET /v2/destinations`: every destination id up to the catalog's highest that this node
/// serves, with its synthetic name and hotel count, and the catalog's date horizon.
pub fn render_destinations_served(cat: &Catalog, served: impl Fn(i32) -> bool, out: &mut Vec<u8>) {
    out.extend_from_slice(b"{\"destinations\":[");
    let mut first = true;
    for d in 0..cat.destinations() {
        if !served(d as i32) {
            continue;
        }
        if !first {
            out.push(b',');
        }
        first = false;
        write!(out, "{{\"id\":{d},\"name\":").unwrap();
        out.extend_from_slice(&json_string(&destination_name(d)));
        write!(out, ",\"hotels\":{}}}", cat.hotels_in(d as i32)).unwrap();
    }
    out.push(b']');
    if let Some(h) = cat.hotels.first() {
        out.extend_from_slice(b",\"firstDate\":");
        date(out, h.first_day);
        out.extend_from_slice(b",\"lastDate\":");
        date(out, h.first_day + h.days - 1);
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
        let err = |s: &str| parse_available(&Query::parse(s), 0, &mut SearchRequest::default()).unwrap_err().message;
        assert_eq!(err("destination=x"), "destination must be an integer");
        assert_eq!(err("checkin=2027-03-01"), "destination required");
        assert_eq!(err("destination=1&checkin=2027-03-01&checkout=2027-03-02&occupancy=2-1000"), "occupancy must be adults[-childAge]*");
        assert_eq!(err("destination=1&checkin=2027-03-01&checkout=2027-03-02&occupancy=2&limit="), "limit required");
        assert_eq!(err("destination=1&checkin=2027-03-01&checkout=2027-03-02&occupancy=2&rooms=3&extraRooms=2-5"),
                   "rooms must count every room: the first one and extraRooms");
        let q = Query::parse("destination=1&checkin=2027-03-01&checkout=2027-03-02&occupancy=2");
        let served = parse_available_with(&q, 0, &mut req, &ApiLimits::default(), |d| d == 0).unwrap_err();
        assert_eq!(served.status, 421);
    }

    #[test]
    fn extra_rooms_and_extras_in_both_syntaxes() {
        let mut a = SearchRequest::default();
        let mut b = SearchRequest::default();
        let base = "destination=1&checkin=2027-03-01&checkout=2027-03-08&occupancy=2";
        parse_available(&Query::parse(&format!("{base}&extraRooms=2-5%3B1&extras=3:2,4")), 0, &mut a).unwrap();
        parse_available(&Query::parse(&format!("{base}&extraRooms=2/5;1/&extras=3:2;4:1")), 0, &mut b).unwrap();
        for r in [&a, &b] {
            assert_eq!((r.rooms, r.extra_room_count, r.extra_room_adults[0], r.extra_room_children[0], r.extra_room_ages[0]),
                       (3, 2, 2, 1, 5));
            assert_eq!((r.extra_count, r.extra_codes[0], r.extra_quantities[0], r.extra_codes[1], r.extra_quantities[1]),
                       (2, 3, 2, 4, 1));
        }
    }

    #[test]
    fn page_limits() {
        let mut req = SearchRequest::default();
        let base = "destination=1&checkin=2027-03-01&checkout=2027-03-08&occupancy=2";
        let limits = ApiLimits { max_limit: 100, max_repeat: 5 };
        let page = |extra: &str, req: &mut SearchRequest| {
            parse_available_with(&Query::parse(&format!("{base}{extra}")), 0, req, &limits, |_| true).unwrap()
        };
        let p = page("", &mut req);
        assert_eq!((p.limit, p.offset, p.repeat), (50, 0, 1));
        let p = page("&limit=5000&offset=-3&repeat=9", &mut req);
        assert_eq!((p.limit, p.offset, p.repeat), (100, 0, 5));
    }

    #[test]
    fn rate_conditions_suffix() {
        let mut req = SearchRequest::default();
        req.set(1, 21000, 3, 20900, 2).unwrap();
        let mut out = Vec::new();
        rate_conditions(&mut out, &req);
        assert!(out.is_empty());
        req.buyer(7, 0, 2, 0).unwrap().set_promo(3).unwrap().extra(5, 2).unwrap();
        rate_conditions(&mut out, &req);
        assert_eq!(String::from_utf8(out).unwrap(), "~c7.t2.p3.x5-2");
        let mut back = SearchRequest::default();
        back.set(1, 21000, 3, 20900, 2).unwrap();
        apply_rate_conditions("c7.t2.p3.x5-2", &mut back).unwrap();
        assert_eq!((back.client, back.agent_type, back.promo, back.extra_count, back.extra_codes[0], back.extra_quantities[0]),
                   (7, 2, 3, 1, 5, 2));
        assert!(apply_rate_conditions("z1", &mut back).is_err());
    }

    #[test]
    fn destination_names_like_datagen() {
        assert_eq!(destination_name(0), "Bahía Lumen");
        assert_eq!(destination_name(1), "Ciudad Alta");
        assert_eq!(destination_name(5), "Pico Escarcha");
        assert_eq!(destination_name(15), "Bahía Lumen 2");
    }
}
