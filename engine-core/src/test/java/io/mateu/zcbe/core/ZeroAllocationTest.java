package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Guard for the hot-path contract: once warmed up, search and valuation allocate nothing, with
 * every v2 feature in play (several plans and modes, restrictions, offers, packages, markup, tax).
 */
class ZeroAllocationTest {

    private static final com.sun.management.ThreadMXBean THREADS =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

    @Test
    void searchAndValuationDoNotAllocate() {
        HotelSnapshot[] hotels = new HotelSnapshot[50];
        for (int i = 0; i < hotels.length; i++) {
            HotelSnapshotBuilder b = hotel(i, DEST, 3)
                    .plan(1, PricingMode.PER_PERSON, CommercialModel.NET)
                    .price(1, ALL, AD, FIRST_DAY, LAST_DAY_EXCL, 6_000)
                    .markup(1, ALL, 1_500, 500)
                    .plan(2, PricingMode.OCCUPANCY_TABLE, CommercialModel.COMMISSIONABLE)
                    .price(2, ALL, MP, FIRST_DAY, LAST_DAY_EXCL, 9_000, 14_000, 18_000, 21_000, 24_000, 3_000, 0, 2_000)
                    .minStayThrough(ALL, ALL, CHECK_IN + 10, CHECK_IN + 20, 3)
                    .closedToDeparture(2, ALL, CHECK_IN + 3, CHECK_IN + 4, true)
                    .add(new HotelSnapshotBuilder.OfferDef(OfferType.EARLY_BOOKING, OfferEffect.PERCENT, 1_000).minAdvance(60).combinable(true))
                    .add(new HotelSnapshotBuilder.OfferDef(OfferType.LONG_STAY, OfferEffect.PERCENT, 1_500).minNights(7))
                    .add(HotelSnapshotBuilder.OfferDef.freeNights(7, 6).combinable(true))
                    .add(new HotelSnapshotBuilder.PackageDef().perAdult(4_000).nights(CHECK_IN + 5, CHECK_IN + 6))
                    .touristTax(150, 16, 7)
                    .stopSales(CHECK_IN + (i % 20), CHECK_IN + (i % 20) + 1, i % 5 == 0);
            hotels[i] = b.build();
        }
        SearchEngine engine = engine(hotels);
        SearchRequest[] requests = {
                request(3, 2),
                request(7, 2, 4, 9).rooms(2),
                request(14, 3).channel(2, 1),
                request(5, 2, 0, 12),
        };
        SearchResult out = new SearchResult(hotels.length);
        ValuationGrid grid = new ValuationGrid();

        long checksum = run(engine, requests, out, grid, 100_000);   // warm-up: interpreter + JIT

        long thread = Thread.currentThread().getId();
        long baseline = THREADS.getThreadAllocatedBytes(thread);
        long calibration = THREADS.getThreadAllocatedBytes(thread) - baseline;
        long before = THREADS.getThreadAllocatedBytes(thread);
        checksum += run(engine, requests, out, grid, 50_000);
        long allocated = THREADS.getThreadAllocatedBytes(thread) - before - calibration;

        assertTrue(checksum > 0);
        assertEquals(0, allocated, "bytes allocated by 50,000 searches + valuations");
    }

    @Test
    void mixedOccupanciesDoNotAllocateEither() {
        HotelSnapshot[] hotels = new HotelSnapshot[5];
        for (int i = 0; i < hotels.length; i++) {
            hotels[i] = hotel(i, DEST, 2)
                    .plan(1, PricingMode.POSITIONAL, CommercialModel.NET)
                    .price(1, ALL, AD, FIRST_DAY, LAST_DAY_EXCL, 20_000, 15_000, 0, 0, 6_000)
                    .markup(FLEX, ALL, 1_000, 0).markupLimits(FLEX, 500, 4_000)
                    .add(HotelSnapshotBuilder.OfferDef.roomUpgrade(FAM).rooms(1L << DBL).combinable(true))
                    .add(new HotelSnapshotBuilder.OfferDef(OfferType.OTHER, OfferEffect.PERCENT, 1_000).requestRooms(2, 0))
                    .add(new HotelSnapshotBuilder.PackageDef().perRoom(1_000).extra(1))
                    .allotment(DBL, CHECK_IN, CHECK_IN + 1, 1)
                    .build();
        }
        SearchEngine engine = engine(hotels);
        SearchRequest[] requests = {
                request(3, 2).room(3),
                request(4, 2, 6).room(1).room(2, 9, 3),
                request(3, 1).room(2).extra(1, 1),
                request(5, 2).room(4),
        };
        SearchResult out = new SearchResult(hotels.length);
        ValuationGrid grid = new ValuationGrid();
        long checksum = run(engine, requests, out, grid, 20_000);
        long thread = Thread.currentThread().getId();
        long before = THREADS.getThreadAllocatedBytes(thread);
        checksum += run(engine, requests, out, grid, 5_000);
        long allocated = THREADS.getThreadAllocatedBytes(thread) - before;
        assertTrue(checksum > 0);
        assertEquals(0, allocated, "bytes allocated by 5,000 mixed searches + valuations");
    }

    private static long run(SearchEngine engine, SearchRequest[] requests, SearchResult out, ValuationGrid grid, int n) {
        long checksum = 0;
        for (int i = 0; i < n; i++) {
            SearchRequest req = requests[i & 3];
            int found = engine.search(req, out);
            for (int k = 0; k < found; k++) {
                checksum += out.totalCents(k);
            }
            for (int k = 0; found > 0 && k < Math.max(1, out.mixedRooms(0)); k++) {
                if (Valuator.valuateRoom(req, out, 0, k, grid)) {
                    checksum += grid.totalCents();
                }
            }
        }
        return checksum;
    }
}
