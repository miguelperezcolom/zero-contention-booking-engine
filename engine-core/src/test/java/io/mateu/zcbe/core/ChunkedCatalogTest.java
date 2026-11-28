package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import java.util.SplittableRandom;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

/** Per-destination chunks: a swap copies only the touched destination; catalog indexes are stable. */
class ChunkedCatalogTest {

    static final int OTHER = 3;

    /** Hotels 10..15 interleaved over DEST, OTHER and destination 0 (indexes 0..5). */
    private static Catalog catalog() {
        return new Catalog(hotel(10).build(), hotel(11, OTHER).build(), hotel(12).build(),
                hotel(13, 0).build(), hotel(14, OTHER).build(), hotel(15).build());
    }

    private static int[] hotelIds(SearchResult r) {
        int[] ids = new int[r.size()];
        for (int i = 0; i < ids.length; i++) {
            ids[i] = r.hotelId(i);
        }
        return ids;
    }

    private static SearchResult searchIn(Catalog c, int destination) {
        SearchResult out = new SearchResult(Math.max(1, c.maxHotelsPerDestination()));
        new SearchEngine(new CatalogRef(c)).search(new SearchRequest().set(destination, CHECK_IN, 3, TODAY, 2), out);
        return out;
    }

    @Test
    void indexesAreDenseAndStableAndChunksFollowCatalogOrder() {
        Catalog c = catalog();
        assertEquals(6, c.size());
        assertEquals(3, c.maxHotelsPerDestination());
        assertEquals(0, c.hotelsIn(1), "gap between destination ids");
        assertEquals(0, c.hotelsIn(-1));
        assertEquals(0, c.hotelsIn(1_000));
        for (int i = 0; i < c.size(); i++) {
            assertEquals(10 + i, c.hotel(i).hotelId());
            assertEquals(i, c.indexOf(10 + i));
        }
        assertArrayEquals(new int[]{0, 2, 5}, c.chunk(DEST).indexes);
        SearchResult r = searchIn(c, DEST);
        assertArrayEquals(new int[]{10, 12, 15}, hotelIds(r), "catalog order within the destination");
        assertEquals(2, r.hotelIndex(1));
        assertEquals(0, searchIn(c, 1).size());
    }

    @Test
    void aSwapCopiesOnlyTheTouchedChunk() {
        Catalog c0 = catalog();
        HotelSnapshot booked = c0.hotel(2).withAllotmentDelta(DBL, CHECK_IN, CHECK_IN + 3, -5);
        Catalog c1 = c0.withHotel(booked, 5);
        assertNotSame(c0.chunks, c1.chunks, "top-level array copied");
        assertNotSame(c0.chunk(DEST), c1.chunk(DEST));
        assertNotSame(c0.chunk(DEST).hotels, c1.chunk(DEST).hotels);
        assertSame(c0.chunk(DEST).indexes, c1.chunk(DEST).indexes);
        assertSame(c0.chunk(OTHER), c1.chunk(OTHER), "untouched destination shared");
        assertSame(c0.chunk(0), c1.chunk(0));
        assertSame(c0.chunk(DEST).hotels[0], c1.chunk(DEST).hotels[0], "untouched hotels shared");
        assertSame(booked, c1.hotel(2));
        assertEquals(5, c1.version(2));
        assertEquals(0, c0.version(2), "the old catalog is untouched");
        assertNotSame(booked, c0.hotel(2));
        assertEquals(c0.maxHotelsPerDestination(), c1.maxHotelsPerDestination());
        assertEquals(FAM, searchIn(c1, DEST).room(1), "no DBL left at hotel 12");
        assertEquals(DBL, searchIn(c0, DEST).room(1));
    }

    @Test
    void staleAndDuplicateVersionsAreIgnoredPerHotel() {
        Catalog c1 = catalog().withHotel(hotel(12).build(), 5).withHotel(hotel(11, OTHER).build(), 3);
        assertSame(c1, c1.withHotel(hotel(12).build(), 5), "duplicate");
        assertSame(c1, c1.withHotel(hotel(12).build(), 4), "stale");
        assertSame(c1, c1.withHotel(hotel(12, OTHER).build(), 4), "a stale move is ignored too");
        assertNotSame(c1, c1.withHotel(hotel(11, OTHER).build(), 4), "versions are per hotel");
        assertEquals(5, c1.version(2));
        assertEquals(3, c1.version(1));
        assertEquals(0, c1.version(0));
    }

