package io.mateu.zcbe.core;

/**
 * Builds the {@link ValuationGrid} of one option. Uses the same rules and arithmetic as the
 * search, so the grid total always equals the search total. Never runs for discarded options.
 */
public final class Valuator {

    private Valuator() {
    }

    /** Valuates option {@code i} of a search result, against the same catalog the search used. */
    public static boolean valuate(SearchRequest req, SearchResult result, int i, ValuationGrid out) {
        return valuate(result.catalog, result.hotelIndex(i), result.room(i), result.board(i), req, out);
    }

    /**
     * Valuates a given hotel, room and board for the request.
     *
     * @return false if the option is not available (the grid is then left empty)
     */
    public static boolean valuate(Catalog catalog, int hotelIndex, int room, int board,
                                  SearchRequest req, ValuationGrid out) {
        out.nights = 0;
        out.exactTotal = 0;
        final HotelSnapshot h = catalog.hotels[hotelIndex];
        final int checkIn = req.checkIn;
        final int nights = req.nights;
        final int lead = checkIn - req.bookingDay;
        if (lead < 0 || room < 0 || room >= h.rooms || board < 0 || board >= h.boards) {
            return false;
        }
        final int d0 = Rules.openDayIndex(h, checkIn, nights);
        if (d0 < 0) {
            return false;
        }
        Rules.occupancy(h, req);
        if (!Rules.roomAvailable(h, room, d0, nights, lead, req.effAdults, req.effChildren)) {
            return false;
        }
        final int base = (room * h.boards + board) * h.days + d0;
        for (int n = 0; n < nights; n++) {
            if (h.rate[base + n] <= 0) {
                return false;
            }
        }
        final int extraAdults = Math.max(0, req.effAdults - h.includedAdults[room]);
        final int offer = Rules.bestOffer(h, checkIn, nights, lead);
        final long bp = offer < 0 ? 0 : h.offerBp[offer];
        long total = 0;
        for (int n = 0; n < nights; n++) {
            final long rate = h.rate[base + n];
            final long extra = h.extraAdult[base + n];
            // raw units (1e-4 cent) per concept, then scaled to 1e-8 cent
            final long rawBase = rate * Money.BP;
            final long rawAdults = extra * extraAdults * Money.BP;
            final long rawChildren = extra * req.childBp;
            final long rawNight = rawBase + rawAdults + rawChildren;
            out.day[n] = checkIn + n;
            out.base[n] = rawBase * Money.BP;
            out.extraAdults[n] = rawAdults * Money.BP;
            out.children[n] = rawChildren * Money.BP;
            out.offer[n] = -rawNight * bp;
            total += rawNight * (Money.BP - bp);
        }
        out.nights = nights;
        out.hotelId = h.hotelId;
        out.room = room;
        out.board = board;
        out.offerIndex = offer;
        out.extraAdultCount = extraAdults;
        out.exactTotal = total;
        return true;
    }
}
