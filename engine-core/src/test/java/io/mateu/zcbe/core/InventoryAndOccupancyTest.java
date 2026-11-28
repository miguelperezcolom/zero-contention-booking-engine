package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class InventoryAndOccupancyTest {

    @Test
    void freeSaleIgnoresTheAllotment() {
        HotelSnapshot h = hotel(1).allotment(DBL, FIRST_DAY, LAST_DAY_EXCL, 0)
                .inventoryMode(DBL, CHECK_IN, CHECK_IN + 3, InventoryMode.FREE_SALE).build();
        SearchResult r = search(h, request(3, 2));
        assertEquals(DBL, r.room(0));
        assertFalse(r.onRequest(0));
    }

    @Test
    void onRequestIsAvailableButFlagged() {
        HotelSnapshot h = hotel(1).allotment(DBL, FIRST_DAY, LAST_DAY_EXCL, 0)
                .inventoryMode(DBL, CHECK_IN + 1, CHECK_IN + 2, InventoryMode.ON_REQUEST)
                .allotment(DBL, CHECK_IN, CHECK_IN + 3, 2).build();
        SearchResult r = search(h, request(3, 2));
        assertEquals(DBL, r.room(0));
        assertTrue(r.onRequest(0));
    }

    @Test
    void roomStopSalesCloseOnlyThatRoom() {
        HotelSnapshot h = hotel(1).roomStopSales(DBL, CHECK_IN + 1, CHECK_IN + 2, true).build();
        assertEquals(FAM, search(h, request(3, 2)).room(0));
    }

    @Test
    void severalIdenticalRoomsNeedAllotmentForAllOfThem() {
        HotelSnapshot h = hotel(1).allotment(DBL, CHECK_IN, CHECK_IN + 3, 2).build();
        SearchResult two = search(h, request(3, 2).rooms(2));
        assertEquals(DBL, two.room(0));
        assertEquals(60_000, two.sellingCents(0));
        assertEquals(FAM, search(h, request(3, 2).rooms(3)).room(0));
    }

    @Test
    void minimumOccupancyAndAllowedCombinations() {
        HotelSnapshot family = hotel(1)
                .room(FAM, 2, 4, 3, 0, 3, 5, 2)                  // family room: at least 3 guests
                .allowedOccupancies(DBL, HotelSnapshotBuilder.occupancyBit(2, 0) | HotelSnapshotBuilder.occupancyBit(2, 1)
                        | HotelSnapshotBuilder.occupancyBit(1, 0))
                .build();
        assertEquals(-1, price(family, request(3, 1, 5, 6)), "DBL does not allow 1A+2C, FAM needs 2 adults");
        assertEquals(DBL, search(family, request(3, 2, 5)).room(0));
        assertEquals(FAM, search(family, request(3, 2, 5, 6)).room(0), "2A+2C only fits the family room");
        assertEquals(FAM, search(family, request(3, 3, 5)).room(0), "3A+1C: too many adults for DBL, fits FAM");
    }

    @Test
    void infantsDoNotCountForOccupancyUpToTheCotLimit() {
        HotelSnapshot h = new HotelSnapshotBuilder(1, DEST, FIRST_DAY, DAYS, 1, 1, 1)
                .room(0, 1, 2, 0, 1, 1, 2, 2)                     // 2 guests max, 1 cot
                .infants(1)
                .plan(0, PricingMode.PER_ROOM, CommercialModel.NET)
                .price(0, 0, 0, FIRST_DAY, LAST_DAY_EXCL, 10_000, 3_000)
                .allotment(0, FIRST_DAY, LAST_DAY_EXCL, 1)
                .build();
        assertEquals(10_000, price(h, request(1, 2, 0)), "2 adults + infant");
        assertEquals(-1, price(h, request(1, 2, 0, 1)), "two infants, one cot");
        assertEquals(-1, price(h, request(1, 2, 3)), "a 3-year-old is a guest (no bands: counts as adult)");
    }
}
