package io.mateu.zcbe.core;

/** How a room type is sold on a night. Inventory is shared by every rate plan of the room. */
public enum InventoryMode {
    /** Needs allotment for the requested rooms. */
    ALLOTMENT,
    /** Always available. */
    FREE_SALE,
    /** Available, but the booking must be confirmed by the hotel. */
    ON_REQUEST
}
