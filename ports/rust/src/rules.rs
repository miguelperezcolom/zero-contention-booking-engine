//! Rules of the search (Rules.java), over the packed layout of [`HotelSnapshot`]. Free functions,
//! allocation-free; working state lives in the request's [`Scratch`].
//!
//! Integer semantics follow Java exactly: `i64` money in units of 10^-4 cent, truncating division,
//! shifts masked to 0..63 where Java masks them implicitly.

use crate::limits::*;
use crate::request::{Audience, Scratch, SearchRequest};
use crate::snapshot::*;

pub const UNAVAILABLE: i32 = -1;
pub const AVAILABLE: i32 = 0;
pub const AVAILABLE_ON_REQUEST: i32 = 1;

// ==================================================================== bitsets (Bits.java)

#[inline]
fn bit(w: &[i64], base: usize, i: usize) -> bool {
    (w[base + (i >> 6)] as u64) & (1u64 << (i & 63)) != 0
}

/// True if any bit in `[from, to)` is set; requires `from < to`.
#[inline]
fn any_set(w: &[i64], base: usize, from: usize, to: usize) -> bool {
    let fw = from >> 6;
    let lw = (to - 1) >> 6;
    let first_mask = u64::MAX << (from & 63);
    let last_mask = u64::MAX >> (63 - ((to - 1) & 63));
    if fw == lw {
        return (w[base + fw] as u64) & first_mask & last_mask != 0;
    }
    if (w[base + fw] as u64) & first_mask != 0 {
        return true;
    }
    if w[base + fw + 1..base + lw].iter().any(|&x| x != 0) {
        return true;
    }
    (w[base + lw] as u64) & last_mask != 0
}

// ==================================================================== hotel level

/// Stay inside the horizon and no hotel stop sales on any night: the day index of the arrival.
#[inline]
pub fn open_day_index(h: &HotelSnapshot, check_in: i32, nights: i32) -> Option<usize> {
    let d0 = check_in - h.first_day;
    if d0 < 0 || d0 + nights > h.days {
        return None;
    }
    let d0 = d0 as usize;
    if any_set(&h.bits, 0, d0, d0 + nights as usize) {
        return None;
    }
    Some(d0)
}

/// Inserts band `c` keeping the oldest (highest band) first.
#[inline]
fn insert_band(bands: &mut [i32], children: &mut usize, c: i32) {
    let mut j = *children;
    *children += 1;
    while j > 0 && bands[j - 1] < c {
        bands[j] = bands[j - 1];
        j -= 1;
    }
    bands[j] = c;
}

/// Classifies the guests with the hotel's age policy (bands oldest first) and counts tax payers.
pub fn classify(h: &HotelSnapshot, req: &mut SearchRequest) {
    let s = &mut req.scratch;
    let mut adults = req.adults;
    let mut children = 0usize;
    let mut infants = 0;
    let mut payers = req.adults;
    for &age in &req.child_ages[..req.child_count] {
        if age >= h.tax_min_age {
            payers += 1;
        }
        match h.age_class(age) {
            -2 => adults += 1,
            -1 => infants += 1,
            c => insert_band(&mut s.child_bands, &mut children, c),
        }
    }
    s.eff_adults = adults;
    s.eff_children = children as i32;
    s.eff_infants = infants;
    s.tax_payers = payers;
    hotel_price_classes(s);
}

/// Prices use the hotel's classification (plans without their own bands).
fn hotel_price_classes(s: &mut Scratch) {
    s.price_adults = s.eff_adults;
    s.price_children = s.eff_children;
    s.price_infants = s.eff_infants;
    let n = s.eff_children as usize;
    s.price_bands[..n].copy_from_slice(&s.child_bands[..n]);
    s.price_class_of = -1;
}

/// Classification for the prices of plan `p` (model v3 §2): the plan's own bands if it has them,
/// else the hotel's. Occupancy and inventory always use the hotel's.
pub fn price_classes(h: &HotelSnapshot, p: usize, adults: i32, ages: &[i32], s: &mut Scratch) {
    let o = h.plan_base as usize + p * PLAN_STRIDE;
    let hdr = &h.hdr;
    let own = hdr[o + PL_OWN_BANDS];
    if own == 0 {
        if s.price_class_of != -1 {
            hotel_price_classes(s);
        }
        return;
    }
    if s.price_class_of == p as i32 {
        return;
    }
    let infant_max = hdr[o + PL_INFANT_MAX];
    let mut adults = adults;
    let mut children = 0usize;
    let mut infants = 0;
    for &age in ages {
        let mut c = -2;
        if age <= infant_max {
            c = -1;
        } else {
            for k in 0..own {
                if age <= hdr[o + PL_BAND_TO + k as usize] {
                    c = k;
                    break;
                }
            }
        }
        match c {
            -2 => adults += 1,
            -1 => infants += 1,
            c => insert_band(&mut s.price_bands, &mut children, c),
        }
    }
    s.price_adults = adults;
    s.price_children = children as i32;
    s.price_infants = infants;
    s.price_class_of = p as i32;
}

