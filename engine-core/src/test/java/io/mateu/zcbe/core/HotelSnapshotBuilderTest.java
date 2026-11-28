package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class HotelSnapshotBuilderTest {

    @Test
    void snapshotIsIsolatedFromLaterBuilderChanges() {
        HotelSnapshotBuilder b = hotel(1);
        HotelSnapshot before = b.build();
        b.price(FLEX, DBL, SA, FIRST_DAY, LAST_DAY_EXCL, 1, 0);
        assertEquals(30_000, price(before, request(3, 2)));
        assertEquals(3, price(b.build(), request(3, 2)));
    }

    @Test
    void pricesAndRestrictionsAreDictionaryEncoded() {
        HotelSnapshot h = hotel(1).minStayThrough(FLEX, ALL, CHECK_IN, CHECK_IN + 30, 3).build();
        // 2 rooms x 4 boards with one price all year: 2 distinct tariff vectors (+ the empty one)
        assertEquals(3, h.tariffs(FLEX));
        assertEquals(2, h.restrictionSets(), "open + min stay 3");
        assertTrue(h.footprintBytes() < 10_000, "was " + h.footprintBytes());
    }

    @Test
    void copyOnWriteKeepsEverythingAndLeavesTheOriginalUntouched() {
        HotelSnapshot original = hotel(1, DEST, 2)
                .plan(1, PricingMode.PER_PERSON, CommercialModel.COMMISSIONABLE)
                .price(1, ALL, AD, FIRST_DAY, LAST_DAY_EXCL, 5_500)
                .commission(1, 1_500)
                .channels(1, 0b11, -1L)
                .infantFactor(1, 0)
                .add(new HotelSnapshotBuilder.OfferDef(OfferType.LONG_STAY, OfferEffect.PERCENT, 1_500).minNights(7))
                .add(HotelSnapshotBuilder.OfferDef.freeNights(7, 6).combinable(true).priority(5))
                .add(new HotelSnapshotBuilder.PackageDef().perAdult(1_000).rhythm(PostingRhythm.LAST_NIGHT))
                .cancellation(FLEX, HotelSnapshotBuilder.CancellationTier.beforeArrival(7, CancellationBasis.NIGHTS, 1))
                .cancellation(1, HotelSnapshotBuilder.CancellationTier.nonRefundable())
                .touristTax(200, 16, 7)
                .stopSales(CHECK_IN + 20, CHECK_IN + 21, true)
                .roomStopSales(FAM, CHECK_IN + 9, CHECK_IN + 10, true)
                .inventoryMode(FAM, CHECK_IN, CHECK_IN + 5, InventoryMode.ON_REQUEST)
                .closedToArrival(FLEX, DBL, CHECK_IN + 1, CHECK_IN + 2, true)
                .closedToDeparture(ALL, ALL, CHECK_IN + 6, CHECK_IN + 7, true)
                .minStayThrough(FLEX, DBL, CHECK_IN + 5, CHECK_IN + 6, 3)
                .minAdvance(ALL, FAM, CHECK_IN, CHECK_IN + 1, 7)
                .build();
        HotelSnapshot copy = HotelSnapshotBuilder.from(original).build();
        assertEquals(original.contentHash(), copy.contentHash());

        HotelSnapshot changed = HotelSnapshotBuilder.from(original).allotment(DBL, FIRST_DAY, LAST_DAY_EXCL, 0).build();
        assertNotEquals(original.contentHash(), changed.contentHash());
        assertEquals(DBL, search(original, request(3, 2)).room(0));
        assertNotEquals(DBL, search(changed, request(3, 2)).room(0));
    }

    @Test
    void childBandsMustBeContiguousFromTheInfantAge() {
        HotelSnapshotBuilder b = new HotelSnapshotBuilder(1, DEST, FIRST_DAY, DAYS, 1, 1, 1).infants(1);
        assertThrows(IllegalArgumentException.class, () -> b.childBand(0, 11));
        b.childBand(2, 6);
        assertThrows(IllegalArgumentException.class, () -> b.childBand(8, 11));
        b.childBand(7, 11);
    }

    @Test
    void invalidInputIsRejected() {
        HotelSnapshotBuilder b = new HotelSnapshotBuilder(1, DEST, FIRST_DAY, DAYS, 1, 1, 1);
        assertThrows(IllegalArgumentException.class, () -> b.room(0, 2, 0, 3, 2), "occupancy above adults + children");
        assertThrows(IllegalArgumentException.class, () -> b.room(0, 2, 0, 2, 3), "included above max adults");
        assertThrows(IllegalArgumentException.class, () -> b.price(0, 0, 0, FIRST_DAY, FIRST_DAY + 1, 100), "plan not declared");
        b.plan(0, PricingMode.PER_ROOM, CommercialModel.NET);
        assertThrows(IllegalArgumentException.class, () -> b.price(0, 0, 0, FIRST_DAY - 1, FIRST_DAY + 1, 100), "outside horizon");
        assertThrows(IllegalArgumentException.class, () -> b.price(0, 0, 0, FIRST_DAY, FIRST_DAY + 1, Limits.MAX_PRICE_CENTS + 1));
        assertThrows(IllegalArgumentException.class, () -> b.price(0, 0, 0, FIRST_DAY, FIRST_DAY + 1, 1, 2, 3), "too many slots");
        assertThrows(IllegalArgumentException.class, () -> b.add(new HotelSnapshotBuilder.OfferDef(OfferType.OTHER, OfferEffect.PERCENT, 10_000)));
        assertThrows(IllegalArgumentException.class, () -> b.add(HotelSnapshotBuilder.OfferDef.freeNights(3, 3)));
        assertThrows(IllegalArgumentException.class, b::build, "room without capacity");
        assertThrows(IllegalArgumentException.class, () -> new SearchRequest().set(DEST, CHECK_IN, Limits.MAX_NIGHTS + 1, TODAY, 2));
        assertThrows(IllegalArgumentException.class, () -> new SearchRequest().set(DEST, CHECK_IN, 3, TODAY, 0));
        assertThrows(IllegalArgumentException.class, () -> new SearchRequest().rooms(Limits.MAX_ROOMS + 1));
    }
}
