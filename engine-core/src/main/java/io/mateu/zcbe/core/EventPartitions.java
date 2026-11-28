package io.mateu.zcbe.core;

import java.util.BitSet;

/**
 * Where a hotel's events live in the partitioned event topics ({@code zcbe.snapshots},
 * {@code zcbe.inventory}): the record key is the hotel id (compaction keeps the latest state per
 * hotel), the partition is chosen by the producer from the hotel's DESTINATION:
 * <pre>
 *   partition = destinationId mod partitions        (destination ids are &gt;= 0)
 * </pre>
 * Stable (no hashing, no dependency on the Kafka client's partitioner), so a shard serving a set of
 * destinations reads exactly the partitions {@code {d mod P}} and nothing else; several destinations
 * may share a partition, so a node still filters by destination. Writers and readers must agree on
 * {@code P}: both take it from the topic's metadata, not from configuration.
 */
public final class EventPartitions {

    /** Partition count of new topics when nothing else is configured. */
    public static final int DEFAULT_PARTITIONS = 16;

    private EventPartitions() {
    }

    /** Partition of a destination's events among {@code partitions}. */
    public static int of(long destinationId, int partitions) {
        if (partitions <= 0) {
            throw new IllegalArgumentException("partitions must be positive: " + partitions);
        }
        return (int) Math.floorMod(destinationId, (long) partitions);
    }

    /** Partitions holding the events of {@code destinations} (set bits = destination ids). */
    public static BitSet of(BitSet destinations, int partitions) {
        BitSet out = new BitSet(partitions);
        for (int d = destinations.nextSetBit(0); d >= 0 && out.cardinality() < partitions; d = destinations.nextSetBit(d + 1)) {
            out.set(of(d, partitions));
        }
        return out;
    }
}
