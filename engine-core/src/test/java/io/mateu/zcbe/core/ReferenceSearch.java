package io.mateu.zcbe.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * ORACLE — what {@link SearchEngine#search} must return, computed the slow and obvious way.
 *
 * <p>Every hotel of the catalog whose destination matches, in catalog order; for each, every
 * (plan, room, board) valued one by one with {@link ReferenceValuator}, and the cheapest kept. Mixed
 * occupancies: every assignment of room types to the rooms, checked against the inventory together.
 * No bounds, no cheapest-first order, no memo, no derived shortcut arrays.
 *
 * <p>Tie rules, written out here because the fast path gets them implicitly from its order:
 * <ul>
 *   <li>one occupancy: the lowest total (selling + VAT); ties go to the lowest (plan, priced room,
 *       board), in that order;</li>
 *   <li>mixed occupancies: per (plan, board) the lowest net of the booking; ties go to the first
 *       assignment when the room types of each room are ranked by their net (ties by room type) and
 *       assignments compared room by room on those ranks. Across (plan, board): the lowest total,
 *       ties to the lowest plan, then board.</li>
 * </ul>
 * Changed only when the model changes, never for speed (see {@link ReferenceRules}).
 */
final class ReferenceSearch {

    private ReferenceSearch() {
    }

    static int search(Catalog cat, SearchRequest req, SearchResult out) {
        out.clear(cat);
        if (req.checkIn - req.bookingDay < 0) {
            return 0;
        }
        boolean mixed = req.extraRoomCount > 0 && req.mixedOccupancies();
        if (mixed) {
            req.prepareRooms();
        }
        ValuationGrid g = new ValuationGrid();
        for (int hi = 0; hi < cat.size(); hi++) {
            HotelSnapshot h = cat.hotel(hi);
            if (h.destinationId != req.destinationId) {
                continue;
            }
            if (mixed) {
                mixedHotel(cat, h, hi, req, out);
            } else {
                oneOccupancy(cat, h, hi, req, out, g);
            }
        }
        return out.size();
    }

    private static void oneOccupancy(Catalog cat, HotelSnapshot h, int hi, SearchRequest req, SearchResult out, ValuationGrid g) {
        long bestTotal = Long.MAX_VALUE;
        int bp = -1, bRoom = -1, bBoard = -1, bSoldRoom = -1, bSoldBoard = -1, bLine = -1;
        long bOffers = 0, bNet = 0, bSelling = 0, bTax = 0;
        boolean bOnRequest = false;
        for (int p = 0; p < h.plans; p++) {
            for (int r = 0; r < h.rooms; r++) {
                for (int b = 0; b < h.boards; b++) {
                    if (!ReferenceValuator.valuate(cat, hi, p, r, b, req, g)) {
                        continue;
                    }
                    long total = g.sellingCents() + g.vatCents();
                    if (total < bestTotal) {            // strict: ties keep the lowest (plan, room, board)
                        bestTotal = total;
                        bp = p;
                        bRoom = r;
                        bBoard = b;
                        bSoldRoom = g.room();
                        bSoldBoard = g.board();
                        bLine = g.line();
                        bOffers = g.offers();
                        bNet = g.netCents();
                        bSelling = g.sellingCents();
                        bTax = g.taxCents();
                        bOnRequest = g.onRequest();
                    }
                }
            }
        }
        if (bp < 0) {
            return;
        }
        out.add(hi, h.hotelId, bp, bSoldRoom, bSoldBoard, bRoom, bBoard, bLine, bOffers, bNet, bSelling, bTax,
                flags(h, bp, bOnRequest));
    }

    private static int flags(HotelSnapshot h, int p, boolean onRequest) {
        int flags = onRequest ? SearchResult.ON_REQUEST : 0;
        if (h.hdr[h.planBase + p * HotelSnapshot.PLAN_STRIDE + HotelSnapshot.PL_REFUNDABLE] != 0) {
            flags |= SearchResult.REFUNDABLE;
        }
        return flags;
    }

    // ================================================================ mixed occupancies

    /** One room of the booking valued alone in one room type. */
    private static final class Cell {
        boolean ok;
        long net;
        long tax;                                       // without VAT: VAT goes on the booking
        long offers;
        int line;
        int houseLine;                                  // the house line too, for pools bound to the house; -1 if not
        int sold;
        int soldBoard;
        boolean onRequest;
    }

    private static void mixedHotel(Catalog cat, HotelSnapshot h, int hi, SearchRequest req, SearchResult out) {
        final int d0 = ReferenceRules.openDayIndex(h, req.checkIn, req.nights);
        if (d0 < 0) {
            return;
        }
        final int rooms = req.roomsRequested;
        final int types = h.rooms;
        ValuationGrid g = new ValuationGrid();
        long bestTotal = Long.MAX_VALUE;
        int bestPlan = -1, bestBoard = -1;
        long bestNet = 0, bestSelling = 0, bestTax = 0, bestOffers = 0;
        boolean bestOnRequest = false;
        int[] winSold = new int[rooms], winPriced = new int[rooms], winBoard = new int[rooms], winLine = new int[rooms];

        for (int p = 0; p < h.plans; p++) {
            if (!ReferenceRules.planSellable(h, p, req)) {
                continue;
            }
            int planAt = h.planBase + p * HotelSnapshot.PLAN_STRIDE;
            int pool = h.hdr[planAt + HotelSnapshot.PL_POOL];
            int share = h.hdr[planAt + HotelSnapshot.PL_SHARE];
            boolean bound = pool != 0 && (h.poolFlags[pool] & HotelSnapshot.POOL_BOUND_TO_HOUSE) != 0;
            for (int b = 0; b < h.boards; b++) {
                Cell[][] cell = new Cell[rooms][types];
                int[][] rank = new int[rooms][];        // room types of each room, by net then type
                boolean every = true;
                for (int k = 0; k < rooms; k++) {
                    SearchRequest one = req.roomRequests[k];
                    java.util.List<Integer> ok = new java.util.ArrayList<>();
                    for (int r = 0; r < types; r++) {
                        Cell c = new Cell();
                        cell[k][r] = c;
                        if (!ReferenceValuator.valuate(cat, hi, p, r, b, one, g)) {
                            continue;
                        }
                        c.ok = true;
                        c.net = g.netCents();
                        c.tax = g.taxCents() - g.vatCents();
                        c.offers = g.offers();
                        c.line = g.line();
                        c.sold = g.room();
                        c.soldBoard = g.board();
                        c.onRequest = g.onRequest();
                        c.houseLine = bound ? ReferenceRules.matchingLine(h, 0, g.room(), one.effAdults, one.effChildren) : -1;
                        ok.add(r);
                    }
                    final int kk = k;
                    ok.sort((x, y) -> cell[kk][x].net != cell[kk][y].net ? Long.compare(cell[kk][x].net, cell[kk][y].net)
                            : Integer.compare(x, y));
                    rank[k] = ok.stream().mapToInt(Integer::intValue).toArray();
                    every &= rank[k].length > 0;
                }
                if (!every) {
                    continue;
                }
                // every assignment, in rank order (room 0 first); the first with the lowest net wins
                int[] pick = new int[rooms];            // position in rank[k]
                int[] best = null;
                long bestBookingNet = Long.MAX_VALUE;
                while (true) {
                    long net = 0;
                    int[] types01 = new int[rooms];
                    for (int k = 0; k < rooms; k++) {
                        types01[k] = rank[k][pick[k]];
                        net += cell[k][types01[k]].net;
                    }
                    if (net < bestBookingNet && fitsTogether(h, cell, types01, share, d0, req.nights)) {
                        bestBookingNet = net;
                        best = types01;
                    }
                    int k = rooms - 1;                  // next assignment: odometer, last room fastest
                    while (k >= 0 && ++pick[k] == rank[k].length) {
                        pick[k] = 0;
                        k--;
                    }
                    if (k < 0) {
                        break;
                    }
                }
                if (best == null) {
                    continue;
                }
                long selling = ReferenceRules.selling(h, p, req.channel, bestBookingNet, rooms);
                long vat = ReferenceRules.vat(h, p, selling);
                if (selling + vat < bestTotal) {        // strict: ties keep the lowest plan, then board
                    bestTotal = selling + vat;
                    bestSelling = selling;
                    bestNet = bestBookingNet;
                    bestPlan = p;
                    bestBoard = b;
                    bestOffers = 0;
                    bestOnRequest = false;
                    bestTax = vat;
                    for (int k = 0; k < rooms; k++) {
                        Cell c = cell[k][best[k]];
                        winSold[k] = c.sold;
                        winPriced[k] = best[k];
                        winBoard[k] = c.soldBoard;
                        winLine[k] = c.line;
                        bestOffers |= c.offers;
                        bestOnRequest |= c.onRequest;
                        bestTax += c.tax;
                    }
                }
            }
        }
        if (bestPlan < 0) {
            return;
        }
        out.add(hi, h.hotelId, bestPlan, winSold[0], winBoard[0], winPriced[0], bestBoard, winLine[0], bestOffers,
                bestNet, bestSelling, bestTax, flags(h, bestPlan, bestOnRequest));
        out.setRooms(rooms, winSold, winPriced, winBoard, winLine);
    }

    /**
     * Whether the rooms fit the inventory together: every line (and house line of a bound pool) must
     * sell as many units as rooms take it. One unit was already checked when each room was valued.
     */
    private static boolean fitsTogether(HotelSnapshot h, Cell[][] cell, int[] types, int share, int d0, int nights) {
        java.util.Map<Integer, Integer> poolUnits = new java.util.HashMap<>();
        java.util.Map<Integer, Integer> houseUnits = new java.util.HashMap<>();
        for (int k = 0; k < types.length; k++) {
            Cell c = cell[k][types[k]];
            poolUnits.merge(c.line, 1, Integer::sum);
            if (c.houseLine >= 0) {
                houseUnits.merge(c.houseLine, 1, Integer::sum);
            }
        }
        for (var e : poolUnits.entrySet()) {
            if (e.getValue() > 1 && ReferenceRules.lineInventory(h, e.getKey(), d0, nights, e.getValue(), share) == ReferenceRules.UNAVAILABLE) {
                return false;
            }
        }
        for (var e : houseUnits.entrySet()) {
            if (e.getValue() > 1 && ReferenceRules.lineInventory(h, e.getKey(), d0, nights, e.getValue(), (int) Money.BP) == ReferenceRules.UNAVAILABLE) {
                return false;
            }
        }
        return true;
    }

    // ================================================================ comparison

    /** Asserts that {@code actual} is exactly {@code expected}: same hotels in the same order, every field. */
    static void assertSameResults(SearchResult expected, SearchResult actual, String what) {
        assertEquals(expected.size(), actual.size(), what + ": hotels with an option");
        for (int i = 0; i < expected.size(); i++) {
            String at = what + ", result " + i + " (hotel " + expected.hotelId(i) + ")";
            assertEquals(expected.hotelIndex(i), actual.hotelIndex(i), at + ": hotel index");
            assertEquals(expected.hotelId(i), actual.hotelId(i), at + ": hotel id");
            assertEquals(expected.plan(i), actual.plan(i), at + ": plan");
            assertEquals(expected.room(i), actual.room(i), at + ": room");
            assertEquals(expected.board(i), actual.board(i), at + ": board");
            assertEquals(expected.pricedRoom(i), actual.pricedRoom(i), at + ": priced room");
            assertEquals(expected.pricedBoard(i), actual.pricedBoard(i), at + ": priced board");
            assertEquals(expected.line(i), actual.line(i), at + ": line");
            assertEquals(expected.offers(i), actual.offers(i), at + ": offers");
            assertEquals(expected.netCents(i), actual.netCents(i), at + ": net");
            assertEquals(expected.sellingCents(i), actual.sellingCents(i), at + ": selling");
            assertEquals(expected.taxCents(i), actual.taxCents(i), at + ": tax");
            assertEquals(expected.onRequest(i), actual.onRequest(i), at + ": on request");
            assertEquals(expected.refundable(i), actual.refundable(i), at + ": refundable");
            assertEquals(expected.mixedRooms(i), actual.mixedRooms(i), at + ": mixed rooms");
            for (int k = 0; k < expected.mixedRooms(i); k++) {
                assertEquals(expected.room(i, k), actual.room(i, k), at + ": room " + k);
                assertEquals(expected.pricedRoom(i, k), actual.pricedRoom(i, k), at + ": priced room " + k);
                assertEquals(expected.board(i, k), actual.board(i, k), at + ": board " + k);
                assertEquals(expected.line(i, k), actual.line(i, k), at + ": line " + k);
            }
        }
    }
}