// ==================================================================== room level (shared by plans)

#[inline]
pub fn occupancy_fits(h: &HotelSnapshot, r: usize, adults: i32, children: i32, infants: i32) -> bool {
    let room = &h.hdr[r * ROOM_STRIDE..(r + 1) * ROOM_STRIDE];
    if adults < room[RM_MIN_ADULTS] || adults > room[RM_MAX_ADULTS] || children > room[RM_MAX_CHILDREN]
        || infants > room[RM_MAX_INFANTS] {
        return false;
    }
    let occupancy = adults + children;
    if occupancy < room[RM_MIN_OCC] || occupancy > room[RM_MAX_OCC] {
        return false;
    }
    let allowed = h.masks[r] as u64;
    allowed == 0 || (adults < 8 && children < 8 && allowed & (1u64 << (8 * adults + children)) != 0)
}

/// Inventory of one line over the stay for `units` rooms (range checks on the bitsets first).
/// A plan limited to a share of the pool sees `units * share_bp / BP` (rounded down).
#[inline(always)] // hot in engine::search: keep it inlined as search grows (v3 lost it)
pub fn line_inventory(h: &HotelSnapshot, line: usize, d0: usize, nights: usize, units: i32, share_bp: i32) -> i32 {
    let bits = &h.bits;
    let w = line * h.words as usize;
    let end = d0 + nights;
    let base = line * h.days as usize + d0;
    let allotment = &h.allotment[base..base + nights];
    let free_sale_at = h.bits_free_sale as usize + w;
    let on_request_at = h.bits_on_request as usize + w;
    let special = h.fast.line_special[line];       // most lines are plain allotment every night
    let free_sale = special && any_set(bits, free_sale_at, d0, end);
    let on_request = special && any_set(bits, on_request_at, d0, end);
    let share = (share_bp as i64) < BP;
    let avail = |a: i16| if share { (a as i64 * share_bp as i64 / BP) as i32 } else { a as i32 };
    if !free_sale && !on_request {
        // the common case: plain allotment
        return if allotment.iter().all(|&a| avail(a) >= units) { AVAILABLE } else { UNAVAILABLE };
    }
    let mut status = AVAILABLE;
    for (i, &a) in allotment.iter().enumerate() {
        let d = d0 + i;
        if free_sale && bit(bits, free_sale_at, d) {
            continue;
        }
        if on_request && bit(bits, on_request_at, d) {
            status = AVAILABLE_ON_REQUEST;
            continue;
        }
        if avail(a) < units {
            return UNAVAILABLE;
        }
    }
    status
}

/// The inventory line that sells room `r` to plan `p` for the classified occupancy, or -1; its
/// status goes to `s.line_status`.
#[allow(clippy::too_many_arguments)]
pub fn plan_room_line(h: &HotelSnapshot, p: usize, r: usize, s: &mut Scratch, d0: usize, nights: usize, units: i32) -> i32 {
    let o = h.plan_base as usize + p * PLAN_STRIDE;
    pool_room_line(h, h.hdr[o + PL_POOL] as usize, r, s, d0, nights, units, h.hdr[o + PL_SHARE])
}

/// The line of `pool` that sells room `r`: the first of the pool's lines for the room whose use
/// allows the occupancy; if it cannot sell the stay, its fallbacks in turn. A pool bound to the
/// house also needs the house to have the room. Room stop sales close every pool.
#[allow(clippy::too_many_arguments)]
#[inline(always)] // hot in engine::search: keep it inlined as search grows (v3 lost it)
pub fn pool_room_line(h: &HotelSnapshot, pool: usize, r: usize, s: &mut Scratch, d0: usize, nights: usize, units: i32,
                      share_bp: i32) -> i32 {
    if h.fast.room_stops[r] && any_set(&h.bits, h.bits_room_stop as usize + r * h.words as usize, d0, d0 + nights) {
        s.line_status = UNAVAILABLE;
        return -1;
    }
    let mut line = matching_line(h, pool, r, s.eff_adults, s.eff_children);
    let mut hop = 0;
    while line >= 0 && hop <= MAX_FALLBACK_HOPS {
        let mut status = line_inventory(h, line as usize, d0, nights, units, share_bp);
        if status != UNAVAILABLE {
            if pool != 0 && h.pool_flags[pool] & POOL_BOUND_TO_HOUSE != 0 {
                let house = matching_line(h, 0, r, s.eff_adults, s.eff_children);
                let house_status = if house < 0 {
                    UNAVAILABLE
                } else {
                    line_inventory(h, house as usize, d0, nights, units, BP as i32)
                };
                if house_status == UNAVAILABLE {
                    break;
                }
                status = status.max(house_status);
            }
            s.line_status = status;
            return line;
        }
        line = h.line_fallback[line as usize] as i32;
        hop += 1;
    }
    s.line_status = UNAVAILABLE;
    -1
}

