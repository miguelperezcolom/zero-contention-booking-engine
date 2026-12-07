//! Availability and pricing search (SearchEngine.java). Stateless: any number of threads share
//! the catalog, each with its own [`SearchRequest`] and [`SearchResult`].
//!
//! Hot path contract, as in Java: one atomic load of the catalog, no locks, no allocation. Cheap
//! discards first, prices last; offers only for candidates that can still win; the tourist tax
//! only for the winner.

use crate::catalog::{Catalog, CatalogRef};
use crate::limits::*;
use crate::request::{Mixed, MixedScratch, Scratch, SearchRequest};
use crate::result::{SearchResult, ON_REQUEST, REFUNDABLE};
use crate::rules::{self, AVAILABLE_ON_REQUEST, UNAVAILABLE};
use crate::snapshot::*;

const RT: usize = MAX_ROOM_TYPES as usize;

/// Searches the current catalog of `catalog` (one atomic load).
pub fn search_ref(catalog: &CatalogRef, req: &mut SearchRequest, out: &mut SearchResult) -> usize {
    let cat = catalog.load();
    search(&cat, req, out)
}

/// Fills `out` with the cheapest option (selling price + VAT) of every available hotel of the
/// destination, in catalog order. Returns the number of hotels with an option.
pub fn search(cat: &Catalog, req: &mut SearchRequest, out: &mut SearchResult) -> usize {
    out.clear();
    let lead = req.check_in - req.booking_day;
    if lead < 0 {
        return 0; // arrival in the past
    }
    if req.extra_room_count > 0 && req.mixed_occupancies() {
        req.prepare_rooms(); // rooms with different occupancies: the slower path
        for &hi in cat.hotels_of(req.destination_id) {
            search_mixed(&cat.hotels[hi as usize], hi as usize, req, out);
        }
        return out.size();
    }
    for &hi in cat.hotels_of(req.destination_id) {
        search_hotel(&cat.hotels[hi as usize], hi as usize, req, lead, out);
    }
    out.size()
}

/// Rooms of `rooms_fit` that `pool` can sell for the stay, memoized in the scratch for this hotel.
#[allow(clippy::too_many_arguments)]
fn pool_inventory(h: &HotelSnapshot, pool: usize, rooms_fit: u64, s: &mut Scratch, d0: usize, nights: usize, units: i32,
                  stamp: i32) {
    let mut ok = 0u64;
    let mut on_request = 0u64;
    let base = pool * RT;
    let mut left = rooms_fit;
    while left != 0 {
        let r = left.trailing_zeros() as usize;
        left &= left - 1;
        let line = rules::pool_room_line(h, pool, r, s, d0, nights, units, BP as i32);
        if line >= 0 {
            ok |= 1 << r;
            s.pool_line[base + r] = line as i16;
            if s.line_status == AVAILABLE_ON_REQUEST {
                on_request |= 1 << r;
            }
        }
    }
    s.pool_ok[pool] = ok;
    s.pool_on_request[pool] = on_request;
    s.pool_stamp[pool] = stamp;
}

