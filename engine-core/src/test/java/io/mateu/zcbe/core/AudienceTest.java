package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

/** Who can buy a plan (model-v3 §4): client, client group, agent type, sale scope, markets 0..255, sell window in minutes. */
class AudienceTest {

    /** FLEX plus a second per-room plan priced 10 % lower, with the given audience. */
    private static HotelSnapshotBuilder twoPlans() {
        HotelSnapshotBuilder b = hotel(1, DEST, 2).plan(1, PricingMode.PER_ROOM, CommercialModel.NET).childPct(1, 1, 5_000);
        for (int board = 0; board < 4; board++) {
            b.price(1, DBL, board, FIRST_DAY, LAST_DAY_EXCL, DBL_RATES[board] * 9 / 10, 3_000);
            b.price(1, FAM, board, FIRST_DAY, LAST_DAY_EXCL, (DBL_RATES[board] + 5_000) * 9 / 10, 3_000);
        }
        return b;
    }

    @Test
    void aPlanReservedToAClientIsSoldOnlyToIt() {
        HotelSnapshot h = twoPlans().audience(1, 42, 0, -1L, -1L).build();
        assertEquals(FLEX, search(h, request(3, 2)).plan(0), "anonymous");
        assertEquals(FLEX, search(h, request(3, 2).buyer(41, 0, 0, 0)).plan(0), "another client");
        assertEquals(1, search(h, request(3, 2).buyer(42, 0, 0, 0)).plan(0));
    }

    @Test
    void aPlanReservedToAGroupIsSoldToAnyClientOfIt() {
        HotelSnapshot h = twoPlans().audience(1, 0, 9, -1L, -1L).build();
        assertEquals(FLEX, search(h, request(3, 2).buyer(5, 8, 0, 0)).plan(0));
        assertEquals(1, search(h, request(3, 2).buyer(5, 9, 0, 0)).plan(0));
        assertEquals(1, search(h, request(3, 2).buyer(6, 9, 0, 0)).plan(0));
    }

    @Test
    void agentTypesAndSaleScopesAreMasks() {
        HotelSnapshot h = twoPlans().audience(1, 0, 0, (1L << 2) | (1L << 63), 1L << 5).build();
        assertEquals(FLEX, search(h, request(3, 2).buyer(0, 0, 2, 0)).plan(0), "wrong sale scope");
        assertEquals(FLEX, search(h, request(3, 2).buyer(0, 0, 1, 5)).plan(0), "wrong agent type");
        assertEquals(1, search(h, request(3, 2).buyer(0, 0, 2, 5)).plan(0));
        assertEquals(1, search(h, request(3, 2).buyer(0, 0, 63, 5)).plan(0));
    }

    @Test
    void marketsGoUpTo255() {
        HotelSnapshot h = twoPlans().markets(1, 64, 255).build();
        assertEquals(FLEX, search(h, request(3, 2).channel(0, 0)).plan(0));
        assertEquals(FLEX, search(h, request(3, 2).channel(0, 128)).plan(0));
        assertEquals(1, search(h, request(3, 2).channel(0, 64)).plan(0));
        assertEquals(1, search(h, request(3, 2).channel(0, 255)).plan(0));
    }

    @Test
    void aV2MarketMaskOfAllMeansEveryMarket() {
        HotelSnapshot h = twoPlans().channels(1, -1L, -1L).build();
        assertEquals(1, search(h, request(3, 2).channel(0, 200)).plan(0));
        HotelSnapshot low = twoPlans().channels(1, -1L, 1L).build();
        assertEquals(FLEX, search(low, request(3, 2).channel(0, 200)).plan(0), "a v2 mask covers markets 0..63 only");
    }

    @Test
    void theSellWindowHasATime() {
        int nine = TODAY * 1440 + 9 * 60;
        HotelSnapshot h = twoPlans().sellWindowMinutes(1, nine, nine + 60).build();
        assertEquals(FLEX, search(h, request(3, 2).bookingTime(nine - 1)).plan(0));
        assertEquals(1, search(h, request(3, 2).bookingTime(nine)).plan(0));
        assertEquals(1, search(h, request(3, 2).bookingTime(nine + 59)).plan(0));
        assertEquals(FLEX, search(h, request(3, 2).bookingTime(nine + 60)).plan(0));
        assertEquals(FLEX, search(h, request(3, 2)).plan(0), "midnight of the booking day");
    }

    @Test
    void theAudienceSurvivesTheCodecAndTheBuilder() {
        int nine = TODAY * 1440 + 9 * 60;
        HotelSnapshot h = twoPlans().audience(1, 42, 9, 1L << 3, 1L << 4).markets(1, 70, 200)
                .sellWindowMinutes(1, nine, nine + 60).build();
        HotelSnapshot decoded = SnapshotCodec.decode(SnapshotCodec.encode(h, 1)).snapshot;
        HotelSnapshot rebuilt = HotelSnapshotBuilder.from(h).build();
        for (HotelSnapshot s : new HotelSnapshot[]{decoded, rebuilt}) {
            assertEquals(h.contentHash(), s.contentHash());
            assertEquals(42, s.planClient(1));
            assertEquals(9, s.planClientGroup(1));
            assertEquals(1L << 3, s.planAgentTypes(1));
            assertEquals(1L << 4, s.planSaleScopes(1));
            assertEquals(1L << 6, s.planMarkets(1, 1));
            assertEquals(1L << 8, s.planMarkets(1, 3));
            assertEquals(nine, s.planSellFromMinute(1));
            assertEquals(TODAY, s.planSellFrom(1));
            assertEquals(TODAY + 1, s.planSellTo(1));
        }
        SearchRequest req = request(3, 2).buyer(42, 9, 3, 4).channel(0, 200).bookingTime(nine);
        assertEquals(1, search(decoded, req).plan(0));
    }

    @Test
    void sixtyFourPlans() {
        HotelSnapshotBuilder b = hotel(1, DEST, 64);
        for (int p = 1; p < 64; p++) {
            b.plan(p, PricingMode.PER_ROOM, CommercialModel.NET);
            for (int board = 0; board < 4; board++) {
                b.price(p, DBL, board, FIRST_DAY, LAST_DAY_EXCL, DBL_RATES[board] + (p == 63 ? -100 : 100), 3_000);
                b.price(p, FAM, board, FIRST_DAY, LAST_DAY_EXCL, DBL_RATES[board] + 5_000, 3_000);
            }
        }
        assertEquals(63, search(b.build(), request(3, 2)).plan(0));
    }
}
