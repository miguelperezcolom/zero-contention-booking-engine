package io.mateu.zcbe.core;

/**
 * Availability rules and occupancy classification, shared by search and valuation so both
 * always agree. Static, allocation-free, small enough to be inlined by the JIT.
 */
final class Rules {

    private Rules() {
    }

    /** Hotel-level discards: stay inside the horizon and no stop sales on any night. Returns day index or -1. */
    static int openDayIndex(HotelSnapshot h, int checkIn, int nights) {
        int d0 = checkIn - h.firstDay;
        if (d0 < 0 || d0 + nights > h.days) {
            return -1;
        }
        if (Bits.anySet(h.stopSales, 0, d0, d0 + nights)) {
            return -1;
        }
        return d0;
    }

    /**
     * Classifies children with the hotel's age bands into {@code req.effAdults},
     * {@code req.effChildren} and {@code req.childBp} (sum of the children's percentages).
     */
    static void occupancy(HotelSnapshot h, SearchRequest req) {
        int adults = req.adults;
        int children = 0;
        long bp = 0;
        int[] ages = req.childAges;
        for (int i = 0, n = req.childCount; i < n; i++) {
            int band = h.bandOf(ages[i]);
            if (band < 0) {
                adults++;
            } else {
                children++;
                bp += h.bandBp[band];
            }
        }
        req.effAdults = adults;
        req.effChildren = children;
        req.childBp = bp;
    }

    /**
     * Room-level discards, cheapest first: capacity, closed to arrival, and then per night
     * minimum stay, release and allotment (fused in one pass over contiguous memory).
     *
     * @param lead days between booking and arrival ({@code >= 0})
     */
    static boolean roomAvailable(HotelSnapshot h, int r, int d0, int nights, int lead, int adults, int children) {
        if (adults > h.maxAdults[r] || children > h.maxChildren[r] || adults + children > h.maxOccupancy[r]) {
            return false;
        }
        if (Bits.get(h.closedToArrival, r * h.words, d0)) {
            return false;
        }
        int base = r * h.days + d0;
        byte[] minStay = h.minStay;
        byte[] release = h.release;
        short[] allotment = h.allotment;
        for (int i = 0; i < nights; i++) {
            int k = base + i;
            if (minStay[k] > nights || release[k] > lead + i || allotment[k] <= 0) {
                return false;
            }
        }
        return true;
    }

    /** Best eligible offer (highest discount; first one on ties), or -1. Offers never accumulate. */
    static int bestOffer(HotelSnapshot h, int checkIn, int nights, int lead) {
        int best = -1;
        int bestBp = 0;
        byte[] type = h.offerType;
        for (int o = 0; o < type.length; o++) {
            if (checkIn < h.offerArrivalFrom[o] || checkIn >= h.offerArrivalTo[o]) {
                continue;
            }
            int measure = type[o] == 0 ? lead : nights; // 0 = EARLY_BOOKING, 1 = LONG_STAY
            if (measure >= h.offerThreshold[o] && h.offerBp[o] > bestBp) {
                best = o;
                bestBp = h.offerBp[o];
            }
        }
        return best;
    }
}
