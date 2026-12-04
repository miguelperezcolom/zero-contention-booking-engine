package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Allotments of contracts (model-v3 §3, §5), as a contracting department would state them.
 *
 * <p>The default hotel (house allotment 5 rooms of each type) plus a tour-operator contract: plan
 * {@code TTOO}, reserved to client 7, priced 10 % below FLEX (DBL SA 90.00, FAM SA 135.00), sold
 * from its own allotment (pool 1): 3 DBL and 3 FAM every night unless a test says otherwise.
 */
class PoolsAndUsesTest {

    static final int TTOO = 1;
    static final int CLIENT = 7;
    static final int CONTRACT = 1;      // pool of the tour-operator contract
    static final int ANY = 0;           // use: any occupancy
    static final int SINGLE = 1;        // use: one adult alone in the room

    private static HotelSnapshotBuilder contract() {
        HotelSnapshotBuilder b = hotel(1, DEST, 2)
                .plan(TTOO, PricingMode.PER_ROOM, CommercialModel.NET)
                .childPct(TTOO, 1, 5_000)
                .audience(TTOO, CLIENT, 0, -1L, -1L)
                .pool(CONTRACT, false)
                .planPool(TTOO, CONTRACT, (int) Money.BP)
                .distribution(CONTRACT, DBL, ANY)
                .distribution(CONTRACT, FAM, ANY)
                .allotment(CONTRACT, DBL, ANY, FIRST_DAY, LAST_DAY_EXCL, 3)
                .allotment(CONTRACT, FAM, ANY, FIRST_DAY, LAST_DAY_EXCL, 3);
        for (int board = 0; board < 4; board++) {
            b.price(TTOO, DBL, board, FIRST_DAY, LAST_DAY_EXCL, DBL_RATES[board] * 9 / 10, 3_000);
            b.price(TTOO, FAM, board, FIRST_DAY, LAST_DAY_EXCL, (DBL_RATES[board] + 5_000) * 9 / 10, 3_000);
        }
        return b;
    }

    private static SearchRequest client(int nights, int adults) {
        return request(nights, adults).buyer(CLIENT, 0, 0, 0);
    }

    @Test
    void theContractSellsFromItsOwnAllotmentEvenWhenTheHouseIsFull() {
        HotelSnapshot h = contract().allotment(ALL, FIRST_DAY, LAST_DAY_EXCL, 0).build();
        assertEquals(0, search(h, request(3, 2)).size(), "the public plan sells from the house: full");
        SearchResult r = search(h, client(3, 2));
        assertEquals(TTOO, r.plan(0));
        assertEquals(DBL, r.room(0));
        assertEquals(27_000, r.sellingCents(0), "3 nights x 90.00");
        assertEquals(h.poolRoomLines(CONTRACT, DBL)[0], r.line(0), "the booking must take the unit from the contract");
    }

    @Test
    void whenTheContractAllotmentIsUsedUpTheClientGetsThePublicPlan() {
        HotelSnapshot h = contract().allotment(CONTRACT, DBL, ANY, CHECK_IN + 1, CHECK_IN + 2, 0).build();
        SearchResult r = search(h, client(3, 2));
        assertEquals(FLEX, r.plan(0), "one night without contract units: the contract cannot sell the stay");
        assertEquals(30_000, r.sellingCents(0));
        assertEquals(DBL, r.line(0), "sold from the house line of the DBL");
    }

    @Test
    void everyRoomOfTheRequestNeedsAUnit() {
        HotelSnapshot h = contract().allotment(ALL, FIRST_DAY, LAST_DAY_EXCL, 0).build();
        assertEquals(TTOO, search(h, client(3, 2).rooms(3)).plan(0), "3 rooms, 3 units");
        assertEquals(0, search(h, client(3, 2).rooms(4)).size(), "4 rooms, 3 units");
    }

