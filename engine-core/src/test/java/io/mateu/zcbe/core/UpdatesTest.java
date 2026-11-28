package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

/** Phase 4 building blocks: wire format, inventory copy-on-write and versioned catalog swaps. */
class UpdatesTest {

    static HotelSnapshot rich() {
        return hotel(1, DEST, 2)
                .plan(1, PricingMode.PER_PERSON, CommercialModel.COMMISSIONABLE)
                .price(1, ALL, AD, FIRST_DAY, LAST_DAY_EXCL, 5_500)
                .add(new HotelSnapshotBuilder.OfferDef(OfferType.LONG_STAY, OfferEffect.PERCENT, 1_500).minNights(7))
                .add(new HotelSnapshotBuilder.PackageDef().perAdult(1_000).rhythm(PostingRhythm.LAST_NIGHT))
                .cancellation(1, HotelSnapshotBuilder.CancellationTier.nonRefundable())
                .touristTax(200, 16, 7)
                .stopSales(CHECK_IN + 20, CHECK_IN + 21, true)
                .minStayThrough(FLEX, DBL, CHECK_IN + 5, CHECK_IN + 6, 3)
                .build();
    }

    @Test
    void snapshotsRoundTripThroughTheWireFormat() {
        HotelSnapshot s = rich();
        byte[] bytes = SnapshotCodec.encode(s, 42);
        SnapshotCodec.Decoded d = SnapshotCodec.decode(bytes);
        assertEquals(42, d.hotelVersion);
        assertEquals(s.contentHash(), d.snapshot.contentHash());
        assertEquals(price(s, request(7, 2)), price(d.snapshot, request(7, 2)));
        assertTrue(bytes.length < 64 * 1024, "bytes: " + bytes.length);
        assertThrows(IllegalArgumentException.class, () -> SnapshotCodec.decode(new byte[]{1, 2, 3, 4, 0, 0, 0, 0}));
    }

    @Test
    void inventoryUpdatesShareTheContractAndChangeOnlyTheInventory() {
        HotelSnapshot s = rich();
        HotelSnapshot booked = s.withAllotmentDelta(DBL, CHECK_IN, CHECK_IN + 3, -5);
        assertSame(s.hdr, booked.hdr, "contract shared");
        assertSame(s.cal, booked.cal);
        assertNotSame(s.allotment, booked.allotment);
        assertEquals(5, s.allotment(DBL, CHECK_IN - FIRST_DAY), "original untouched");
        assertEquals(0, booked.allotment(DBL, CHECK_IN - FIRST_DAY));
        assertEquals(FAM, search(booked, request(3, 2)).room(0), "no DBL left");

        HotelSnapshot closed = s.withStopSales(-1, CHECK_IN, CHECK_IN + 1, true);
        assertEquals(-1, price(closed, request(3, 2)));
        HotelSnapshot reopened = closed.withStopSales(-1, CHECK_IN, CHECK_IN + 1, false);
        assertEquals(price(s, request(3, 2)), price(reopened, request(3, 2)));

        HotelSnapshot roomClosed = s.withStopSales(DBL, CHECK_IN, CHECK_IN + 1, true);
        assertEquals(FAM, search(roomClosed, request(3, 2)).room(0));
    }

    @Test
    void inventoryTravelsAloneOnTheWire() {
        HotelSnapshot s = rich();
        HotelSnapshot changed = s.withAllotment(DBL, FIRST_DAY, LAST_DAY_EXCL, 0);
        byte[] bytes = SnapshotCodec.encodeInventory(changed, 7);
        SnapshotCodec.Inventory inv = SnapshotCodec.decodeInventory(bytes);
        assertEquals(7, inv.hotelVersion);
        HotelSnapshot applied = s.withInventory(inv);
        assertEquals(changed.contentHash(), applied.contentHash());
        assertTrue(bytes.length < 8 * 1024, "inventory bytes: " + bytes.length);
        HotelSnapshot other = hotel(2).build();
        assertThrows(IllegalArgumentException.class, () -> other.withInventory(inv));
    }

