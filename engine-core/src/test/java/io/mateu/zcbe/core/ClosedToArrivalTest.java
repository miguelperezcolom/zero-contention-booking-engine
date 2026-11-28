package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class ClosedToArrivalTest {

    @Test
    void closedOnArrivalDayDiscardsTheRoom() {
        HotelSnapshot h = hotel(1).closedToArrival(FLEX, DBL, CHECK_IN, CHECK_IN + 1, true).build();
        assertEquals(FAM, search(h, request(3, 2)).room(0));
    }

    @Test
    void closedOnALaterDayDoesNotAffectAStayThrough() {
        HotelSnapshot h = hotel(1).closedToArrival(FLEX, DBL, CHECK_IN + 1, CHECK_IN + 3, true).build();
        assertEquals(DBL, search(h, request(3, 2)).room(0));
    }

    @Test
    void canBeReopened() {
        HotelSnapshot h = hotel(1)
                .closedToArrival(FLEX, DBL, FIRST_DAY, LAST_DAY_EXCL, true)
                .closedToArrival(FLEX, DBL, CHECK_IN, CHECK_IN + 1, false)
                .build();
        assertEquals(DBL, search(h, request(3, 2)).room(0));
        assertEquals(FAM, search(h, requestAt(CHECK_IN + 1, 3, 2)).room(0));
    }
}
