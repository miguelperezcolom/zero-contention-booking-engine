package io.mateu.zcbe.core;

/** What a penalty tier charges for (model-v3 §12). */
public enum PenaltyType {
    /** Cancelling the booking (v2's cancellation tiers). */
    CANCELLATION,
    /** Not showing up. */
    NO_SHOW,
    /** Changing the booking. */
    MODIFICATION
}
