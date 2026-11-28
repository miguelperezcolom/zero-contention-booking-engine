package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class ChildPricingTest {

    @Test
    void babiesAreFree() {
        assertEquals(30_000, search(hotel(1).build(), request(3, 2, 0)).totalCents(0));
        assertEquals(30_000, search(hotel(1).build(), request(3, 2, 1)).totalCents(0));
    }

    @Test
    void childPaysItsBandPercentageOfTheExtraAdult() {
        assertEquals((10_000 + 1_500) * 3, search(hotel(1).build(), request(3, 2, 2)).totalCents(0));
        assertEquals((10_000 + 1_500) * 3, search(hotel(1).build(), request(3, 2, 11)).totalCents(0));
    }

    @Test
    void childrenPayEvenWhenIncludedPlacesAreFree() {
        // 1 adult in a room with 2 included: the child still pays its percentage
        assertEquals((10_000 + 1_500) * 3, search(hotel(1).build(), request(3, 1, 5)).totalCents(0));
    }

    @Test
    void childPercentageFollowsTheSupplementOfEachNight() {
        HotelSnapshot h = hotel(1).price(FLEX, DBL, SA, CHECK_IN + 1, CHECK_IN + 2, 10_000, 5_000).build();
        assertEquals(10_000 * 3 + 1_500 + 2_500 + 1_500, search(h, request(3, 2, 5)).totalCents(0));
    }

    @Test
    void fractionalCentsAreAccumulatedAndRoundedOnce() {
        // 50 % of 30.01 = 15.005 per night; 3 nights = 45.015 -> total 345.015 -> 345.02.
        // Rounding per night would give 3 x 115.01 = 345.03.
        HotelSnapshot h = hotel(1).price(FLEX, DBL, SA, FIRST_DAY, LAST_DAY_EXCL, 10_000, 3_001).build();
        assertEquals(34_502, search(h, request(3, 2, 5)).totalCents(0));
    }

    @Test
    void halfCentRoundsUp() {
        HotelSnapshot h = hotel(1).price(FLEX, DBL, SA, FIRST_DAY, LAST_DAY_EXCL, 10_000, 3_001).build();
        assertEquals(11_501, search(h, request(1, 2, 5)).totalCents(0), "115.005 -> 115.01");
    }

    @Test
    void twoHalfPayingChildrenMakeWholeCents() {
        HotelSnapshot h = hotel(1).price(FLEX, DBL, SA, FIRST_DAY, LAST_DAY_EXCL, 10_000, 3_001).build();
        assertEquals((10_000 + 3_001) * 3, search(h, request(3, 2, 5, 7)).totalCents(0));
    }
}
