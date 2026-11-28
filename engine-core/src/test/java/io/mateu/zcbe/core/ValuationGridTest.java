package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class ValuationGridTest {

    @Test
    void gridBreaksDownEveryNightByConcept() {
        HotelSnapshot h = hotel(1)
                .rate(FAM, SA, CHECK_IN + 1, CHECK_IN + 2, 16_000)
                .offer(OfferType.EARLY_BOOKING, 0, 1_000)
                .build();
        SearchRequest req = request(3, 3, 5);
        SearchResult r = search(h, req);
        ValuationGrid g = new ValuationGrid();
        assertTrue(Valuator.valuate(req, r, 0, g));

        assertEquals(3, g.nights());
        assertEquals(FAM, g.room());
        assertEquals(SA, g.board());
        assertEquals(1, g.extraAdultCount());
        assertEquals(0, g.offerIndex());
        assertEquals(CHECK_IN + 1, g.day(1));
        assertEquals(15_000, ValuationGrid.cents(g.baseScaled(0)));
        assertEquals(16_000, ValuationGrid.cents(g.baseScaled(1)));
        assertEquals(3_000, ValuationGrid.cents(g.extraAdultsScaled(1)));
        assertEquals(1_500, ValuationGrid.cents(g.childrenScaled(1)));
        assertEquals(-2_050, ValuationGrid.cents(g.offerScaled(1)));
        assertEquals(18_450, ValuationGrid.cents(g.nightScaled(1)));
        assertEquals(r.totalCents(0), g.totalCents());
        assertEquals((19_500 + 20_500 + 19_500) * 9 / 10, g.totalCents());
    }

    @Test
    void gridTotalAlwaysEqualsSearchTotal() {
        Random random = new Random(42);
        for (int iteration = 0; iteration < 300; iteration++) {
            HotelSnapshotBuilder b = hotel(1)
                    .offer(OfferType.EARLY_BOOKING, 1 + random.nextInt(120), 1 + random.nextInt(3_000))
                    .offer(OfferType.LONG_STAY, 1 + random.nextInt(14), 1 + random.nextInt(3_000));
            for (int night = 0; night < 21; night++) {
                for (int room = 0; room < 2; room++) {
                    for (int board = 0; board < 4; board++) {
                        int d = CHECK_IN + night;
                        b.rate(room, board, d, d + 1, 5_000 + random.nextInt(30_000));
                        b.extraAdult(room, board, d, d + 1, random.nextInt(9_999));
                    }
                }
            }
            HotelSnapshot h = b.build();
            int nights = 1 + random.nextInt(21);
            int adults = 1 + random.nextInt(3);
            SearchRequest req = request(nights, adults);
            for (int c = random.nextInt(3); c > 0; c--) {
                req.addChild(random.nextInt(14));
            }
            SearchResult r = search(h, req);
            if (r.size() == 0) {
                continue;
            }
            ValuationGrid g = new ValuationGrid();
            assertTrue(Valuator.valuate(req, r, 0, g));
            assertEquals(r.totalCents(0), g.totalCents(), "iteration " + iteration);

            long sum = 0;
            for (int n = 0; n < g.nights(); n++) {
                sum += g.nightScaled(n);
            }
            assertEquals(g.totalScaled(), sum, "rows add up exactly");
        }
    }

    @Test
    void anyOptionCanBeValuatedNotOnlyTheWinner() {
        HotelSnapshot h = hotel(1).build();
        Catalog catalog = new Catalog(h);
        ValuationGrid g = new ValuationGrid();
        assertTrue(Valuator.valuate(catalog, 0, FAM, PC, request(2, 2), g));
        assertEquals(46_000, g.totalCents());
    }

    @Test
    void unavailableOptionIsNotValuated() {
        HotelSnapshot h = hotel(1)
                .allotment(FAM, CHECK_IN, CHECK_IN + 1, 0)
                .rate(DBL, MP, CHECK_IN + 1, CHECK_IN + 2, 0)
                .build();
        Catalog catalog = new Catalog(h);
        ValuationGrid g = new ValuationGrid();
        assertFalse(Valuator.valuate(catalog, 0, FAM, SA, request(3, 2), g), "no allotment");
        assertFalse(Valuator.valuate(catalog, 0, DBL, MP, request(3, 2), g), "board not for sale");
        assertFalse(Valuator.valuate(catalog, 0, DBL, SA, request(3, 3), g), "capacity");
        assertEquals(0, g.nights());
    }

    @Test
    void valuationUsesTheCatalogTheSearchRanAgainst() {
        CatalogRef ref = new CatalogRef(new Catalog(hotel(1).build()));
        SearchEngine engine = new SearchEngine(ref);
        SearchRequest req = request(3, 2);
        SearchResult r = search(engine, req);

        ref.swap(new Catalog(hotel(1).rate(DBL, SA, FIRST_DAY, LAST_DAY_EXCL, 99_000).build()));

        ValuationGrid g = new ValuationGrid();
        assertTrue(Valuator.valuate(req, r, 0, g));
        assertEquals(30_000, g.totalCents());
        assertEquals(36_000, search(engine, req).totalCents(0), "new searches see the new catalog");
    }
}