    @Test
    void aSingleUseAllotmentSellsOnlyToOneAdult() {
        HotelSnapshot h = contract()
                .use(SINGLE, HotelSnapshotBuilder.occupancyBit(1, 0))
                .distribution(CONTRACT, DBL, SINGLE)
                .allotment(CONTRACT, DBL, SINGLE, FIRST_DAY, LAST_DAY_EXCL, 2)
                .allotment(CONTRACT, DBL, ANY, FIRST_DAY, LAST_DAY_EXCL, 0)
                .allotment(CONTRACT, FAM, ANY, FIRST_DAY, LAST_DAY_EXCL, 0)
                .build();
        int singleLine = h.poolRoomLines(CONTRACT, DBL)[0];
        assertEquals(SINGLE, h.lineUse(singleLine), "specific uses are matched first");
        SearchResult one = search(h, client(3, 1));
        assertEquals(TTOO, one.plan(0));
        assertEquals(singleLine, one.line(0));
        assertEquals(27_000, one.sellingCents(0), "a single adult pays the room rate");
        assertEquals(FLEX, search(h, client(3, 2)).plan(0), "two adults do not fit the single-use allotment");
        assertEquals(TTOO, search(h, client(3, 1).rooms(2)).plan(0));
        assertEquals(FLEX, search(h, client(3, 1).rooms(3)).plan(0), "only 2 single-use units");
    }

    @Test
    void anExhaustedRoomCanBeSoldFromTheAllotmentOfItsBaseRoom() {
        HotelSnapshot h = contract()
                .allotment(CONTRACT, FAM, ANY, FIRST_DAY, LAST_DAY_EXCL, 0)
                .fallback(CONTRACT, FAM, ANY, DBL, ANY)
                .allotment(ALL, FIRST_DAY, LAST_DAY_EXCL, 0)
                .build();
        SearchResult r = search(h, client(3, 3));
        assertEquals(FAM, r.room(0), "3 adults only fit the FAM");
        assertEquals(TTOO, r.plan(0));
        assertEquals(3 * (13_500 + 3_000), r.sellingCents(0), "priced as a FAM: 135.00 + extra adult 30.00");
        assertEquals(h.poolRoomLines(CONTRACT, DBL)[0], r.line(0), "the unit comes from the DBL allotment");
    }

    @Test
    void aContractBoundToTheHouseNeedsTheHotelToHaveTheRoom() {
        HotelSnapshot ordinary = contract().allotment(ALL, FIRST_DAY, LAST_DAY_EXCL, 0).build();
        assertEquals(TTOO, search(ordinary, client(3, 2)).plan(0), "an ordinary allotment ignores the house");
        HotelSnapshot boundToHouse = boundContract().allotment(ALL, FIRST_DAY, LAST_DAY_EXCL, 0).build();
        assertEquals(0, search(boundToHouse, client(3, 2)).size(), "no house rooms: nothing to sell");
        HotelSnapshot oneLeft = boundContract().allotment(ALL, FIRST_DAY, LAST_DAY_EXCL, 1).build();
        assertEquals(TTOO, search(oneLeft, client(3, 2)).plan(0));
        assertEquals(0, search(boundContract().allotment(ALL, FIRST_DAY, LAST_DAY_EXCL, 1).build(),
                client(3, 2).rooms(2)).size(), "2 rooms: the house has 1");
    }

    /** The same contract, its allotment bound to the house. */
    private static HotelSnapshotBuilder boundContract() {
        HotelSnapshotBuilder b = hotel(1, DEST, 2)
                .plan(TTOO, PricingMode.PER_ROOM, CommercialModel.NET)
                .audience(TTOO, CLIENT, 0, -1L, -1L)
                .pool(CONTRACT, true)
                .planPool(TTOO, CONTRACT, (int) Money.BP)
                .distribution(CONTRACT, DBL, ANY)
                .allotment(CONTRACT, DBL, ANY, FIRST_DAY, LAST_DAY_EXCL, 3);
        for (int board = 0; board < 4; board++) {
            b.price(TTOO, DBL, board, FIRST_DAY, LAST_DAY_EXCL, DBL_RATES[board] * 9 / 10, 3_000);
            b.price(TTOO, FAM, board, FIRST_DAY, LAST_DAY_EXCL, (DBL_RATES[board] + 5_000) * 9 / 10, 3_000);
        }
        return b;
    }

