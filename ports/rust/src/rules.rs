//! Rules of the search (Rules.java), over the packed layout of [`HotelSnapshot`]. Free functions,
//! allocation-free; working state lives in the request's [`Scratch`].
//!
//! Integer semantics follow Java exactly: `i64` money in units of 10^-4 cent, truncating division,
//! shifts masked to 0..63 where Java masks them implicitly.

use crate::limits::*;
use crate::request::{Scratch, SearchRequest};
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
            c => {
                let mut j = children; // keep the oldest (highest band) first
                children += 1;
                while j > 0 && s.child_bands[j - 1] < c {
                    s.child_bands[j] = s.child_bands[j - 1];
                    j -= 1;
                }
                s.child_bands[j] = c;
            }
        }
    }
    s.eff_adults = adults;
    s.eff_children = children as i32;
    s.eff_infants = infants;
    s.tax_payers = payers;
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

/// Inventory of a room type over the stay for `units` rooms (range checks on the bitsets first).
#[inline]
pub fn inventory(h: &HotelSnapshot, r: usize, d0: usize, nights: usize, units: i32) -> i32 {
    let bits = &h.bits;
    let w = r * h.words as usize;
    let end = d0 + nights;
    if any_set(bits, h.bits_room_stop as usize + w, d0, end) {
        return UNAVAILABLE;
    }
    let base = r * h.days as usize + d0;
    let allotment = &h.allotment[base..base + nights];
    let free_sale_at = h.bits_free_sale as usize + w;
    let on_request_at = h.bits_on_request as usize + w;
    let free_sale = any_set(bits, free_sale_at, d0, end);
    let on_request = any_set(bits, on_request_at, d0, end);
    if !free_sale && !on_request {
        // the common case: plain allotment
        return if allotment.iter().all(|&a| a as i32 >= units) { AVAILABLE } else { UNAVAILABLE };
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
        if (a as i32) < units {
            return UNAVAILABLE;
        }
    }
    status
}

// ==================================================================== plan level

#[inline]
pub fn plan_sellable(h: &HotelSnapshot, p: usize, channel: i32, market: i32, booking_day: i32) -> bool {
    let o = h.plan_base as usize + p * PLAN_STRIDE;
    (h.masks[h.mask_plan_channels as usize + p] as u64) & (1u64 << channel) != 0
        && (h.masks[h.mask_plan_markets as usize + p] as u64) & (1u64 << market) != 0
        && booking_day >= h.hdr[o + PL_SELL_FROM]
        && booking_day < h.hdr[o + PL_SELL_TO]
}

/// All restrictions of a plan and room for the stay (model-v2 §6). A restriction set is checked
/// once per run of consecutive nights sharing it (release grows with the night).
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

