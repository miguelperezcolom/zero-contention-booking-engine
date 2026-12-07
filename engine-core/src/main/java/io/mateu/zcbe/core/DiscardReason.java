package io.mateu.zcbe.core;

/** Why an option was discarded, in the order the engine checks. For diagnostics, never in the hot path. */
public enum DiscardReason {
    NONE,
    OUT_OF_HORIZON,
    STOP_SALES,
    OCCUPANCY,
    NO_INVENTORY,
    PLAN_NOT_SOLD,
    CLOSED,
    CLOSED_TO_ARRIVAL,
    CLOSED_TO_DEPARTURE,
    LENGTH_OF_STAY,
    ADVANCE,
    NOT_FOR_SALE,
    /** The request asks for an optional extra this option does not provide. */
    NO_EXTRA
}
