package io.mateu.zcbe.core;

/** What an offer does to the accommodation price of the nights inside its travel window. */
public enum OfferEffect {
    /** Each night minus {@code value} basis points. */
    PERCENT,
    /** Stay {@code stayNights}, pay {@code payNights}, repeatable; the cheapest nights are free. */
    FREE_NIGHTS,
    /** {@code value} cents off each night (never below zero). */
    FIXED_PER_NIGHT,
    /** {@code value} cents off the stay (never below zero). */
    FIXED_PER_STAY,
    /**
     * Model v3 §9: priced as the requested room, sold as room {@code target}, which must be available
     * for the plan; otherwise the benefit is skipped.
     */
    ROOM_UPGRADE,
    /** Priced as the requested board, sold as board {@code target}. */
    BOARD_UPGRADE,
    /** Informative: an alternative price of {@code value} loyalty points per night of its window. */
    POINTS
}
