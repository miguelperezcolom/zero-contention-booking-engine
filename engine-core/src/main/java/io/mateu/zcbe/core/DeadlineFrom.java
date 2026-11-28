package io.mateu.zcbe.core;

/** What a cancellation tier's deadline is relative to. */
public enum DeadlineFrom {
    /** {@code days} before arrival. */
    ARRIVAL,
    /** {@code days} after the booking was made. */
    BOOKING,
    /** A fixed date ({@code date}, epoch day). */
    ABSOLUTE
}
