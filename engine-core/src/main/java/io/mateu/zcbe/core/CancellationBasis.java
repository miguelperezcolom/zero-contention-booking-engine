package io.mateu.zcbe.core;

/** Penalty of a cancellation tier. */
public enum CancellationBasis {
    /** {@code value} nights (the first ones of the stay). */
    NIGHTS,
    /** {@code value} basis points of the stay. */
    PERCENT,
    /** {@code value} cents. */
    FLAT,
    /** The whole stay. */
    FULL
}
