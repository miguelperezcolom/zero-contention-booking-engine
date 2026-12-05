package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The search takes shortcuts: plans, rooms and boards in price order, lower bounds that skip
 * candidates, offers evaluated only when they can still win, the inventory of a pool computed once
 * per hotel. None of that may change the answer. On random hotels that mix every feature, the
 * search must return exactly what valuing every (plan, room, board) one by one and keeping the
 * cheapest returns: same option, same prices, same inventory line, same flags.
 *
 * <p>The rules themselves (what is available, what it costs) are checked by hand in the tests of
 * each feature; this test checks that the fast path applies them to every candidate.
 */
class SearchAgainstBruteForceTest {

    static final int DEST = 7;
    static final int FIRST_DAY = Fixtures.day(2027, 3, 1);
    static final int DAYS = 60;
    static final int TODAY = FIRST_DAY - 30;
    static final PricingMode[] MODES = PricingMode.values();

    @Test
    void theSearchAlwaysReturnsTheCheapestOptionOfABruteForceValuation() {
        SplittableRandom rnd = new SplittableRandom(20261204);
        int compared = 0;
        int available = 0;
        for (int i = 0; i < 400; i++) {
            HotelSnapshot h = randomHotel(rnd, 1 + i);
            Catalog catalog = new Catalog(new HotelSnapshot[]{h});
            SearchEngine engine = new SearchEngine(new CatalogRef(catalog));
            for (int k = 0; k < 40; k++) {
                SearchRequest req = randomRequest(rnd);
                SearchResult r = new SearchResult(4);
                engine.search(req, r);
                Best best = bruteForce(catalog, h, req);
                String what = "hotel " + i + ", request " + k + ": " + describe(req);
                if (best == null) {
                    assertEquals(0, r.size(), what + " — the search found an option no valuation finds");
                    continue;
                }
                assertEquals(1, r.size(), what + " — the search missed " + best);
                assertEquals(best.plan, r.plan(0), what);
                assertEquals(best.room, r.room(0), what);
                assertEquals(best.board, r.board(0), what);
                assertEquals(best.pricedRoom, r.pricedRoom(0), what);
                assertEquals(best.pricedBoard, r.pricedBoard(0), what);
                assertEquals(best.selling, r.sellingCents(0), what);
                assertEquals(best.net, r.netCents(0), what);
                assertEquals(best.tax, r.taxCents(0), what);
                assertEquals(best.offers, r.offers(0), what);
                assertEquals(best.line, r.line(0), what);
                assertEquals(best.onRequest, r.onRequest(0), what);
                available++;
                compared++;
            }
        }
        assertTrue(available > 3_000, "too few available cases to mean anything: " + available);
        assertTrue(compared > 0);
    }

    private record Best(int plan, int room, int board, int pricedRoom, int pricedBoard, long selling, long tax, long net, long offers, int line, boolean onRequest,
                        long total) {
    }

    /**
     * Values every (plan, room, board) and keeps the cheapest for the client (selling price plus VAT);
     * ties go to the lowest plan, room, board.
     */
    private static Best bruteForce(Catalog catalog, HotelSnapshot h, SearchRequest req) {
        ValuationGrid g = new ValuationGrid();
        Best best = null;
        for (int p = 0; p < h.plans(); p++) {
            for (int room = 0; room < h.rooms(); room++) {
                for (int b = 0; b < h.boards(); b++) {
                    if (Valuator.valuate(catalog, 0, p, room, b, req, g)
                            && (best == null || g.sellingCents() + g.vatCents() < best.total)) {
                        best = new Best(p, g.room(), g.board(), room, b, g.sellingCents(), g.taxCents(), g.netCents(),
                                g.offers(), g.line(), g.onRequest(), g.sellingCents() + g.vatCents());
                    }
                }
            }
        }
        return best;
    }

    // ================================================================ random hotels