/// Slot weights (basis points) of plan `p`, room `r` for the classified occupancy into
/// `s.weights` / `s.non_zero_slots`. Returns the main slot (not for sale when its price is <= 0).
pub fn weights(h: &HotelSnapshot, p: usize, r: usize, s: &mut Scratch) -> usize {
    let hdr = &h.hdr;
    let o = h.plan_base as usize + p * PLAN_STRIDE;
    let slots = hdr[o + PL_SLOTS] as usize;
    let w = &mut s.weights;
    w[..slots].fill(0);
    let adults = s.eff_adults;
    let bands = &s.child_bands[..s.eff_children as usize];
    let infants = s.eff_infants as i64;
    let main;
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
        _ => {
            // OCCUPANCY_TABLE
            main = (adults.min(5) - 1) as usize;
            w[main] = BP;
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
#[inline]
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

/// Nights of the stay each package is charged on (independent of plan, room and board).
pub fn prepare_packages(h: &HotelSnapshot, req: &mut SearchRequest) {
    let n = req.nights;
    for k in 0..h.pkg_plans.len() {
        req.scratch.package_nights[k] = (0..n).filter(|&i| package_on_night(h, k, req.check_in + i, i, n)).count() as i32;
    }
}

fn package_on_night(h: &HotelSnapshot, k: usize, date: i32, i: i32, nights: i32) -> bool {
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

/// Package amount for one room of the stay, in units of 10^-4 cent.
pub fn package_units(h: &HotelSnapshot, s: &Scratch, p: usize, r: usize, b: usize) -> i64 {
    let mut total = 0i64;
    for k in 0..h.pkg_plans.len() {
        let count = s.package_nights[k];
        if count == 0 || !package_applies(h, k, p, r, b) {
            continue;
        }
        let per_night = h.pkg_per_room[k] as i64 + s.eff_adults as i64 * h.pkg_per_adult[k] as i64
            + s.eff_children as i64 * h.pkg_per_child[k] as i64;
        total += per_night * count as i64 + h.pkg_flat[k] as i64;
    }
    total * BP
}

// ==================================================================== offers

/// Offers eligible for this request, their night ranges and an upper bound of the discount.
pub fn prepare_offers(h: &HotelSnapshot, req: &mut SearchRequest, lead: i32) {
    let n = req.nights;
    let s = &mut req.scratch;
    let mut count = 0;
    let mut best_single_bp = 0i64;
    let mut best_single_fixed = 0i64;
    let mut combo_remaining = BP;
    let mut combo_fixed = 0i64;
    for o in 0..h.off_type.len() {
        let max_nights = h.off_max_nights[o] as i32;
        let max_advance = h.off_max_advance[o] as i32;
        if (h.off_channels[o] as u64) & (1u64 << req.channel) == 0
            || req.booking_day < h.off_book_from[o] || req.booking_day >= h.off_book_to[o]
            || n < h.off_min_nights[o] as i32 || (max_nights != 0 && n > max_nights)
            || lead < h.off_min_advance[o] as i32 || (max_advance >= 0 && lead > max_advance) {
            continue;
        }
        let from = 0i64.max(h.off_travel_from[o] as i64 - req.check_in as i64);
        let to = (n as i64).min(h.off_travel_to[o] as i64 - req.check_in as i64);
        if from >= to {
            continue;
        }
        let (i0, i1) = (from as usize, to as usize);
        s.eligible_offers[count] = o;
        s.offer_first_night[count] = i0;
        s.offer_end_night[count] = i1;
        count += 1;
        let mut bp = 0i64;
        let mut fixed = 0i64;
        let value = h.off_value[o] as i64;
        match h.off_effect[o] {
            0 => bp = value,
            1 => {
                let window = (i1 - i0) as i32;
                let stay = h.off_stay[o] as i32;
                let free = window / stay * (stay - h.off_pay[o] as i32);
                bp = free as i64 * BP / window as i64;
            }
            2 => fixed = value * BP * (i1 - i0) as i64,
            _ => fixed = value * BP,
        }
        if h.off_combinable[o] {
            combo_remaining = combo_remaining * (BP - bp) / BP;
            combo_fixed += fixed;
        } else {
            best_single_bp = best_single_bp.max(bp);
            best_single_fixed = best_single_fixed.max(fixed);
        }
    }
    s.eligible_count = count;
    s.bound_bp = best_single_bp.max(BP - combo_remaining);
    s.bound_fixed = best_single_fixed.max(combo_fixed);
}

/// Applies the eligible offers to the nights in `s.night_units`: every non-combinable offer alone
/// and all combinable ones in cascade; keeps the cheapest outcome in `s.offer_mask`.
/// Returns the accommodation units after the best outcome (never below zero).
pub fn apply_offers(h: &HotelSnapshot, s: &mut Scratch, n: usize, p: usize, r: usize, b: usize, base_total: i64) -> i64 {
    let mut best = base_total;
    let mut best_mask = 0i64;
    let applies = |o: usize| {
        (h.off_plans[o] as u64) & (1 << p) != 0 && (h.off_rooms[o] as u64) & (1 << r) != 0
            && (h.off_boards[o] as i32) & (1 << b) != 0
    };
    let mut any_combinable = false;
    for e in 0..s.eligible_count {
        let o = s.eligible_offers[e];
        if !applies(o) {
            continue;
        }
        if h.off_combinable[o] {
            any_combinable = true;
            continue;
        }
        s.work[..n].copy_from_slice(&s.night_units[..n]);
        let stay = apply(h, o, &mut s.work, s.offer_first_night[e], s.offer_end_night[e]);
        let total = (s.work[..n].iter().sum::<i64>() - stay).max(0);
        if total < best {
            best = total;
            best_mask = 1 << o;
        }
    }
    if any_combinable {
        s.work[..n].copy_from_slice(&s.night_units[..n]);
        let mut stay = 0i64;
        let mut mask = 0i64;
        for e in 0..s.eligible_count {
            let o = s.eligible_offers[e];
            if !h.off_combinable[o] || !applies(o) {
                continue;
            }
            stay += apply(h, o, &mut s.work, s.offer_first_night[e], s.offer_end_night[e]);
            mask |= 1 << o;
        }
        let total = (s.work[..n].iter().sum::<i64>() - stay).max(0);
        if total < best {
            best = total;
            best_mask = mask;
        }
    }
    s.offer_mask = best_mask;
    best
}

/// Applies one offer to nights `[i0, i1)` of `work`; returns its per-stay discount (units).
fn apply(h: &HotelSnapshot, o: usize, work: &mut [i64], i0: usize, i1: usize) -> i64 {
    match h.off_effect[o] {
        0 => {
            // PERCENT, rounded at 10^-4 cent
            let bp = h.off_value[o] as i64;
            for x in &mut work[i0..i1] {
                *x -= (*x * bp + BP / 2) / BP;
            }
            0
        }
        1 => {
            // FREE_NIGHTS: the cheapest nights of the window, ties -> the latest
            let stay = h.off_stay[o] as i32;
            let free = (i1 - i0) as i32 / stay * (stay - h.off_pay[o] as i32);
            let mut freed = 0u64;
            for _ in 0..free {
                let mut pick: Option<usize> = None;
                for i in i0..i1 {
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
            for x in &mut work[i0..i1] {
                *x = (*x - off).max(0);
            }
            0
        }
        _ => h.off_value[o] as i64 * BP, // FIXED_PER_STAY
    }
}

// ==================================================================== money

/// Units of 10^-4 cent to cents, half up (non-negative).
#[inline]
pub fn to_cents(units: i64) -> i64 {
    (units + BP / 2) / BP
}

/// Selling price before taxes, in cents, for a net total in cents.
#[inline]
pub fn selling(h: &HotelSnapshot, p: usize, channel: i32, net_cents: i64, rooms: i32) -> i64 {
    if h.hdr[h.plan_base as usize + p * PLAN_STRIDE + PL_COMMERCIAL] != 0 || channel >= MAX_CHANNELS {
        return net_cents; // commissionable: the price is retail
    }
    let k = p * MAX_CHANNELS as usize + channel as usize;
    net_cents + (net_cents * h.markup_bp[k] as i64 + BP / 2) / BP + h.markup_fixed[k] as i64 * rooms as i64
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
