//! Hard limits (Limits.java) and money scale (Money.java).

pub const MAX_NIGHTS: usize = 60;
pub const MAX_ADULTS: i32 = 20;
pub const MAX_CHILDREN: usize = 8;
/// Rooms of one request (identical, or with their own occupancies).
pub const MAX_ROOMS: usize = 9;
pub const MAX_ROOM_TYPES: i32 = 64;
pub const MAX_PLANS: usize = 64;
pub const MAX_CHANNELS: i32 = 16;
/// Markets 0..255: a plan (and an offer) holds them in MARKET_WORDS words.
pub const MAX_MARKETS: i32 = 256;
pub const MARKET_WORDS: usize = (MAX_MARKETS / 64) as usize;
pub const MAX_AGENT_TYPES: i32 = 64;
pub const MAX_SALE_SCOPES: i32 = 64;
/// Sell windows are in epoch minutes.
pub const MINUTES_PER_DAY: i32 = 1440;
/// Inventory pools per hotel (pool 0 is the house).
pub const MAX_POOLS: usize = 64;
/// Longest chain of fallback lines tried when a distribution is exhausted.
pub const MAX_FALLBACK_HOPS: usize = 4;
pub const MAX_BANDS: usize = 4;
/// Positions with their own price in positional tariffs (model v3 §6).
pub const POS_ADULTS: usize = 4;
pub const POS_CHILDREN: usize = 3;
/// Price slots per board: positional (unit, single use, adults, children by band, infant).
pub const MAX_SLOTS: usize = 2 + POS_ADULTS + MAX_BANDS * POS_CHILDREN + 1;
pub const MAX_OFFERS: usize = 64;
pub const MAX_PACKAGES: usize = 32;
/// Different optional extras one request may ask for (model-v3 §8).
pub const MAX_REQUESTED_EXTRAS: usize = 4;

/// Basis points in 100 %; also the scale of raw units (10^-4 cent) over cents.
pub const BP: i64 = 10_000;

/// 28-day blocks of the price lower bounds (HotelSnapshotBuilder.BOUND_BLOCK).
pub const BOUND_BLOCK: usize = 28;
/// Block minimum meaning "not for sale in the block" (HotelSnapshotBuilder.NOT_SELLABLE).
pub const NOT_SELLABLE: i32 = i32::MAX;