/// First line of (pool, room) whose use allows the occupancy, or -1.
#[inline(always)] // hot in engine::search: keep it inlined as search grows (v3 lost it)
pub fn matching_line(h: &HotelSnapshot, pool: usize, r: usize, adults: i32, children: i32) -> i32 {
    let direct = h.fast.pool_room_direct[pool * h.rooms as usize + r];
    if direct >= 0 {
        return direct as i32;                          // the first line takes any occupancy (always, in v2-shaped data)
    }
    let bit = if adults < 8 && children < 8 { 1u64 << (8 * adults + children) } else { 0 };
    let at = pool * h.rooms as usize + r;
    for k in h.pool_room_start[at] as usize..h.pool_room_start[at + 1] as usize {
        let line = h.line_order[k] as usize;
        let mask = h.use_masks[h.line_use[line] as usize] as u64;
        if mask == 0 || mask & bit != 0 {
            return line as i32;
        }
    }
    -1
}

// ==================================================================== plan level

/// Audience of a plan (model-v3 §4): client and client group (0 = any), agent type, sale scope,
/// channel, market and sell window (epoch minutes).
#[inline(always)] // hot in engine::search: keep it inlined as search grows (v3 lost it)
pub fn plan_sellable(h: &HotelSnapshot, p: usize, a: &Audience) -> bool {
    let o = h.plan_base as usize + p * PLAN_STRIDE;
    let hdr = &h.hdr;
    let masks = &h.masks;
    let client = hdr[o + PL_CLIENT];
    let group = hdr[o + PL_CLIENT_GROUP];
    (masks[h.mask_plan_channels as usize + p] as u64) & (1u64 << a.channel) != 0
        && (masks[h.mask_plan_markets as usize + p * MARKET_WORDS + (a.market as usize >> 6)] as u64)
            & (1u64 << (a.market & 63)) != 0
        && (client == 0 || client == a.client)
        && (group == 0 || group == a.client_group)
        && (masks[h.mask_plan_agent_types as usize + p] as u64) & (1u64 << a.agent_type) != 0
        && (masks[h.mask_plan_sale_scopes as usize + p] as u64) & (1u64 << a.sale_scope) != 0
        && a.booking_minute >= hdr[o + PL_SELL_FROM]
        && a.booking_minute < hdr[o + PL_SELL_TO]
}

/// All restrictions of a plan and room for the stay (model-v2 §6). A restriction set is checked
/// once per run of consecutive nights sharing it (release grows with the night).
#[inline(always)] // hot in engine::search: keep it inlined as search grows (v3 lost it)
pub fn restrictions_ok(h: &HotelSnapshot, p: usize, r: usize, d0: usize, nights: usize, lead: i32, channel: i32) -> bool {
    let cal = &h.cal;
    let hdr = &h.hdr;
    let rs_base = h.rs_base as usize;
    let days = h.days as usize;
    let row = ((p * h.rooms as usize + r) * days) * 2;
    let nights_i = nights as i32;
    let arrival = cal[row + d0 * 2 + 1] as usize;
    if arrival != 0 {
        let o = rs_base + arrival * RS_STRIDE;
        if hdr[o + RS_FLAGS] & RS_CTA != 0 {
            return false;
        }
        let max = hdr[o + RS_MAX_LOS_ARRIVAL];
        if nights_i < hdr[o + RS_MIN_LOS_ARRIVAL] || (max != 0 && nights_i > max) {
            return false;
        }
        if nights <= 8 && hdr[o + RS_LOS_MASK] & (1 << (nights - 1)) != 0 {
            return false;
        }
        let max_adv = hdr[o + RS_MAX_ADVANCE];
        if max_adv != 0 && lead > max_adv {
            return false;
        }
    }
    let channel_bit = 1u64 << channel;
    let mut previous = -1i32;
    let stay = &cal[row + d0 * 2..row + (d0 + nights) * 2];
    for (i, pair) in stay.chunks_exact(2).enumerate() {
        let s = pair[1] as i32;
        if s == previous || s == 0 {
            previous = s;
            continue; // same set as the night before, or fully open
        }
        previous = s;
        let s = s as usize;
        let o = rs_base + s * RS_STRIDE;
        let flags = hdr[o + RS_FLAGS];
        if flags & RS_CLOSED != 0
            || (flags & RS_HAS_CHANNELS != 0 && (h.masks[h.mask_closed_channels as usize + s] as u64) & channel_bit != 0) {
            return false;
        }
        let max = hdr[o + RS_MAX_THROUGH];
        if nights_i < hdr[o + RS_MIN_THROUGH] || (max != 0 && nights_i > max) {
            return false;
        }
        if lead + (i as i32) < hdr[o + RS_MIN_ADVANCE] {
            return false;
        }
    }
    let departure = d0 + nights;
    if departure < days {
        let s = cal[row + departure * 2 + 1] as usize;
        if hdr[rs_base + s * RS_STRIDE + RS_FLAGS] & RS_CTD != 0 {
            return false;
        }
    }
    true
}

// ==================================================================== prices

