package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

/** The three pricing modes (model-v2 §5), each on a one-room, one-board hotel. */
class PricingModesTest {

    private static HotelSnapshotBuilder oneRoom(PricingMode mode) {
        return new HotelSnapshotBuilder(1, DEST, FIRST_DAY, DAYS, 1, 1, 1)
                .room(0, 1, 5, 3, 1, 1, 6, 2)
                .infants(1).childBand(2, 6).childBand(7, 12)
                .plan(0, mode, CommercialModel.NET)
                .allotment(ALL, FIRST_DAY, LAST_DAY_EXCL, 3);
    }

    @Test
    void perPersonWithSingleUseThirdAdultAndChildPositions() {
        HotelSnapshot h = oneRoom(PricingMode.PER_PERSON)
                .price(0, 0, 0, FIRST_DAY, LAST_DAY_EXCL, 5_000)       // 50.00 per adult
                .adultFactor(0, 0, 15_000)                               // alone: +50 %
                .adultFactor(0, 3, 8_000)                                // 3rd adult: -20 %
                .childFactor(0, 0, 0, 0).childFactor(0, 0, 1, 5_000)     // 2-6: first free, others 50 %
                .childFactor(0, 1, 0, 5_000).childFactor(0, 1, 1, 7_000) // 7-12: 50 % / 70 %
                .infantFactor(0, 0)
                .build();
        assertEquals(7_500, price(h, request(1, 1)), "single use");
        assertEquals(10_000, price(h, request(1, 2)));
        assertEquals(14_000, price(h, request(1, 3)), "50 + 50 + 40");
        assertEquals(10_000, price(h, request(1, 2, 4)), "first child 2-6 free");
        assertEquals(12_500, price(h, request(1, 2, 4, 5)), "second child 2-6 at 50 %");
        // oldest first: the 9-year-old is the first child (50 %), the 4-year-old the second (50 %)
        assertEquals(15_000, price(h, request(1, 2, 4, 9)));
        assertEquals(10_000, price(h, request(1, 2, 0)), "infant free and not counted");
        assertEquals(7_500 + 2_500, price(h, request(1, 1, 9)), "one adult and a child: single use still applies");
    }

    @Test
    void occupancyTableHasItsOwnPricePerNumberOfAdults() {
        HotelSnapshot h = oneRoom(PricingMode.OCCUPANCY_TABLE)
                // 1..5 adults, extra adult, child 2-6, child 7-12
                .price(0, 0, 0, FIRST_DAY, LAST_DAY_EXCL, 8_000, 11_000, 13_500, 15_000, 16_000, 2_000, 1_000, 3_000)
                .build();
        assertEquals(8_000, price(h, request(1, 1)));
        assertEquals(11_000, price(h, request(1, 2)));
        assertEquals(13_500, price(h, request(1, 3)), "not proportional: the third adult adds 25.00");
        assertEquals(16_000, price(h, request(1, 5)));
        assertEquals(11_000 + 1_000 + 3_000, price(h, request(1, 2, 3, 8)));
    }

    @Test
    void occupancyTableWithoutAPriceForTheOccupancyIsNotForSale() {
        HotelSnapshot h = oneRoom(PricingMode.OCCUPANCY_TABLE)
                .price(0, 0, 0, FIRST_DAY, LAST_DAY_EXCL, 0, 11_000)   // no single price
                .build();
        assertEquals(-1, price(h, request(1, 1)));
        assertEquals(11_000, price(h, request(1, 2)));
    }

    @Test
    void perRoomInfantsPayTheirOwnPercentage() {
        HotelSnapshot h = oneRoom(PricingMode.PER_ROOM)
                .price(0, 0, 0, FIRST_DAY, LAST_DAY_EXCL, 10_000, 4_000)
                .childPct(0, 0, 2_500).childPct(0, 1, 5_000).infantPct(0, 1_000)
                .build();
        assertEquals(10_000 + 1_000 + 2_000 + 400, price(h, request(1, 2, 3, 10, 1)));
    }

    @Test
    void theCheapestOptionComparesAcrossPricingModes() {
        HotelSnapshotBuilder b = hotel(1, DEST, 2)
                .plan(1, PricingMode.PER_PERSON, CommercialModel.NET);
        for (int board = 0; board < 4; board++) {
            b.price(1, ALL, board, FIRST_DAY, LAST_DAY_EXCL, 4_000 + board * 1_000);   // SA 40.00 pp
        }
        HotelSnapshot h = b.build();
        SearchResult two = search(h, request(3, 2));
        assertEquals(1, two.plan(0), "per person: 80.00 a night beats 100.00");
        assertEquals(24_000, two.sellingCents(0));
    }
}
