package io.mateu.zcbe.core;

/**
 * Explains why options are discarded, checking the same rules in the same order as the search
 * but one at a time. Slow on purpose and never used by the search: it is for dataset statistics
 * and debugging. A test keeps it in agreement with {@link SearchEngine}.
 */
public final class Diagnostics {

    private Diagnostics() {
    }

    /** First reason why the hotel cannot be sold at all for the request, or NONE. */
    public static DiscardReason hotel(Catalog catalog, int hotelIndex, SearchRequest req) {
        HotelSnapshot h = catalog.hotels[hotelIndex];
        int d0 = req.checkIn - h.firstDay;
        if (req.checkIn < req.bookingDay || d0 < 0 || d0 + req.nights > h.days) {
            return DiscardReason.OUT_OF_HORIZON;
        }
        if (Bits.anySet(h.stopSales, 0, d0, d0 + req.nights)) {
            return DiscardReason.STOP_SALES;
        }
        return DiscardReason.NONE;
    }

    /** First reason why the room (any board) is discarded, or NONE if it can be sold on some board. */
    public static DiscardReason room(Catalog catalog, int hotelIndex, int room, SearchRequest req) {
        DiscardReason hotel = hotel(catalog, hotelIndex, req);
        if (hotel != DiscardReason.NONE) {
            return hotel;
        }
        HotelSnapshot h = catalog.hotels[hotelIndex];
        int d0 = req.checkIn - h.firstDay;
        int n = req.nights;
        int lead = req.checkIn - req.bookingDay;
        Rules.occupancy(h, req);
        int adults = req.effAdults;
        int children = req.effChildren;
        if (adults > h.maxAdults[room] || children > h.maxChildren[room] || adults + children > h.maxOccupancy[room]) {
            return DiscardReason.CAPACITY;
        }
        if (Bits.get(h.closedToArrival, room * h.words, d0)) {
            return DiscardReason.CLOSED_TO_ARRIVAL;
        }
        int base = room * h.days + d0;
        for (int i = 0; i < n; i++) {
            if (h.minStay[base + i] > n) {
                return DiscardReason.MIN_STAY;
            }
        }
        for (int i = 0; i < n; i++) {
            if (h.release[base + i] > lead + i) {
                return DiscardReason.RELEASE;
            }
        }
        for (int i = 0; i < n; i++) {
            if (h.allotment[base + i] <= 0) {
                return DiscardReason.NO_ALLOTMENT;
            }
        }
        for (int b = 0; b < h.boards; b++) {
            int rb = (room * h.boards + b) * h.days + d0;
            boolean sellable = true;
            for (int i = 0; i < n && sellable; i++) {
                sellable = h.rate[rb + i] > 0;
            }
            if (sellable) {
                return DiscardReason.NONE;
            }
        }
        return DiscardReason.NOT_FOR_SALE;
    }
}
