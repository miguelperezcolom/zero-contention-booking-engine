//! Immutable read model of one hotel, packed for locality (HotelSnapshot.java):
//!
//! - `hdr` (`i32`): room blocks, plan blocks, restriction-set table, tariff tables, block minimums
//!   and cheapest-first orders, contiguous, addressed by the offset constants below;
//! - `cal` (`i16`): per plan × room × day, tariff index and restriction-set index side by side;
//! - `masks` (`i64`): allowed occupancies, plan channels, markets (256 bits per plan), agent types
//!   and sale scopes, closed channels per set;
//! - inventory apart (`allotment`, `bits`), so an inventory event replaces only those; one row per
//!   inventory line (pool, room, use), lines `[0, rooms)` being the house (model v3 §5).
//!
//! Every array is an `Arc<[T]>`: one indirection, like a Java array reference, and an inventory
//! update shares the whole contract with the previous snapshot (copy-on-write, writer side only).

use std::sync::Arc;

use crate::codec::{DecodeError, Inventory, Reader, Result};

pub const ROOM_STRIDE: usize = 7;
pub const RM_MIN_ADULTS: usize = 0;
pub const RM_MAX_ADULTS: usize = 1;
pub const RM_MAX_CHILDREN: usize = 2;
pub const RM_MAX_INFANTS: usize = 3;
pub const RM_MIN_OCC: usize = 4;
pub const RM_MAX_OCC: usize = 5;
pub const RM_INCLUDED: usize = 6;

pub const PLAN_STRIDE: usize = 46;
pub const PL_MODE: usize = 0;
pub const PL_COMMERCIAL: usize = 1;
pub const PL_SELL_FROM: usize = 2;
pub const PL_SELL_TO: usize = 3;
pub const PL_SLOTS: usize = 4;
pub const PL_TARIFFS: usize = 5;
pub const PL_COMMISSION: usize = 6;
pub const PL_REFUNDABLE: usize = 7;
pub const PL_INFANT_PCT: usize = 8;
pub const PL_INFANT_FACTOR: usize = 9;
pub const PL_CHILD_PCT: usize = 10;
pub const PL_ADULT_FACTOR: usize = 14;
pub const PL_CHILD_FACTOR: usize = 19;
pub const PL_TARIFF_COUNT: usize = 27;
pub const PL_BLOCK_MIN: usize = 28;
pub const PL_ROOM_ORDER: usize = 29;
pub const PL_BOARD_ORDER: usize = 30;
pub const PL_CLIENT: usize = 31; // 0 = any client
pub const PL_CLIENT_GROUP: usize = 32; // 0 = any client group
pub const PL_POOL: usize = 33; // inventory pool the plan consumes (0 = house)
pub const PL_SHARE: usize = 34; // share of the pool's units the plan may sell, bp (BP = all)
pub const PL_POS_FLAGS: usize = 35; // positional plans: POS_PER_UNIT, POS_SINGLE_USE
pub const PL_OWN_BANDS: usize = 36; // number of the plan's own child bands, 0 = the hotel's
pub const PL_INFANT_MAX: usize = 37; // the plan's infant max age when it has own bands
pub const PL_BAND_TO: usize = 38; // + band (MAX_BANDS): last age of each own band
pub const PL_MARKUP_MIN: usize = 42; // markup per stay, cents: minimum (0 = none)
pub const PL_MARKUP_MAX: usize = 43; //   and maximum (0 = none)
pub const PL_FX_PPM: usize = 44; // plan currency -> hotel currency, parts per million
pub const PL_VAT_BP: usize = 45; // VAT on top of the selling price, bp (0 = taxes included)

pub const POS_PER_UNIT: i32 = 1;
pub const POS_SINGLE_USE: i32 = 2;

pub const POOL_BOUND_TO_HOUSE: i8 = 1;

pub const RS_STRIDE: usize = 8;
pub const RS_FLAGS: usize = 0;
pub const RS_MIN_LOS_ARRIVAL: usize = 1;
pub const RS_MAX_LOS_ARRIVAL: usize = 2;
pub const RS_LOS_MASK: usize = 3;
pub const RS_MIN_THROUGH: usize = 4;
pub const RS_MAX_THROUGH: usize = 5;
pub const RS_MIN_ADVANCE: usize = 6;
pub const RS_MAX_ADVANCE: usize = 7;

pub const RS_CLOSED: i32 = 1;
pub const RS_CTA: i32 = 2;
pub const RS_CTD: i32 = 4;
pub const RS_HAS_CHANNELS: i32 = 8;

pub const OFFER_TYPES: [&str; 5] = ["EARLY_BOOKING", "LONG_STAY", "LAST_MINUTE", "FREE_NIGHTS", "OTHER"];
pub const OFFER_EFFECTS: [&str; 7] =
    ["PERCENT", "FREE_NIGHTS", "FIXED_PER_NIGHT", "FIXED_PER_STAY", "ROOM_UPGRADE", "BOARD_UPGRADE", "POINTS"];

