package io.mateu.zcbe.core;

/** How a rate plan prices an occupancy (docs/design/model-v2.md §5). */
public enum PricingMode {
    /** Slot 0 = room rate covering the included adults, slot 1 = extra adult; children pay a % of slot 1. */
    PER_ROOM,
    /** Slot 0 = price per adult; every guest pays a factor of it by position and age band. */
    PER_PERSON,
    /** Slots 0..4 = price for 1..5 adults, 5 = extra adult, 6.. = price per child of each band. */
    OCCUPANCY_TABLE
}