    private static HotelSnapshot randomHotel(SplittableRandom rnd, int id) {
        int rooms = 1 + rnd.nextInt(3);
        int boards = 1 + rnd.nextInt(3);
        int plans = 1 + rnd.nextInt(5);
        int end = FIRST_DAY + DAYS;
        HotelSnapshotBuilder b = new HotelSnapshotBuilder(id, DEST, FIRST_DAY, DAYS, rooms, boards, plans).infants(1);
        int bands = 1 + rnd.nextInt(2);
        b.childBand(2, bands == 1 ? 11 : 6);
        if (bands == 2) {
            b.childBand(7, 11);
        }
        for (int r = 0; r < rooms; r++) {
            int maxAdults = 2 + rnd.nextInt(3);
            int maxChildren = rnd.nextInt(4);
            int maxOcc = maxAdults + Math.max(0, maxChildren - rnd.nextInt(2));
            b.room(r, 1, maxAdults, maxChildren, 2, 1, maxOcc, 1 + rnd.nextInt(Math.min(2, maxAdults)));
        }

        // house inventory: allotment by periods, sometimes free sale or on request
        for (int r = 0; r < rooms; r++) {
            for (int d = FIRST_DAY; d < end; d += 10) {
                b.allotment(r, d, d + 10, rnd.nextInt(10) == 0 ? 0 : rnd.nextInt(4));
                int mode = rnd.nextInt(12);
                if (mode == 0) {
                    b.inventoryMode(r, d, d + 3, InventoryMode.FREE_SALE);
                } else if (mode == 1) {
                    b.inventoryMode(r, d, d + 3, InventoryMode.ON_REQUEST);
                }
            }
        }
        if (rnd.nextInt(8) == 0) {
            b.roomStopSales(rnd.nextInt(rooms), FIRST_DAY + rnd.nextInt(DAYS), FIRST_DAY + DAYS, true);
        }

        // a contract pool, sometimes bound to the house, with a single-use line and a fallback
        boolean pool = rnd.nextBoolean();
        if (pool) {
            b.pool(1, rnd.nextInt(3) == 0);
            boolean single = rnd.nextBoolean();
            if (single) {
                b.use(1, HotelSnapshotBuilder.occupancyBit(1, 0)).distribution(1, 0, 1)
                        .allotment(1, 0, 1, FIRST_DAY, end, rnd.nextInt(3));
            }
            for (int r = 0; r < rooms; r++) {
                b.distribution(1, r, 0);
                for (int d = FIRST_DAY; d < end; d += 15) {
                    b.allotment(1, r, 0, d, d + 15, rnd.nextInt(4));
                }
            }
            if (rooms > 1 && rnd.nextBoolean()) {
                b.fallback(1, rooms - 1, 0, 0, 0);
            }
            if (rnd.nextInt(4) == 0) {
                b.inventoryMode(1, 0, 0, FIRST_DAY + 5, FIRST_DAY + 9, InventoryMode.ON_REQUEST);
            }
        }

        for (int p = 0; p < plans; p++) {
            PricingMode mode = MODES[rnd.nextInt(MODES.length)];
            b.plan(p, mode, rnd.nextInt(4) == 0 ? CommercialModel.COMMISSIONABLE : CommercialModel.NET);
            switch (mode) {
                case PER_ROOM -> {
                    for (int band = 0; band < bands; band++) {
                        b.childPct(p, band, rnd.nextInt(3) * 5_000);
                    }
                    b.infantPct(p, rnd.nextInt(2) * 1_000);
                }
                case PER_PERSON -> {
                    b.adultFactor(p, 0, 12_000 + rnd.nextInt(5_000));
                    b.adultFactor(p, 3, 6_000 + rnd.nextInt(4_000));
                    b.childFactor(p, 0, 1, rnd.nextInt(2) * 5_000);
                }
                case POSITIONAL -> {
                    b.positional(p, rnd.nextBoolean(), rnd.nextBoolean());
                    if (rnd.nextInt(3) == 0) {
                        b.planBands(p, 1, 11, 15);
                    }
                }
                default -> {
                }
            }
            int slots = switch (mode) {
                case PER_ROOM -> 2;
                case PER_PERSON -> 1;
                case OCCUPANCY_TABLE -> 6 + bands;
                case POSITIONAL -> Limits.MAX_SLOTS;
            };
            int level = 5_000 + rnd.nextInt(20_000);
            for (int r = 0; r < rooms; r++) {
                for (int board = 0; board < boards; board++) {
                    for (int d = FIRST_DAY; d < end; d += 20) {
                        int[] s = new int[slots];
                        for (int k = 0; k < slots; k++) {
                            s[k] = rnd.nextInt(10) == 0 ? 0 : level / (k == 0 ? 1 : 3) + rnd.nextInt(3_000) + board * 2_000;
                        }
                        if (rnd.nextInt(25) == 0) {
                            s[0] = 0;                   // not for sale in this period
                        }
                        b.price(p, r, board, d, d + 20, s);
                    }
                }
            }
            if (pool && rnd.nextInt(3) != 0) {
                b.planPool(p, 1, rnd.nextInt(3) == 0 ? 5_000 : (int) Money.BP);
            }
            if (p > 0 && rnd.nextInt(3) == 0) {
                b.audience(p, 1 + rnd.nextInt(3), 0, -1L, -1L);
            }
            if (rnd.nextInt(3) == 0) {
                b.markup(p, rnd.nextInt(3), rnd.nextInt(2_000), rnd.nextInt(2) * 500);
                if (rnd.nextBoolean()) {
                    b.markupLimits(p, rnd.nextInt(3_000), rnd.nextBoolean() ? 0 : 3_000 + rnd.nextInt(5_000));
                }
            }
            if (rnd.nextInt(5) == 0) {
                b.exchangeRate(p, 800_000 + rnd.nextInt(400_000));
            }
            if (rnd.nextInt(5) == 0) {
                b.vat(p, rnd.nextInt(2_200));
            }
            // restrictions on a random room and window
            int room = rnd.nextInt(rooms);
            int from = FIRST_DAY + rnd.nextInt(DAYS - 5);
            switch (rnd.nextInt(6)) {
                case 0 -> b.minStayThrough(p, room, from, Math.min(end, from + 5), 2 + rnd.nextInt(4));
                case 1 -> b.closedToArrival(p, room, from, from + 3, true);
                case 2 -> b.closed(p, room, from, from + 2, true);
                case 3 -> b.minAdvance(p, room, from, Math.min(end, from + 10), 25 + rnd.nextInt(20));
                case 4 -> b.closedToDeparture(p, room, from, from + 3, true);
                default -> {
                }
            }
        }

        // supplements and optional extras (codes 1 and 2)
        for (int k = rnd.nextInt(4); k > 0; k--) {
            HotelSnapshotBuilder.PackageDef pk = new HotelSnapshotBuilder.PackageDef()
                    .perRoom(rnd.nextInt(2) * 1_000).perAdult(rnd.nextInt(3) * 500).perChild(rnd.nextInt(2) * 300)
                    .perBand(rnd.nextInt(400), rnd.nextInt(400)).perInfant(rnd.nextInt(2) * 200)
                    .perGuestAndStay(rnd.nextInt(2) * 700).flat(rnd.nextInt(2) * 1_500)
                    .plans(rnd.nextBoolean() ? -1L : 1L << rnd.nextInt(plans))
                    .rooms(rnd.nextBoolean() ? -1L : 1L << rnd.nextInt(rooms))
                    .boards(rnd.nextBoolean() ? 0xFF : 1 << rnd.nextInt(boards));
            if (rnd.nextBoolean()) {
                pk.extra(1 + rnd.nextInt(2));
            }
            if (rnd.nextInt(4) == 0) {
                pk.occupancy(HotelSnapshotBuilder.occupancyBit(2, 0));
            }
            if (rnd.nextInt(3) == 0) {
                int from = FIRST_DAY + rnd.nextInt(DAYS - 1);
                pk.nights(from, Math.min(end, from + 1 + rnd.nextInt(10)));
            }
            b.add(pk);
        }

        // offers that the bounds must account for; some with several benefits (a group)
        int groupOf = -1;
        boolean groupCombinable = false;
        int groupPriority = 0;
        for (int o = rnd.nextInt(5); o > 0; o--) {
            HotelSnapshotBuilder.OfferDef offer = switch (rnd.nextInt(7)) {
                case 0 -> HotelSnapshotBuilder.OfferDef.freeNights(3 + rnd.nextInt(3), 2);
                case 1 -> HotelSnapshotBuilder.OfferDef.roomUpgrade(rnd.nextInt(rooms));
                case 2 -> HotelSnapshotBuilder.OfferDef.boardUpgrade(rnd.nextInt(boards));
                case 3 -> new HotelSnapshotBuilder.OfferDef(OfferType.OTHER, OfferEffect.FIXED_PER_NIGHT, 500 + rnd.nextInt(3_000));
                case 4 -> new HotelSnapshotBuilder.OfferDef(OfferType.OTHER, OfferEffect.FIXED_PER_STAY, 1_000 + rnd.nextInt(5_000));
                default -> new HotelSnapshotBuilder.OfferDef(OfferType.OTHER, OfferEffect.PERCENT, 500 + rnd.nextInt(2_000));
            };
            boolean sameOffer = groupOf >= 0 && rnd.nextBoolean();
            if (!sameOffer) {
                groupOf = rnd.nextInt(3) == 0 ? -1 : o;
                groupCombinable = rnd.nextBoolean();
                groupPriority = rnd.nextInt(3);
            }
            offer.plans(rnd.nextBoolean() ? -1L : 1L << rnd.nextInt(plans)).combinable(groupCombinable)
                    .priority(groupPriority).group(groupOf);
            if (rnd.nextInt(3) == 0) {
                offer.rooms(1L << rnd.nextInt(rooms));
            }
            if (rnd.nextInt(4) == 0) {
                offer.weekdays(rnd.nextInt(128));
            }
            switch (rnd.nextInt(8)) {
                case 0 -> offer.promo(1);
                case 1 -> offer.loyalty(1L << 1 | 1L << 2);
                case 2 -> offer.audience(1 + rnd.nextInt(3), 0, -1L, -1L);
                case 3 -> offer.guestType(1 + rnd.nextInt(2));
                case 4 -> offer.requestRooms(2, 0);
                case 5 -> offer.guestsPerRoom(1, 2);
                default -> {
                }
            }
            if (rnd.nextBoolean()) {
                offer.minNights(2 + rnd.nextInt(4));
            }
            if (rnd.nextBoolean()) {
                int from = FIRST_DAY + rnd.nextInt(DAYS);
                offer.travelWindow(from, Math.min(end, from + 1 + rnd.nextInt(10)));
            }
            b.add(offer);
        }
        return b.build();
    }

    private static SearchRequest randomRequest(SplittableRandom rnd) {
        int nights = 1 + rnd.nextInt(7);
        int checkIn = FIRST_DAY + rnd.nextInt(DAYS - nights);
        SearchRequest r = new SearchRequest().set(DEST, checkIn, nights, TODAY + rnd.nextInt(25), 1 + rnd.nextInt(4));
        for (int c = rnd.nextInt(4); c > 0; c--) {
            r.addChild(rnd.nextInt(18));
        }
        r.rooms(rnd.nextInt(5) == 0 ? 2 : 1);
        r.buyer(rnd.nextInt(4), 0, 0, 0);
        r.channel(rnd.nextInt(3), 0);
        r.promo(rnd.nextInt(2));
        r.loyalty(rnd.nextInt(3));
        if (rnd.nextInt(5) == 0) {
            r.extra(1 + rnd.nextInt(2), 1 + rnd.nextInt(2));
        }
        return r;
    }

    private static String describe(SearchRequest r) {
        return "checkIn " + r.checkIn + ", " + r.nights + " nights, " + r.adults + " adults, "
                + r.childCount + " children, " + r.roomsRequested + " rooms";
    }
}
