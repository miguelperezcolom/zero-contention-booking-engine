package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

/** Offers: conditions, per-night travel windows, effects and combination (model-v2 §8). */
class OffersTest {

    private static HotelSnapshotBuilder.OfferDef percent(OfferType type, int bp) {
        return new HotelSnapshotBuilder.OfferDef(type, OfferEffect.PERCENT, bp);
    }

    @Test
    void earlyBookingAppliesFromItsMinimumAdvance() {
        HotelSnapshot h = hotel(1).add(percent(OfferType.EARLY_BOOKING, 1_000).minAdvance(60)).build();
        SearchResult r = search(h, booked(60, 3, 2));
        assertEquals(27_000, r.sellingCents(0));
        assertEquals(1L, r.offers(0));
        assertEquals(30_000, price(h, booked(59, 3, 2)));
    }

    @Test
    void lastMinuteAppliesUpToItsMaximumAdvance() {
        HotelSnapshot h = hotel(1).add(percent(OfferType.LAST_MINUTE, 1_500).maxAdvance(7)).build();
        assertEquals(25_500, price(h, booked(7, 3, 2)));
        assertEquals(30_000, price(h, booked(8, 3, 2)));
    }

    @Test
    void longStayAppliesFromItsMinimumNights() {
        HotelSnapshot h = hotel(1).add(percent(OfferType.LONG_STAY, 1_500).minNights(7)).build();
        assertEquals(59_500, price(h, booked(10, 7, 2)));
        assertEquals(60_000, price(h, booked(10, 6, 2)));
    }

    @Test
    void bookingWindowIsOnTheBookingDay() {
        HotelSnapshot h = hotel(1).add(percent(OfferType.EARLY_BOOKING, 2_000).bookingWindow(TODAY, TODAY + 1)).build();
        assertEquals(24_000, price(h, request(3, 2)));
        assertEquals(30_000, price(h, new SearchRequest().set(DEST, CHECK_IN, 3, TODAY + 1, 2)));
    }

    @Test
    void travelWindowDiscountsOnlyTheNightsInside() {
        // 20 % on the first two nights only: 100 + 100 + 100 -> 80 + 80 + 100
        HotelSnapshot h = hotel(1).add(percent(OfferType.OTHER, 2_000).travelWindow(CHECK_IN - 5, CHECK_IN + 2)).build();
        assertEquals(26_000, price(h, request(3, 2)));
        assertEquals(30_000, price(h, requestAt(CHECK_IN + 2, 3, 2)), "no night inside the window");
    }

    @Test
    void freeNightsAreTheCheapestAndRepeat() {
        // every board costs 300 on the second night; DBL SA nights: 100, 300, 100, 100, ...
        HotelSnapshotBuilder b = hotel(1).add(HotelSnapshotBuilder.OfferDef.freeNights(7, 6));
        for (int board = 0; board < 4; board++) {
            b.price(FLEX, ALL, board, CHECK_IN + 1, CHECK_IN + 2, 30_000, 3_000);
        }
        HotelSnapshot h = b.build();
        assertEquals(90_000 - 10_000, price(h, request(7, 2)), "the cheapest night is free, not the 300 one");
        assertEquals(160_000 - 2 * 10_000, price(h, request(14, 2)), "two free nights in 14");
        assertEquals(80_000, price(h, request(6, 2)), "6 nights: none free");
    }

    @Test
    void fixedAmountsPerNightAndPerStay() {
        HotelSnapshot perNight = hotel(1).add(new HotelSnapshotBuilder.OfferDef(OfferType.OTHER, OfferEffect.FIXED_PER_NIGHT, 1_500)).build();
        assertEquals(30_000 - 3 * 1_500, price(perNight, request(3, 2)));
        HotelSnapshot perStay = hotel(1).add(new HotelSnapshotBuilder.OfferDef(OfferType.OTHER, OfferEffect.FIXED_PER_STAY, 5_000)).build();
        assertEquals(25_000, price(perStay, request(3, 2)));
        HotelSnapshot huge = hotel(1).add(new HotelSnapshotBuilder.OfferDef(OfferType.OTHER, OfferEffect.FIXED_PER_STAY, 9_000_000)).build();
        assertEquals(0, price(huge, request(3, 2)), "never below zero");
    }

