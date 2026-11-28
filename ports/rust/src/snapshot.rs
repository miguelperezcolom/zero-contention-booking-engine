//! Immutable read model of one hotel, packed for locality (HotelSnapshot.java):
//!
//! - `hdr` (`i32`): room blocks, plan blocks, restriction-set table, tariff tables, block minimums
//!   and cheapest-first orders, contiguous, addressed by the offset constants below;
//! - `cal` (`i16`): per plan × room × day, tariff index and restriction-set index side by side;
//! - `masks` (`i64`): allowed occupancies, plan channels and markets, closed channels per set;
//! - inventory apart (`allotment`, `bits`), so an inventory event replaces only those.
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

pub const PLAN_STRIDE: usize = 31;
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
pub const OFFER_EFFECTS: [&str; 4] = ["PERCENT", "FREE_NIGHTS", "FIXED_PER_NIGHT", "FIXED_PER_STAY"];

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
        }

        impl HotelSnapshot {
            /// Reads the fields after the `ZCBS` header (struct fields evaluate in source order).
            pub(crate) fn read(r: &mut Reader<'_>) -> Result<Self> {
                Ok(HotelSnapshot { $( $name: r.$kind()?, )* })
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
}

impl HotelSnapshot {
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
