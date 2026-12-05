package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import java.util.SplittableRandom;

import static io.mateu.zcbe.core.RandomHotels.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Differential test: the fast path ({@link SearchEngine}) against the oracle ({@link ReferenceSearch}),
 * which values every option the slow and obvious way, without the fast path's shortcuts.
 *
 * <p>The fast path is allowed to be unreadable (specialized, duplicated, laid out for the cache):
 * this test, together with the golden data shared by the ports, is what keeps it right. It searches
 * random catalogs the way a node does, and on purpose where shortcuts break:
 * <ul>
 *   <li>several hotels per destination and another destination in the catalog (state that leaks
 *       from one hotel to the next, chunking);</li>
 *   <li>the same request object searched again after others (scratch reused between searches);</li>
 *   <li>one occupancy, identical rooms and mixed occupancies;</li>
 *   <li>after inventory updates (bookings, allotment changes, stop sales: derived arrays rebuilt on
 *       the copy-on-write path);</li>
 *   <li>after a round trip through the wire format (derived arrays rebuilt on decode).</li>
 * </ul>
 * Every field of every result must be equal. The counters at the end prove the random data reach
 * each feature, so a green run means something.
 */
class FastPathAgainstOracleTest {

    static final int OTHER_DEST = 8;

    int compared;
    int available;
    int withOffers;
    int onRequest;
    int poolLines;
    int mixed;
    int identicalRooms;
    int refundable;

    @Test
    void theFastPathReturnsExactlyWhatTheOracleReturns() {
        SplittableRandom rnd = new SplittableRandom(20261205);
        for (int c = 0; c < 200; c++) {
            int n = 1 + rnd.nextInt(10);
            HotelSnapshot[] hotels = new HotelSnapshot[n + 1 + rnd.nextInt(2)];
            for (int i = 0; i < hotels.length; i++) {
                hotels[i] = randomHotel(rnd, c * 100 + i + 1, i < n ? DEST : OTHER_DEST);
            }
            shuffle(rnd, hotels);                       // the other destination's hotels in between
            String what = "catalog " + c;
            compareOn(rnd, hotels, what);

            // the copy-on-write path: bookings, allotment changes and stop sales
            for (int u = 0; u < hotels.length; u++) {
                hotels[u] = update(rnd, hotels[u]);
            }
            compareOn(rnd, hotels, what + " after updates");

            // the wire format: decoded snapshots rebuild their derived arrays
            for (int u = 0; u < hotels.length; u++) {
                hotels[u] = SnapshotCodec.decode(SnapshotCodec.encode(hotels[u], 1 + u)).snapshot;
            }
            compareOn(rnd, hotels, what + " after a wire round trip");
        }
        String counts = "compared " + compared + ", available " + available + ", with offers " + withOffers
                + ", on request " + onRequest + ", pool lines " + poolLines + ", mixed " + mixed
                + ", identical rooms " + identicalRooms + ", refundable " + refundable + ", valuations " + valuations
                + ", with points " + points;
        System.out.println("[oracle] " + counts);
        assertTrue(available > 20_000, counts);
        assertTrue(withOffers > 1_000, counts);
        assertTrue(onRequest > 200, counts);
        assertTrue(poolLines > 1_000, counts);
        assertTrue(mixed > 1_000, counts);
        assertTrue(identicalRooms > 1_000, counts);
        assertTrue(refundable > 1_000 && available - refundable > 1_000, counts);
        assertTrue(valuations > available && points > 500, counts);
    }

    private void compareOn(SplittableRandom rnd, HotelSnapshot[] hotels, String what) {
        Catalog catalog = new Catalog(hotels);
        SearchEngine engine = new SearchEngine(new CatalogRef(catalog));
        SearchResult fast = new SearchResult(catalog.maxHotelsPerDestination());
        SearchResult oracle = new SearchResult(catalog.maxHotelsPerDestination());
        SearchRequest[] requests = new SearchRequest[24];
        for (int k = 0; k < requests.length; k++) {
            int kind = rnd.nextInt(4);
            requests[k] = kind == 0 ? randomMixedRequest(rnd) : randomRequest(rnd);
            if (rnd.nextInt(10) == 0) {
                requests[k].destinationId = OTHER_DEST;
            }
        }
        // each request twice, the second time after all the others (stale scratch shows there)
        for (int round = 0; round < 2; round++) {
            for (int k = 0; k < requests.length; k++) {
                SearchRequest req = requests[k];
                if (rnd.nextInt(16) == 0) {
                    req.hotelStamp = -1 - rnd.nextInt(3);   // the per-hotel memo stamp wraps within this search
                }
                String at = what + ", request " + k + " round " + round + ": " + describe(req);
                int found = engine.search(req, fast);
                ReferenceSearch.search(catalog, req, oracle);
                try {
                    ReferenceSearch.assertSameResults(oracle, fast, at);
                } catch (AssertionError e) {
                    System.out.println(dump(catalog, req, oracle, fast));
                    throw e;
                }
                assertEquals(fast.size(), found, at + ": returned count");
                sameValuations(req, oracle, fast, at);
                count(req, oracle);
            }
        }
    }