/// Slot weights (basis points) of plan `p`, room `r` for the occupancy (`adults` and child
/// `ages` of the request, classified for the plan) into `s.weights` / `s.non_zero_slots`.
/// Returns the main slot (not for sale when its price is <= 0), or -1 if the plan cannot price it.
#[inline(always)] // hot in engine::search: keep it inlined as search grows (v3 lost it)
pub fn weights(h: &HotelSnapshot, p: usize, r: usize, adults: i32, ages: &[i32], s: &mut Scratch) -> i32 {
    price_classes(h, p, adults, ages, s);
    let hdr = &h.hdr;
    let o = h.plan_base as usize + p * PLAN_STRIDE;
    let slots = hdr[o + PL_SLOTS] as usize;
    let w = &mut s.weights;
    w[..slots].fill(0);
    let adults = s.price_adults;
    let bands = &s.price_bands[..s.price_children as usize];
    let infants = s.price_infants as i64;
    let main: i32;
    match hdr[o + PL_MODE] {
        0 => {
            // PER_ROOM
            main = 0;
            w[0] = BP;
            let mut extra = (adults - hdr[r * ROOM_STRIDE + RM_INCLUDED]).max(0) as i64 * BP;
            for &b in bands {
                extra += hdr[o + PL_CHILD_PCT + b as usize] as i64;
            }
            extra += infants * hdr[o + PL_INFANT_PCT] as i64;
            w[1] = extra;
        }
        1 => {
            // PER_PERSON
            main = 0;
            let mut f = 0i64;
            if adults == 1 {
                f += hdr[o + PL_ADULT_FACTOR] as i64;
            } else {
                for a in 1..=adults {
                    f += hdr[o + PL_ADULT_FACTOR + a.min(4) as usize] as i64;
                }
            }
            for (c, &b) in bands.iter().enumerate() {
                f += hdr[o + PL_CHILD_FACTOR + b as usize * 2 + if c == 0 { 0 } else { 1 }] as i64;
            }
            f += infants * hdr[o + PL_INFANT_FACTOR] as i64;
            w[0] = f;
        }
        3 => {
            // POSITIONAL: every occupied position weighs 1
            let flags = hdr[o + PL_POS_FLAGS];
            if flags & POS_SINGLE_USE != 0 && adults == 1 && bands.is_empty() {
                main = 1; // a lone adult pays the single-use price
                w[1] = BP;
            } else {
                main = if flags & POS_PER_UNIT != 0 { 0 } else { 2 };
                if main == 0 {
                    w[0] = BP;
                }
                for a in 1..=adults as usize {
                    w[1 + a.min(POS_ADULTS)] += BP;
                }
                for (c, &b) in bands.iter().enumerate() {
                    w[2 + POS_ADULTS + b as usize * POS_CHILDREN + c.min(POS_CHILDREN - 1)] += BP;
                }
            }
            if infants > 0 {
                w[slots - 1] += infants * BP;
            }
        }
        _ => {
            // OCCUPANCY_TABLE
            main = adults.min(5) - 1;
            w[main as usize] = BP;
            if adults > 5 {
                w[5] = (adults - 5) as i64 * BP;
            }
            for &b in bands {
                w[6 + b as usize] += BP;
            }
        }
    }
    let mut n = 0;
    for k in 0..slots {
        if w[k] != 0 {
            s.non_zero_slots[n] = k;
            n += 1;
        }
    }
    s.non_zero_count = n;
    main
}

/// hdr offset of the tariff of each night for a plan and room, board 0: read once, reused by
/// every board.
#[inline(always)] // hot in engine::search: keep it inlined as search grows (v3 lost it)
pub fn night_offsets(h: &HotelSnapshot, p: usize, r: usize, d0: usize, nights: usize, s: &mut Scratch) {
    let o = h.plan_base as usize + p * PLAN_STRIDE;
    let tariffs = h.hdr[o + PL_TARIFFS] as usize;
    let width = h.boards as usize * h.hdr[o + PL_SLOTS] as usize;
    let at = ((p * h.rooms as usize + r) * h.days as usize + d0) * 2;
    let stay = &h.cal[at..at + nights * 2];
    for (out, pair) in s.night_offsets[..nights].iter_mut().zip(stay.chunks_exact(2)) {
        *out = tariffs + pair[0] as usize * width;
    }
}

/// Weekday of an epoch day, Monday = 0.
#[inline]
pub fn weekday(epoch_day: i32) -> i32 {
    (epoch_day + 3).rem_euclid(7)
}

