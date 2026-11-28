package io.mateu.zcbe.core;

/**
 * Hard limits of the engine. They exist so that every price computation fits in a {@code long}
 * without overflow checks in the hot path (see {@link Money}).
 */
public final class Limits {

    /** Maximum length of a stay, in nights. */
    public static final int MAX_NIGHTS = 60;

    /** Maximum price of a single night (rate or extra-adult supplement), in cents: 100,000.00. */
    public static final int MAX_PRICE_CENTS = 10_000_000;

    /** Maximum adults in a request. */
    public static final int MAX_ADULTS = 20;

    /** Maximum children in a request. */
    public static final int MAX_CHILDREN = 8;

    /** Maximum value of minimum stay and release (stored as {@code byte}). */
    public static final int MAX_DAY_RULE = 127;

    /** Maximum allotment per room and day (stored as {@code short}). */
    public static final int MAX_ALLOTMENT = Short.MAX_VALUE;

    /** Destination ids must be in {@code [0, MAX_DESTINATION_ID)}: they index an array. */
    public static final int MAX_DESTINATION_ID = 1 << 20;

    private Limits() {
    }
}
