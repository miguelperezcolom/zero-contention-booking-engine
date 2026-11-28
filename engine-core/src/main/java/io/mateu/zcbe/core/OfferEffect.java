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
    FIXED_PER_STAY
}
