package io.mateu.zcbe.node;

import io.mateu.zcbe.core.Catalog;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.SnapshotCodec;
import io.mateu.zcbe.datagen.DatasetSpec;
import io.mateu.zcbe.datagen.SyntheticCatalog;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Shard filter: parsing, the synthetic shard and the feed dropping other destinations. */
class DestinationFilterTest {

    @Test
    void listsAndRanges() {
        DestinationFilter f = DestinationFilter.parse(" 3, 7 ,10-12");
        assertFalse(f.all());
        for (int d = 0; d < 20; d++) {
            assertEquals(d == 3 || d == 7 || (d >= 10 && d <= 12), f.contains(d), "destination " + d);
        }
        assertFalse(f.contains(-1));
        assertEquals(12, f.maxId());
        assertTrue(DestinationFilter.parse(null).all());
        assertTrue(DestinationFilter.parse("*").all());
        assertTrue(DestinationFilter.parse(" ").contains(1000));
        assertThrows(IllegalArgumentException.class, () -> DestinationFilter.parse("5-2"));
        assertThrows(IllegalArgumentException.class, () -> DestinationFilter.parse(","));
        assertThrows(NumberFormatException.class, () -> DestinationFilter.parse("a-b"));
    }

    @Test
    void assignedPartitionsAreThoseOfTheDestinations() {
        assertEquals(List.of(0, 1, 2), partitions(KafkaFeed.assignment("t", 3, DestinationFilter.ALL)));
        assertEquals(List.of(3), partitions(KafkaFeed.assignment("t", 16, DestinationFilter.parse("3"))));
        assertEquals(List.of(0, 1, 2), partitions(KafkaFeed.assignment("t", 16, DestinationFilter.parse("0-2,16-17"))));
        assertEquals(List.of(1, 3, 7), partitions(KafkaFeed.assignment("t", 16, DestinationFilter.parse("3,7,17"))));
        assertEquals(16, KafkaFeed.assignment("t", 16, DestinationFilter.parse("0-71")).size());
        assertEquals(List.of(0), partitions(KafkaFeed.assignment("t", 1, DestinationFilter.parse("5"))), "one partition");
        assertEquals("t", KafkaFeed.assignment("t", 4, DestinationFilter.parse("2")).get(0).topic());
    }

    private static List<Integer> partitions(List<org.apache.kafka.common.TopicPartition> tps) {
        return tps.stream().map(org.apache.kafka.common.TopicPartition::partition).toList();
    }

    @Test
    void sizesWithRepetition() {
        assertArrayEquals(new int[]{25, 100, 25, 100, 25, 100}, SearchNode.parseSizes("25,100*3"));
        assertArrayEquals(new int[]{10, 50}, SearchNode.parseSizes("10, 50"));
    }

    @Test
    void syntheticShardHoldsTheSameHotelsAsTheFullCatalog() {
        DatasetSpec spec = DatasetSpec.benchmark(3, 5, 2, 4);
        Catalog full = SyntheticCatalog.generate(spec);
        Catalog shard = DestinationFilter.parse("1,3").synthetic(spec);
        assertEquals(9, shard.size());
        assertEquals(0, shard.hotelsIn(0));
        assertEquals(5, shard.hotelsIn(1));
        assertEquals(0, shard.hotelsIn(2));
        assertEquals(4, shard.hotelsIn(3));
        for (int id = 0; id < spec.totalHotels(); id++) {
            int d = full.hotel(full.indexOf(id)).destinationId();
            int i = shard.indexOf(id);
            if (d == 1 || d == 3) {
                assertTrue(i >= 0, "hotel " + id);
                assertArrayEquals(SnapshotCodec.encode(full.hotel(full.indexOf(id)), 0), SnapshotCodec.encode(shard.hotel(i), 0),
                        "hotel " + id + " identical to the full catalog's");
            } else {
                assertEquals(-1, i, "hotel " + id + " is not in the shard");
            }
        }
        Catalog all = DestinationFilter.ALL.synthetic(spec);
        assertEquals(full.size(), all.size());
        for (int i = 0; i < full.size(); i++) {
            assertArrayEquals(SnapshotCodec.encode(full.hotel(i), 0), SnapshotCodec.encode(all.hotel(i), 0));
        }
    }

    @Test
    void feedKeepsOnlyItsDestinations() {
        DatasetSpec spec = DatasetSpec.benchmark(3, 4);
        SearchNode node = SearchNode.fed(spec, DestinationFilter.parse("1"));
        CatalogFeed feed = node.feed;
        HotelSnapshot foreign = SyntheticCatalog.hotel(spec, 0, 0);
        // inventory before its snapshot: parked, then discarded with the filtered snapshot
        feed.inventory(SnapshotCodec.encodeInventory(foreign, 4), 3, 0);
        assertEquals(1, feed.parkedCount());
        for (int id = 0; id < 7; id++) {
            feed.snapshot(SnapshotCodec.encode(SyntheticCatalog.hotel(spec, id, id < 3 ? 0 : 1), 3), null, 0);
        }
        assertEquals(0, feed.parkedCount(), "the parked inventory of a foreign hotel is dropped");
        feed.inventory(SnapshotCodec.encodeInventory(foreign, 5), 3, 0);
        assertEquals(0, feed.parkedCount(), "later inventories of a foreign hotel are not parked");
        assertEquals(4, feed.filtered);
        assertEquals(4, feed.flush(false));
        Catalog c = node.catalog.get();
        assertEquals(4, c.size());
        assertEquals(0, c.hotelsIn(0));
        assertEquals(4, c.hotelsIn(1));
        assertEquals(-1, c.indexOf(0));
        int[] ids = new int[4];
        for (int i = 0; i < 4; i++) {
            ids[i] = c.hotel(i).hotelId();
        }
        Arrays.sort(ids);
        assertArrayEquals(new int[]{3, 4, 5, 6}, ids);
    }
}
