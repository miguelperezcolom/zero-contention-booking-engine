package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

/** Restriction sets per plan × room × day (model-v2 §6). */
class RestrictionsTest {

    private static int room(HotelSnapshotBuilder b, SearchRequest req) {
        SearchResult r = search(b.build(), req);
        return r.size() == 0 ? -1 : r.room(0);
    }

    @Test
    void closedToDepartureIsCheckedOnTheDepartureDay() {
        HotelSnapshotBuilder b = hotel(1).closedToDeparture(FLEX, DBL, CHECK_IN + 3, CHECK_IN + 4, true);
        assertEquals(FAM, room(b, request(3, 2)));
        assertEquals(DBL, room(b, request(2, 2)), "leaving the day before");
        assertEquals(DBL, room(b, request(4, 2)), "staying through the closed departure day");
    }

    @Test
    void minAndMaxLengthOfStayOnArrival() {
        HotelSnapshotBuilder b = hotel(1)
                .minLosArrival(FLEX, DBL, CHECK_IN, CHECK_IN + 1, 4)
                .maxLosArrival(FLEX, DBL, CHECK_IN, CHECK_IN + 1, 7);
        assertEquals(FAM, room(b, request(3, 2)));
        assertEquals(DBL, room(b, request(4, 2)));
        assertEquals(DBL, room(b, request(7, 2)));
        assertEquals(FAM, room(b, request(8, 2)));
        assertEquals(DBL, room(b, requestAt(CHECK_IN - 1, 3, 2)), "on arrival only: arriving the day before is fine");
    }

    @Test
    void lengthsOfStayNotAvailable() {
        HotelSnapshotBuilder b = hotel(1).losNotAvailable(FLEX, DBL, CHECK_IN, CHECK_IN + 1, 0b101);   // 1 and 3 nights
        assertEquals(FAM, room(b, request(1, 2)));
        assertEquals(DBL, room(b, request(2, 2)));
        assertEquals(FAM, room(b, request(3, 2)));
        assertEquals(DBL, room(b, request(4, 2)));
    }

    @Test
    void maxStayThroughAppliesToEveryNight() {
        HotelSnapshotBuilder b = hotel(1).maxStayThrough(FLEX, DBL, CHECK_IN + 5, CHECK_IN + 6, 7);
        assertEquals(DBL, room(b, request(7, 2)));
        assertEquals(FAM, room(b, request(8, 2)));
        assertEquals(DBL, room(b, request(5, 2)), "the night is not part of the stay");
    }

    @Test
    void maxAdvanceIsCheckedOnArrival() {
        HotelSnapshotBuilder b = hotel(1).maxAdvance(FLEX, DBL, CHECK_IN, CHECK_IN + 1, 30);
        assertEquals(DBL, room(b, booked(30, 3, 2)));
        assertEquals(FAM, room(b, booked(31, 3, 2)));
    }

    @Test
    void closedAndClosedForAChannel() {
        HotelSnapshotBuilder closed = hotel(1).closed(FLEX, DBL, CHECK_IN + 2, CHECK_IN + 3, true);
        assertEquals(FAM, room(closed, request(3, 2)));
        HotelSnapshotBuilder perChannel = hotel(1).closedChannels(FLEX, DBL, CHECK_IN + 2, CHECK_IN + 3, 1L << 4);
        assertEquals(DBL, room(perChannel, request(3, 2)));
        assertEquals(FAM, room(perChannel, request(3, 2).channel(4, 0)));
    }

    @Test
    void restrictionsArePerRatePlan() {
        HotelSnapshotBuilder b = hotel(1, DEST, 2).plan(1, PricingMode.PER_ROOM, CommercialModel.NET);
        Fixtures.priceFlex(b, 1);
        b.price(1, ALL, SA, FIRST_DAY, LAST_DAY_EXCL, 9_000, 3_000)        // plan 1 cheaper...
                .minStayThrough(1, ALL, FIRST_DAY, LAST_DAY_EXCL, 5);       // ...but only for 5+ nights
        SearchResult shortStay = search(b.build(), request(3, 2));
        assertEquals(FLEX, shortStay.plan(0));
        SearchResult longStay = search(b.build(), request(5, 2));
        assertEquals(1, longStay.plan(0));
    }
}