fn search_hotel(h: &HotelSnapshot, hi: usize, req: &mut SearchRequest, lead: i32, out: &mut SearchResult) {
    let Some(d0) = rules::open_day_index(h, req.check_in, req.nights) else {
        return;
    };
    let nights = req.nights as usize;
    rules::classify(h, req);
    let units = req.rooms;

    // rooms whose occupancy fits, then the house inventory (pool 0), once for every plan
    let mut rooms_fit = 0u64;
    {
        let s = &req.scratch;
        for r in 0..h.rooms as usize {
            if rules::occupancy_fits(h, r, s.eff_adults, s.eff_children, s.eff_infants) {
                rooms_fit |= 1 << r;
            }
        }
    }
    if rooms_fit == 0 {
        return;
    }
    let stamp = {
        let s = &mut req.scratch;
        s.hotel_stamp = s.hotel_stamp.wrapping_add(1);
        if s.hotel_stamp == 0 {
            s.pool_stamp.fill(0); // wrapped: forget every memo
            s.hotel_stamp = 1;
        }
        let stamp = s.hotel_stamp;
        pool_inventory(h, 0, rooms_fit, s, d0, nights, units, stamp);
        if s.pool_ok[0] == 0 && h.pools == 1 {
            return;
        }
        stamp
    };
    if !h.off_type.is_empty() {
        rules::prepare_offers(h, req, lead);
    } else {
        req.scratch.eligible_count = 0;
    }
    let packages = !h.pkg_plans.is_empty();
    if packages {
        rules::prepare_packages(h, req);
    } else if req.extra_count > 0 {
        return; // extras asked for and none offered
    }
    let extras = req.extra_count > 0;

    // from here on the scratch is borrowed mutably: the query is read through these
    let audience = req.audience();
    let channel = req.channel;
    let adults = req.adults;
    let ages = &req.child_ages[..req.child_count];
    let extra_codes = &req.extra_codes[..req.extra_count];
    let s = &mut req.scratch;

    // nights of the stay per 28-day block of the price lower bounds
    let first_block = d0 / BOUND_BLOCK;
    let last_block = (d0 + nights - 1) / BOUND_BLOCK;
    for k in first_block..=last_block {
        let from = d0.max(k * BOUND_BLOCK);
        let to = (d0 + nights).min((k + 1) * BOUND_BLOCK);
        s.block_nights[k - first_block] = (to - from) as i64;
    }
    let block_count = last_block - first_block + 1;

    let boards = h.boards as usize;
    let rooms = h.rooms as usize;
    let bound_blocks = h.bound_blocks as usize;
    let hdr: &[i32] = &h.hdr;
    let offers = s.eligible_count > 0;
    let keep_bp = if offers { BP - s.bound_bp } else { BP };
    let minus_fixed = if offers { s.bound_fixed } else { 0 };

    let mut best_selling = i64::MAX;
    let mut best_total = i64::MAX; // selling + VAT: what the client pays, the ranking key
    let mut best_vat = 0i64;
    let mut best_net = 0i64;
    let mut best_offers = 0i64;
    let mut best_line = -1i32;
    let mut best_on_request = false;
    let mut best_sold_room = -1i32;
    let mut best_sold_board = -1i32;
    let mut best_key = i32::MAX; // (plan, room, board): ties keep catalog order

    // cheapest plans, rooms and boards first: a good winner early lets the bounds prune the rest
    for &p in &hdr[h.plan_order_base as usize..][..h.plans as usize] {
        let p = p as usize;
        if !rules::plan_sellable(h, p, &audience) {
            continue;
        }
        let plan_at = h.plan_base as usize + p * PLAN_STRIDE;
        // inventory of the plan's pool: memoized per pool, or for this plan alone if it has a share
        let pool = hdr[plan_at + PL_POOL] as usize;
        let share = hdr[plan_at + PL_SHARE];
        let rooms_ok;
        let rooms_on_request;
        let shared_lines = share as i64 != BP;
        if !shared_lines {
            if s.pool_stamp[pool] != stamp {
                pool_inventory(h, pool, rooms_fit, s, d0, nights, units, stamp);
            }
            rooms_ok = s.pool_ok[pool];
            rooms_on_request = s.pool_on_request[pool];
        } else {
            let mut ok = 0u64;
            let mut on_request = 0u64;
            let mut left = rooms_fit;
            while left != 0 {
                let r = left.trailing_zeros() as usize;
                left &= left - 1;
                let line = rules::pool_room_line(h, pool, r, s, d0, nights, units, share);
                if line >= 0 {
                    ok |= 1 << r;
                    s.share_line[r] = line as i16;
                    if s.line_status == AVAILABLE_ON_REQUEST {
                        on_request |= 1 << r;
                    }
                }
            }
            rooms_ok = ok;
            rooms_on_request = on_request;
        }
        if rooms_ok == 0 {
            continue;
        }
        let slots = hdr[plan_at + PL_SLOTS] as usize;
        let room_order = &hdr[hdr[plan_at + PL_ROOM_ORDER] as usize..][..rooms];
        let board_order = &hdr[hdr[plan_at + PL_BOARD_ORDER] as usize..][..boards];
        let block_min = hdr[plan_at + PL_BLOCK_MIN] as usize;
        for &r in room_order {
            let r = r as usize;
            if rooms_ok & (1 << r) == 0 {
                continue;
            }
            let main = rules::weights(h, p, r, adults, ages, s);
            if main < 0 {
                continue;
            }
            let main = main as usize;
            // lower bound per board: no night costs less than the cheapest main slot of its block
            let w_main = s.weights[main];
            let mut boards_to_price = 0u32;
            for (bo, &b) in board_order.iter().enumerate() {
                let at = block_min + (r * boards + b as usize) * bound_blocks + first_block;
                let mut bound = 0i64;
                let mut sellable = true;
                for (&min, &n) in hdr[at..at + block_count].iter().zip(&s.block_nights[..block_count]) {
                    if min == NOT_SELLABLE {
                        sellable = false;
                        break;
                    }
                    bound += min as i64 * n;
                }
                if !sellable {
                    continue;
                }
                let lower = (bound * w_main * keep_bp / BP - minus_fixed).max(0);
                let lower_selling = rules::selling(h, p, channel, rules::net_cents(h, p, lower * units as i64), units);
                if lower_selling + rules::vat(h, p, lower_selling) > best_total {
                    continue; // cannot win, not even with the best offer
                }
                boards_to_price |= 1 << bo;
            }
            if boards_to_price == 0 || !rules::restrictions_ok(h, p, r, d0, nights, lead, channel) {
                continue;
            }
            rules::night_offsets(h, p, r, d0, nights, s); // tariff of each night, read once for every board
            let nz_count = s.non_zero_count;
            let s0 = s.non_zero_slots[0];
            let w0 = s.weights[s0];
            let s1 = if nz_count > 1 { s.non_zero_slots[1] } else { 0 };
            let w1 = if nz_count > 1 { s.weights[s1] } else { 0 };
            for (bo, &b) in board_order.iter().enumerate() {
                if boards_to_price & (1 << bo) == 0 {
                    continue;
                }
                let b = b as usize;
                if extras && !rules::extras_available(h, s, extra_codes, p, r, b) {
                    continue; // cannot provide an extra the client asked for
                }
                let board_offset = b * slots;
                let mut accommodation = 0i64;
                let mut priced = true;
                for i in 0..nights {
                    let v = s.night_offsets[i] + board_offset;
                    if hdr[v + main] <= 0 {
                        priced = false; // not for sale on this night
                        break;
                    }
                    let night = match nz_count {
                        1 => w0 * hdr[v + s0] as i64,
                        2 => w0 * hdr[v + s0] as i64 + w1 * hdr[v + s1] as i64,
                        _ => s.non_zero_slots[..nz_count].iter().map(|&z| s.weights[z] * hdr[v + z] as i64).sum(),
                    };
                    s.night_units[i] = night;
                    accommodation += night;
                }
                if !priced {
                    continue;
                }
                let package_units = if packages { rules::package_units(h, s, p, r, b) } else { 0 };
                let mut mask = 0i64;
                let mut sold_room = r as i32;
                let mut sold_board = b as i32;
                if offers {
                    // offers only if the best they could do might beat the current winner
                    let lower = (accommodation * keep_bp / BP - minus_fixed).max(0);
                    let lower_selling = rules::selling(h, p, channel,
                                                       rules::net_cents(h, p, (lower + package_units) * units as i64), units);
                    if lower_selling + rules::vat(h, p, lower_selling) <= best_total {
                        s.offer_rooms_ok = rooms_ok;
                        accommodation = rules::apply_offers(h, s, nights, p, r, b, accommodation);
                        mask = s.offer_mask;
                        if s.upgrade_room >= 0 {
                            sold_room = s.upgrade_room;
                        }
                        if s.upgrade_board >= 0 {
                            sold_board = s.upgrade_board;
                        }
                    }
                }
                let net = rules::net_cents(h, p, (accommodation + package_units) * units as i64);
                let selling = rules::selling(h, p, channel, net, units);
                let vat = rules::vat(h, p, selling);
                let total = selling + vat;
                let key = (p as i32 * MAX_ROOM_TYPES + r as i32) * 8 + b as i32;
                if total < best_total || (total == best_total && key < best_key) {
                    best_total = total; // cheapest wins; ties keep the lower plan, room, board
                    best_selling = selling;
                    best_vat = vat;
                    best_net = net;
                    best_offers = mask;
                    best_key = key;
                    let sr = sold_room as usize;
                    best_line = if shared_lines { s.share_line[sr] } else { s.pool_line[pool * RT + sr] } as i32;
                    best_on_request = (rooms_on_request >> sr) & 1 != 0;
                    best_sold_room = sold_room;
                    best_sold_board = sold_board;
                }
            }
        }
    }
    if best_key == i32::MAX {
        return;
    }
    let best_plan = (best_key / (MAX_ROOM_TYPES * 8)) as usize;
    let best_room = ((best_key / 8) % MAX_ROOM_TYPES) as usize;
    let best_board = (best_key % 8) as usize;
    let mut flags = if best_on_request { ON_REQUEST } else { 0 };
    if hdr[h.plan_base as usize + best_plan * PLAN_STRIDE + PL_REFUNDABLE] != 0 {
        flags |= REFUNDABLE;
    }
    out.add(hi, h.hotel_id, best_plan, best_sold_room, best_sold_board, best_room, best_board, best_line, best_offers,
            best_net, best_selling, rules::tourist_tax(h, req) + best_vat, flags);
}