    @Test
    void catalogSwapsAreVersionedAndShareEverythingElse() {
        Catalog c0 = new Catalog(hotel(1).build(), hotel(2).build(), hotel(3, 99).build());
        HotelSnapshot updated = c0.hotel(1).withAllotment(DBL, FIRST_DAY, LAST_DAY_EXCL, 0);
        Catalog c1 = c0.withHotel(updated, 10);
        assertNotSame(c0, c1);
        assertSame(updated, c1.hotel(1));
        assertSame(c0.hotel(0), c1.hotel(0), "other hotels shared");
        assertSame(c0.chunk(99), c1.chunk(99), "other destinations shared");
        assertSame(c0.chunk(DEST).indexes, c1.chunk(DEST).indexes, "index shared");
        assertEquals(10, c1.version(1));
        assertSame(c1, c1.withHotel(c0.hotel(1), 9), "older event ignored");
        assertSame(c1, c1.withHotel(c0.hotel(1), 10), "duplicate ignored");
        assertEquals(1, c1.indexOf(2));
        assertEquals(-1, c1.indexOf(77));

        Catalog c2 = c1.withHotel(hotel(77).build(), 1);
        assertEquals(4, c2.size());
        assertEquals(3, c2.hotelsIn(DEST));
    }

    @Test
    void batchesApplyOnlyNewerVersionsWithOneCopy() {
        Catalog c0 = new Catalog(hotel(1).build(), hotel(2).build());
        HotelSnapshot u1 = c0.hotel(0).withAllotment(DBL, FIRST_DAY, LAST_DAY_EXCL, 0);
        HotelSnapshot u1b = c0.hotel(0).withAllotment(DBL, FIRST_DAY, LAST_DAY_EXCL, 1);
        HotelSnapshot stale = c0.hotel(1).withAllotment(DBL, FIRST_DAY, LAST_DAY_EXCL, 2);
        Catalog c1 = c0.withHotels(new HotelSnapshot[]{u1, u1b, hotel(9).build(), hotel(9, 99).build()},
                new long[]{5, 4, 1, 2});
        assertSame(u1, c1.hotel(0), "version 4 after 5 ignored inside the batch");
        assertEquals(5, c1.version(0));
        assertEquals(3, c1.size(), "hotel 9 added once");
        assertEquals(2, c1.version(c1.indexOf(9)));
        assertEquals(99, c1.hotel(c1.indexOf(9)).destinationId());
        assertEquals(1, c1.hotelsIn(99));

        Catalog c2 = c1.withHotels(new HotelSnapshot[]{stale}, new long[]{0});
        assertSame(c1, c2, "nothing newer");
        Catalog c3 = c1.withHotels(new HotelSnapshot[]{stale}, new long[]{1});
        assertSame(stale, c3.hotel(1));
        assertSame(c1.chunk(99), c3.chunk(99), "an untouched destination is shared, not copied");
        assertNotSame(c1.chunk(DEST), c3.chunk(DEST), "only the touched destination is copied");
    }

    @Test
    void readersOfAnOldCatalogAreNotAffectedBySwaps() {
        CatalogRef ref = new CatalogRef(new Catalog(hotel(1).build()));
        SearchEngine engine = new SearchEngine(ref);
        SearchResult before = search(engine, request(3, 2));
        Catalog old = ref.get();
        ref.swap(old.withHotel(old.hotel(0).withStopSales(-1, FIRST_DAY, LAST_DAY_EXCL, true), 1));
        assertEquals(0, search(engine, request(3, 2)).size(), "new searches see the stop sales");
        ValuationGrid g = new ValuationGrid();
        assertTrue(Valuator.valuate(request(3, 2), before, 0, g), "an earlier result still valuates on its catalog");
    }
}
