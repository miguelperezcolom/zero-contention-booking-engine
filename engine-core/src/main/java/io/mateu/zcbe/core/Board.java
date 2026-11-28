package io.mateu.zcbe.core;

/** Board types. The engine only sees their {@link #ordinal()}; the enum is for the edges. */
public enum Board {
    /** Room only. */
    SA,
    /** Bed and breakfast. */
    AD,
    /** Half board. */
    MP,
    /** Full board. */
    PC
}