    @Test
    void aPlanWithAShareSellsOnlyItsPartOfTheAllotment() {
        HotelSnapshot h = contract()
                .allotment(CONTRACT, DBL, ANY, FIRST_DAY, LAST_DAY_EXCL, 10)
                .allotment(CONTRACT, FAM, ANY, FIRST_DAY, LAST_DAY_EXCL, 0)
                .allotment(ALL, FIRST_DAY, LAST_DAY_EXCL, 0)
                .planPool(TTOO, CONTRACT, 3_500)
                .build();
        assertEquals(TTOO, search(h, client(3, 2).rooms(3)).plan(0), "35 % of 10 units = 3 (rounded down)");
        assertEquals(0, search(h, client(3, 2).rooms(4)).size());
    }

    @Test
    void anOnRequestAllotmentIsFlagged() {
        HotelSnapshot h = contract()
                .allotment(ALL, FIRST_DAY, LAST_DAY_EXCL, 0)
                .inventoryMode(CONTRACT, DBL, ANY, CHECK_IN, CHECK_IN + 1, InventoryMode.ON_REQUEST)
                .allotment(CONTRACT, DBL, ANY, CHECK_IN, CHECK_IN + 1, 0)
                .build();
        SearchResult r = search(h, client(3, 2));
        assertEquals(TTOO, r.plan(0));
        assertTrue(r.onRequest(0));
    }

    @Test
    void roomStopSalesCloseTheContractToo() {
        HotelSnapshot h = contract().roomStopSales(DBL, CHECK_IN, CHECK_IN + 1, true).build();
        SearchResult r = search(h, client(3, 2));
        assertEquals(FAM, r.room(0), "the DBL is stopped for every allotment");
    }

    @Test
    void theValuationAndTheDiagnosticsAgreeWithTheSearch() {
        HotelSnapshot h = contract().allotment(ALL, FIRST_DAY, LAST_DAY_EXCL, 0).build();
        Catalog catalog = new Catalog(new HotelSnapshot[]{h});
        SearchRequest req = client(3, 2);
        SearchResult r = search(new SearchEngine(new CatalogRef(catalog)), req);
        ValuationGrid g = new ValuationGrid();
        assertTrue(Valuator.valuate(req, r, 0, g));
        assertEquals(r.line(0), g.line());
        assertEquals(r.sellingCents(0), g.sellingCents());
        assertEquals(DiscardReason.NO_INVENTORY, Diagnostics.option(catalog, 0, FLEX, DBL, req));
        assertEquals(DiscardReason.NONE, Diagnostics.option(catalog, 0, TTOO, DBL, req));
    }

    @Test
    void poolsSurviveTheCodecAndTheBuilder() {
        HotelSnapshot h = contract()
                .use(SINGLE, HotelSnapshotBuilder.occupancyBit(1, 0))
                .distribution(CONTRACT, DBL, SINGLE)
                .allotment(CONTRACT, DBL, SINGLE, FIRST_DAY, LAST_DAY_EXCL, 2)
                .fallback(CONTRACT, FAM, ANY, DBL, ANY)
                .planPool(TTOO, CONTRACT, 5_000)
                .build();
        HotelSnapshot decoded = SnapshotCodec.decode(SnapshotCodec.encode(h, 1)).snapshot;
        HotelSnapshot rebuilt = HotelSnapshotBuilder.from(h).build();
        assertEquals(h.contentHash(), decoded.contentHash());
        assertEquals(h.contentHash(), rebuilt.contentHash());
        assertEquals(2 + 3, h.lines(), "2 house lines and 3 distributions");
        assertEquals(2, h.pools());
    }

    @Test
    void aBookingTakesTheUnitFromTheLineItWasSoldFrom() {
        HotelSnapshot h = contract().allotment(ALL, FIRST_DAY, LAST_DAY_EXCL, 0)
                .allotment(CONTRACT, DBL, ANY, FIRST_DAY, LAST_DAY_EXCL, 1).build();
        SearchResult r = search(h, client(3, 2));
        HotelSnapshot after = h.withLineAllotmentDelta(r.line(0), CHECK_IN, CHECK_IN + 3, -1);
        SearchResult again = search(after, client(3, 2));
        assertEquals(FAM, again.room(0), "the last contract DBL is sold; the FAM is still there");
    }
}