/// Per package: nights of the stay it is charged on, times it is charged (0 = not, 1 =
/// mandatory, n = extra asked n times), amount per night and per stay for the occupancy.
pub fn prepare_packages(h: &HotelSnapshot, req: &mut SearchRequest) {
    let n = req.nights;
    let s = &mut req.scratch;
    let occupancy_bit = if s.eff_adults < 8 && s.eff_children < 8 { 1u64 << (8 * s.eff_adults + s.eff_children) } else { 0 };
    for k in 0..h.pkg_plans.len() {
        let mut qty = 1;
        let extra = h.pkg_extra[k];
        if extra != 0 {
            qty = 0;
            for i in 0..req.extra_count {
                if req.extra_codes[i] == extra {
                    qty = req.extra_quantities[i];
                }
            }
        }
        let mut count = 0;
        let occ = h.pkg_occupancy[k] as u64;
        if qty > 0 && (occ == 0 || occ & occupancy_bit != 0) {
            count = (0..n).filter(|&i| package_on_night(h, k, req.check_in + i, i, n)).count() as i32;
        }
        s.package_nights[k] = count;
        s.package_qty[k] = qty;
        let mut per_night = h.pkg_per_room[k] as i64 + s.eff_adults as i64 * h.pkg_per_adult[k] as i64
            + s.eff_children as i64 * h.pkg_per_child[k] as i64 + s.eff_infants as i64 * h.pkg_per_infant[k] as i64;
        for c in 0..s.eff_children as usize {
            per_night += h.pkg_per_band[k * MAX_BANDS + s.child_bands[c] as usize] as i64;
        }
        s.package_per_night[k] = per_night;
        s.package_per_stay[k] = h.pkg_flat[k] as i64 + (s.eff_adults + s.eff_children) as i64 * h.pkg_flat_per_guest[k] as i64;
    }
}

pub fn package_on_night(h: &HotelSnapshot, k: usize, date: i32, i: i32, nights: i32) -> bool {
    if date < h.pkg_from[k] || date >= h.pkg_to[k] {
        return false;
    }
    match h.pkg_rhythm[k] {
        1 => i == 0,          // ARRIVAL_NIGHT
        2 => i == nights - 1, // LAST_NIGHT
        3 => (h.pkg_weekdays[k] as i32) & (1 << weekday(date)) != 0,
        _ => true,            // EVERY_NIGHT
    }
}

#[inline]
fn package_applies(h: &HotelSnapshot, k: usize, p: usize, r: usize, b: usize) -> bool {
    (h.pkg_plans[k] as u64) & (1 << p) != 0 && (h.pkg_rooms[k] as u64) & (1 << r) != 0
        && (h.pkg_boards[k] as i32) & (1 << b) != 0
}

/// Whether package `k` is charged to (plan, room, board): offered in the stay, mandatory or asked for, in scope.
#[inline]
pub fn package_active(h: &HotelSnapshot, s: &Scratch, k: usize, p: usize, r: usize, b: usize) -> bool {
    s.package_nights[k] > 0 && package_applies(h, k, p, r, b)
}

/// Every extra the request asks for (`codes`) can be provided with (plan, room, board).
pub fn extras_available(h: &HotelSnapshot, s: &Scratch, codes: &[i32], p: usize, r: usize, b: usize) -> bool {
    codes.iter().all(|&code| {
        (0..h.pkg_plans.len()).any(|k| h.pkg_extra[k] == code && package_active(h, s, k, p, r, b))
    })
}

/// Package amount for one room of the stay, in units of 10^-4 cent.
pub fn package_units(h: &HotelSnapshot, s: &Scratch, p: usize, r: usize, b: usize) -> i64 {
    let mut total = 0i64;
    for k in 0..h.pkg_plans.len() {
        if !package_active(h, s, k, p, r, b) {
            continue;
        }
        total += (s.package_per_night[k] * s.package_nights[k] as i64 + s.package_per_stay[k]) * s.package_qty[k] as i64;
    }
    total * BP
}

// ==================================================================== offers

