package io.mateu.zcbe.core;

/**
 * Exact integer money arithmetic.
 *
 * <p>Prices are stored in cents ({@code int} per night). Percentages are basis points
 * ({@code 10_000 = 100 %}). A stay is accumulated in <em>raw units</em> of 10<sup>-4</sup> cent,
 * so that a child paying a percentage of the extra-adult supplement is exact. The discount is
 * applied on the raw total (10<sup>-8</sup> cent) and the result is rounded half-up exactly once.
 *
 * <p>Overflow: with {@link Limits} the largest raw total is about 1.7·10<sup>14</sup> and the
 * discounted value about 1.7·10<sup>18</sup>, below {@link Long#MAX_VALUE} (9.2·10<sup>18</sup>).
 */
public final class Money {

    /** Basis points in 100 %. Also the scale of raw units over cents. */
    public static final long BP = 10_000L;

    /** Scale of discounted raw units over cents (10<sup>8</sup>). */
    public static final long SCALE2 = BP * BP;

    private static final long HALF = SCALE2 / 2;

    private Money() {
    }

    /** Applies a discount (basis points) to a raw total and rounds half-up to cents. */
    public static long toCents(long raw, int discountBp) {
        return (raw * (BP - discountBp) + HALF) / SCALE2;
    }

    /** Rounds a value expressed in 10<sup>-8</sup> cent (may be negative) half-up to cents. */
    public static long roundScaled(long scaled) {
        return Math.floorDiv(scaled + HALF, SCALE2);
    }
}
