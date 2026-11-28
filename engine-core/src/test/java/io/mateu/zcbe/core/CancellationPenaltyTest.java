package io.mateu.zcbe.core;

import io.mateu.zcbe.core.HotelSnapshotBuilder.CancellationTier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CancellationPenaltyTest {

    private static final int CHECK_IN = 20_000;
    private static final int BOOKED = 19_900;
    private static final long[] NIGHTS = {100, 300, 100, 100};   // accommodation per night (proportions)

    private static long cost(int cancelDay, CancellationTier... tiers) {
        return CancellationPenalty.cents(tiers, CHECK_IN, BOOKED, cancelDay, 60_000, NIGHTS);
    }

    @Test
    void noTiersIsFree() {
        assertEquals(0, cost(CHECK_IN));
    }

    @Test
    void arrivalTierAppliesFromItsDeadlineDay() {
        CancellationTier t = CancellationTier.beforeArrival(7, CancellationBasis.PERCENT, 5_000);
        assertEquals(0, cost(CHECK_IN - 8, t));
        assertEquals(30_000, cost(CHECK_IN - 7, t));
        assertEquals(30_000, cost(CHECK_IN, t));
    }

    @Test
    void nonRefundableCostsEverythingFromTheBookingDay() {
        assertEquals(60_000, cost(BOOKED, CancellationTier.nonRefundable()));
    }

    @Test
    void theLargestApplicableTierWins() {
        CancellationTier late = CancellationTier.beforeArrival(2, CancellationBasis.FULL, 0);
        CancellationTier week = CancellationTier.beforeArrival(7, CancellationBasis.NIGHTS, 1);
        assertEquals(10_000, cost(CHECK_IN - 5, late, week), "first night = 100/600 of the stay");
        assertEquals(60_000, cost(CHECK_IN - 1, late, week));
    }

    @Test
    void nightsAreWeightedAndFlatIsCapped() {
        assertEquals(40_000, cost(CHECK_IN, CancellationTier.beforeArrival(0, CancellationBasis.NIGHTS, 2)));
        assertEquals(60_000, cost(CHECK_IN, new CancellationTier(DeadlineFrom.ABSOLUTE, 0, CHECK_IN - 30,
                CancellationBasis.FLAT, 99_999_999)));
        assertEquals(0, cost(CHECK_IN - 31, new CancellationTier(DeadlineFrom.ABSOLUTE, 0, CHECK_IN - 30,
                CancellationBasis.FLAT, 500)));
    }

    @Test
    void minusUsageSubtractsAndClamps() {
        HotelSnapshot h = Fixtures.hotel(1).allotment(Fixtures.DBL, Fixtures.CHECK_IN, Fixtures.CHECK_IN + 2, 3).build();
        int d = Fixtures.CHECK_IN - h.firstDay();
        int[] used = new int[h.rooms() * h.days()];
        used[Fixtures.DBL * h.days() + d] = 2;
        used[Fixtures.DBL * h.days() + d + 1] = 5;
        HotelSnapshot after = h.minusUsage(used);
        assertEquals(1, after.allotment(Fixtures.DBL, d));
        assertEquals(0, after.allotment(Fixtures.DBL, d + 1));
        assertEquals(3, h.allotment(Fixtures.DBL, d), "copy on write: the original is untouched");
        assertEquals(h.allotment(Fixtures.FAM, d), after.allotment(Fixtures.FAM, d));
    }
}
