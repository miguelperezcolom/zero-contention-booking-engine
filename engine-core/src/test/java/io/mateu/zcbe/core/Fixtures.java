package io.mateu.zcbe.core;

import java.time.LocalDate;

/**
 * Small, hand-checkable hotels for correctness tests.
 *
 * <p>Default hotel (horizon 2027-01-01 + 365 days, 4 boards, allotment 5 everywhere):
 * <pre>
 *   room 0 DBL : max 2A / 2N / 4 total, 2 included.  SA 100.00  AD 120.00  MP 150.00  PC 180.00
 *   room 1 FAM : max 4A / 3N / 5 total, 2 included.  SA 150.00  AD 170.00  MP 200.00  PC 230.00
 *   extra adult: 30.00 per night, every room and board
 *   children   : 0-1 free, 2-11 pay 50 % of the extra adult; 12+ count as adults
 * </pre>
 */
final class Fixtures {

    static final int FIRST_DAY = day(2027, 1, 1);
    static final int DAYS = 365;
    static final int LAST_DAY_EXCL = FIRST_DAY + DAYS;
    static final int DEST = 7;

    static final int DBL = 0;
    static final int FAM = 1;
    static final int SA = Board.SA.ordinal();
    static final int AD = Board.AD.ordinal();
    static final int MP = Board.MP.ordinal();
    static final int PC = Board.PC.ordinal();

    /** Booking day used by default: 90 days before {@link #CHECK_IN}. */
    static final int TODAY = day(2026, 12, 1);
    static final int CHECK_IN = day(2027, 3, 1);

    private Fixtures() {
    }

    static int day(int y, int m, int d) {
        return (int) LocalDate.of(y, m, d).toEpochDay();
    }

    static HotelSnapshotBuilder hotel(int hotelId) {
        return hotel(hotelId, DEST);
    }

    static HotelSnapshotBuilder hotel(int hotelId, int destination) {
        HotelSnapshotBuilder b = new HotelSnapshotBuilder(hotelId, destination, FIRST_DAY, DAYS, 2, 4)
                .room(DBL, 2, 2, 4, 2)
                .room(FAM, 4, 3, 5, 2)
                .childBand(0, 1, 0)
                .childBand(2, 11, 5_000);
        int[] dbl = {10_000, 12_000, 15_000, 18_000};
        for (int board = 0; board < 4; board++) {
            b.rate(DBL, board, FIRST_DAY, LAST_DAY_EXCL, dbl[board]);
            b.rate(FAM, board, FIRST_DAY, LAST_DAY_EXCL, dbl[board] + 5_000);
            b.extraAdult(DBL, board, FIRST_DAY, LAST_DAY_EXCL, 3_000);
            b.extraAdult(FAM, board, FIRST_DAY, LAST_DAY_EXCL, 3_000);
        }
        b.allotment(DBL, FIRST_DAY, LAST_DAY_EXCL, 5);
        b.allotment(FAM, FIRST_DAY, LAST_DAY_EXCL, 5);
        return b;
    }

    static SearchEngine engine(HotelSnapshot... hotels) {
        return new SearchEngine(new CatalogRef(new Catalog(hotels)));
    }

    static SearchRequest request(int nights, int adults, int... childAges) {
        return requestAt(CHECK_IN, nights, adults, childAges);
    }

    static SearchRequest requestAt(int checkIn, int nights, int adults, int... childAges) {
        SearchRequest r = new SearchRequest().set(DEST, checkIn, nights, TODAY, adults);
        for (int age : childAges) {
            r.addChild(age);
        }
        return r;
    }

    /** Runs a search and returns the result (tests only; the hot path reuses results). */
    static SearchResult search(SearchEngine engine, SearchRequest req) {
        SearchResult out = new SearchResult(64);
        engine.search(req, out);
        return out;
    }

    static SearchResult search(HotelSnapshot hotel, SearchRequest req) {
        return search(engine(hotel), req);
    }
}