/// Offers eligible for this request (conditions, travel window and weekdays overlapping the
/// stay), their nights, and an upper bound of the possible discount.
pub fn prepare_offers(h: &HotelSnapshot, req: &mut SearchRequest, lead: i32) {
    let n = req.nights;
    let mut count = 0;
    let mut best_single_bp = 0i64;
    let mut best_single_fixed = 0i64;
    let mut combo_remaining = BP;
    let mut combo_fixed = 0i64;
    let start_weekday = weekday(req.check_in);
    let mut group_bp = 0i64; // the non-combinable group being summed
    let mut group_fixed = 0i64;
    let mut group = -1i32;
    for o in 0..h.off_type.len() {
        if !offer_conditions(h, o, req, lead) {
            continue;
        }
        let from = 0i64.max(h.off_travel_from[o] as i64 - req.check_in as i64);
        let to = (n as i64).min(h.off_travel_to[o] as i64 - req.check_in as i64);
        if from >= to {
            continue;
        }
        let len = to - from;
        let mut nights_mask: u64 = (if len == 64 { u64::MAX } else { (1u64 << len) - 1 }) << from;
        let weekdays = h.off_weekdays[o] as i32;
        if weekdays != 0x7F {
            let mut left = nights_mask;
            while left != 0 {
                let i = left.trailing_zeros() as i32;
                left &= left - 1;
                if weekdays & (1 << ((start_weekday + i) % 7)) == 0 {
                    nights_mask &= !(1u64 << i);
                }
            }
            if nights_mask == 0 {
                continue;
            }
        }
        let effect = h.off_effect[o];
        if effect == 6 {
            continue; // POINTS: informative, only the valuation reads it
        }
        let s = &mut req.scratch;
        s.eligible_offers[count] = o;
        s.offer_nights[count] = nights_mask;
        count += 1;
        let mut bp = 0i64;
        let mut fixed = 0i64;
        let window = nights_mask.count_ones() as i64;
        match effect {
            0 => bp = h.off_value[o] as i64,
            1 => {
                let stay = h.off_stay[o] as i64;
                let free = window / stay * (stay - h.off_pay[o] as i64);
                bp = (free * BP + window - 1) / window; // rounded up: a bound never above the price
            }
            2 => fixed = h.off_value[o] as i64 * BP * window,
            3 => fixed = h.off_value[o] as i64 * BP,
            _ => {} // upgrades do not change the price
        }
        if h.off_combinable[o] {
            combo_remaining = combo_remaining * (BP - bp) / BP;
            combo_fixed += fixed;
        } else {
            // the benefits of one offer add up: bound the group by the sum of its benefits
            if h.off_group[o] as i32 != group {
                group = h.off_group[o] as i32;
                group_bp = 0;
                group_fixed = 0;
            }
            group_bp = BP.min(group_bp + bp);
            group_fixed += fixed;
            best_single_bp = best_single_bp.max(group_bp);
            best_single_fixed = best_single_fixed.max(group_fixed);
        }
    }
    let s = &mut req.scratch;
    s.eligible_count = count;
    s.bound_bp = best_single_bp.max(BP - combo_remaining);
    // apply rounds each night's percentage discount half up: one unit per night and offer of slack
    s.bound_fixed = best_single_fixed.max(combo_fixed) + n as i64 * count as i64;
}

/// Request-level conditions of an offer (model-v3 §9): channel, booking window, nights, advance,
/// buyer, promo code, loyalty tier, rooms in the request, guests per room, guest type, occupancy.
pub fn offer_conditions(h: &HotelSnapshot, o: usize, req: &SearchRequest, lead: i32) -> bool {
    let n = req.nights;
    let max_nights = h.off_max_nights[o] as i32;
    let max_advance = h.off_max_advance[o] as i32;
    (h.off_channels[o] as u64) & (1u64 << req.channel) != 0
        && req.booking_day >= h.off_book_from[o] && req.booking_day < h.off_book_to[o]
        && n >= h.off_min_nights[o] as i32 && (max_nights == 0 || n <= max_nights)
        && lead >= h.off_min_advance[o] as i32 && (max_advance < 0 || lead <= max_advance)
        && (h.fast.off_plain[o] || offer_conditions_v3(h, o, req))
}

/// The v3 conditions of an offer (buyer, promo, loyalty, rooms, guests, guest type, occupancy).
#[inline]
fn offer_conditions_v3(h: &HotelSnapshot, o: usize, req: &SearchRequest) -> bool {
    let s = &req.scratch;
    let guests = s.eff_adults + s.eff_children;
    let kids = s.eff_children + s.eff_infants > 0;
    let occupancy_bit = if s.eff_adults < 8 && s.eff_children < 8 { 1u64 << (8 * s.eff_adults + s.eff_children) } else { 0 };
    let max_rooms = h.off_max_rooms[o] as i32;
    let max_guests = h.off_max_guests[o] as i32;
    let guest_type = h.off_guest_type[o];
    let occupancy = h.off_occupancy[o] as u64;
    let client = h.off_client[o];
    let group = h.off_client_group[o];
    let promo = h.off_promo[o];
    req.rooms_in_request >= h.off_min_rooms[o] as i32 && (max_rooms == 0 || req.rooms_in_request <= max_rooms)
        && guests >= h.off_min_guests[o] as i32 && (max_guests == 0 || guests <= max_guests)
        && !(guest_type == 1 && !kids) && !(guest_type == 2 && kids)
        && (occupancy == 0 || occupancy & occupancy_bit != 0)
        && (client == 0 || client == req.client)
        && (group == 0 || group == req.client_group)
        && (h.off_agent_types[o] as u64) & (1u64 << req.agent_type) != 0
        && (h.off_sale_scopes[o] as u64) & (1u64 << req.sale_scope) != 0
        && (h.off_markets[o * MARKET_WORDS + (req.market as usize >> 6)] as u64) & (1u64 << (req.market & 63)) != 0
        && (promo == 0 || promo == req.promo)
        && (h.off_loyalty[o] as u64) & (1u64 << req.loyalty_tier) != 0
}

/// Applies the eligible offers to the nights in `s.night_units`: every non-combinable offer alone
/// (all its benefits together) and all combinable ones in cascade; keeps the cheapest outcome (on
/// a tie, the one with more upgrades) in `s.offer_mask`, `s.stay_discount`, `s.upgrade_room`,
/// `s.upgrade_board`. A room upgrade needs its room in `s.offer_rooms_ok`, else it is skipped.
/// Returns the accommodation units after the best outcome (never below zero).
#[allow(clippy::too_many_arguments)]
pub fn apply_offers(h: &HotelSnapshot, s: &mut Scratch, n: usize, p: usize, r: usize, b: usize, base_total: i64) -> i64 {
    apply_offers_impl::<false>(h, s, n, p, r, b, base_total)
}

