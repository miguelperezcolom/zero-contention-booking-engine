package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class CheapestOptionTest {

    @Test
    void cheapestRoomWinsNotTheMostExpensive() {
        HotelSnapshot h = hotel(1).price(FLEX, FAM, MP, FIRST_DAY, LAST_DAY_EXCL, 9_000, 3_000).build();
        SearchResult r = search(h, request(3, 2));
        assertEquals(FAM, r.room(0));
        assertEquals(MP, r.board(0));
        assertEquals(27_000, r.totalCents(0));
    }

    @Test
    void theWholeStayDecidesNotTheFirstNight() {
        HotelSnapshot h = hotel(1).price(FLEX, DBL, SA, CHECK_IN + 1, CHECK_IN + 2, 30_000, 3_000).build();
        SearchResult r = search(h, request(3, 2));
        // DBL SA = 500.00, DBL AD = 360.00, FAM SA = 450.00
        assertEquals(DBL, r.room(0));
        assertEquals(AD, r.board(0));
        assertEquals(36_000, r.totalCents(0));
    }

    @Test
    void tiesKeepTheLowestRoomThenBoard() {
        HotelSnapshot rooms = hotel(1).price(FLEX, FAM, SA, FIRST_DAY, LAST_DAY_EXCL, 10_000, 3_000).build();
        assertEquals(DBL, search(rooms, request(3, 2)).room(0));
        HotelSnapshot boards = hotel(1).price(FLEX, DBL, SA, FIRST_DAY, LAST_DAY_EXCL, 12_000, 3_000).build();
        SearchResult r = search(boards, request(3, 2));
        assertEquals(DBL, r.room(0));
        assertEquals(SA, r.board(0));
    }

    @Test
    void occupancyChangesWhichRoomIsCheapest() {
        // room 0: 80.00 with 1 adult included, extra adult 40.00; room 1: 110.00 with 2 included
        HotelSnapshot h = new HotelSnapshotBuilder(5, DEST, FIRST_DAY, DAYS, 2, 1, 1)
                .room(0, 2, 0, 2, 1)
                .room(1, 2, 0, 2, 2)
                .plan(0, PricingMode.PER_ROOM, CommercialModel.NET)
                .price(0, 0, 0, FIRST_DAY, LAST_DAY_EXCL, 8_000, 4_000)
                .price(0, 1, 0, FIRST_DAY, LAST_DAY_EXCL, 11_000)
                .allotment(ALL, FIRST_DAY, LAST_DAY_EXCL, 1)
                .build();
        SearchResult single = search(h, request(2, 1));
        assertEquals(0, single.room(0));
        assertEquals(16_000, single.totalCents(0));
        SearchResult pair = search(h, request(2, 2));
        assertEquals(1, pair.room(0));
        assertEquals(22_000, pair.totalCents(0));
    }

    @Test
    void eachHotelReportsItsOwnCheapestOption() {
        SearchEngine engine = engine(
                hotel(1).build(),
                hotel(2).allotment(DBL, FIRST_DAY, LAST_DAY_EXCL, 0).build(),
                hotel(3).price(FLEX, DBL, SA, FIRST_DAY, LAST_DAY_EXCL, 0).build());
        SearchResult r = search(engine, request(3, 2));
        assertEquals(3, r.size());
        assertEquals(DBL, r.room(r.indexOfHotelId(1)));
        assertEquals(SA, r.board(r.indexOfHotelId(1)));
        assertEquals(FAM, r.room(r.indexOfHotelId(2)));
        assertEquals(SA, r.board(r.indexOfHotelId(2)));
        assertEquals(DBL, r.room(r.indexOfHotelId(3)));
        assertEquals(AD, r.board(r.indexOfHotelId(3)));
    }
}
