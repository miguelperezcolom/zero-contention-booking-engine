//! Validation of decoded snapshots (Java `HotelSnapshot.validate`, C `codec.c` validate()).
//!
//! Checks every offset, index and value range the search reads, so that a corrupt or hostile
//! snapshot is rejected when it is decoded instead of panicking (or pricing wrongly) inside a
//! search. Built snapshots satisfy it by construction; [`crate::codec::decode`] calls it. The checks
//! and their order follow Java, so both name the same first failing check.

use crate::codec::DecodeError;
use crate::limits::*;
use crate::snapshot::*;

/// Java `Limits`: not needed by the search, only here.
const MAX_DESTINATION_ID: i64 = 1 << 20;
const MAX_PRICE_CENTS: i64 = 10_000_000;
const MAX_LINES: i64 = 4096;
const MAX_USES: i64 = 64;
/// Enum sizes of Java (`values().length`).
const BOARDS: i64 = 4; // Board
const PRICING_MODES: i64 = 4; // PricingMode
const POSTING_RHYTHMS: i64 = 4; // PostingRhythm
const PENALTY_TYPES: i64 = 3; // PenaltyType
const ROOM_UPGRADE: i64 = 4; // OfferEffect ordinals
const BOARD_UPGRADE: i64 = 5;
const PERCENT: i64 = 0;
const FREE_NIGHTS: i64 = 1;

/// Price slots per board of a pricing mode (HotelSnapshotBuilder.slotsOf).
fn slots_of(mode: i64) -> i64 {
    match mode {
        0 => 2,                // PER_ROOM
        1 => 1,                // PER_PERSON
        3 => MAX_SLOTS as i64, // POSITIONAL
        _ => 6 + MAX_BANDS as i64,
    }
}

#[inline]
fn within(v: i64, min: i64, max: i64) -> bool {
    v >= min && v <= max
}

fn region(length: i64, from: i64, count: i64) -> bool {
    from >= 0 && count >= 0 && from + count <= length
}

/// Every element of `a` within `[min, max]`.
fn all_in<T: Copy + Into<i64>>(a: &[T], min: i64, max: i64) -> bool {
    a.iter().all(|&v| within(v.into(), min, max))
}

