package io.mateu.zcbe.core;

/** Why an option was discarded, in the order the engine checks. For diagnostics, never in the hot path. */
public enum DiscardReason {
    NONE,
    OUT_OF_HORIZON,
    STOP_SALES,
    CAPACITY,
    CLOSED_TO_ARRIVAL,
    MIN_STAY,
    RELEASE,
    NO_ALLOTMENT,
    NOT_FOR_SALE
}