    @Test
    void nonCombinableOffersDoNotAccumulateTheBestOneWins() {
        HotelSnapshot h = hotel(1)
                .add(percent(OfferType.EARLY_BOOKING, 1_000).minAdvance(60))
                .add(percent(OfferType.LONG_STAY, 1_500).minNights(7))
                .build();
        SearchResult both = search(h, booked(90, 7, 2));
        assertEquals(59_500, both.sellingCents(0), "15 %, not 10 + 15");
        assertEquals(1L << 1, both.offers(0));
        assertEquals(54_000, price(h, booked(90, 6, 2)));
    }

    @Test
    void combinableOffersCascadeByPriority() {
        // 10 % then 20 %: 300 -> 270 -> 216 (not 300 - 30 %)
        HotelSnapshot h = hotel(1)
                .add(percent(OfferType.EARLY_BOOKING, 1_000).combinable(true).priority(1))
                .add(percent(OfferType.OTHER, 2_000).combinable(true).priority(2))
                .build();
        SearchResult r = search(h, request(3, 2));
        assertEquals(21_600, r.sellingCents(0));
        assertEquals(0b11, r.offers(0));
    }

    @Test
    void theCascadeCompetesWithTheBestSingleOffer() {
        HotelSnapshot h = hotel(1)
                .add(percent(OfferType.EARLY_BOOKING, 1_000).combinable(true))
                .add(percent(OfferType.OTHER, 500).combinable(true))
                .add(percent(OfferType.LONG_STAY, 2_500))                        // alone: 25 %
                .build();
        SearchResult r = search(h, request(3, 2));
        assertEquals(22_500, r.sellingCents(0), "25 % beats 10 % then 5 % (14.5 %)");
        assertEquals(1L << 2, r.offers(0));
    }

    @Test
    void offersCanBeRestrictedToPlansRoomsBoardsAndChannels() {
        HotelSnapshot h = hotel(1).add(percent(OfferType.OTHER, 5_000).rooms(1L << FAM).boards(1 << MP)).build();
        SearchResult r = search(h, request(3, 2));
        // FAM MP 200 -> 100 beats DBL SA 100? equal: 300 vs 300 -> DBL SA keeps (lower room)
        assertEquals(30_000, r.sellingCents(0));
        assertEquals(DBL, r.room(0));
        HotelSnapshot channel = hotel(1).add(percent(OfferType.OTHER, 5_000).channels(1L << 3)).build();
        assertEquals(30_000, price(channel, request(3, 2)));
        assertEquals(15_000, price(channel, request(3, 2).channel(3, 0)));
    }

    @Test
    void percentIsRoundedOnceOnTheTotal() {
        HotelSnapshot h = hotel(1)
                .price(FLEX, DBL, SA, FIRST_DAY, LAST_DAY_EXCL, 10_005, 3_000)
                .add(percent(OfferType.OTHER, 1_000))
                .build();
        assertEquals(9_005, price(h, request(1, 2)), "100.05 - 10 % = 90.045 -> 90.05");
        assertEquals(27_014, price(h, request(3, 2)), "300.15 - 10 % = 270.135 -> 270.14");
    }

    @Test
    void offersApplyOnTopOfChildrenAndExtraAdults() {
        HotelSnapshot h = hotel(1).add(percent(OfferType.OTHER, 1_000)).build();
        // FAM SA, 3A + child 5: (150 + 30 + 15) x 3 = 585.00 -> -10 % = 526.50
        assertEquals(52_650, price(h, request(3, 3, 5)));
    }
}
