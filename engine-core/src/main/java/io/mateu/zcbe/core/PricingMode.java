package io.mateu.zcbe.core;

/** How a rate plan prices an occupancy (docs/design/model-v2.md §5). */
public enum PricingMode {
    /** Slot 0 = room rate covering the included adults, slot 1 = extra adult; children pay a % of slot 1. */
    PER_ROOM,
    /** Slot 0 = price per adult; every guest pays a factor of it by position and age band. */
    PER_PERSON,
    /** Slots 0..4 = price for 1..5 adults, 5 = extra adult, 6.. = price per child of each band. */
    OCCUPANCY_TABLE,
    /**
     * Model v3 §6: one amount per position. Slot 0 = unit price (0 when priced per person), 1 = unit
     * price for single use, 2..5 = adult in position 1..4 (later adults pay position 4), 6.. = child
     * of band b in position q (1..3, later children pay position 3), last = per infant. Every
     * occupied position weighs 1, so the night is still {@code Σ W·slot}.
     */
    POSITIONAL
}
