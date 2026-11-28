package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class HotelSnapshotBuilderTest {

    @Test
    void snapshotIsIsolatedFromLaterBuilderChanges() {
        HotelSnapshotBuilder b = hotel(1);
        HotelSnapshot before = b.build();
        b.rate(DBL, SA, FIRST_DAY, LAST_DAY_EXCL, 1);
        assertEquals(30_000, search(before, request(3, 2)).totalCents(0));
        assertEquals(3, search(b.build(), request(3, 2)).totalCents(0));
    }

    @Test
    void copyOnWriteKeepsEverythingAndLeavesTheOriginalUntouched() {
        HotelSnapshot original = hotel(1)
                .offer(OfferType.LONG_STAY, 7, 1_500)
                .stopSales(CHECK_IN + 20, CHECK_IN + 21, true)
                .closedToArrival(DBL, CHECK_IN + 1, CHECK_IN + 2, true)
                .minStay(DBL, CHECK_IN + 5, CHECK_IN + 6, 3)
                .release(FAM, CHECK_IN, CHECK_IN + 1, 7)
                .build();
        HotelSnapshot copy = HotelSnapshotBuilder.from(original).build();

        SearchRequest[] requests = {
                request(3, 2), request(7, 2), requestAt(CHECK_IN + 1, 3, 2), requestAt(CHECK_IN + 4, 3, 3, 5),
                requestAt(CHECK_IN + 18, 5, 2), new SearchRequest().set(DEST, CHECK_IN, 3, CHECK_IN - 3, 4),
        };
        for (SearchRequest req : requests) {
            SearchResult a = search(original, req);
            SearchResult b = search(copy, req);
            assertEquals(a.size(), b.size());
            for (int i = 0; i < a.size(); i++) {
                assertEquals(a.room(i), b.room(i));
                assertEquals(a.board(i), b.board(i));
                assertEquals(a.totalCents(i), b.totalCents(i));
                assertEquals(a.offer(i), b.offer(i));
            }
        }

        HotelSnapshot changed = HotelSnapshotBuilder.from(original).allotment(DBL, FIRST_DAY, LAST_DAY_EXCL, 0).build();
        assertEquals(FAM, search(changed, request(3, 2)).room(0));
        assertEquals(DBL, search(original, request(3, 2)).room(0));
    }

    @Test
    void childBandsMustBeContiguousFromZero() {
        HotelSnapshotBuilder b = new HotelSnapshotBuilder(1, DEST, FIRST_DAY, DAYS, 1, 1);
        assertThrows(IllegalArgumentException.class, () -> b.childBand(2, 11, 5_000));
        b.childBand(0, 1, 0);
        assertThrows(IllegalArgumentException.class, () -> b.childBand(3, 11, 5_000));
        b.childBand(2, 11, 5_000);
    }

    @Test
    void invalidInputIsRejected() {
        HotelSnapshotBuilder b = new HotelSnapshotBuilder(1, DEST, FIRST_DAY, DAYS, 1, 1);
        assertThrows(IllegalArgumentException.class, () -> b.room(0, 2, 0, 3, 2), "occupancy above adults + children");
        assertThrows(IllegalArgumentException.class, () -> b.room(0, 2, 0, 2, 3), "included above max adults");
        assertThrows(IllegalArgumentException.class, () -> b.rate(0, 0, FIRST_DAY - 1, FIRST_DAY + 1, 100), "outside horizon");
        assertThrows(IllegalArgumentException.class, () -> b.rate(0, 0, FIRST_DAY, FIRST_DAY + 1, Limits.MAX_PRICE_CENTS + 1));
        assertThrows(IllegalArgumentException.class, () -> b.offer(OfferType.LONG_STAY, 7, 10_000), "100 % discount");
        assertThrows(IllegalArgumentException.class, b::build, "room without capacity");
        assertThrows(IllegalArgumentException.class, () -> new SearchRequest().set(DEST, CHECK_IN, Limits.MAX_NIGHTS + 1, TODAY, 2));
        assertThrows(IllegalArgumentException.class, () -> new SearchRequest().set(DEST, CHECK_IN, 3, TODAY, 0));
    }
}
