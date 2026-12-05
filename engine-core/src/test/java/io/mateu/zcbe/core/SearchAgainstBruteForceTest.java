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


    @Test
    void theSearchAlwaysReturnsTheCheapestOptionOfABruteForceValuation() {
        SplittableRandom rnd = new SplittableRandom(20261204);
        int compared = 0;
        int available = 0;
        for (int i = 0; i < 600; i++) {
            HotelSnapshot h = RandomHotels.randomHotel(rnd, 1 + i);
            Catalog catalog = new Catalog(new HotelSnapshot[]{h});
            SearchEngine engine = new SearchEngine(new CatalogRef(catalog));
            for (int k = 0; k < 40; k++) {
                SearchRequest req = RandomHotels.randomRequest(rnd);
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

    private static String describe(SearchRequest r) {
        return "checkIn " + r.checkIn + ", " + r.nights + " nights, " + r.adults + " adults, "
                + r.childCount + " children, " + r.roomsRequested + " rooms";
    }
}
