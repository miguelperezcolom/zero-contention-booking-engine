package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class DiagnosticsTest {

    private static DiscardReason dbl(HotelSnapshot h, SearchRequest req) {
        return Diagnostics.option(new Catalog(h), 0, FLEX, DBL, req);
    }

    @Test
    void reportsTheFirstFailingRuleInEngineOrder() {
        assertEquals(DiscardReason.NONE, dbl(hotel(1).build(), request(3, 2)));
        assertEquals(DiscardReason.OUT_OF_HORIZON, dbl(hotel(1).build(), requestAt(FIRST_DAY - 1, 3, 2)));
        assertEquals(DiscardReason.STOP_SALES, dbl(hotel(1).stopSales(CHECK_IN, CHECK_IN + 1, true).build(), request(3, 2)));
        assertEquals(DiscardReason.OCCUPANCY, dbl(hotel(1).build(), request(3, 3)));
        assertEquals(DiscardReason.STOP_SALES, dbl(hotel(1).roomStopSales(DBL, CHECK_IN + 1, CHECK_IN + 2, true).build(), request(3, 2)));
        assertEquals(DiscardReason.NO_INVENTORY, dbl(hotel(1).allotment(DBL, CHECK_IN + 2, CHECK_IN + 3, 0).build(), request(3, 2)));
        assertEquals(DiscardReason.PLAN_NOT_SOLD, dbl(hotel(1).channels(FLEX, 1L << 5, -1L).build(), request(3, 2)));
        assertEquals(DiscardReason.CLOSED, dbl(hotel(1).closed(FLEX, DBL, CHECK_IN + 1, CHECK_IN + 2, true).build(), request(3, 2)));
        assertEquals(DiscardReason.CLOSED_TO_ARRIVAL, dbl(hotel(1).closedToArrival(FLEX, DBL, CHECK_IN, CHECK_IN + 1, true).build(), request(3, 2)));
        assertEquals(DiscardReason.CLOSED_TO_DEPARTURE, dbl(hotel(1).closedToDeparture(FLEX, DBL, CHECK_IN + 3, CHECK_IN + 4, true).build(), request(3, 2)));
        assertEquals(DiscardReason.LENGTH_OF_STAY, dbl(hotel(1).minStayThrough(FLEX, DBL, CHECK_IN + 1, CHECK_IN + 2, 5).build(), request(3, 2)));
        assertEquals(DiscardReason.ADVANCE, dbl(hotel(1).minAdvance(FLEX, DBL, CHECK_IN, CHECK_IN + 1, 100).build(), request(3, 2)));
        HotelSnapshotBuilder closed = hotel(1);
        for (int b = 0; b < 4; b++) {
            closed.price(FLEX, DBL, b, CHECK_IN, CHECK_IN + 1, 0);
        }
        assertEquals(DiscardReason.NOT_FOR_SALE, dbl(closed.build(), request(3, 2)));
    }

    @Test
    void agreesWithTheSearchOnWhetherAHotelHasAnOption() {
        HotelSnapshot[] hotels = {
                hotel(1).build(),
                hotel(2).allotment(DBL, CHECK_IN, CHECK_IN + 1, 0).allotment(FAM, CHECK_IN + 1, CHECK_IN + 2, 0).build(),
                hotel(3).minStayThrough(FLEX, DBL, CHECK_IN, CHECK_IN + 1, 5).build(),
                hotel(4).stopSales(CHECK_IN + 2, CHECK_IN + 3, true).build(),
                hotel(5).closedToDeparture(FLEX, ALL, CHECK_IN + 3, CHECK_IN + 4, true).build(),
        };
        Catalog catalog = new Catalog(hotels);
        SearchEngine engine = new SearchEngine(new CatalogRef(catalog));
        for (SearchRequest req : new SearchRequest[]{request(3, 2), request(5, 3), request(1, 2, 5, 5, 5)}) {
            SearchResult r = search(engine, req);
            for (int hi = 0; hi < hotels.length; hi++) {
                boolean any = false;
                for (int room = 0; room < hotels[hi].rooms(); room++) {
                    any |= Diagnostics.option(catalog, hi, FLEX, room, req) == DiscardReason.NONE;
                }
                assertEquals(any, r.indexOfHotelId(hotels[hi].hotelId()) >= 0, "hotel " + hotels[hi].hotelId());
            }
        }
    }
}