impl HotelSnapshot {
    /// The first failing check, as `DecodeError::Corrupt(name)` (Java's message names the same check).
    pub fn validate(&self) -> Result<(), DecodeError> {
        let check = |ok: bool, what: &'static str| if ok { Ok(()) } else { Err(DecodeError::Corrupt(what)) };
        let hdr = &self.hdr[..];
        let n = hdr.len() as i64;
        // hdr[i] for an i already proven in range by region(); otherwise a failed check, never a panic
        let at = |i: i64| -> i64 { if i >= 0 && i < n { hdr[i as usize] as i64 } else { i64::MIN } };
        let values_in = |from: i64, count: i64, min: i64, max: i64| -> bool {
            region(n, from, count) && (from..from + count).all(|i| within(at(i), min, max))
        };

        check(within(self.destination_id as i64, 0, MAX_DESTINATION_ID - 1), "destination id")?;
        check(within(self.days as i64, 1, 1 << 14), "days")?;
        check(within(self.rooms as i64, 1, MAX_ROOM_TYPES as i64), "rooms")?;
        check(within(self.boards as i64, 1, BOARDS), "boards")?;
        check(within(self.plans as i64, 1, MAX_PLANS as i64), "plans")?;
        check(self.words == (self.days + 63) / 64, "words")?;
        check(self.band_from_age.len() == self.band_to_age.len() && self.band_from_age.len() <= MAX_BANDS, "age bands")?;

        let r = self.rooms as i64;
        let p = self.plans as i64;
        let b = self.boards as i64;
        let d = self.days as i64;
        let w = self.words as i64;
        let sets = self.restriction_sets as i64;
        let plan_base = self.plan_base as i64;
        check(plan_base == r * ROOM_STRIDE as i64 && self.rs_base as i64 == plan_base + p * PLAN_STRIDE as i64, "hdr layout")?;
        check(within(sets, 1, i16::MAX as i64) && region(n, self.rs_base as i64, sets * RS_STRIDE as i64), "restriction sets")?;
        for k in 0..r {
            let o = k * ROOM_STRIDE as i64;
            let max_adults = at(o + RM_MAX_ADULTS as i64);
            check(within(max_adults, 1, MAX_ADULTS as i64) && within(at(o + RM_MIN_ADULTS as i64), 1, max_adults), "room adults")?;
            check(within(at(o + RM_MAX_CHILDREN as i64), 0, MAX_CHILDREN as i64)
                && within(at(o + RM_MAX_INFANTS as i64), 0, MAX_CHILDREN as i64), "room children")?;
            check(within(at(o + RM_MAX_OCC as i64), at(o + RM_MIN_ADULTS as i64), max_adults + at(o + RM_MAX_CHILDREN as i64))
                && within(at(o + RM_MIN_OCC as i64), 1, at(o + RM_MAX_OCC as i64)), "room occupancy")?;
            check(within(at(o + RM_INCLUDED as i64), 1, max_adults), "room included adults")?;
        }
        let blocks = self.bound_blocks as i64;
        check(blocks == (d + BOUND_BLOCK as i64 - 1) / BOUND_BLOCK as i64, "bound blocks")?;
        check(values_in(self.plan_order_base as i64, p, 0, p - 1), "plan order")?;
        for k in 0..p {
            let o = plan_base + k * PLAN_STRIDE as i64;
            let f = |field: usize| at(o + field as i64);
            let mode = f(PL_MODE);
            check(within(mode, 0, PRICING_MODES - 1) && f(PL_SLOTS) == slots_of(mode), "plan mode")?;
            check(within(f(PL_INFANT_PCT), 0, BP) && within(f(PL_INFANT_FACTOR), 0, BP), "plan infants")?;
            check(f(PL_CLIENT) >= 0 && f(PL_CLIENT_GROUP) >= 0, "plan client")?;
            check(within(f(PL_POS_FLAGS), 0, 3) && within(f(PL_OWN_BANDS), 0, MAX_BANDS as i64)
                && within(f(PL_INFANT_MAX), -1, 5), "plan positional and bands")?;
            let mut from = f(PL_INFANT_MAX) + 1;
            for band in 0..f(PL_OWN_BANDS) {
                let to = f(PL_BAND_TO + band as usize);
                check(within(to, from, 17), "plan band ages")?;
                from = to + 1;
            }
            check(f(PL_SELL_FROM) < f(PL_SELL_TO), "plan sell window")?;
            check(values_in(o + PL_CHILD_PCT as i64, MAX_BANDS as i64, 0, BP), "plan child %")?;
            check(values_in(o + PL_ADULT_FACTOR as i64, 5, 0, 3 * BP), "plan adult factors")?;
            check(values_in(o + PL_CHILD_FACTOR as i64, 2 * MAX_BANDS as i64, 0, BP), "plan child factors")?;
            let width = b * f(PL_SLOTS);
            let tariffs = f(PL_TARIFF_COUNT);
            check(within(tariffs, 1, i16::MAX as i64)
                && values_in(f(PL_TARIFFS), tariffs * width, -MAX_PRICE_CENTS, MAX_PRICE_CENTS), "plan tariffs")?;
            let bounds = r * b * blocks;
            let bound_base = f(PL_BLOCK_MIN);
            check(region(n, bound_base, bounds), "plan bounds")?;
            for i in bound_base..bound_base + bounds {
                let v = at(i);
                check(v == NOT_SELLABLE as i64 || within(v, 1, MAX_PRICE_CENTS), "plan bound value")?;
            }
            check(values_in(f(PL_ROOM_ORDER), r, 0, r - 1), "room order")?;
            check(values_in(f(PL_BOARD_ORDER), b, 0, b - 1), "board order")?;
        }
        check(self.cal.len() as i64 == p * r * d * 2, "cal length")?;
        for k in 0..p {
            let tariffs = at(plan_base + k * PLAN_STRIDE as i64 + PL_TARIFF_COUNT as i64);
            let cal = &self.cal[(2 * k * r * d) as usize..(2 * (k + 1) * r * d) as usize];
            check(cal.chunks_exact(2).all(|c| within(c[0] as i64, 0, tariffs - 1) && within(c[1] as i64, 0, sets - 1)),
                "cal index")?;
        }
        let words = MARKET_WORDS as i64;
        let plan_mask_words = p * (3 + words);
        let agent_types = self.mask_plan_agent_types as i64;
        check(self.mask_plan_channels as i64 == r && self.mask_plan_markets as i64 == r + p && agent_types == r + p + p * words
            && self.mask_plan_sale_scopes as i64 == agent_types + p && self.mask_closed_channels as i64 == r + plan_mask_words
            && self.masks.len() as i64 == r + plan_mask_words + sets, "masks layout")?;
        let channels = p * MAX_CHANNELS as i64;
        check(self.markup_bp.len() as i64 == channels && self.markup_fixed.len() as i64 == channels, "markups")?;
        check(all_in(&self.markup_bp, 0, BP) && all_in(&self.markup_fixed, 0, MAX_PRICE_CENTS), "markup value")?;

        let l = self.lines as i64;
        let pools = self.pools as i64;
        check(l >= r && l <= MAX_LINES && pools >= 1 && pools <= MAX_POOLS as i64, "lines and pools")?;
        check(self.allotment.len() as i64 == l * d && self.bits.len() as i64 == w + r * w + 2 * l * w, "inventory length")?;
        check(self.bits_room_stop as i64 == w && self.bits_free_sale as i64 == w + r * w
            && self.bits_on_request as i64 == w + r * w + l * w, "bits layout")?;
        let uses = self.use_masks.len() as i64;
        check(self.line_room.len() as i64 == l && self.line_use.len() as i64 == l && self.line_fallback.len() as i64 == l
            && self.pool_flags.len() as i64 == pools && uses >= 1 && uses <= MAX_USES && self.use_masks[0] == 0
            && self.pool_room_start.len() as i64 == pools * r + 1 && self.line_order.len() as i64 == l, "pool arrays")?;
        for k in 0..l as usize {
            let fallback = self.line_fallback[k] as i64;
            check(within(self.line_room[k] as i64, 0, r - 1) && within(self.line_use[k] as i64, 0, uses - 1)
                && (fallback == -1 || (within(fallback, 0, l - 1) && fallback != k as i64)), "line")?;
            check(k as i64 >= r || (self.line_room[k] as usize == k && self.line_use[k] == 0), "house line")?;
        }
        let start = &self.pool_room_start[..];
        check(start[0] == 0 && start[(pools * r) as usize] as i64 == l, "pool index")?;
        for k in 0..(pools * r) as usize {
            check(start[k] <= start[k + 1] && start[k + 1] as i64 <= l, "pool index order")?;
            for j in start[k]..start[k + 1] {
                let line = self.line_order[j as usize] as i64; // j < l: checked just above
                check(within(line, 0, l - 1) && self.line_room[line as usize] as i64 == k as i64 % r, "pool line")?;
            }
        }
        for k in 0..p {
            let o = plan_base + k * PLAN_STRIDE as i64;
            check(within(at(o + PL_POOL as i64), 0, pools - 1) && within(at(o + PL_SHARE as i64), 1, BP), "plan pool")?;
        }

        let np = self.pkg_plans.len();
        check(np <= MAX_PACKAGES && [self.pkg_rooms.len(), self.pkg_boards.len(), self.pkg_from.len(), self.pkg_to.len(),
            self.pkg_rhythm.len(), self.pkg_weekdays.len(), self.pkg_per_room.len(), self.pkg_per_adult.len(),
            self.pkg_per_child.len(), self.pkg_flat.len()].iter().all(|&len| len == np), "packages")?;
        check(all_in(&self.pkg_rhythm, 0, POSTING_RHYTHMS - 1) && all_in(&self.pkg_per_room, 0, MAX_PRICE_CENTS)
            && all_in(&self.pkg_per_adult, 0, MAX_PRICE_CENTS) && all_in(&self.pkg_per_child, 0, MAX_PRICE_CENTS)
            && all_in(&self.pkg_flat, 0, MAX_PRICE_CENTS), "package value")?;

        let no = self.off_type.len();
        check(no <= MAX_OFFERS && [self.off_effect.len(), self.off_combinable.len(), self.off_plans.len(),
            self.off_rooms.len(), self.off_boards.len(), self.off_channels.len(), self.off_book_from.len(),
            self.off_book_to.len(), self.off_travel_from.len(), self.off_travel_to.len(), self.off_min_nights.len(),
            self.off_max_nights.len(), self.off_min_advance.len(), self.off_max_advance.len(), self.off_value.len(),
            self.off_stay.len(), self.off_pay.len()].iter().all(|&len| len == no), "offers")?;
        check([self.off_group.len(), self.off_weekdays.len(), self.off_client.len(), self.off_client_group.len(),
            self.off_agent_types.len(), self.off_sale_scopes.len(), self.off_promo.len(), self.off_loyalty.len(),
            self.off_min_rooms.len(), self.off_max_rooms.len(), self.off_min_guests.len(), self.off_max_guests.len(),
            self.off_guest_type.len(), self.off_occupancy.len(), self.off_target.len()].iter().all(|&len| len == no)
            && self.off_markets.len() == no * MARKET_WORDS, "offers v3")?;
        let max_rooms = MAX_ROOMS as i64;
        for k in 0..no {
            let effect = self.off_effect[k] as i64;
            check(within(self.off_type[k] as i64, 0, OFFER_TYPES.len() as i64 - 1)
                && within(effect, 0, OFFER_EFFECTS.len() as i64 - 1), "offer kind")?;
            check(within(self.off_group[k] as i64, 0, no as i64 - 1) && within(self.off_weekdays[k] as i64, 0, 127)
                && self.off_client[k] >= 0 && self.off_client_group[k] >= 0 && self.off_promo[k] >= 0
                && within(self.off_min_rooms[k] as i64, 0, max_rooms) && within(self.off_max_rooms[k] as i64, 0, max_rooms)
                && within(self.off_min_guests[k] as i64, 0, 127) && within(self.off_max_guests[k] as i64, 0, 127)
                && within(self.off_guest_type[k] as i64, 0, 2), "offer conditions")?;
            let target = self.off_target[k] as i64;
            if effect == ROOM_UPGRADE {
                check(within(target, 0, r - 1), "offer upgrade room")?;
            } else if effect == BOARD_UPGRADE {
                check(within(target, 0, b - 1), "offer upgrade board")?;
            }
            let value = self.off_value[k] as i64;
            if effect == PERCENT {
                check(within(value, 0, BP), "offer percent")?;
            } else if effect >= ROOM_UPGRADE {
                check(within(value, 0, MAX_PRICE_CENTS), "offer points")?;
            } else if effect == FREE_NIGHTS {
                let stay = self.off_stay[k] as i64;
                check(within(stay, 1, MAX_NIGHTS as i64) && within(self.off_pay[k] as i64, 0, stay), "offer free nights")?;
            } else {
                check(within(value, 0, MAX_PRICE_CENTS), "offer amount")?;
            }
        }

        let nc = self.cx_from.len();
        check(self.cx_plan_start.len() as i64 == p + 1 && [self.cx_days.len(), self.cx_date.len(), self.cx_basis.len(),
            self.cx_value.len(), self.cx_type.len(), self.cx_payment.len()].iter().all(|&len| len == nc), "cancellation")?;
        check(all_in(&self.cx_type, 0, PENALTY_TYPES - 1), "penalty type")?;
        check(self.pkg_per_band.len() == np * MAX_BANDS && self.pkg_per_infant.len() == np
            && self.pkg_flat_per_guest.len() == np && self.pkg_occupancy.len() == np && self.pkg_extra.len() == np,
            "packages v3")?;
        check(all_in(&self.pkg_per_infant, 0, MAX_PRICE_CENTS) && all_in(&self.pkg_flat_per_guest, 0, MAX_PRICE_CENTS)
            && self.pkg_extra.iter().all(|&e| e >= 0), "package v3 value")?;
        check(all_in(&self.pkg_per_band, 0, MAX_PRICE_CENTS), "package band value")?;
        for k in 0..p {
            let o = plan_base + k * PLAN_STRIDE as i64;
            let (min, max) = (at(o + PL_MARKUP_MIN as i64), at(o + PL_MARKUP_MAX as i64));
            check(min >= 0 && max >= 0 && (max == 0 || max >= min) && within(at(o + PL_FX_PPM as i64), 1, 1_000_000_000)
                && within(at(o + PL_VAT_BP as i64), 0, BP), "plan money")?;
        }
        for k in 0..=p as usize {
            let lo = if k == 0 { 0 } else { self.cx_plan_start[k - 1] as i64 };
            check(within(self.cx_plan_start[k] as i64, lo, nc as i64), "cancellation index")?;
        }
        check(within(self.tax_cents as i64, 0, 100_000) && within(self.tax_min_age as i64, 0, 18)
            && within(self.tax_max_nights as i64, 0, 127), "tourist tax")
    }
}
