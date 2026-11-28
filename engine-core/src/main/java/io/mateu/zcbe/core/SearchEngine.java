package io.mateu.zcbe.core;

/**
 * Availability and pricing search (model v2). Stateless and thread-safe: any number of threads may
 * share one engine, each with its own {@link SearchRequest} and {@link SearchResult}.
 *
 * <p>Hot path contract: one volatile read of the catalog, no locks, no allocation, no boxing, no
 * collections. Cheap discards first, prices last; offers only for candidates that can still win;
 * the tourist tax only for the winner. See docs/design/model-v2.md §13.
 */
public final class SearchEngine {

    private final CatalogRef catalog;

    public SearchEngine(CatalogRef catalog) {
        this.catalog = catalog;
    }

    /**
     * Fills {@code out} with the cheapest option (selling price before taxes) of every available
     * hotel of the destination, in catalog order.
     *
     * @return number of hotels with an option
     */
    public int search(SearchRequest req, SearchResult out) {
        final Catalog cat = catalog.get();              // the only shared read
        out.clear(cat);
        final int lead = req.checkIn - req.bookingDay;
        if (lead < 0) {
            return 0;                                   // arrival in the past
        }
        final int[] candidates = cat.hotelsOf(req.destinationId);
        final HotelSnapshot[] hotels = cat.hotels;
        for (int k = 0; k < candidates.length; k++) {
            final int hi = candidates[k];
            searchHotel(hotels[hi], hi, req, lead, out);
        }
        return out.size();
    }

    private static void searchHotel(HotelSnapshot h, int hi, SearchRequest req, int lead, SearchResult out) {
        final int nights = req.nights;
        final int d0 = Rules.openDayIndex(h, req.checkIn, nights);
        if (d0 < 0) {
            return;
        }
        Rules.classify(h, req);
        final int units = req.roomsRequested;

        // rooms: occupancy and shared inventory, once for every plan
        long roomsOk = 0;
        long roomsOnRequest = 0;
        for (int r = 0, rooms = h.rooms; r < rooms; r++) {
            if (!Rules.occupancyFits(h, r, req.effAdults, req.effChildren, req.effInfants)) {
                continue;
            }
            int status = Rules.inventory(h, r, d0, nights, units);
            if (status == Rules.UNAVAILABLE) {
                continue;
            }
            roomsOk |= 1L << r;
            if (status == Rules.AVAILABLE_ON_REQUEST) {
                roomsOnRequest |= 1L << r;
            }
        }
        if (roomsOk == 0) {
            return;
        }
        Rules.prepareOffers(h, req, lead);
        Rules.preparePackages(h, req);

        final int days = h.days;
        final int boards = h.boards;
        final int[] values = h.tariffValues;
        final short[] tariffIndex = h.tariffIndex;
        final long[] w = req.weights;
        final int[] nz = req.nonZeroSlots;
        final long[] nightUnits = req.nightUnits;
        final boolean offers = req.eligibleCount > 0;

        long bestSelling = Long.MAX_VALUE;
        long bestNet = 0;
        long bestOffers = 0;
        int bestPlan = -1;
        int bestRoom = -1;
        int bestBoard = -1;

        for (int p = 0, plans = h.plans; p < plans; p++) {
            if (!Rules.planSellable(h, p, req)) {
                continue;
            }
            final int slots = h.planSlots[p];
            final int planValues = h.tariffOffset[p];
            for (long pending = roomsOk; pending != 0; pending &= pending - 1) {
                final int r = Long.numberOfTrailingZeros(pending);
                if (!Rules.restrictionsOk(h, p, r, d0, nights, lead, req.channel)) {
                    continue;
                }
                final int main = Rules.weights(h, p, r, req);
                if (main < 0) {
                    continue;
                }
                final int nzCount = req.nonZeroCount;
                final int dayBase = (p * h.rooms + r) * days + d0;
                for (int b = 0; b < boards; b++) {
                    long accommodation = 0;
                    int i = 0;
                    for (; i < nights; i++) {
                        final int v = planValues + (tariffIndex[dayBase + i] * boards + b) * slots;
                        if (values[v + main] <= 0) {
                            break;                      // not for sale on this night
                        }
                        long night = 0;
                        for (int z = 0; z < nzCount; z++) {
                            final int s = nz[z];
                            night += w[s] * values[v + s];
                        }
                        nightUnits[i] = night;
                        accommodation += night;
                    }
                    if (i < nights) {
                        continue;
                    }
                    final long packages = Rules.packageUnits(h, req, p, r, b);
                    long mask = 0;
                    if (offers) {
                        // offers only if the best they could do might beat the current winner
                        long lower = Math.max(0, accommodation * (Money.BP - req.boundBp) / Money.BP - req.boundFixed);
                        long lowerSelling = Rules.selling(h, p, req.channel, Rules.toCents((lower + packages) * units), units);
                        if (lowerSelling < bestSelling) {
                            accommodation = Rules.applyOffers(h, req, p, r, b, accommodation, false);
                            mask = req.offerMask;
                        }
                    }
                    final long net = Rules.toCents((accommodation + packages) * units);
                    final long selling = Rules.selling(h, p, req.channel, net, units);
                    if (selling < bestSelling) {        // strictly cheaper wins; ties keep lower plan, room, board
                        bestSelling = selling;
                        bestNet = net;
                        bestOffers = mask;
                        bestPlan = p;
                        bestRoom = r;
                        bestBoard = b;
                    }
                }
            }
        }
        if (bestPlan >= 0) {
            int flags = ((roomsOnRequest >>> bestRoom) & 1L) != 0 ? SearchResult.ON_REQUEST : 0;
            if (h.planRefundable[bestPlan]) {
                flags |= SearchResult.REFUNDABLE;
            }
            out.add(hi, h.hotelId, bestPlan, bestRoom, bestBoard, bestOffers, bestNet, bestSelling,
                    Rules.touristTax(h, req), flags);
        }
    }
}