// ==================================================================== mixed occupancies

/// Mixed occupancies (model-v3 §1): one plan and board for the whole booking, a room type per
/// room. Per (plan, board) every room is valued alone in every room type; then a depth-first
/// search with lower bounds picks the cheapest assignment whose rooms fit the inventory together
/// (each line, and the house for pools bound to it, must have a unit for every room taking it).
/// Markup and VAT are applied once to the booking's net.
fn search_mixed(h: &HotelSnapshot, hi: usize, req: &mut SearchRequest, out: &mut SearchResult) {
    let nights = req.nights as usize;
    let Some(d0) = rules::open_day_index(h, req.check_in, req.nights) else {
        return;
    };
    let rooms = req.rooms as usize;
    let types = h.rooms as usize;
    let audience = req.audience();
    let channel = req.channel;
    let Some(mx) = req.mixed.as_deref_mut() else {
        return;
    };
    let Mixed { rooms: reqs, m } = mx;
    let hdr: &[i32] = &h.hdr;
    let mut best_total = i64::MAX;
    let mut best_selling = 0i64;
    let mut best_net = 0i64;
    let mut best_tax = 0i64;
    let mut best_offers = 0i64;
    let mut best_on_request = false;
    let mut best_plan = -1i32;
    let mut best_board = -1i32;
    for p in 0..h.plans as usize {
        if !rules::plan_sellable(h, p, &audience) {
            continue;
        }
        let plan_at = h.plan_base as usize + p * PLAN_STRIDE;
        let pool = hdr[plan_at + PL_POOL] as usize;
        let bound = pool != 0 && h.pool_flags[pool] & POOL_BOUND_TO_HOUSE != 0;
        for b in 0..h.boards as usize {
            let mut every = true;
            let mut k = 0;
            while k < rooms && every {
                let one = &mut reqs[k];
                let base = k * RT;
                let mut c = 0;
                for r in 0..types {
                    let Some(v) = valuate(h, p, r, b, one) else {
                        continue;
                    };
                    let at = base + r;
                    m.net[at] = v.net;
                    m.tax[at] = v.tourist_tax;
                    m.offers[at] = v.offers;
                    m.line[at] = v.line as i16;
                    m.sold[at] = v.room as u8;
                    m.sold_board[at] = v.board as u8;
                    m.on_request[at] = v.on_request;
                    m.house_line[at] = if bound {
                        rules::matching_line(h, 0, v.room as usize, one.scratch.eff_adults, one.scratch.eff_children) as i16
                    } else {
                        -1
                    };
                    let mut j = c; // keep the room types of room k cheapest first
                    c += 1;
                    while j > 0 && m.net[base + m.order[base + j - 1] as usize] > m.net[at] {
                        m.order[base + j] = m.order[base + j - 1];
                        j -= 1;
                    }
                    m.order[base + j] = r as u8;
                }
                m.count[k] = c;
                every = c > 0;
                k += 1;
            }
            if !every {
                continue;
            }
            m.rest_min[rooms] = 0;
            for k in (0..rooms).rev() {
                m.rest_min[k] = m.rest_min[k + 1] + m.net[k * RT + m.order[k * RT] as usize];
            }
            m.best_net = i64::MAX;
            m.used = 0;
            assign(h, hdr[plan_at + PL_SHARE], m, rooms, 0, 0, d0, nights);
            if m.best_net == i64::MAX {
                continue;
            }
            let selling = rules::selling(h, p, channel, m.best_net, rooms as i32);
            let vat = rules::vat(h, p, selling);
            if selling + vat < best_total {
                // ties keep the lower plan, then board
                best_total = selling + vat;
                best_selling = selling;
                best_net = m.best_net;
                best_plan = p as i32;
                best_board = b as i32;
                best_offers = 0;
                best_on_request = false;
                best_tax = vat;
                for k in 0..rooms {
                    let at = k * RT + m.best[k];
                    m.win_room[k] = m.sold[at] as i32;
                    m.win_priced[k] = m.best[k] as i32;
                    m.win_board[k] = m.sold_board[at] as i32;
                    m.win_line[k] = m.line[at] as i32;
                    best_offers |= m.offers[at];
                    best_on_request |= m.on_request[at];
                    best_tax += m.tax[at];
                }
            }
        }
    }
    if best_plan < 0 {
        return;
    }
    let mut flags = if best_on_request { ON_REQUEST } else { 0 };
    if hdr[h.plan_base as usize + best_plan as usize * PLAN_STRIDE + PL_REFUNDABLE] != 0 {
        flags |= REFUNDABLE;
    }
    out.add(hi, h.hotel_id, best_plan as usize, m.win_room[0], m.win_board[0], m.win_priced[0] as usize,
            best_board as usize, m.win_line[0], best_offers, best_net, best_selling, best_tax, flags);
    out.set_rooms(rooms, &m.win_room, &m.win_priced, &m.win_board, &m.win_line);
}

