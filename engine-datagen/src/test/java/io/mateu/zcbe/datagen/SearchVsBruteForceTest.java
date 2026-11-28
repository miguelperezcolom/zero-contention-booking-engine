package io.mateu.zcbe.datagen;

import io.mateu.zcbe.core.Catalog;
import io.mateu.zcbe.core.CatalogRef;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.SearchEngine;
import io.mateu.zcbe.core.SearchRequest;
import io.mateu.zcbe.core.SearchResult;
import io.mateu.zcbe.core.ValuationGrid;
import io.mateu.zcbe.core.Valuator;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The search prunes candidates (lower bounds, cheapest-first order). This test values every
 * plan × room × board of every hotel with the {@link Valuator} and checks that the search returns
 * exactly the cheapest one (ties: lowest plan, room, board), on realistic synthetic hotels.
 */
class SearchVsBruteForceTest {

    @Test
    void pruningNeverChangesTheResult() {
        DatasetSpec spec = DatasetSpec.benchmark(50, 50, 50);
        Catalog catalog = SyntheticCatalog.generate(spec);
        SearchEngine engine = new SearchEngine(new CatalogRef(catalog));
        SearchResult out = new SearchResult(catalog.maxHotelsPerDestination());
        ValuationGrid grid = new ValuationGrid();
        int compared = 0;
        for (int d = 0; d < spec.destinations(); d++) {
            for (int nights : new int[]{2, 7, 14}) {
                for (Occupancy occupancy : Occupancy.values()) {
                    for (SearchRequest req : RequestMix.generate(spec, d, nights, occupancy, 12)) {
                        engine.search(req, out);
                        for (int hi = 0; hi < catalog.size(); hi++) {
                            HotelSnapshot h = catalog.hotel(hi);
                            if (h.destinationId() != d) {
                                continue;
                            }
                            long best = Long.MAX_VALUE;
                            int bp = -1, br = -1, bb = -1;
                            for (int p = 0; p < h.plans(); p++) {
                                for (int r = 0; r < h.rooms(); r++) {
                                    for (int b = 0; b < h.boards(); b++) {
                                        if (Valuator.valuate(catalog, hi, p, r, b, req, grid) && grid.sellingCents() < best) {
                                            best = grid.sellingCents();
                                            bp = p;
                                            br = r;
                                            bb = b;
                                        }
                                    }
                                }
                            }
                            int i = out.indexOfHotelId(h.hotelId());
                            String what = "hotel " + h.hotelId() + " " + nights + "n " + occupancy + " ch " + req.channel();
                            if (bp < 0) {
                                assertEquals(-1, i, what + ": no option expected");
                                continue;
                            }
                            assertTrue(i >= 0, what + ": option expected");
                            assertEquals(best, out.sellingCents(i), what + ": price");
                            assertEquals(bp, out.plan(i), what + ": plan");
                            assertEquals(br, out.room(i), what + ": room");
                            assertEquals(bb, out.board(i), what + ": board");
                            compared++;
                        }
                    }
                }
            }
        }
        assertTrue(compared > 2_000, "compared " + compared);
    }
}