macro_rules! wire_type {
    (int) => { i32 };
    (string) => { String };
    (bytes) => { Arc<[i8]> };
    (booleans) => { Arc<[bool]> };
    (shorts) => { Arc<[i16]> };
    (ints) => { Arc<[i32]> };
    (longs) => { Arc<[i64]> };
}

/// One list of fields, in wire order, generates both the struct and its decoder (as in Java,
/// where write and read are generated from the field list), so the order cannot drift.
macro_rules! snapshot_fields {
    ($( $name:ident : $kind:ident ),* $(,)?) => {
        #[derive(Clone, Debug)]
        pub struct HotelSnapshot {
            $( pub $name: wire_type!($kind), )*
            /// Derived on decode, not on the wire (as in Java's HotelSnapshot).
            pub fast: Fast,
        }

        impl HotelSnapshot {
            /// Reads the fields after the `ZCBS` header (struct fields evaluate in source order).
            pub(crate) fn read(r: &mut Reader<'_>) -> Result<Self> {
                let mut h = HotelSnapshot { $( $name: r.$kind()?, )* fast: Fast::default() };
                h.fast = Fast::of(&h);
                Ok(h)
            }
        }
    };
}

snapshot_fields! {
    hotel_id: int,
    destination_id: int,
    first_day: int,
    days: int,
    rooms: int,
    boards: int,
    plans: int,
    words: int,
    currency: string,
    infant_max_age: int,
    band_from_age: bytes,
    band_to_age: bytes,
    hdr: ints,
    cal: shorts,
    masks: longs,
    plan_base: int,
    rs_base: int,
    plan_order_base: int,
    bound_blocks: int,
    restriction_sets: int,
    mask_plan_channels: int,
    mask_plan_markets: int,
    mask_plan_agent_types: int,
    mask_plan_sale_scopes: int,
    mask_closed_channels: int,
    markup_bp: shorts,
    markup_fixed: ints,
    allotment: shorts,
    bits: longs,
    bits_room_stop: int,
    bits_free_sale: int,
    bits_on_request: int,
    pkg_plans: longs,
    pkg_rooms: longs,
    pkg_boards: bytes,
    pkg_from: ints,
    pkg_to: ints,
    pkg_rhythm: bytes,
    pkg_weekdays: bytes,
    pkg_per_room: ints,
    pkg_per_adult: ints,
    pkg_per_child: ints,
    pkg_flat: ints,
    off_type: bytes,
    off_effect: bytes,
    off_combinable: booleans,
    off_plans: longs,
    off_rooms: longs,
    off_boards: bytes,
    off_channels: longs,
    off_book_from: ints,
    off_book_to: ints,
    off_travel_from: ints,
    off_travel_to: ints,
    off_min_nights: bytes,
    off_max_nights: bytes,
    off_min_advance: shorts,
    off_max_advance: shorts,
    off_value: ints,
    off_stay: bytes,
    off_pay: bytes,
    cx_plan_start: ints,
    cx_from: bytes,
    cx_days: shorts,
    cx_date: ints,
    cx_basis: bytes,
    cx_value: ints,
    tax_cents: int,
    tax_min_age: int,
    tax_max_nights: int,
    // model v3: pools and uses (lines [0, rooms) are the house: pool 0, use 0)
    lines: int,
    pools: int,
    line_room: shorts,
    line_use: shorts,
    line_fallback: shorts,
    pool_room_start: ints,
    line_order: shorts,
    use_masks: longs,
    pool_flags: bytes,
    // offers v3: one entry per benefit; markets MARKET_WORDS per offer
    off_group: shorts,
    off_weekdays: bytes,
    off_client: ints,
    off_client_group: ints,
    off_agent_types: longs,
    off_sale_scopes: longs,
    off_markets: longs,
    off_promo: ints,
    off_loyalty: longs,
    off_min_rooms: bytes,
    off_max_rooms: bytes,
    off_min_guests: bytes,
    off_max_guests: bytes,
    off_guest_type: bytes,
    off_occupancy: longs,
    off_target: bytes,
    // phase 5: packages per band / infant / guest and stay, occupancy, extra code; penalty type and payment
    pkg_per_band: ints,
    pkg_per_infant: ints,
    pkg_flat_per_guest: ints,
    pkg_occupancy: longs,
    pkg_extra: ints,
    cx_type: bytes,
    cx_payment: longs,
}

/// Fast paths that keep v2-shaped data at v2 cost (Java HotelSnapshot: offPlain, poolRoomDirect,
/// lineSpecial, roomStops). Out-of-range data takes the slow, checked path.
#[derive(Clone, Debug, Default)]
pub struct Fast {
    /// The offer has no v3 condition: only the v2 checks apply.
    pub off_plain: Arc<[bool]>,
    /// `[pool * rooms + room]` -> its first line if that line takes any occupancy, else -1.
    pub pool_room_direct: Arc<[i16]>,
    /// The line has a free-sale or on-request night somewhere in the horizon.
    pub line_special: Arc<[bool]>,
    /// The room has a stop-sale night somewhere in the horizon.
    pub room_stops: Arc<[bool]>,
}

