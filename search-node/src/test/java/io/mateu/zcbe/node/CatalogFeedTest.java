package io.mateu.zcbe.node;

import com.sun.net.httpserver.HttpServer;
import io.mateu.zcbe.core.Catalog;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.SnapshotCodec;
import io.mateu.zcbe.datagen.DatasetSpec;
import io.mateu.zcbe.datagen.SyntheticCatalog;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.*;

/** The event-fed catalog without Kafka: ordering, versions, parking and what the node serves. */
class CatalogFeedTest {

    private static final DatasetSpec SPEC = DatasetSpec.benchmark(3, 4);

    private static HotelSnapshot hotel(int id) {
        return SyntheticCatalog.hotel(SPEC, id, id < 3 ? 0 : 1);
    }

    private static StaticInfo.Labels labels(String name) {
        return new StaticInfo.Labels(name, 4, new String[]{"Flexible", "Non refundable"});
    }

    @Test
    void snapshotsReplaceOnlyWhenNewerAndBatchesSwapOnce() {
        SearchNode node = SearchNode.fed(SPEC);
        CatalogFeed feed = node.feed;
        Catalog empty = node.catalog.get();
        for (int id = 0; id < 7; id++) {
            feed.snapshot(SnapshotCodec.encode(hotel(id), 3), labels("Hotel Test " + id), 0);
        }
        assertSame(empty, node.catalog.get(), "nothing visible before the flush");
        assertEquals(7, feed.flush(false));
        Catalog c1 = node.catalog.get();
        assertEquals(7, c1.size());
        assertEquals(3, c1.hotelsIn(0));
        assertEquals(4, c1.hotelsIn(1));
        assertEquals("\"Hotel Test 5\"", new String(node.info.hotelName(c1.indexOf(5))));
        assertEquals(2, node.info.destinationName.length);

        feed.snapshot(SnapshotCodec.encode(hotel(5).withAllotment(0, 0, Integer.MAX_VALUE, 0), 2), null, 0);
        assertEquals(1, feed.stale);
        assertEquals(0, feed.flush(true));
        assertSame(c1, node.catalog.get());

        feed.snapshot(SnapshotCodec.encode(hotel(5).withAllotment(0, 0, Integer.MAX_VALUE, 0), 4), null, Visibility.nowMicros() - 1000);
        assertEquals(1, feed.flush(true));
        assertEquals(4, node.catalog.get().version(node.catalog.get().indexOf(5)));
        assertEquals(0, node.catalog.get().hotel(node.catalog.get().indexOf(5)).allotment(0, 10));
        long[] v = feed.visibility.stats();
        assertEquals(1, v[0]);
        assertTrue(v[1] >= 1000, "latency measured from the creation stamp: " + v[1]);
    }

    @Test
    void inventoryArrivingBeforeItsSnapshotWaitsForIt() {
        SearchNode node = SearchNode.fed(SPEC);
        CatalogFeed feed = node.feed;
        HotelSnapshot v1 = hotel(1);
        feed.snapshot(SnapshotCodec.encode(v1, 1), null, 0);
        feed.flush(false);

        // the contract changes (v2), then a booking (v3, computed on v2) overtakes it on the wire
        HotelSnapshot v2 = v1.withStopSales(-1, SPEC.firstDay() + 100, SPEC.firstDay() + 101, true);
        HotelSnapshot v3 = v2.withAllotment(0, SPEC.firstDay(), SPEC.firstDay() + 30, 1);
        feed.inventory(SnapshotCodec.encodeInventory(v3, 3), 2, 0);
        feed.flush(true);
        Catalog c = node.catalog.get();
        assertEquals(1, c.version(c.indexOf(1)), "not applied on the old contract");
        assertEquals(1, feed.parkedCount());

        feed.snapshot(SnapshotCodec.encode(v2, 2), null, 0);
        feed.flush(true);
        c = node.catalog.get();
        assertEquals(3, c.version(c.indexOf(1)));
        assertEquals(v3.contentHash(), c.hotel(c.indexOf(1)).contentHash(), "contract v2 + inventory v3");
        assertEquals(0, feed.parkedCount());

        // an inventory computed on an older snapshot is obsolete
        feed.inventory(SnapshotCodec.encodeInventory(v1, 4), 1, 0);
        assertEquals(0, feed.flush(true));
        // a newer inventory on the current snapshot applies
        HotelSnapshot v5 = v3.withAllotment(0, SPEC.firstDay(), SPEC.firstDay() + 30, 0);
        feed.inventory(SnapshotCodec.encodeInventory(v5, 5), 2, 0);
        assertEquals(1, feed.flush(true));
        c = node.catalog.get();
        assertEquals(v5.contentHash(), c.hotel(c.indexOf(1)).contentHash());
        assertEquals(2, feed.inventoriesApplied);

        feed.snapshot(new byte[]{1, 2, 3}, null, 0);
        feed.inventory(new byte[]{1, 2, 3}, 0, 0);
        assertEquals(2, feed.rejected);
    }

    /** Hotel {@code id} of SPEC placed in {@code destination} (a move when it differs from its own). */
    private static HotelSnapshot hotelIn(int id, int destination) {
        return SyntheticCatalog.hotel(SPEC, id, destination);
    }

