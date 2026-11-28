package io.mateu.zcbe.core;

/** Which nights of a stay a package is charged on. */
public enum PostingRhythm {
    EVERY_NIGHT,
    ARRIVAL_NIGHT,
    LAST_NIGHT,
    /** Nights whose weekday is in the package's weekday mask (bit 0 = Monday). */
    WEEKDAYS
}
