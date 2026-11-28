//! Hard limits (Limits.java) and money scale (Money.java).

pub const MAX_NIGHTS: usize = 60;
pub const MAX_ADULTS: i32 = 20;
pub const MAX_CHILDREN: usize = 8;
pub const MAX_ROOMS: i32 = 9;
pub const MAX_ROOM_TYPES: i32 = 64;
pub const MAX_CHANNELS: i32 = 16;
pub const MAX_BANDS: usize = 4;
pub const MAX_SLOTS: usize = 6 + MAX_BANDS;
pub const MAX_OFFERS: usize = 32;
pub const MAX_PACKAGES: usize = 32;

/// Basis points in 100 %; also the scale of raw units (10^-4 cent) over cents.
pub const BP: i64 = 10_000;

/// 28-day blocks of the price lower bounds (HotelSnapshotBuilder.BOUND_BLOCK).
pub const BOUND_BLOCK: usize = 28;
/// Block minimum meaning "not for sale in the block" (HotelSnapshotBuilder.NOT_SELLABLE).
pub const NOT_SELLABLE: i32 = i32::MAX;