    @Test
    void tombstoneBeforeTheNewSnapshotRemovesTheHotelUntilItArrives() {
        SearchNode node = SearchNode.fed(SPEC);
        CatalogFeed feed = node.feed;
        for (int id = 0; id < 7; id++) {
            feed.snapshot(SnapshotCodec.encode(hotel(id), 3), labels("Hotel Test " + id), 0);
        }
        feed.flush(false);
        // hotel 1 moves from destination 0 to 1: tombstone at 4 in the old partition, snapshot at 5 in the new one
        feed.tombstone(1, 4);
        assertEquals(1, feed.flush(true));
        Catalog c = node.catalog.get();
        assertEquals(-1, c.indexOf(1), "removed");
        assertEquals(2, c.hotelsIn(0));
        assertEquals(6, c.size());
        assertEquals("\"Hotel Test 5\"", new String(node.info.hotelName(c.indexOf(5))), "names follow the new indexes");
        // late events older than the tombstone are stale, not parked
        feed.inventory(SnapshotCodec.encodeInventory(hotel(1), 4), 3, 0);
        feed.snapshot(SnapshotCodec.encode(hotel(1), 3), null, 0);
        assertEquals(0, feed.parkedCount());
        assertEquals(0, feed.flush(true));

        feed.snapshot(SnapshotCodec.encode(hotelIn(1, 1), 5), labels("Hotel Moved"), 0);
        assertEquals(1, feed.flush(true));
        c = node.catalog.get();
        assertEquals(5, c.hotelsIn(1));
        assertEquals(1, c.hotel(c.indexOf(1)).destinationId());
        assertEquals("\"Hotel Moved\"", new String(node.info.hotelName(c.indexOf(1))));
        assertEquals(1, feed.tombstones);
        assertEquals(1, feed.removedCount);
    }

    @Test
    void tombstoneAfterTheNewSnapshotIsIgnored() {
        SearchNode node = SearchNode.fed(SPEC);
        CatalogFeed feed = node.feed;
        for (int id = 0; id < 7; id++) {
            feed.snapshot(SnapshotCodec.encode(hotel(id), 3), null, 0);
        }
        feed.flush(false);
        feed.snapshot(SnapshotCodec.encode(hotelIn(1, 1), 5), null, 0);   // the new partition came first
        feed.tombstone(1, 4);
        feed.flush(true);
        Catalog c = node.catalog.get();
        assertEquals(7, c.size());
        assertEquals(1, c.hotel(c.indexOf(1)).destinationId());
        assertEquals(0, feed.removedCount);
        // in the same batch, either order: a tombstone then a newer snapshot keeps the hotel
        feed.tombstone(2, 6);
        feed.snapshot(SnapshotCodec.encode(hotelIn(2, 1), 7), null, 0);
        feed.flush(true);
        c = node.catalog.get();
        assertEquals(7, c.size());
        assertEquals(7, c.version(c.indexOf(2)));
        // a tombstone of a hotel the node never had, or without a version header (Long.MAX_VALUE), on an empty slot
        feed.tombstone(99, 1);
        assertEquals(0, feed.flush(true));
        feed.tombstone(6, Long.MAX_VALUE);
        assertEquals(1, feed.flush(true));
        assertEquals(-1, node.catalog.get().indexOf(6));
    }

    @Test
    void aShardDropsAHotelThatMovesToAForeignDestination() {
        SearchNode node = SearchNode.fed(SPEC, DestinationFilter.parse("0"));
        CatalogFeed feed = node.feed;
        for (int id = 0; id < 7; id++) {
            feed.snapshot(SnapshotCodec.encode(hotel(id), 3), null, 0);
        }
        feed.flush(false);
        assertEquals(3, node.catalog.get().size());
        // an old snapshot of the hotel in the foreign destination (late, other partition): stale, the hotel stays
        feed.snapshot(SnapshotCodec.encode(hotelIn(2, 1), 2), null, 0);
        assertEquals(0, feed.flush(true));
        // its newer snapshot names destination 1, not served here: removed (the node read it because 0 and 1 share a partition)
        feed.snapshot(SnapshotCodec.encode(hotelIn(2, 1), 4), null, 0);
        assertEquals(1, feed.flush(true));
        assertEquals(-1, node.catalog.get().indexOf(2));
        assertEquals(2, node.catalog.get().hotelsIn(0));
        feed.inventory(SnapshotCodec.encodeInventory(hotelIn(2, 1), 5), 4, 0);
        assertEquals(0, feed.parkedCount(), "its inventories are dropped");
    }

    @Test
    void aFedNodeServesWhatTheFeedApplied() throws Exception {
        SearchNode node = SearchNode.fed(SPEC);
        HttpServer server = node.start(0, 1);
        try {
            String base = "http://localhost:" + server.getAddress().getPort();
            HttpClient client = HttpClient.newHttpClient();
            assertTrue(get(client, base + "/v2/admin/status").contains("\"ready\":false,\"hotels\":0"));
            assertTrue(get(client, base + "/v2/admin/hotel?hotelId=4").contains("\"version\":-1"));
            for (int id = 0; id < 7; id++) {
                node.feed.snapshot(SnapshotCodec.encode(hotel(id), 10 + id), labels("Hotel Test " + id), 0);
            }
            node.feed.flush(false);
            node.ready = true;
            assertTrue(get(client, base + "/v2/admin/hotel?hotelId=4").contains("\"version\":14"));
            String rs = get(client, base + "/v2/hotel/available?destination=1&checkin=2027-07-10&checkout=2027-07-17&occupancy=2&bookingDate=2027-03-01&limit=100");
            assertTrue(rs.contains("\"hotelsEvaluated\":4"), rs);
            assertTrue(rs.contains("\"hotelName\":\"Hotel Test"), rs);
            assertTrue(get(client, base + "/v2/destinations").contains("\"hotels\":4"));
        } finally {
            server.stop(0);
        }
    }

    private static String get(HttpClient client, String url) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofString()).body();
    }
}
