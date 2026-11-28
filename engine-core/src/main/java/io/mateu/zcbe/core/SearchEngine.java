package io.mateu.zcbe.core;

/**
 * Availability and pricing search. Stateless and thread-safe: any number of threads may share
 * one engine, each with its own {@link SearchRequest} and {@link SearchResult}.
 *
 * <p>Hot path contract: one volatile read of the catalog, no locks, no allocation, no boxing,
 * no collections. Cheap discards first, price last; only the winner of each hotel is rounded.
 */
public final class SearchEngine {

    private static final int EARLY_BOOKING = OfferType.EARLY_BOOKING.ordinal();

    static {
        // Rules.bestOffer relies on this encoding.
        if (EARLY_BOOKING != 0 || OfferType.LONG_STAY.ordinal() != 1) {
            throw new AssertionError("OfferType ordinals changed");
        }
    }

    private final CatalogRef catalog;

    public SearchEngine(CatalogRef catalog) {
        this.catalog = catalog;
    }

    /**
     * Fills {@code out} with the cheapest option of every available hotel of the destination,
     * in catalog order.
     *
     * @return number of hotels with an option
     */
    public int search(SearchRequest req, SearchResult out) {
        final Catalog cat = catalog.get();           // the only shared read
        out.clear(cat);
        final int checkIn = req.checkIn;
        final int nights = req.nights;
        final int lead = checkIn - req.bookingDay;
        if (lead < 0) {
            return 0;                                // arrival in the past
        }
        final int[] candidates = cat.hotelsOf(req.destinationId);
        final HotelSnapshot[] hotels = cat.hotels;
        for (int k = 0; k < candidates.length; k++) {
            final int hi = candidates[k];
            final HotelSnapshot h = hotels[hi];
            final int d0 = Rules.openDayIndex(h, checkIn, nights);
            if (d0 < 0) {
                continue;
            }
            Rules.occupancy(h, req);
            final int adults = req.effAdults;
            final int children = req.effChildren;
            final long childBp = req.childBp;
            final int days = h.days;
            final int boards = h.boards;
            final int[] rate = h.rate;
            final int[] extra = h.extraAdult;

            long bestRaw = Long.MAX_VALUE;
            int bestRoom = -1;
            int bestBoard = -1;
            for (int r = 0, rooms = h.rooms; r < rooms; r++) {
                if (!Rules.roomAvailable(h, r, d0, nights, lead, adults, children)) {
                    continue;
                }
                final int extraAdults = Math.max(0, adults - h.includedAdults[r]);
                final long paxFactor = extraAdults * Money.BP + childBp;
                for (int b = 0; b < boards; b++) {
                    final int base = (r * boards + b) * days + d0;
                    long sumRate = 0;
                    long sumExtra = 0;
                    int i = 0;
                    for (; i < nights; i++) {
                        final int night = rate[base + i];
                        if (night <= 0) {
                            break;
                        }
                        sumRate += night;
                        sumExtra += extra[base + i];
                    }
                    if (i < nights) {
                        continue;                    // some night not for sale on this board
                    }
                    final long raw = sumRate * Money.BP + sumExtra * paxFactor;
                    if (raw < bestRaw) {             // strictly cheaper wins; ties keep lowest room, board
                        bestRaw = raw;
                        bestRoom = r;
                        bestBoard = b;
                    }
                }
            }
            if (bestRoom >= 0) {
                // The offer is chosen per hotel and is the same % for every option, so it does not
                // change which option is cheapest: apply it (and round) only to the winner.
                final int offer = Rules.bestOffer(h, checkIn, nights, lead);
                final int bp = offer < 0 ? 0 : h.offerBp[offer];
                out.add(hi, h.hotelId, bestRoom, bestBoard, offer, Money.toCents(bestRaw, bp));
            }
        }
        return out.size();
    }
}
