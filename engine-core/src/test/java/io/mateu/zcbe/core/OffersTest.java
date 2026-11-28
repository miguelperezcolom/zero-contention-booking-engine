package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class OffersTest {

    private static SearchRequest req(int lead, int nights) {
        return new SearchRequest().set(DEST, CHECK_IN, nights, CHECK_IN - lead, 2);
    }

    @Test
    void earlyBookingAppliesFromItsThreshold() {
        HotelSnapshot h = hotel(1).offer(OfferType.EARLY_BOOKING, 60, 1_000).build();
        SearchResult r = search(h, req(60, 3));
        assertEquals(27_000, r.totalCents(0));
        assertEquals(0, r.offer(0));
        SearchResult late = search(h, req(59, 3));
        assertEquals(30_000, late.totalCents(0));
        assertEquals(-1, late.offer(0));
    }

    @Test
    void longStayAppliesFromItsThreshold() {
        HotelSnapshot h = hotel(1).offer(OfferType.LONG_STAY, 7, 1_500).build();
        assertEquals(59_500, search(h, req(10, 7)).totalCents(0));
        assertEquals(60_000, search(h, req(10, 6)).totalCents(0));
    }

    @Test
    void offersDoNotAccumulateTheBestOneWins() {
        HotelSnapshot h = hotel(1)
                .offer(OfferType.EARLY_BOOKING, 60, 1_000)
                .offer(OfferType.LONG_STAY, 7, 1_500)
                .build();
        SearchResult both = search(h, req(90, 7));
        assertEquals(59_500, both.totalCents(0), "15 %, not 10 + 15");
        assertEquals(1, both.offer(0));
        SearchResult onlyEarly = search(h, req(90, 6));
        assertEquals(54_000, onlyEarly.totalCents(0));
        assertEquals(0, onlyEarly.offer(0));
    }

    @Test
    void onEqualDiscountTheFirstOfferIsKept() {
        HotelSnapshot h = hotel(1)
                .offer(OfferType.LONG_STAY, 3, 1_000)
                .offer(OfferType.EARLY_BOOKING, 0, 1_000)
                .build();
        assertEquals(0, search(h, req(90, 3)).offer(0));
    }

    @Test
    void arrivalWindowIsRespected() {
        HotelSnapshot h = hotel(1)
                .offer(OfferType.EARLY_BOOKING, 0, 2_000, CHECK_IN + 1, CHECK_IN + 30)
                .build();
        assertEquals(-1, search(h, req(90, 3)).offer(0), "arrival before the window");
        SearchRequest inside = new SearchRequest().set(DEST, CHECK_IN + 1, 3, TODAY, 2);
        assertEquals(24_000, search(h, inside).totalCents(0));
        SearchRequest after = new SearchRequest().set(DEST, CHECK_IN + 30, 3, TODAY, 2);
        assertEquals(-1, search(h, after).offer(0), "window end is exclusive");
    }

    @Test
    void discountIsRoundedOnceOnTheTotal() {
        HotelSnapshot h = hotel(1)
                .rate(DBL, SA, FIRST_DAY, LAST_DAY_EXCL, 10_005)
                .offer(OfferType.EARLY_BOOKING, 0, 1_000)
                .build();
        assertEquals(9_005, search(h, req(10, 1)).totalCents(0), "100.05 - 10 % = 90.045 -> 90.05");
        assertEquals(27_014, search(h, req(10, 3)).totalCents(0), "300.15 - 10 % = 270.135 -> 270.14");
    }

    @Test
    void offerAppliesOnTopOfChildrenAndExtraAdults() {
        HotelSnapshot h = hotel(1).offer(OfferType.EARLY_BOOKING, 0, 1_000).build();
        // FAM SA, 3A + child 5: (150 + 30 + 15) x 3 = 585.00 -> -10 % = 526.50
        assertEquals(52_650, search(h, new SearchRequest().set(DEST, CHECK_IN, 3, TODAY, 3).addChild(5)).totalCents(0));
    }
}
