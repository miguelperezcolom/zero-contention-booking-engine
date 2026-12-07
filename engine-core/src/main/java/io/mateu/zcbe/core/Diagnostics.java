package io.mateu.zcbe.core;

/**
 * Explains why options are discarded, checking the same rules in the same order as the search but
 * one at a time. Slow on purpose and never used by the search: for dataset statistics and
 * debugging. A test keeps it in agreement with {@link SearchEngine}.
 */
public final class Diagnostics {

    private Diagnostics() {
    }

    /** First reason why the hotel cannot be sold at all for the request, or NONE. */
    public static DiscardReason hotel(Catalog catalog, int hotelIndex, SearchRequest req) {
        HotelSnapshot h = catalog.hotel(hotelIndex);
        int d0 = req.checkIn - h.firstDay;
        if (req.checkIn < req.bookingDay || d0 < 0 || d0 + req.nights > h.days) {
            return DiscardReason.OUT_OF_HORIZON;
        }
        if (Bits.anySet(h.bits, 0, d0, d0 + req.nights)) {
            return DiscardReason.STOP_SALES;
        }
        return DiscardReason.NONE;
    }

    /** First reason why a plan and room (any board) is discarded, or NONE if some board can be sold. */
    public static DiscardReason option(Catalog catalog, int hotelIndex, int plan, int room, SearchRequest req) {
        DiscardReason hotel = hotel(catalog, hotelIndex, req);
        if (hotel != DiscardReason.NONE) {
            return hotel;
        }
        HotelSnapshot h = catalog.hotel(hotelIndex);
        int d0 = req.checkIn - h.firstDay;
        int n = req.nights;
        int lead = req.checkIn - req.bookingDay;
        Rules.classify(h, req);
        if (!Rules.occupancyFits(h, room, req.effAdults, req.effChildren, req.effInfants)) {
            return DiscardReason.OCCUPANCY;
        }
        if (Bits.anySet(h.bits, h.bitsRoomStop + room * h.words, d0, d0 + n)) {
            return DiscardReason.STOP_SALES;
        }
        if (Rules.planRoomLine(h, plan, room, req, d0, n, req.roomsRequested) < 0) {
            return DiscardReason.NO_INVENTORY;
        }
        if (!Rules.planSellable(h, plan, req)) {
            return DiscardReason.PLAN_NOT_SOLD;
        }
        for (int i = 0; i < n; i++) {
            if (h.closed(plan, room, d0 + i) || (h.closedChannels(plan, room, d0 + i) & (1L << req.channel)) != 0) {
                return DiscardReason.CLOSED;
            }
        }
        if (h.closedToArrival(plan, room, d0)) {
            return DiscardReason.CLOSED_TO_ARRIVAL;
        }
        if (d0 + n < h.days && h.closedToDeparture(plan, room, d0 + n)) {
            return DiscardReason.CLOSED_TO_DEPARTURE;
        }
        int min = h.minLosArrival(plan, room, d0);
        int max = h.maxLosArrival(plan, room, d0);
        if (n < min || (max != 0 && n > max) || (n <= 8 && (h.losNotAvailable(plan, room, d0) & (1 << (n - 1))) != 0)) {
            return DiscardReason.LENGTH_OF_STAY;
        }
        for (int i = 0; i < n; i++) {
            int maxThrough = h.maxStayThrough(plan, room, d0 + i);
            if (n < h.minStayThrough(plan, room, d0 + i) || (maxThrough != 0 && n > maxThrough)) {
                return DiscardReason.LENGTH_OF_STAY;
            }
        }
        int maxAdvance = h.maxAdvance(plan, room, d0);
        if (maxAdvance != 0 && lead > maxAdvance) {
            return DiscardReason.ADVANCE;
        }
        for (int i = 0; i < n; i++) {
            if (lead + i < h.minAdvance(plan, room, d0 + i)) {
                return DiscardReason.ADVANCE;
            }
        }
        int main = Rules.weights(h, plan, room, req);
        if (main < 0) {
            return DiscardReason.NOT_FOR_SALE;
        }
        Rules.preparePackages(h, req);
        boolean anySellable = false;
        for (int b = 0; b < h.boards; b++) {
            boolean sellable = true;
            for (int i = 0; i < n && sellable; i++) {
                sellable = h.price(plan, room, b, d0 + i, main) > 0;
            }
            anySellable |= sellable;
            if (sellable && Rules.extrasAvailable(h, req, plan, room, b)) {
                return DiscardReason.NONE;
            }
        }
        return anySellable ? DiscardReason.NO_EXTRA : DiscardReason.NOT_FOR_SALE;
    }
}