/// Depth-first: room `k` onwards, cheapest room types first, pruned by the best net found.
#[allow(clippy::too_many_arguments)]
fn assign(h: &HotelSnapshot, share_bp: i32, m: &mut MixedScratch, rooms: usize, k: usize, net: i64, d0: usize,
          nights: usize) {
    if k == rooms {
        if net < m.best_net {
            m.best_net = net;
            m.best[..rooms].copy_from_slice(&m.pick[..rooms]);
        }
        return;
    }
    let base = k * RT;
    for c in 0..m.count[k] {
        let r = m.order[base + c] as usize;
        let at = base + r;
        let next = net + m.net[at];
        if next + m.rest_min[k + 1] >= m.best_net {
            return; // cheapest first: no later type can do better
        }
        let line = m.line[at] as i32;
        let house = m.house_line[at] as i32;
        if !take(h, m, line, share_bp, d0, nights) {
            continue;
        }
        if house >= 0 && !take(h, m, house, BP as i32, d0, nights) {
            release(m, line);
            continue;
        }
        m.pick[k] = r;
        assign(h, share_bp, m, rooms, k + 1, next, d0, nights);
        if house >= 0 {
            release(m, house);
        }
        release(m, line);
    }
}

/// One more unit of `line`: fine for the first room (it was valued alone), checked from the second.
fn take(h: &HotelSnapshot, m: &mut MixedScratch, line: i32, share_bp: i32, d0: usize, nights: usize) -> bool {
    for i in 0..m.used {
        if m.used_line[i] == line {
            if rules::line_inventory(h, line as usize, d0, nights, m.used_count[i] + 1, share_bp) == UNAVAILABLE {
                return false;
            }
            m.used_count[i] += 1;
            return true;
        }
    }
    m.used_line[m.used] = line;
    m.used_count[m.used] = 1;
    m.used += 1;
    true
}

