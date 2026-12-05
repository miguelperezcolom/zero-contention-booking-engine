package io.mateu.zcbe.core;

/**
 * ORACLE — a frozen copy of {@code Valuator} (2026-12-05) over {@link ReferenceRules}, test scope
 * only. Same rules as {@link ReferenceRules}: changed only when the model changes, never for speed.
 */
final class ReferenceValuator {

    private ReferenceValuator() {
    }

    /**
     * Valuates option {@code i} of a search result, against the same catalog the search used.
     *
     * @throws IllegalArgumentException for a mixed-occupancy option, whose rooms are valued one by
     *         one with {@link #valuateRoom}
     */
    public static boolean valuate(SearchRequest req, SearchResult result, int i, ValuationGrid out) {
        if (result.mixedRooms(i) > 0) {
            throw new IllegalArgumentException("a mixed-occupancy option is valued room by room: valuateRoom");
        }
        return valuateOption(req, result, i, out);
    }

    private static boolean valuateOption(SearchRequest req, SearchResult result, int i, ValuationGrid out) {
        return valuate(result.catalog, result.hotelIndex(i), result.plan(i), result.pricedRoom(i), result.pricedBoard(i),
                req, out);
    }

    /**
     * Valuates room {@code k} of a mixed-occupancy option (each room is valued alone; markup and VAT of
     * the booking are applied once by the search, on the sum of the rooms' nets).
     */
    public static boolean valuateRoom(SearchRequest req, SearchResult result, int i, int k, ValuationGrid out) {
        if (result.mixedRooms(i) == 0) {
            return valuateOption(req, result, i, out);
        }
        return valuate(result.catalog, result.hotelIndex(i), result.plan(i), result.pricedRoom(i, k), result.pricedBoard(i),
                req.roomRequests[k], out);
    }

