package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

/** Minimum stay "through": checked on every night of the stay; the stay must satisfy the strictest one. */
class MinStayTest {

    @Test
    void shortStayOnArrivalNightIsDiscarded() {
        HotelSnapshot h = hotel(1).minStayThrough(FLEX, DBL, CHECK_IN, CHECK_IN + 1, 5).build();
        assertEquals(FAM, search(h, request(3, 2)).room(0));
        assertEquals(DBL, search(h, request(5, 2)).room(0));
    }

    @Test
    void minimumStayOfAMiddleNightAlsoApplies() {
        HotelSnapshot h = hotel(1).minStayThrough(FLEX, DBL, CHECK_IN + 1, CHECK_IN + 2, 4).build();
        assertEquals(FAM, search(h, request(3, 2)).room(0));
        assertEquals(DBL, search(h, request(4, 2)).room(0));
    }

    @Test
    void minimumStayOnCheckOutDayIsIrrelevant() {
        HotelSnapshot h = hotel(1).minStayThrough(FLEX, DBL, CHECK_IN + 3, CHECK_IN + 4, 7).build();
        assertEquals(DBL, search(h, request(3, 2)).room(0));
    }

    @Test
    void zeroAndOneMeanNoRestriction() {
        HotelSnapshot h = hotel(1)
                .minStayThrough(FLEX, DBL, CHECK_IN, CHECK_IN + 1, 0)
                .minStayThrough(FLEX, DBL, CHECK_IN + 1, CHECK_IN + 2, 1)
                .build();
        assertEquals(DBL, search(h, request(2, 2)).room(0));
        assertEquals(DBL, search(h, request(1, 2)).room(0));
    }
}
