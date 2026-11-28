package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class CapacityTest {

    private final HotelSnapshot h = hotel(1).build();

    @Test
    void tooManyAdultsForTheDoubleGoesToTheFamilyRoom() {
        SearchResult r = search(h, request(3, 3));
        assertEquals(FAM, r.room(0));
        assertEquals((15_000 + 3_000) * 3, r.totalCents(0));
    }

    @Test
    void tooManyChildrenForTheDouble() {
        SearchResult r = search(h, request(3, 2, 5, 5, 5));
        assertEquals(FAM, r.room(0));
        assertEquals((15_000 + 3 * 1_500) * 3, r.totalCents(0));
    }

    @Test
    void childrenFitInTheDoubleUpToItsMaxima() {
        SearchResult r = search(h, request(3, 2, 5, 5));
        assertEquals(DBL, r.room(0));
        assertEquals((10_000 + 2 * 1_500) * 3, r.totalCents(0));
    }

    @Test
    void maxOccupancyIsEnforced() {
        assertEquals(0, search(h, request(3, 4, 5, 5)).size(), "6 people, max 5");
        assertEquals(1, search(h, request(3, 4, 5)).size(), "5 people");
        assertEquals(0, search(h, request(3, 5)).size(), "5 adults, max 4");
    }

    @Test
    void childOlderThanTheLastBandCountsAsAdult() {
        SearchResult r = search(h, request(3, 2, 12));
        assertEquals(FAM, r.room(0), "2A + 12y = 3A, does not fit the double");
        assertEquals((15_000 + 3_000) * 3, r.totalCents(0));
    }

    @Test
    void hotelWithoutChildBandsTreatsEveryChildAsAdult() {
        HotelSnapshot noBands = new HotelSnapshotBuilder(9, DEST, FIRST_DAY, DAYS, 1, 1, 1)
                .room(0, 3, 2, 3, 2)
                .plan(0, PricingMode.PER_ROOM, CommercialModel.NET)
                .price(0, 0, 0, FIRST_DAY, LAST_DAY_EXCL, 10_000, 2_000)
                .allotment(0, FIRST_DAY, LAST_DAY_EXCL, 1)
                .build();
        assertEquals(12_000, search(noBands, request(1, 2, 1)).totalCents(0));
        assertEquals(0, search(noBands, request(1, 2, 1, 1)).size(), "4 adults, max 3");
    }

    @Test
    void fewerAdultsThanIncludedPayTheFullRoom() {
        assertEquals(30_000, search(h, request(3, 1)).totalCents(0));
    }
}