    /**
     * The valuation of every option found (what the client sees when opening it: nights, units,
     * offers, packages, points, markup, taxes): {@link Valuator} against {@link ReferenceValuator}.
     */
    private void sameValuations(SearchRequest req, SearchResult oracle, SearchResult fast, String what) {
        for (int i = 0; i < fast.size(); i++) {
            int rooms = fast.mixedRooms(i) == 0 ? 1 : fast.mixedRooms(i);
            for (int k = 0; k < rooms; k++) {
                boolean a = fast.mixedRooms(i) == 0 ? Valuator.valuate(req, fast, i, gFast) : Valuator.valuateRoom(req, fast, i, k, gFast);
                boolean e = oracle.mixedRooms(i) == 0 ? ReferenceValuator.valuate(req, oracle, i, gRef)
                        : ReferenceValuator.valuateRoom(req, oracle, i, k, gRef);
                String at = what + ", valuation of result " + i + " room " + k;
                assertEquals(e, a, at + ": valued");
                assertEquals(gRef.nights(), gFast.nights(), at + ": nights");
                assertEquals(gRef.rooms(), gFast.rooms(), at + ": rooms");
                assertEquals(gRef.plan(), gFast.plan(), at + ": plan");
                assertEquals(gRef.room(), gFast.room(), at + ": room");
                assertEquals(gRef.board(), gFast.board(), at + ": board");
                assertEquals(gRef.line(), gFast.line(), at + ": line");
                assertEquals(gRef.offers(), gFast.offers(), at + ": offers");
                assertEquals(gRef.points(), gFast.points(), at + ": points");
                assertEquals(gRef.extraAdultCount(), gFast.extraAdultCount(), at + ": extra adults");
                for (int n = 0; n < gRef.nights(); n++) {
                    assertEquals(gRef.day(n), gFast.day(n), at + ": day " + n);
                    assertEquals(gRef.baseUnits(n), gFast.baseUnits(n), at + ": base " + n);
                    assertEquals(gRef.extraAdultsUnits(n), gFast.extraAdultsUnits(n), at + ": extra adults " + n);
                    assertEquals(gRef.childrenUnits(n), gFast.childrenUnits(n), at + ": children " + n);
                    assertEquals(gRef.offerUnits(n), gFast.offerUnits(n), at + ": offer " + n);
                    assertEquals(gRef.packagesUnits(n), gFast.packagesUnits(n), at + ": packages " + n);
                    assertEquals(gRef.nightUnits(n), gFast.nightUnits(n), at + ": night " + n);
                }
                assertEquals(gRef.stayOfferUnits(), gFast.stayOfferUnits(), at + ": stay offer");
                assertEquals(gRef.stayPackagesUnits(), gFast.stayPackagesUnits(), at + ": stay packages");
                assertEquals(gRef.netCents(), gFast.netCents(), at + ": net");
                assertEquals(gRef.markupCents(), gFast.markupCents(), at + ": markup");
                assertEquals(gRef.sellingCents(), gFast.sellingCents(), at + ": selling");
                assertEquals(gRef.vatCents(), gFast.vatCents(), at + ": VAT");
                assertEquals(gRef.taxCents(), gFast.taxCents(), at + ": tax");
                assertEquals(gRef.onRequest(), gFast.onRequest(), at + ": on request");
                assertEquals(gRef.refundable(), gFast.refundable(), at + ": refundable");
                valuations++;
                points += gRef.points() != 0 ? 1 : 0;
            }
        }
    }

