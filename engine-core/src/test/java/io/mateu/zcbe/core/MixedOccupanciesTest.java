package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Mixed occupancies (model-v3 §1): one booking, several rooms with different guests. Default hotel:
 * DBL SA 100.00 (max 2 adults), FAM SA 150.00 (max 4 adults), 2 adults included, extra adult 30.00,
 * children 2-11 pay 50 % of it; 3 nights.
 */
class MixedOccupanciesTest {

    @Test
    void eachRoomGetsTheCheapestRoomTypeForItsGuests() {
        // a couple in one room, a family of 3 adults in another
        SearchRequest req = request(3, 2).room(3);
        SearchResult r = search(hotel(1).build(), req);
        assertEquals(2, r.mixedRooms(0));
        assertEquals(DBL, r.room(0, 0));
        assertEquals(FAM, r.room(0, 1), "3 adults only fit the FAM");
        assertEquals(3 * 10_000 + 3 * (15_000 + 3_000), r.sellingCents(0));
    }

    @Test
    void childrenAreClassifiedPerRoom() {
        // room 1: 2 adults; room 2: 2 adults and a child of 5 (DBL: 100.00 + 15.00)
        SearchResult r = search(hotel(1).build(), request(3, 2).room(2, 5));
        assertEquals(3 * 10_000 + 3 * 11_500, r.sellingCents(0));
        assertEquals(DBL, r.room(0, 1));
    }

    @Test
    void roomsSharingARoomTypeNeedAUnitEach() {
        // one DBL left: a couple and a single adult cannot both have it; the single goes to the FAM
        HotelSnapshot h = hotel(1).allotment(DBL, FIRST_DAY, LAST_DAY_EXCL, 1).build();
        SearchResult r = search(h, request(3, 2).room(1));
        assertEquals(DBL, r.room(0, 0));
        assertEquals(FAM, r.room(0, 1));
        assertEquals(3 * 10_000 + 3 * 15_000, r.sellingCents(0));
        HotelSnapshot none = hotel(1).allotment(DBL, FIRST_DAY, LAST_DAY_EXCL, 1).allotment(FAM, FIRST_DAY, LAST_DAY_EXCL, 0).build();
        assertEquals(0, search(none, request(3, 2).room(1)).size(), "only one room can be placed");
    }

    @Test
    void theWholeBookingGoesInOnePlanAndBoard() {
        // plan 1 is 20.00 cheaper on the DBL and 40.00 dearer on the FAM: FLEX wins for DBL + FAM
        HotelSnapshotBuilder b = hotel(1, DEST, 2).plan(1, PricingMode.PER_ROOM, CommercialModel.NET).childPct(1, 1, 5_000);
        priceFlex(b, 1);
        b.price(1, DBL, SA, FIRST_DAY, LAST_DAY_EXCL, 8_000, 3_000);
        b.price(1, FAM, SA, FIRST_DAY, LAST_DAY_EXCL, 19_000, 3_000);
        SearchResult r = search(b.build(), request(1, 2).room(3));
        assertEquals(FLEX, r.plan(0));
        assertEquals(SA, r.board(0));
        assertEquals(10_000 + 18_000, r.sellingCents(0));
        assertEquals(1, search(b.build(), request(1, 2).room(1)).plan(0), "two DBL: plan 1 is cheaper");
    }

    @Test
    void markupAppliesOnceToTheBooking() {
        HotelSnapshot h = hotel(1).markup(FLEX, 0, 1_000, 0).markupLimits(FLEX, 0, 5_000).build();
        SearchResult r = search(h, request(3, 2).room(3));
        assertEquals(30_000 + 54_000, r.netCents(0));
        assertEquals(30_000 + 54_000 + 5_000, r.sellingCents(0), "10 % = 84.00, capped at 50.00 for the booking");
    }

    @Test
    void offerConditionsSeeEveryRoomOfTheRequest() {
        HotelSnapshot h = hotel(1).add(new HotelSnapshotBuilder.OfferDef(OfferType.OTHER, OfferEffect.PERCENT, 1_000)
                .requestRooms(2, 0)).build();
        assertEquals((30_000 + 54_000) * 9 / 10, price(h, request(3, 2).room(3)));
        assertEquals(54_000, price(h, request(3, 3)), "one room alone");
    }

    @Test
    void identicalRoomsTakeTheUsualPath() {
        HotelSnapshot h = hotel(1).build();
        SearchResult same = search(h, request(3, 2).room(2));
        assertEquals(0, same.mixedRooms(0), "the same occupancy twice is rooms(2)");
        assertEquals(search(h, request(3, 2).rooms(2)).sellingCents(0), same.sellingCents(0));
        assertFalse(request(3, 2, 5, 7).room(2, 7, 5).mixedOccupancies(), "the order of the ages does not matter");
    }

    @Test
    void aSingleUseAllotmentTakesTheSingleRoom() {
        // contract pool: 1 DBL for single use, 1 DBL for any use; a couple and a single
        HotelSnapshot h = hotel(1)
                .pool(1, false).planPool(FLEX, 1, (int) Money.BP)
                .use(1, HotelSnapshotBuilder.occupancyBit(1, 0))
                .distribution(1, DBL, 1).distribution(1, DBL, 0)
                .allotment(1, DBL, 1, FIRST_DAY, LAST_DAY_EXCL, 1)
                .allotment(1, DBL, 0, FIRST_DAY, LAST_DAY_EXCL, 1)
                .build();
        SearchResult r = search(h, request(3, 2).room(1));
        assertEquals(DBL, r.room(0, 0));
        assertEquals(DBL, r.room(0, 1));
        assertNotEquals(r.line(0, 0), r.line(0, 1), "one unit from each line");
        assertEquals(0, search(h, request(3, 2).room(2)).size(), "two couples: only one any-use DBL");
    }

    @Test
    void eachRoomCanBeValuedAndTheirNetsAddUp() {
        SearchRequest req = request(3, 2).room(3).room(2, 5);
        SearchResult r = search(hotel(1).build(), req);
        assertEquals(3, r.mixedRooms(0));
        ValuationGrid g = new ValuationGrid();
        long net = 0;
        for (int k = 0; k < 3; k++) {
            assertTrue(Valuator.valuateRoom(req, r, 0, k, g));
            assertEquals(r.room(0, k), g.room());
            net += g.netCents();
        }
        assertEquals(r.netCents(0), net);
        assertThrows(IllegalArgumentException.class, () -> Valuator.valuate(req, r, 0, g),
                "the booking is not one room times the rooms: valued room by room");
    }

    @Test
    void aRoomUpgradeAppliesPerRoom() {
        HotelSnapshot h = hotel(1).add(HotelSnapshotBuilder.OfferDef.roomUpgrade(FAM).rooms(1L << DBL)
                .guestType(HotelSnapshotBuilder.OfferDef.WITH_CHILDREN)).build();
        SearchResult r = search(h, request(3, 2).room(2, 5));
        assertEquals(DBL, r.room(0, 0), "the couple keeps the DBL");
        assertEquals(FAM, r.room(0, 1), "the family is upgraded");
        assertEquals(DBL, r.pricedRoom(0, 1));
        assertEquals(3 * 10_000 + 3 * 11_500, r.sellingCents(0));
    }

    @Test
    void touristTaxAddsUpOverTheRooms() {
        HotelSnapshot h = hotel(1).touristTax(200, 16, 0).build();
        SearchResult r = search(h, request(3, 2).room(3));
        assertEquals(5 * 200 * 3, r.taxCents(0), "5 adults, 3 nights");
    }
}