/// [`apply_offers`] that also keeps the nights of the best outcome in `s.best_nights` (the
/// per-night breakdown of a valuation; Rules.applyOffers with `keepNights`).
#[allow(clippy::too_many_arguments)]
pub fn apply_offers_keeping_nights(h: &HotelSnapshot, s: &mut Scratch, n: usize, p: usize, r: usize, b: usize, base_total: i64)
    -> i64 {
    apply_offers_impl::<true>(h, s, n, p, r, b, base_total)
}

#[allow(clippy::too_many_arguments)]
#[inline(always)]
fn apply_offers_impl<const KEEP: bool>(h: &HotelSnapshot, s: &mut Scratch, n: usize, p: usize, r: usize, b: usize,
                                       base_total: i64) -> i64 {
    if KEEP {
        s.best_nights[..n].copy_from_slice(&s.night_units[..n]);
    }
    let mut best = base_total;
    let mut best_mask = 0i64;
    let mut best_stay = 0i64;
    let mut best_upgrades = 0;
    let mut best_room = -1i32;
    let mut best_board = -1i32;
    let plan_bit = 1u64 << p;
    let room_bit = 1u64 << r;
    let board_bit = 1i32 << b;
    let applies = |k: usize| {
        (h.off_plans[k] as u64) & plan_bit != 0 && (h.off_rooms[k] as u64) & room_bit != 0
            && (h.off_boards[k] as i32) & board_bit != 0
    };
    let mut any_combinable = false;
    let count = s.eligible_count;
    let mut e = 0;
    while e < count {
        let o = s.eligible_offers[e];
        if h.off_combinable[o] {
            any_combinable = true;
            e += 1;
            continue;
        }
        // one non-combinable offer: its eligible benefits are consecutive entries of one group
        let group = h.off_group[o];
        s.work[..n].copy_from_slice(&s.night_units[..n]);
        let mut stay = 0i64;
        let mut mask = 0i64;
        let mut upgrades = 0;
        let mut room = -1i32;
        let mut board = -1i32;
        while e < count && h.off_group[s.eligible_offers[e]] == group {
            let k = s.eligible_offers[e];
            let nights = s.offer_nights[e];
            e += 1;
            if !applies(k) {
                continue;
            }
            let target = h.off_target[k] as i32;
            match h.off_effect[k] {
                4 => {
                    if room >= 0 || target == r as i32 || (s.offer_rooms_ok >> target) & 1 == 0 {
                        continue;
                    }
                    room = target;
                    upgrades += 1;
                }
                5 => {
                    if board >= 0 || target == b as i32 {
                        continue;
                    }
                    board = target;
                    upgrades += 1;
                }
                _ => stay += apply(h, k, &mut s.work, nights),
            }
            mask |= 1i64 << k;
        }
        if mask == 0 {
            continue;
        }
        let total = (s.work[..n].iter().sum::<i64>() - stay).max(0);
        if total < best || (total == best && upgrades > best_upgrades) {
            best = total;
            best_mask = mask;
            best_stay = stay;
            best_upgrades = upgrades;
            best_room = room;
            best_board = board;
            if KEEP {
                s.best_nights[..n].copy_from_slice(&s.work[..n]);
            }
        }
    }
    if any_combinable {
        s.work[..n].copy_from_slice(&s.night_units[..n]);
        let mut stay = 0i64;
        let mut mask = 0i64;
        let mut upgrades = 0;
        let mut room = -1i32;
        let mut board = -1i32;
        for e in 0..count {
            let o = s.eligible_offers[e];
            if !h.off_combinable[o] || !applies(o) {
                continue;
            }
            let target = h.off_target[o] as i32;
            match h.off_effect[o] {
                4 => {
                    if room >= 0 || target == r as i32 || (s.offer_rooms_ok >> target) & 1 == 0 {
                        continue;
                    }
                    room = target;
                    upgrades += 1;
                }
                5 => {
                    if board >= 0 || target == b as i32 {
                        continue;
                    }
                    board = target;
                    upgrades += 1;
                }
                _ => stay += apply(h, o, &mut s.work, s.offer_nights[e]),
            }
            mask |= 1i64 << o;
        }
        let total = (s.work[..n].iter().sum::<i64>() - stay).max(0);
        if mask != 0 && (total < best || (total == best && upgrades > best_upgrades)) {
            best = total;
            best_mask = mask;
            best_stay = stay;
            best_room = room;
            best_board = board;
            if KEEP {
                s.best_nights[..n].copy_from_slice(&s.work[..n]);
            }
        }
    }
    s.offer_mask = best_mask;
    s.stay_discount = best_stay;
    s.upgrade_room = best_room;
    s.upgrade_board = best_board;
    best
}

