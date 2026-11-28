//! Availability and pricing search (SearchEngine.java). Stateless: any number of threads share
//! the catalog, each with its own [`SearchRequest`] and [`SearchResult`].
//!
//! Hot path contract, as in Java: one atomic load of the catalog, no locks, no allocation. Cheap
//! discards first, prices last; offers only for candidates that can still win; the tourist tax
//! only for the winner.

use crate::catalog::{Catalog, CatalogRef};
use crate::limits::*;
use crate::request::SearchRequest;
use crate::result::{SearchResult, ON_REQUEST, REFUNDABLE};
use crate::rules::{self, AVAILABLE_ON_REQUEST, UNAVAILABLE};
use crate::snapshot::*;

/// Searches the current catalog of `catalog` (one atomic load).
pub fn search_ref(catalog: &CatalogRef, req: &mut SearchRequest, out: &mut SearchResult) -> usize {
    let cat = catalog.load();
    search(&cat, req, out)
}

/// Fills `out` with the cheapest option (selling price before taxes) of every available hotel of
/// the destination, in catalog order. Returns the number of hotels with an option.
pub fn search(cat: &Catalog, req: &mut SearchRequest, out: &mut SearchResult) -> usize {
    out.clear();
    let lead = req.check_in - req.booking_day;
    if lead < 0 {
        return 0; // arrival in the past
    }
    for &hi in cat.hotels_of(req.destination_id) {
        search_hotel(&cat.hotels[hi as usize], hi as usize, req, lead, out);
    }
    out.size()
}

fn search_hotel(h: &HotelSnapshot, hi: usize, req: &mut SearchRequest, lead: i32, out: &mut SearchResult) {
    let Some(d0) = rules::open_day_index(h, req.check_in, req.nights) else {
        return;
    };
    let nights = req.nights as usize;
    rules::classify(h, req);
    let units = req.rooms;
    let channel = req.channel;

    // rooms: occupancy and shared inventory, once for every plan
    let mut rooms_ok = 0u64;
    let mut rooms_on_request = 0u64;
    {
        let s = &req.scratch;
        for r in 0..h.rooms as usize {
            if !rules::occupancy_fits(h, r, s.eff_adults, s.eff_children, s.eff_infants) {
                continue;
            }
            let status = rules::inventory(h, r, d0, nights, units);
            if status == UNAVAILABLE {
                continue;
            }
            rooms_ok |= 1 << r;
            if status == AVAILABLE_ON_REQUEST {
                rooms_on_request |= 1 << r;
            }
        }
    }
    if rooms_ok == 0 {
        return;
    }
    if !h.off_type.is_empty() {
        rules::prepare_offers(h, req, lead);
    } else {
        req.scratch.eligible_count = 0;
    }
    let packages = !h.pkg_plans.is_empty();
    if packages {
        rules::prepare_packages(h, req);
    }

    // from here on the scratch is borrowed mutably: the query is read through these copies
    let (market, booking_day) = (req.market, req.booking_day);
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
    let mut best_net = 0i64;
    let mut best_offers = 0i64;
    let mut best_key = i32::MAX; // (plan, room, board): ties keep catalog order

    // cheapest plans, rooms and boards first: a good winner early lets the bounds prune the rest
    for &p in &hdr[h.plan_order_base as usize..][..h.plans as usize] {
        let p = p as usize;
        if !rules::plan_sellable(h, p, channel, market, booking_day) {
            continue;
        }
        let plan_at = h.plan_base as usize + p * PLAN_STRIDE;
        let slots = hdr[plan_at + PL_SLOTS] as usize;
        let room_order = &hdr[hdr[plan_at + PL_ROOM_ORDER] as usize..][..rooms];
        let board_order = &hdr[hdr[plan_at + PL_BOARD_ORDER] as usize..][..boards];
        let block_min = hdr[plan_at + PL_BLOCK_MIN] as usize;
        for &r in room_order {
            let r = r as usize;
            if rooms_ok & (1 << r) == 0 {
                continue;
            }
            let main = rules::weights(h, p, r, s);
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
                if rules::selling(h, p, channel, rules::to_cents(lower * units as i64), units) > best_selling {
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
                if offers {
                    // offers only if the best they could do might beat the current winner
                    let lower = (accommodation * keep_bp / BP - minus_fixed).max(0);
                    let lower_selling = rules::selling(h, p, channel, rules::to_cents((lower + package_units) * units as i64), units);
                    if lower_selling <= best_selling {
                        accommodation = rules::apply_offers(h, s, nights, p, r, b, accommodation);
                        mask = s.offer_mask;
                    }
                }
                let net = rules::to_cents((accommodation + package_units) * units as i64);
                let selling = rules::selling(h, p, channel, net, units);
                let key = (p as i32 * MAX_ROOM_TYPES + r as i32) * 8 + b as i32;
                if selling < best_selling || (selling == best_selling && key < best_key) {
                    best_selling = selling; // cheapest wins; ties keep the lower plan, room, board
                    best_net = net;
                    best_offers = mask;
                    best_key = key;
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
    let mut flags = if (rooms_on_request >> best_room) & 1 != 0 { ON_REQUEST } else { 0 };
    if hdr[h.plan_base as usize + best_plan * PLAN_STRIDE + PL_REFUNDABLE] != 0 {
        flags |= REFUNDABLE;
    }
    out.add(hi, h.hotel_id, best_plan, best_room, best_board, best_offers, best_net, best_selling,
            rules::tourist_tax(h, req), flags);
}
