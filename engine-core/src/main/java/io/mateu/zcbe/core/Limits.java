package io.mateu.zcbe.core;

/**
 * Hard limits of the engine. They keep every intermediate amount inside a {@code long} without
 * overflow checks in the hot path (see docs/design/model-v2.md §12).
 */
public final class Limits {

    /** Maximum length of a stay, in nights. */
    public static final int MAX_NIGHTS = 60;

    /** Maximum value of a price slot (rate, supplement, package amount), in cents: 100,000.00. */
    public static final int MAX_PRICE_CENTS = 10_000_000;

    /** Maximum adults per room in a request. */
    public static final int MAX_ADULTS = 20;

    /** Maximum children (including infants) per room in a request. */
    public static final int MAX_CHILDREN = 8;

    /** Maximum identical rooms in one request. */
    public static final int MAX_ROOMS = 9;

    /** Room types per hotel (they index a 64-bit mask). */
    public static final int MAX_ROOM_TYPES = 64;

    /** Rate plans per hotel (they index a 64-bit mask): contracts with many clients need many plans. */
    public static final int MAX_PLANS = 64;

    /** Channels with their own markup (channel ids 0..MAX_CHANNELS-1). Masks cover 64 ids. */
    public static final int MAX_CHANNELS = 16;

    /** Markets (e.g. countries of origin): ids 0..MAX_MARKETS-1, a plan holds them in MARKET_WORDS longs. */
    public static final int MAX_MARKETS = 256;
    public static final int MARKET_WORDS = MAX_MARKETS / 64;

    /** Agent types and sale scopes: ids 0..63 (64-bit masks). */
    public static final int MAX_AGENT_TYPES = 64;
    public static final int MAX_SALE_SCOPES = 64;

    /** Minutes per day: sell windows are in epoch minutes. */
    public static final int MINUTES_PER_DAY = 1440;

    /** Inventory pools per hotel (pool 0 is the house), uses per hotel (use 0 is "any occupancy"). */
    public static final int MAX_POOLS = 64;
    public static final int MAX_USES = 64;

    /** Inventory lines per hotel: one per (pool, room, use) distribution; the house has one per room. */
    public static final int MAX_LINES = 4096;

    /** Longest chain of fallback lines tried when a distribution is exhausted. */
    public static final int MAX_FALLBACK_HOPS = 4;

    /** Child age bands per hotel. */
    public static final int MAX_BANDS = 4;

    /** Positions with their own price in positional tariffs (model v3 §6). */
    public static final int POS_ADULTS = 4;
    public static final int POS_CHILDREN = 3;

    /** Price slots per board in a tariff: positional (unit, single use, adults, children by band, infant). */
    public static final int MAX_SLOTS = 2 + POS_ADULTS + MAX_BANDS * POS_CHILDREN + 1;

    /** Offers and packages per hotel. */
    public static final int MAX_OFFERS = 64;
    public static final int MAX_PACKAGES = 32;
    /** Different optional extras one request may ask for (model-v3 §8). */
    public static final int MAX_REQUESTED_EXTRAS = 4;

    /** Distinct tariffs per plan and distinct restriction sets per hotel (indexes are shorts). */
    public static final int MAX_DICTIONARY = Short.MAX_VALUE;

    /** Maximum allotment per room and day (stored as {@code short}). */
    public static final int MAX_ALLOTMENT = Short.MAX_VALUE;

    /** Destination ids must be in {@code [0, MAX_DESTINATION_ID)}: they index an array. */
    public static final int MAX_DESTINATION_ID = 1 << 20;

    private Limits() {
    }
}
