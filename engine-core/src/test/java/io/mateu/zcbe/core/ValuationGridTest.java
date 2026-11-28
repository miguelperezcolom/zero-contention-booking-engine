package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class ValuationGridTest {

    @Test
    void gridBreaksDownEveryNightByConcept() {
        HotelSnapshot h = hotel(1)
                .price(FLEX, FAM, SA, CHECK_IN + 1, CHECK_IN + 2, 16_000, 3_000)
                .add(new HotelSnapshotBuilder.OfferDef(OfferType.OTHER, OfferEffect.PERCENT, 1_000))
                .add(new HotelSnapshotBuilder.PackageDef().nights(CHECK_IN + 2, CHECK_IN + 3).perAdult(2_500))
                .build();
        SearchRequest req = request(3, 3, 5);
        SearchResult r = search(h, req);
        ValuationGrid g = new ValuationGrid();
        assertTrue(Valuator.valuate(req, r, 0, g));

        assertEquals(3, g.nights());
        assertEquals(FAM, g.room());
        assertEquals(SA, g.board());
        assertEquals(1, g.extraAdultCount());
        assertEquals(1L, g.offers());
        assertEquals(CHECK_IN + 1, g.day(1));
        assertEquals(15_000, ValuationGrid.cents(g.baseUnits(0)));
        assertEquals(16_000, ValuationGrid.cents(g.baseUnits(1)));
        assertEquals(3_000, ValuationGrid.cents(g.extraAdultsUnits(1)));
        assertEquals(1_500, ValuationGrid.cents(g.childrenUnits(1)));
        assertEquals(-2_050, ValuationGrid.cents(g.offerUnits(1)));
        assertEquals(0, g.packagesUnits(1));
        assertEquals(7_500, ValuationGrid.cents(g.packagesUnits(2)), "3 adults x 25.00, not discounted");
        assertEquals(r.netCents(0), g.netCents());
        assertEquals(r.sellingCents(0), g.sellingCents());
        assertEquals((19_500 + 20_500 + 19_500) * 9 / 10 + 7_500, g.netCents());
    }

    @Test
    void gridAlwaysEqualsTheSearch() {
        Random random = new Random(42);
        for (int iteration = 0; iteration < 300; iteration++) {
            HotelSnapshotBuilder b = hotel(1, DEST, 2)
                    .plan(1, PricingMode.PER_PERSON, CommercialModel.NET)
                    .adultFactor(1, 0, 13_000).adultFactor(1, 3, 7_000)
                    .childFactor(1, 1, 0, 0).childFactor(1, 1, 1, 5_000)
                    .markup(1, ALL, random.nextInt(3_000), random.nextInt(2_000))
                    .add(new HotelSnapshotBuilder.OfferDef(OfferType.EARLY_BOOKING, OfferEffect.PERCENT, 1 + random.nextInt(3_000))
                            .minAdvance(random.nextInt(120)).combinable(random.nextBoolean()))
                    .add(new HotelSnapshotBuilder.OfferDef(OfferType.LONG_STAY, OfferEffect.PERCENT, 1 + random.nextInt(3_000))
                            .minNights(1 + random.nextInt(14)).combinable(random.nextBoolean()))
                    .add(HotelSnapshotBuilder.OfferDef.freeNights(7, 6).combinable(random.nextBoolean()))
                    .add(new HotelSnapshotBuilder.PackageDef().perAdult(random.nextInt(3_000)).rhythm(PostingRhythm.ARRIVAL_NIGHT))
                    .touristTax(random.nextInt(300), 12, 7);
            for (int night = 0; night < 21; night++) {
                int d = CHECK_IN + night;
                for (int room = 0; room < 2; room++) {
                    for (int board = 0; board < 4; board++) {
                        b.price(FLEX, room, board, d, d + 1, 5_000 + random.nextInt(30_000), random.nextInt(9_999));
                        b.price(1, room, board, d, d + 1, 3_000 + random.nextInt(15_000));
                    }
                }
            }
            HotelSnapshot h = b.build();
            int nights = 1 + random.nextInt(21);
            SearchRequest req = request(nights, 1 + random.nextInt(3)).rooms(1 + random.nextInt(2));
            for (int c = random.nextInt(3); c > 0; c--) {
                req.addChild(random.nextInt(14));
            }
            SearchResult r = search(h, req);
            if (r.size() == 0) {
                continue;
            }
            ValuationGrid g = new ValuationGrid();
            assertTrue(Valuator.valuate(req, r, 0, g), "iteration " + iteration);
            assertEquals(r.netCents(0), g.netCents(), "net, iteration " + iteration);
            assertEquals(r.sellingCents(0), g.sellingCents(), "selling, iteration " + iteration);
            assertEquals(r.taxCents(0), g.taxCents(), "tax, iteration " + iteration);
            assertEquals(r.offers(0), g.offers(), "offers, iteration " + iteration);

            long units = g.stayOfferUnits() + g.stayPackagesUnits();
            for (int n = 0; n < g.nights(); n++) {
                units += g.nightUnits(n);
            }
            assertEquals(g.netCents(), (units + Money.BP / 2) / Money.BP, "cells add up to the net, iteration " + iteration);
        }
    }

    @Test
    void unavailableOptionIsNotValuated() {
        HotelSnapshot h = hotel(1)
                .allotment(FAM, CHECK_IN, CHECK_IN + 1, 0)
                .price(FLEX, DBL, MP, CHECK_IN + 1, CHECK_IN + 2, 0)
                .build();
        Catalog catalog = new Catalog(h);
        ValuationGrid g = new ValuationGrid();
        assertFalse(Valuator.valuate(catalog, 0, FLEX, FAM, SA, request(3, 2), g), "no allotment");
        assertFalse(Valuator.valuate(catalog, 0, FLEX, DBL, MP, request(3, 2), g), "board not for sale");
        assertFalse(Valuator.valuate(catalog, 0, FLEX, DBL, SA, request(3, 3), g), "capacity");
        assertEquals(0, g.nights());
    }

    @Test
    void valuationUsesTheCatalogTheSearchRanAgainst() {
        CatalogRef ref = new CatalogRef(new Catalog(hotel(1).build()));
        SearchEngine engine = new SearchEngine(ref);
        SearchRequest req = request(3, 2);
        SearchResult r = search(engine, req);

        ref.swap(new Catalog(hotel(1).price(FLEX, DBL, SA, FIRST_DAY, LAST_DAY_EXCL, 99_000, 3_000).build()));

        ValuationGrid g = new ValuationGrid();
        assertTrue(Valuator.valuate(req, r, 0, g));
        assertEquals(30_000, g.netCents());
        assertEquals(36_000, search(engine, req).sellingCents(0), "new searches see the new catalog");
    }
}