impl Fast {
    fn of(h: &HotelSnapshot) -> Fast {
        Fast {
            off_plain: h.plain_offers(),
            pool_room_direct: h.direct_lines(),
            line_special: h.line_special(),
            room_stops: h.room_stops(),
        }
    }
}

impl HotelSnapshot {
    /// Any bit set in the `words` words from `base`; true (the slow, checked path) when out of range.
    fn any_word(&self, base: i64) -> bool {
        let words = self.words as i64;
        if base < 0 || words < 0 || base + words > self.bits.len() as i64 {
            return true;
        }
        self.bits[base as usize..(base + words) as usize].iter().any(|&w| w != 0)
    }

    fn line_special(&self) -> Arc<[bool]> {
        let words = self.words as i64;
        (0..self.lines.max(0) as i64)
            .map(|l| self.any_word(self.bits_free_sale as i64 + l * words) || self.any_word(self.bits_on_request as i64 + l * words))
            .collect()
    }

    fn room_stops(&self) -> Arc<[bool]> {
        let words = self.words as i64;
        (0..self.rooms.max(0) as i64).map(|r| self.any_word(self.bits_room_stop as i64 + r * words)).collect()
    }

    fn plain_offers(&self) -> Arc<[bool]> {
        let n = self.off_client.len();
        let same = [self.off_client_group.len(), self.off_agent_types.len(), self.off_sale_scopes.len(), self.off_promo.len(),
            self.off_loyalty.len(), self.off_min_rooms.len(), self.off_max_rooms.len(), self.off_min_guests.len(),
            self.off_max_guests.len(), self.off_guest_type.len(), self.off_occupancy.len()];
        if same.iter().any(|&len| len != n) {
            return vec![false; n].into(); // malformed: validation rejects it
        }
        (0..n)
            .map(|o| {
                let markets = (0..crate::limits::MARKET_WORDS)
                    .all(|k| self.off_markets.get(o * crate::limits::MARKET_WORDS + k) == Some(&-1));
                markets && self.off_client[o] == 0 && self.off_client_group[o] == 0 && self.off_agent_types[o] == -1
                    && self.off_sale_scopes[o] == -1 && self.off_promo[o] == 0 && self.off_loyalty[o] == -1
                    && self.off_min_rooms[o] == 0 && self.off_max_rooms[o] == 0 && self.off_min_guests[o] == 0
                    && self.off_max_guests[o] == 0 && self.off_guest_type[o] == 0 && self.off_occupancy[o] == 0
            })
            .collect()
    }

    fn direct_lines(&self) -> Arc<[i16]> {
        let n = self.pool_room_start.len().saturating_sub(1);
        (0..n)
            .map(|at| {
                let k = self.pool_room_start[at];
                if k < 0 || k >= self.pool_room_start[at + 1] {
                    return -1;
                }
                let Some(&line) = self.line_order.get(k as usize) else { return -1 };
                if line < 0 {
                    return -1;
                }
                let Some(&used) = self.line_use.get(line as usize) else { return -1 };
                if used >= 0 && self.use_masks.get(used as usize) == Some(&0) { line } else { -1 }
            })
            .collect()
    }

    /// Classification of a child age: -2 adult, -1 infant, else band index.
    #[inline]
    pub fn age_class(&self, age: i32) -> i32 {
        if age <= self.infant_max_age {
            return -1;
        }
        for i in 0..self.band_from_age.len() {
            if age >= self.band_from_age[i] as i32 && age <= self.band_to_age[i] as i32 {
                return i as i32;
            }
        }
        -2
    }

    /// New snapshot with the inventory of an event, sharing every contract array with `self`.
    pub fn with_inventory(&self, inv: &Inventory) -> std::result::Result<HotelSnapshot, DecodeError> {
        if inv.hotel_id != self.hotel_id
            || inv.allotment.len() != self.allotment.len()
            || inv.bits.len() != self.bits.len()
        {
            return Err(DecodeError::InventoryMismatch);
        }
        let mut next = self.clone(); // Arc clones: no contract data copied
        next.allotment = inv.allotment.clone();
        next.bits = inv.bits.clone();
        next.fast.line_special = next.line_special();  // the bit fast paths follow the inventory
        next.fast.room_stops = next.room_stops();
        Ok(next)
    }

    pub fn offers(&self) -> usize {
        self.off_type.len()
    }

    pub fn offer_type(&self, o: usize) -> &'static str {
        OFFER_TYPES[self.off_type[o] as usize]
    }

    pub fn offer_effect(&self, o: usize) -> &'static str {
        OFFER_EFFECTS[self.off_effect[o] as usize]
    }
}
