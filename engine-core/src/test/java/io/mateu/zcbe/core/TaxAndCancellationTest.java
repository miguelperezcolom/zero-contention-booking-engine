package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class TaxAndCancellationTest {

    @Test
    void touristTaxPerPayerAndNightCappedOnTopOfTheSellingPrice() {
        HotelSnapshot h = hotel(1).touristTax(200, 12, 7).build();
        SearchResult r = search(h, request(3, 2, 5, 13));
        assertEquals(3 * 200 * 3, r.taxCents(0), "2 adults + the 13-year-old pay");
        assertEquals(r.sellingCents(0) + r.taxCents(0), r.totalCents(0));
        assertEquals(2 * 200 * 7 * 2, search(h, request(10, 2).rooms(2)).taxCents(0), "capped at 7 nights, 2 rooms");
    }

    @Test
    void touristTaxDoesNotChangeTheChosenOption() {
        SearchRequest req = request(3, 3, 5);
        SearchResult without = search(hotel(1).build(), req);
        SearchResult with = search(hotel(1).touristTax(5_000, 0, 0).build(), req);
        assertEquals(without.room(0), with.room(0));
        assertEquals(without.board(0), with.board(0));
        assertEquals(without.sellingCents(0), with.sellingCents(0));
        assertEquals(4 * 5_000 * 3, with.taxCents(0));
    }

    @Test
    void refundableFlagComesFromTheCancellationPolicy() {
        HotelSnapshotBuilder b = hotel(1, DEST, 2).plan(1, PricingMode.PER_ROOM, CommercialModel.NET)
                .cancellation(FLEX,
                        HotelSnapshotBuilder.CancellationTier.beforeArrival(7, CancellationBasis.NIGHTS, 1),
                        HotelSnapshotBuilder.CancellationTier.beforeArrival(2, CancellationBasis.PERCENT, 10_000))
                .cancellation(1, HotelSnapshotBuilder.CancellationTier.nonRefundable());
        Fixtures.priceFlex(b, 1);
        b.price(1, DBL, SA, FIRST_DAY, LAST_DAY_EXCL, 9_000, 3_000);
        HotelSnapshot h = b.build();
        SearchResult r = search(h, request(3, 2));
        assertEquals(1, r.plan(0));
        assertFalse(r.refundable(0));
        assertTrue(h.refundable(FLEX));
        assertEquals(2, h.cancellationTiers(FLEX));
        assertEquals(CancellationBasis.NIGHTS, h.cancellationTier(FLEX, 0).basis());
    }
}
