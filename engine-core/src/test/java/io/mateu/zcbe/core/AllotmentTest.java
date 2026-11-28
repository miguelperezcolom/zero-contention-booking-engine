package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class AllotmentTest {

    @Test
    void noAllotmentOnAnyNightDiscardsTheRoom() {
        HotelSnapshot h = hotel(1).allotment(DBL, CHECK_IN + 2, CHECK_IN + 3, 0).build();
        SearchResult r = search(h, request(3, 2));
        assertEquals(FAM, r.room(0));
        assertEquals(45_000, r.totalCents(0));
    }

    @Test
    void allotmentOnCheckOutDayIsIrrelevant() {
        HotelSnapshot h = hotel(1).allotment(DBL, CHECK_IN + 3, CHECK_IN + 4, 0).build();
        assertEquals(DBL, search(h, request(3, 2)).room(0));
    }

    @Test
    void oneUnitIsEnough() {
        HotelSnapshot h = hotel(1).allotment(DBL, CHECK_IN, CHECK_IN + 3, 1).build();
        assertEquals(DBL, search(h, request(3, 2)).room(0));
    }

    @Test
    void noAllotmentInAnyRoomMeansNoOption() {
        HotelSnapshot h = hotel(1)
                .allotment(DBL, CHECK_IN, CHECK_IN + 1, 0)
                .allotment(FAM, CHECK_IN + 1, CHECK_IN + 2, 0)
                .build();
        assertEquals(0, search(h, request(3, 2)).size());
    }
}
