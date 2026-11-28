package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Guard for the hot-path contract: once warmed up, search and valuation allocate nothing.
 * Uses the per-thread allocation counter of HotSpot; JMH with {@code -prof gc} gives the full picture.
 */
class ZeroAllocationTest {

    private static final com.sun.management.ThreadMXBean THREADS =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

    @Test
    void searchAndValuationDoNotAllocate() {
        HotelSnapshot[] hotels = new HotelSnapshot[50];
        for (int i = 0; i < hotels.length; i++) {
            hotels[i] = hotel(i)
                    .offer(OfferType.EARLY_BOOKING, 60, 1_000)
                    .offer(OfferType.LONG_STAY, 7, 1_500)
                    .stopSales(CHECK_IN + (i % 20), CHECK_IN + (i % 20) + 1, i % 5 == 0)
                    .build();
        }
        SearchEngine engine = engine(hotels);
        SearchRequest[] requests = {
                request(3, 2),
                request(7, 2, 4, 9),
                request(14, 3),
                request(5, 2, 0, 12),
        };
        SearchResult out = new SearchResult(hotels.length);
        ValuationGrid grid = new ValuationGrid();

        long checksum = run(engine, requests, out, grid, 200_000);   // warm-up: interpreter + JIT

        long thread = Thread.currentThread().threadId();
        long baseline = THREADS.getThreadAllocatedBytes(thread);
        long calibration = THREADS.getThreadAllocatedBytes(thread) - baseline;
        long before = THREADS.getThreadAllocatedBytes(thread);
        checksum += run(engine, requests, out, grid, 100_000);
        long allocated = THREADS.getThreadAllocatedBytes(thread) - before - calibration;

        assertTrue(checksum > 0);
        assertEquals(0, allocated, "bytes allocated by 100,000 searches + valuations");
    }

    private static long run(SearchEngine engine, SearchRequest[] requests, SearchResult out, ValuationGrid grid, int n) {
        long checksum = 0;
        for (int i = 0; i < n; i++) {
            SearchRequest req = requests[i & 3];
            int found = engine.search(req, out);
            for (int k = 0; k < found; k++) {
                checksum += out.totalCents(k);
            }
            if (found > 0 && Valuator.valuate(req, out, 0, grid)) {
                checksum += grid.totalCents();
            }
        }
        return checksum;
    }
}
