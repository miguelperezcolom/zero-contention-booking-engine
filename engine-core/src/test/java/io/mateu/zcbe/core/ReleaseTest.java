package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

/** Release is checked on every night: night {@code i} is booked {@code lead + i} days in advance. */
class ReleaseTest {

    private static SearchRequest bookedDaysBefore(int lead, int nights) {
        return new SearchRequest().set(DEST, CHECK_IN, nights, CHECK_IN - lead, 2);
    }

    @Test
    void arrivalInsideReleaseIsDiscarded() {
        HotelSnapshot h = hotel(1).minAdvance(FLEX, DBL, CHECK_IN, CHECK_IN + 1, 10).build();
        assertEquals(FAM, search(h, bookedDaysBefore(9, 3)).room(0));
    }

    @Test
    void exactlyTheReleaseIsAllowed() {
        HotelSnapshot h = hotel(1).minAdvance(FLEX, DBL, CHECK_IN, CHECK_IN + 1, 10).build();
        assertEquals(DBL, search(h, bookedDaysBefore(10, 3)).room(0));
    }

    @Test
    void releaseOfALaterNightIsCheckedWithItsOwnLead() {
        // the third night is booked lead + 2 days in advance
        HotelSnapshot h = hotel(1).minAdvance(FLEX, DBL, CHECK_IN + 2, CHECK_IN + 3, 10).build();
        assertEquals(FAM, search(h, bookedDaysBefore(7, 3)).room(0), "7 + 2 = 9 < 10");
        assertEquals(DBL, search(h, bookedDaysBefore(8, 3)).room(0), "8 + 2 = 10");
    }

    @Test
    void releaseOnCheckOutDayIsIrrelevant() {
        HotelSnapshot h = hotel(1).minAdvance(FLEX, DBL, CHECK_IN + 3, CHECK_IN + 4, 100).build();
        assertEquals(DBL, search(h, bookedDaysBefore(0, 3)).room(0));
    }
}
