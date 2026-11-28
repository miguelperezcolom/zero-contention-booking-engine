package io.mateu.zcbe.core;

/**
 * Night-by-night breakdown of one option: nights x {base, extra adults, children, offer}.
 * Computed on demand only for what is shown. Mutable and reusable.
 *
 * <p>Cells are exact, in units of 10<sup>-8</sup> cent ({@link Money#SCALE2} per cent). The total
 * is rounded once from the exact sum and always equals the search total. Cells rounded one by one
 * for display ({@link #cents(long)}) may not add up to it by a cent.
 */
public final class ValuationGrid {

    final int[] day = new int[Limits.MAX_NIGHTS];
    final long[] base = new long[Limits.MAX_NIGHTS];
    final long[] extraAdults = new long[Limits.MAX_NIGHTS];
    final long[] children = new long[Limits.MAX_NIGHTS];
    final long[] offer = new long[Limits.MAX_NIGHTS];
    int nights;
    int hotelId;
    int room;
    int board;
    int offerIndex;
    int extraAdultCount;
    long exactTotal;

    public int nights() {
        return nights;
    }

    public int hotelId() {
        return hotelId;
    }

    public int room() {
        return room;
    }

    public int board() {
        return board;
    }

    /** Offer applied, or -1. */
    public int offerIndex() {
        return offerIndex;
    }

    public int extraAdultCount() {
        return extraAdultCount;
    }

    /** Epoch day of night {@code n}. */
    public int day(int n) {
        return day[n];
    }

    public long baseScaled(int n) {
        return base[n];
    }

    public long extraAdultsScaled(int n) {
        return extraAdults[n];
    }

    public long childrenScaled(int n) {
        return children[n];
    }

    /** Discount of night {@code n}: zero or negative. */
    public long offerScaled(int n) {
        return offer[n];
    }

    public long nightScaled(int n) {
        return base[n] + extraAdults[n] + children[n] + offer[n];
    }

    public long totalScaled() {
        return exactTotal;
    }

    /** Total in cents, rounded once. Equals {@link SearchResult#totalCents(int)} for the same option. */
    public long totalCents() {
        return Money.roundScaled(exactTotal);
    }

    /** Display helper: a scaled cell rounded half-up to cents. */
    public static long cents(long scaled) {
        return Money.roundScaled(scaled);
    }
}