fn release(m: &mut MixedScratch, line: i32) {
    for i in 0..m.used {
        if m.used_line[i] == line {
            m.used_count[i] -= 1;
            if m.used_count[i] == 0 {
                m.used_line[i] = m.used_line[m.used - 1];
                m.used_count[i] = m.used_count[m.used - 1];
                m.used -= 1;
            }
            return;
        }
    }
}

/// What the search needs of the valuation of one room (Valuator.valuate).
struct RoomValue {
    net: i64,
    tourist_tax: i64,
    offers: i64,
    line: i32,
    room: i32,
    board: i32,
    on_request: bool,
}

/// Valuates (plan `p`, room `r`, board `b`) for the request with the rules of the search
/// (Valuator.valuate without the per-night breakdown). `None` if the option is not available.
fn valuate(h: &HotelSnapshot, p: usize, r: usize, b: usize, req: &mut SearchRequest) -> Option<RoomValue> {
    let nights = req.nights as usize;
    let lead = req.check_in - req.booking_day;
    if lead < 0 {
        return None;
    }
    let d0 = rules::open_day_index(h, req.check_in, req.nights)?;
    rules::classify(h, req);
    let units = req.rooms;
    {
        let s = &req.scratch;
        if !rules::occupancy_fits(h, r, s.eff_adults, s.eff_children, s.eff_infants) {
            return None;
        }
    }
    // rooms the plan can sell (a room upgrade needs its room available), then the requested one
    let mut rooms_ok = 0u64;
    {
        let s = &mut req.scratch;
        if !h.off_type.is_empty() {
            for t in 0..h.rooms as usize {
                if rules::occupancy_fits(h, t, s.eff_adults, s.eff_children, s.eff_infants)
                    && rules::plan_room_line(h, p, t, s, d0, nights, units) >= 0 {
                    rooms_ok |= 1 << t;
                }
            }
        }
    }
    let mut line = rules::plan_room_line(h, p, r, &mut req.scratch, d0, nights, units);
    let mut inventory = req.scratch.line_status;
    if line < 0 || !rules::plan_sellable(h, p, &req.audience())
        || !rules::restrictions_ok(h, p, r, d0, nights, lead, req.channel) {
        return None;
    }
    let main = {
        let ages = &req.child_ages[..req.child_count];
        rules::weights(h, p, r, req.adults, ages, &mut req.scratch)
    };
    if main < 0 {
        return None;
    }
    let main = main as usize;
    let slots = h.hdr[h.plan_base as usize + p * PLAN_STRIDE + PL_SLOTS] as usize;
    let mut accommodation = 0i64;
    {
        let s = &mut req.scratch;
        rules::night_offsets(h, p, r, d0, nights, s);
        let hdr = &h.hdr;
        for n in 0..nights {
            let v = s.night_offsets[n] + b * slots;
            if hdr[v + main] <= 0 {
                return None;
            }
            let night: i64 = s.non_zero_slots[..s.non_zero_count].iter().map(|&z| s.weights[z] * hdr[v + z] as i64).sum();
            s.night_units[n] = night;
            accommodation += night;
        }
    }
    rules::prepare_offers(h, req, lead);
    rules::prepare_packages(h, req);
    if !rules::extras_available(h, &req.scratch, &req.extra_codes[..req.extra_count], p, r, b) {
        return None;
    }
    let s = &mut req.scratch;
    let mut after_offers = accommodation;
    let mut mask = 0i64;
    let mut sold_room = r as i32;
    let mut sold_board = b as i32;
    if s.eligible_count > 0 {
        s.offer_rooms_ok = rooms_ok;
        after_offers = rules::apply_offers(h, s, nights, p, r, b, accommodation);
        mask = s.offer_mask;
        if s.upgrade_room >= 0 {
            sold_room = s.upgrade_room;
            line = rules::plan_room_line(h, p, sold_room as usize, s, d0, nights, units);
            inventory = s.line_status;
        }
        if s.upgrade_board >= 0 {
            sold_board = s.upgrade_board;
        }
    }
    let packages = rules::package_units(h, s, p, r, b);
    let net = rules::net_cents(h, p, (after_offers + packages) * units as i64);
    Some(RoomValue {
        net,
        tourist_tax: rules::tourist_tax(h, req),
        offers: mask,
        line,
        room: sold_room,
        board: sold_board,
        on_request: inventory == AVAILABLE_ON_REQUEST,
    })
}