    /**
     * Valuates a given hotel, plan, room and board for the request.
     *
     * @return false if the option is not available (the grid is then left empty)
     */
    public static boolean valuate(Catalog catalog, int hotelIndex, int plan, int room, int board,
                                  SearchRequest req, ValuationGrid out) {
        out.nights = 0;
        final HotelSnapshot h = catalog.hotel(hotelIndex);
        final int nights = req.nights;
        final int lead = req.checkIn - req.bookingDay;
        if (lead < 0 || plan < 0 || plan >= h.plans || room < 0 || room >= h.rooms || board < 0 || board >= h.boards) {
            return false;
        }
        final int d0 = ReferenceRules.openDayIndex(h, req.checkIn, nights);
        if (d0 < 0) {
            return false;
        }
        ReferenceRules.classify(h, req);
        if (!ReferenceRules.occupancyFits(h, room, req.effAdults, req.effChildren, req.effInfants)) {
            return false;
        }
        // rooms the plan can sell (a room upgrade needs its room available), then the requested one
        long roomsOk = 0;
        if (h.offType.length > 0) {
            for (int t = 0; t < h.rooms; t++) {
                if (ReferenceRules.occupancyFits(h, t, req.effAdults, req.effChildren, req.effInfants)
                        && ReferenceRules.planRoomLine(h, plan, t, req, d0, nights, req.roomsRequested) >= 0) {
                    roomsOk |= 1L << t;
                }
            }
        }
        int line = ReferenceRules.planRoomLine(h, plan, room, req, d0, nights, req.roomsRequested);
        int inventory = req.lineStatus;
        if (line < 0 || !ReferenceRules.planSellable(h, plan, req)
                || !ReferenceRules.restrictionsOk(h, plan, room, d0, nights, lead, req.channel)) {
            return false;
        }
        final int main = ReferenceRules.weights(h, plan, room, req);
        if (main < 0) {
            return false;
        }
        final long[] w = req.weights;
        final int slots = h.slots(plan);
        final int units = req.roomsRequested;

        // split the weights into base / extra adults / children, per pricing mode
        long extraW0 = 0;
        long extraW1 = 0;
        int extraAdults = 0;
        long adultW0 = w[0];
        int mode = h.plan(plan, HotelSnapshot.PL_MODE);
        if (mode == 0) {
            extraAdults = Math.max(0, req.priceAdults - h.includedAdults(room));
            extraW1 = (long) extraAdults * Money.BP;
        } else if (mode == 1) {
            adultW0 = 0;
            if (req.priceAdults == 1) {
                adultW0 = h.adultFactor(plan, 0);
            } else {
                for (int a = 1; a <= req.priceAdults; a++) {
                    adultW0 += h.adultFactor(plan, Math.min(a, 4));
                }
            }
        } else if (mode == 2) {
            extraAdults = Math.max(0, req.priceAdults - 5);
        }

        final int[] values = h.hdr;
        ReferenceRules.nightOffsets(h, plan, room, d0, nights, req);
        long accommodation = 0;
        for (int n = 0; n < nights; n++) {
            final int v = req.nightOffsets[n] + board * slots;
            if (values[v + main] <= 0) {
                out.nights = 0;
                return false;
            }
            long b = 0;
            long e = 0;
            long c = 0;
            if (mode == 0) {
                b = w[0] * values[v];
                e = extraW1 * values[v + 1];
                c = (w[1] - extraW1) * values[v + 1];
            } else if (mode == 1) {
                b = adultW0 * values[v];
                c = (w[0] - adultW0) * values[v];
            } else if (mode == 2) {
                b = w[main] * values[v + main];
                e = w[5] * values[v + 5];
                for (int k = 6; k < slots; k++) {
                    c += w[k] * values[v + k];
                }
            } else {                                    // positional: unit and adults / children and infants
                for (int k = 0; k < 2 + Limits.POS_ADULTS; k++) {
                    b += w[k] * values[v + k];
                }
                for (int k = 2 + Limits.POS_ADULTS; k < slots; k++) {
                    c += w[k] * values[v + k];
                }
            }
            req.nightUnits[n] = b + e + c;
            accommodation += b + e + c;
            out.day[n] = req.checkIn + n;
            out.base[n] = b * units;
            out.extraAdults[n] = e * units;
            out.children[n] = c * units;
        }

        ReferenceRules.prepareOffers(h, req, lead);
        ReferenceRules.preparePackages(h, req);
        if (!ReferenceRules.extrasAvailable(h, req, plan, room, board)) {
            out.nights = 0;
            return false;
        }
        long afterOffers = accommodation;
        long mask = 0;
        long stay = 0;
        int soldRoom = room;
        int soldBoard = board;
        if (req.eligibleCount > 0) {
            req.offerRoomsOk = roomsOk;
            afterOffers = ReferenceRules.applyOffers(h, req, plan, room, board, accommodation, true);
            mask = req.offerMask;
            stay = req.stayDiscount;
            if (req.upgradeRoom >= 0) {
                soldRoom = req.upgradeRoom;
                line = ReferenceRules.planRoomLine(h, plan, soldRoom, req, d0, nights, req.roomsRequested);
                inventory = req.lineStatus;
            }
            if (req.upgradeBoard >= 0) {
                soldBoard = req.upgradeBoard;
            }
        }
        for (int n = 0; n < nights; n++) {
            out.offer[n] = req.eligibleCount > 0 ? (req.bestNights[n] - req.nightUnits[n]) * units : 0;
            long pk = 0;
            for (int k = 0; k < h.pkgPlans.length; k++) {
                if (ReferenceRules.packageActive(h, req, k, plan, room, board) && ReferenceRules.packageOnNight(h, k, req.checkIn + n, n, nights)) {
                    pk += req.packagePerNight[k] * req.packageQty[k];
                }
            }
            out.packages[n] = pk * Money.BP * units;
        }
        long flat = 0;
        for (int k = 0; k < h.pkgPlans.length; k++) {
            if (ReferenceRules.packageActive(h, req, k, plan, room, board)) {
                flat += req.packagePerStay[k] * req.packageQty[k];
            }
        }
        // the per-stay offer cannot take the accommodation below zero (same rule as the search)
        long nightsAfter = 0;
        for (int n = 0; n < nights; n++) {
            nightsAfter += req.eligibleCount > 0 ? req.bestNights[n] : req.nightUnits[n];
        }
        out.stayOffer = -(nightsAfter - afterOffers) * units;
        out.stayPackages = flat * Money.BP * units;

        long packages = ReferenceRules.packageUnits(h, req, plan, room, board);
        out.netCents = ReferenceRules.netCents(h, plan, (afterOffers + packages) * units);
        out.sellingCents = ReferenceRules.selling(h, plan, req.channel, out.netCents, units);
        out.markupCents = out.sellingCents - out.netCents;
        out.vatCents = ReferenceRules.vat(h, plan, out.sellingCents);
        out.taxCents = ReferenceRules.touristTax(h, req) + out.vatCents;
        out.nights = nights;
        out.rooms = units;
        out.hotelId = h.hotelId;
        out.plan = plan;
        out.room = soldRoom;
        out.board = soldBoard;
        out.pricedRoom = room;
        out.pricedBoard = board;
        out.points = h.offType.length > 0 ? ReferenceRules.points(h, req, plan, room, board, lead) : 0;
        out.line = line;
        out.offers = mask;
        out.extraAdultCount = extraAdults;
        out.onRequest = inventory == ReferenceRules.AVAILABLE_ON_REQUEST;
        out.refundable = h.refundable(plan);
        return true;
    }
}