    @Test
    void addingAHotelAppendsItsIndexAndKeepsVersions() {
        Catalog c1 = catalog().withHotel(hotel(12).build(), 5);
        Catalog c2 = c1.withHotel(hotel(9, OTHER).build(), 1);
        assertEquals(7, c2.size());
        assertEquals(6, c2.indexOf(9), "appended");
        assertEquals(2, c2.indexOf(12), "existing indexes unchanged");
        assertEquals(5, c2.version(2), "versions survive the rebuild");
        assertEquals(1, c2.version(6));
        assertArrayEquals(new int[]{11, 14, 9}, hotelIds(searchIn(c2, OTHER)));
        Catalog c3 = c2.withHotel(hotel(20, 5).build(), 1);
        assertEquals(1, c3.hotelsIn(5), "new destination");
        assertEquals(0, c3.hotelsIn(4));
    }

    @Test
    void movingAHotelToAnotherDestinationKeepsItsIndex() {
        Catalog c0 = catalog();
        Catalog c1 = c0.withHotel(hotel(12, OTHER).build(), 2);
        assertEquals(6, c1.size());
        assertEquals(2, c1.indexOf(12));
        assertEquals(OTHER, c1.hotel(2).destinationId());
        assertEquals(2, c1.version(2));
        assertArrayEquals(new int[]{10, 15}, hotelIds(searchIn(c1, DEST)));
        assertArrayEquals(new int[]{11, 12, 14}, hotelIds(searchIn(c1, OTHER)), "placed by catalog index");
        assertEquals(3, c1.maxHotelsPerDestination());
        Catalog c2 = c1.withHotel(hotel(10, OTHER).build(), 1).withHotel(hotel(15, OTHER).build(), 1);
        assertEquals(5, c2.maxHotelsPerDestination());
        assertEquals(0, c2.hotelsIn(DEST));
        assertEquals(0, searchIn(c2, DEST).size());
        assertArrayEquals(new int[]{10, 11, 12, 14, 15}, hotelIds(searchIn(c2, OTHER)));
        assertArrayEquals(new int[]{10, 12, 15}, hotelIds(searchIn(c0, DEST)), "the old catalog is untouched");
    }

    @Test
    void manySwapsMatchAFullRebuild() {
        Catalog c = catalog();
        HotelSnapshot[] expected = new HotelSnapshot[c.size()];
        for (int i = 0; i < expected.length; i++) {
            expected[i] = c.hotel(i);
        }
        SplittableRandom rnd = new SplittableRandom(3);
        for (int v = 1; v <= 200; v++) {
            int i = rnd.nextInt(expected.length);
            HotelSnapshot h = expected[i].withAllotmentDelta(rnd.nextInt(2), CHECK_IN, CHECK_IN + 3, rnd.nextBoolean() ? -1 : 1);
            expected[i] = h;
            c = c.withHotel(h, v);
        }
        Catalog rebuilt = new Catalog(expected);
        for (int d : new int[]{0, OTHER, DEST}) {
            SearchResult a = searchIn(c, d);
            SearchResult b = searchIn(rebuilt, d);
            assertArrayEquals(hotelIds(b), hotelIds(a));
            for (int i = 0; i < a.size(); i++) {
                assertEquals(b.hotelIndex(i), a.hotelIndex(i));
                assertEquals(b.room(i), a.room(i));
                assertEquals(b.sellingCents(i), a.sellingCents(i));
            }
        }
        for (int i = 0; i < expected.length; i++) {
            assertSame(expected[i], c.hotel(i));
        }
    }

    @Test
    void withoutRemovesHotelsAndKeepsTheOrderOfTheRest() {
        Catalog c = catalog();
        assertSame(c, c.without(99), "unknown id: same catalog");
        Catalog d = c.without(11, 13, 99);
        assertEquals(4, d.size());
        assertEquals(-1, d.indexOf(11));
        assertEquals(-1, d.indexOf(13));
        assertEquals(1, d.hotelsIn(OTHER));
        assertEquals(0, d.hotelsIn(0));
        assertArrayEquals(new int[]{10, 12, 14, 15},
                new int[]{d.hotel(0).hotelId, d.hotel(1).hotelId, d.hotel(2).hotelId, d.hotel(3).hotelId});
        assertArrayEquals(new int[]{14}, hotelIds(searchIn(d, OTHER)));
        assertEquals(0, c.without(10, 11, 12, 13, 14, 15).size());
        assertEquals(6, c.size(), "the original is untouched");
    }
}
