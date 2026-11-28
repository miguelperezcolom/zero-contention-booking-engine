package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class AvailabilityTest {

    @Test
    void basicSearchReturnsCheapestOption() {
        SearchResult r = search(hotel(1).build(), request(3, 2));
        assertEquals(1, r.size());
        assertEquals(1, r.hotelId(0));
        assertEquals(DBL, r.room(0));
        assertEquals(SA, r.board(0));
        assertEquals(30_000, r.totalCents(0));
        assertEquals(30_000, r.netCents(0));
        assertEquals(0, r.offers(0));
        assertEquals(FLEX, r.plan(0));
    }

    @Test
    void staysOutsideTheHorizonAreDiscarded() {
        HotelSnapshot h = hotel(1).build();
        assertEquals(0, search(h, requestAt(FIRST_DAY - 1, 3, 2)).size(), "starts before horizon");
        assertEquals(0, search(h, requestAt(LAST_DAY_EXCL - 2, 3, 2)).size(), "ends after horizon");
        assertEquals(1, search(h, requestAt(LAST_DAY_EXCL - 3, 3, 2)).size(), "last night is the last day");
        assertEquals(1, search(h, requestAt(FIRST_DAY, 3, 2)).size(), "first night is the first day");
    }

    @Test
    void arrivalInThePastFindsNothing() {
        SearchRequest req = new SearchRequest().set(DEST, CHECK_IN, 3, CHECK_IN + 1, 2);
        assertEquals(0, search(hotel(1).build(), req).size());
    }

    @Test
    void arrivalTodayIsAllowedWithoutRelease() {
        SearchRequest req = new SearchRequest().set(DEST, CHECK_IN, 3, CHECK_IN, 2);
        assertEquals(1, search(hotel(1).build(), req).size());
    }

    @Test
    void onlyHotelsOfTheRequestedDestination() {
        SearchEngine engine = engine(hotel(1, DEST).build(), hotel(2, 99).build(), hotel(3, DEST).build());
        SearchResult r = search(engine, request(3, 2));
        assertEquals(2, r.size());
        assertEquals(1, r.hotelId(0));
        assertEquals(3, r.hotelId(1));
        assertEquals(2, r.hotelIndex(1));

        SearchRequest unknown = new SearchRequest().set(12345, CHECK_IN, 3, TODAY, 2);
        assertEquals(0, search(engine, unknown).size());
    }

    @Test
    void boardNotForSaleOnOneNightIsSkipped() {
        HotelSnapshot h = hotel(1)
                .price(FLEX, DBL, SA, CHECK_IN + 1, CHECK_IN + 2, 0, 3_000)
                .price(FLEX, FAM, SA, CHECK_IN + 1, CHECK_IN + 2, -1, 3_000)
                .build();
        SearchResult r = search(h, request(3, 2));
        assertEquals(DBL, r.room(0));
        assertEquals(AD, r.board(0));
        assertEquals(36_000, r.totalCents(0));
    }

    @Test
    void noBoardForSaleMeansNoOption() {
        HotelSnapshotBuilder b = hotel(1);
        for (int board = 0; board < 4; board++) {
            b.price(FLEX, DBL, board, CHECK_IN, CHECK_IN + 1, 0);
            b.price(FLEX, FAM, board, CHECK_IN + 2, CHECK_IN + 3, 0);
        }
        assertEquals(0, search(b.build(), request(3, 2)).size());
    }

    @Test
    void resultIsReusableAcrossSearches() {
        SearchEngine engine = engine(hotel(1).build(), hotel(2).build());
        SearchResult out = new SearchResult(4);
        assertEquals(2, engine.search(request(3, 2), out));
        assertEquals(0, engine.search(requestAt(FIRST_DAY - 10, 3, 2), out));
        assertEquals(0, out.size());
        assertEquals(2, engine.search(request(3, 2), out));
    }

    @Test
    void resultCapacityExceededFailsLoudly() {
        SearchEngine engine = engine(hotel(1).build(), hotel(2).build());
        assertThrows(IllegalStateException.class, () -> engine.search(request(3, 2), new SearchResult(1)));
    }
}
