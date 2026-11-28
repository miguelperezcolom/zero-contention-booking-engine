package io.mateu.zcbe.core;

/** Offer kinds. Offers never accumulate: the best eligible one wins. */
public enum OfferType {
    /** Eligible when booked at least {@code threshold} days before arrival. */
    EARLY_BOOKING,
    /** Eligible when the stay is at least {@code threshold} nights long. */
    LONG_STAY
}