    /** On a mismatch: both answers and every option of the hotels involved, valued both ways. */
    private static String dump(Catalog catalog, SearchRequest req, SearchResult oracle, SearchResult fast) {
        StringBuilder sb = new StringBuilder("\n--- mismatch dump\n");
        java.util.Set<Integer> hotels = new java.util.TreeSet<>();
        for (SearchResult r : new SearchResult[]{oracle, fast}) {
            String who = r == oracle ? "oracle" : "fast  ";
            for (int i = 0; i < r.size(); i++) {
                sb.append(who).append(" hotel ").append(r.hotelId(i)).append(" plan ").append(r.plan(i))
                        .append(" priced ").append(r.pricedRoom(i)).append('/').append(r.pricedBoard(i))
                        .append(" sold ").append(r.room(i)).append('/').append(r.board(i)).append(" line ").append(r.line(i))
                        .append(" offers ").append(r.offers(i)).append(" net ").append(r.netCents(i))
                        .append(" selling ").append(r.sellingCents(i)).append(" tax ").append(r.taxCents(i))
                        .append(" total ").append(r.totalCents(i)).append('\n');
                hotels.add(r.hotelIndex(i));
            }
        }
        ValuationGrid g = new ValuationGrid();
        for (int hi : hotels) {
            HotelSnapshot h = catalog.hotel(hi);
            for (int p = 0; p < h.plans; p++) {
                for (int r = 0; r < h.rooms; r++) {
                    for (int b = 0; b < h.boards; b++) {
                        String ref = ReferenceValuator.valuate(catalog, hi, p, r, b, req, g)
                                ? g.sellingCents() + "+" + g.vatCents() + " offers " + g.offers() + " sold " + g.room() + "/" + g.board() : "-";
                        String fst = Valuator.valuate(catalog, hi, p, r, b, req, g)
                                ? g.sellingCents() + "+" + g.vatCents() + " offers " + g.offers() + " sold " + g.room() + "/" + g.board() : "-";
                        sb.append("  hotel ").append(h.hotelId).append(" p").append(p).append(" r").append(r).append(" b").append(b)
                                .append(": oracle ").append(ref).append(" | fast valuator ").append(fst).append('\n');
                    }
                }
            }
        }
        return sb.toString();
    }

    private final ValuationGrid gFast = new ValuationGrid();
    private final ValuationGrid gRef = new ValuationGrid();
    int valuations;
    int points;

    private void count(SearchRequest req, SearchResult r) {
        compared++;
        for (int i = 0; i < r.size(); i++) {
            available++;
            withOffers += r.offers(i) != 0 ? 1 : 0;
            onRequest += r.onRequest(i) ? 1 : 0;
            refundable += r.refundable(i) ? 1 : 0;
            HotelSnapshot h = r.catalog.hotel(r.hotelIndex(i));
            poolLines += r.line(i) >= h.rooms ? 1 : 0;
            mixed += r.mixedRooms(i) > 0 ? 1 : 0;
            identicalRooms += r.mixedRooms(i) == 0 && req.roomsRequested > 1 ? 1 : 0;
        }
    }

    /** Random inventory changes through the public update methods (the copy-on-write path). */
    private static HotelSnapshot update(SplittableRandom rnd, HotelSnapshot h) {
        for (int k = rnd.nextInt(4); k > 0; k--) {
            int from = FIRST_DAY + rnd.nextInt(DAYS);
            int to = Math.min(FIRST_DAY + DAYS, from + 1 + rnd.nextInt(10));
            switch (rnd.nextInt(5)) {
                case 0 -> h = h.withAllotmentDelta(rnd.nextInt(h.rooms), from, to, -1 - rnd.nextInt(2));
                case 1 -> h = h.withAllotment(rnd.nextInt(h.rooms), from, to, rnd.nextInt(4));
                case 2 -> h = h.withLineAllotmentDelta(rnd.nextInt(h.lines), from, to, rnd.nextInt(3) - 1);
                case 3 -> h = h.withStopSales(rnd.nextInt(h.rooms), from, Math.min(to, from + 2), rnd.nextBoolean());
                default -> h = h.withStopSales(-1, from, from + 1, rnd.nextInt(3) == 0);
            }
        }
        return h;
    }

    private static void shuffle(SplittableRandom rnd, HotelSnapshot[] a) {
        for (int i = a.length - 1; i > 0; i--) {
            int j = rnd.nextInt(i + 1);
            HotelSnapshot t = a[i];
            a[i] = a[j];
            a[j] = t;
        }
    }

    private static String describe(SearchRequest r) {
        return "dest " + r.destinationId + ", checkIn " + r.checkIn + ", " + r.nights + " nights, " + r.adults + " adults, "
                + r.childCount + " children, " + r.roomsRequested + " rooms" + (r.extraRoomCount > 0 ? " (mixed)" : "")
                + ", channel " + r.channel;
    }
}
