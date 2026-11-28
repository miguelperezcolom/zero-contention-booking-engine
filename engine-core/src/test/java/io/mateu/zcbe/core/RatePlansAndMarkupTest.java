package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

/** Rate plans (channels, markets, sell window) and the commercial model (model-v2 §4, §9). */
class RatePlansAndMarkupTest {

    /** FLEX plus a second per-room plan priced 10 % lower. */
    private static HotelSnapshotBuilder twoPlans() {
        HotelSnapshotBuilder b = hotel(1, DEST, 2).plan(1, PricingMode.PER_ROOM, CommercialModel.NET).childPct(1, 1, 5_000);
        for (int board = 0; board < 4; board++) {
            b.price(1, DBL, board, FIRST_DAY, LAST_DAY_EXCL, DBL_RATES[board] * 9 / 10, 3_000);
            b.price(1, FAM, board, FIRST_DAY, LAST_DAY_EXCL, (DBL_RATES[board] + 5_000) * 9 / 10, 3_000);
        }
        return b;
    }

    @Test
    void theCheapestPlanWins() {
        SearchResult r = search(twoPlans().build(), request(3, 2));
        assertEquals(1, r.plan(0));
        assertEquals(27_000, r.sellingCents(0));
    }

    @Test
    void plansAreSoldOnlyToTheirChannelsAndMarkets() {
        HotelSnapshot h = twoPlans().channels(1, 1L << 2, 1L << 7).build();
        assertEquals(FLEX, search(h, request(3, 2)).plan(0), "channel 0");
        assertEquals(FLEX, search(h, request(3, 2).channel(2, 0)).plan(0), "right channel, wrong market");
        assertEquals(1, search(h, request(3, 2).channel(2, 7)).plan(0));
    }

    @Test
    void sellWindowIsOnTheBookingDay() {
        HotelSnapshot h = twoPlans().sellWindow(1, TODAY - 10, TODAY).build();
        assertEquals(FLEX, search(h, request(3, 2)).plan(0), "booking day after the window");
        assertEquals(1, search(h, new SearchRequest().set(DEST, CHECK_IN, 3, TODAY - 1, 2)).plan(0));
    }

    @Test
    void netPlansSellWithTheChannelMarkup() {
        HotelSnapshot h = hotel(1).markup(FLEX, 3, 2_000, 500).build();
        SearchResult direct = search(h, request(3, 2));
        assertEquals(30_000, direct.netCents(0));
        assertEquals(30_000, direct.sellingCents(0), "channel 0 has no markup");
        SearchResult b2b = search(h, request(3, 2).channel(3, 0));
        assertEquals(30_000, b2b.netCents(0));
        assertEquals(36_000 + 500, b2b.sellingCents(0), "+20 % + 5.00 per room");
        SearchResult twoRooms = search(h, request(3, 2).channel(3, 0).rooms(2));
        assertEquals(60_000, twoRooms.netCents(0));
        assertEquals(72_000 + 1_000, twoRooms.sellingCents(0));
    }

    @Test
    void theRankingIsBySellingPriceNotByNet() {
        // plan 1 is cheaper net (-10 %) but carries a 20 % markup on channel 4: FLEX sells cheaper
        HotelSnapshot h = twoPlans().markup(1, 4, 2_000, 0).build();
        SearchResult r = search(h, request(3, 2).channel(4, 0));
        assertEquals(FLEX, r.plan(0));
        assertEquals(30_000, r.sellingCents(0));
    }

    @Test
    void commissionablePlansSellAtTheirPrice() {
        HotelSnapshot h = hotel(1, DEST, 2)
                .plan(1, PricingMode.PER_ROOM, CommercialModel.COMMISSIONABLE)
                .price(1, DBL, SA, FIRST_DAY, LAST_DAY_EXCL, 9_500, 3_000)
                .commission(1, 1_500)
                .markup(ALL, ALL, 2_000, 0)                               // ignored for commissionable plans
                .build();
        SearchResult r = search(h, request(3, 2));
        assertEquals(1, r.plan(0));
        assertEquals(28_500, r.sellingCents(0));
        assertEquals(1_500, h.commissionBp(1));
    }
}