/// Applies one offer to the nights of `work` in `nights` (bit i = night i); returns its per-stay
/// discount (units).
fn apply(h: &HotelSnapshot, o: usize, work: &mut [i64], nights: u64) -> i64 {
    match h.off_effect[o] {
        0 => {
            // PERCENT, rounded at 10^-4 cent
            let bp = h.off_value[o] as i64;
            let mut left = nights;
            while left != 0 {
                let i = left.trailing_zeros() as usize;
                left &= left - 1;
                work[i] -= (work[i] * bp + BP / 2) / BP;
            }
            0
        }
        1 => {
            // FREE_NIGHTS: the cheapest nights of the window, ties -> the latest
            let stay = h.off_stay[o] as i32;
            let free = nights.count_ones() as i32 / stay * (stay - h.off_pay[o] as i32);
            let mut freed = 0u64;
            for _ in 0..free {
                let mut pick: Option<usize> = None;
                let mut left = nights;
                while left != 0 {
                    let i = left.trailing_zeros() as usize;
                    left &= left - 1;
                    if freed & (1 << i) == 0 && pick.is_none_or(|k| work[i] <= work[k]) {
                        pick = Some(i);
                    }
                }
                let k = pick.expect("free nights never exceed the window");
                freed |= 1 << k;
                work[k] = 0;
            }
            0
        }
        2 => {
            // FIXED_PER_NIGHT
            let off = h.off_value[o] as i64 * BP;
            let mut left = nights;
            while left != 0 {
                let i = left.trailing_zeros() as usize;
                left &= left - 1;
                work[i] = (work[i] - off).max(0);
            }
            0
        }
        _ => h.off_value[o] as i64 * BP, // FIXED_PER_STAY
    }
}

// ==================================================================== money

/// Units of 10^-4 cent to cents, half up (also below zero: floor division).
#[inline]
pub fn to_cents(units: i64) -> i64 {
    (units + BP / 2).div_euclid(BP)
}

/// Selling price before taxes, in cents, for a net total in cents; markup limited per stay.
#[inline(always)] // hot in engine::search: keep it inlined as search grows (v3 lost it)
pub fn selling(h: &HotelSnapshot, p: usize, channel: i32, net_cents: i64, rooms: i32) -> i64 {
    let o = h.plan_base as usize + p * PLAN_STRIDE;
    if h.hdr[o + PL_COMMERCIAL] != 0 || channel >= MAX_CHANNELS {
        return net_cents; // commissionable: the price is retail
    }
    let k = p * MAX_CHANNELS as usize + channel as usize;
    let mut markup = (net_cents * h.markup_bp[k] as i64 + BP / 2) / BP + h.markup_fixed[k] as i64 * rooms as i64;
    let min = h.hdr[o + PL_MARKUP_MIN] as i64;
    let max = h.hdr[o + PL_MARKUP_MAX] as i64;
    if markup < min {
        markup = min; // limits per stay (model-v3 §10)
    }
    if max != 0 && markup > max {
        markup = max;
    }
    net_cents + markup
}

/// Net of the stay in the hotel's currency: units of the plan's currency to cents, then the
/// exchange rate (parts per million).
#[inline]
pub fn net_cents(h: &HotelSnapshot, p: usize, units: i64) -> i64 {
    let cents = to_cents(units);
    let ppm = h.hdr[h.plan_base as usize + p * PLAN_STRIDE + PL_FX_PPM] as i64;
    if ppm == 1_000_000 { cents } else { (cents * ppm + 500_000) / 1_000_000 }
}

/// VAT on top of the selling price for plans priced without taxes (0 when included).
#[inline]
pub fn vat(h: &HotelSnapshot, p: usize, selling_cents: i64) -> i64 {
    let bp = h.hdr[h.plan_base as usize + p * PLAN_STRIDE + PL_VAT_BP] as i64;
    if bp == 0 { 0 } else { (selling_cents * bp + BP / 2) / BP }
}

/// Tourist tax in cents for the stay and all rooms.
pub fn tourist_tax(h: &HotelSnapshot, req: &SearchRequest) -> i64 {
    if h.tax_cents == 0 {
        return 0;
    }
    let nights = if h.tax_max_nights == 0 { req.nights } else { req.nights.min(h.tax_max_nights) };
    h.tax_cents as i64 * req.scratch.tax_payers as i64 * nights as i64 * req.rooms as i64
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn any_set_matches_naive() {
        let w = [0i64, 1 << 5, 0, i64::MIN];
        let naive = |f: usize, t: usize| (f..t).any(|i| bit(&w, 0, i));
        for f in 0..256 {
            for t in f + 1..=256 {
                assert_eq!(any_set(&w, 0, f, t), naive(f, t), "[{f},{t})");
            }
        }
    }

    #[test]
    fn weekday_monday_zero() {
        assert_eq!(weekday(0), 3); // 1970-01-01 was a Thursday
        assert_eq!(weekday(-1), 2);
    }
}
