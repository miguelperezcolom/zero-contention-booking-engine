package io.mateu.zcbe.node;

import io.mateu.zcbe.core.Catalog;
import io.mateu.zcbe.core.CatalogRef;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.SnapshotCodec;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Applies the write side's events (binary snapshots and inventories) to the node's catalog. It is
 * transport-agnostic ({@link KafkaFeed} feeds it) and has a SINGLE WRITER: only the feed thread
 * calls it; searches keep reading the catalog with one volatile read and never wait for it.
 *
 * <p>Events are staged and applied in batches: {@link #flush} applies everything staged since the
 * previous flush with one {@link Catalog#withHotels} and one swap.
 *
 * <p>Versions: every event of a hotel carries the hotel's event sequence (assigned by the write
 * side under the hotel's row lock, so per hotel it follows commit order). A snapshot replaces the
 * hotel if newer. An inventory carries, besides its own version, the version of the snapshot it was
 * computed on (its <em>base</em>): snapshots and inventories travel on different topics, so an
 * inventory may arrive before the snapshot it belongs to. Such an inventory is parked until that
 * snapshot arrives; one based on an older snapshot is obsolete (the newer snapshot already
 * contains its inventory) and is dropped.
 *
 * <p>Shards: with a {@link DestinationFilter} the feed keeps only the hotels of those
 * destinations. A snapshot of another destination is dropped and its hotel id remembered, so its
 * inventories are dropped too instead of being parked forever (an inventory that arrives before
 * the hotel's first snapshot is parked as usual and discarded when that snapshot is filtered).
 * A hotel this shard holds whose newer snapshot names a foreign destination is removed from the
 * catalog ({@link Catalog#without}).
 *
 * <p>Tombstones: the topics are partitioned by destination ({@link io.mateu.zcbe.core.EventPartitions}),
 * so when a hotel moves to another destination the write side writes a tombstone (null value, the
 * hotel id as key, version = an event sequence between the hotel's last event and its first event in
 * the new destination) to the old partition, and compaction eventually deletes the hotel's old records
 * there. A shard that reads only the old partition would otherwise keep the hotel, in a destination
 * it serves. {@link #tombstone} removes the hotel if what the node holds is OLDER than the tombstone;
 * if the hotel's snapshot from its new partition already arrived (newer), the tombstone is ignored.
 * Partitions are not ordered among themselves, so both orders happen; with the tombstone first the
 * hotel disappears until its new snapshot arrives (same poll, usually). Events older than a tombstone
 * that arrive after it (e.g. an inventory on the other topic) are stale.
 */
final class CatalogFeed {

    /** What a node does with a batch just before it becomes visible (e.g. refresh names). */
    interface Listener {
        void beforeSwap(Catalog next, Map<Integer, StaticInfo.Labels> labels);
    }

    final CatalogRef ref;
    final Visibility visibility = new Visibility();
    private final Listener listener;
    private final DestinationFilter destinations;
    /** Hotels seen in snapshots of destinations this shard does not serve. */
    private final java.util.Set<Integer> foreign = new java.util.HashSet<>();
    private final Map<Integer, Long> snapshotVersions = new HashMap<>();
    private final Map<Integer, Parked> parked = new HashMap<>();
    private final Map<Integer, StaticInfo.Labels> labels = new HashMap<>();
    /** Version of the latest tombstone per hotel: older events of the hotel are stale. */
    private final Map<Integer, Long> tombstoned = new HashMap<>();
    /** Hotels to remove from the catalog at the next flush. */
    private final java.util.Set<Integer> removed = new java.util.LinkedHashSet<>();
    private final LinkedHashMap<Integer, Staged> staged = new LinkedHashMap<>();

    long snapshotsApplied;
    long inventoriesApplied;
    long stale;
    long rejected;
    /** Events dropped because their hotel belongs to a destination this shard does not serve. */
    long filtered;
    /** Tombstones read (whether they removed a hotel or not). */
    long tombstones;
    /** Hotels removed from the catalog (moved out by a tombstone or to a foreign destination). */
    long removedCount;

    CatalogFeed(CatalogRef ref, Listener listener) {
        this(ref, listener, DestinationFilter.ALL);
    }

    CatalogFeed(CatalogRef ref, Listener listener, DestinationFilter destinations) {
        this.ref = ref;
        this.listener = listener;
        this.destinations = destinations;
    }

    // ------------------------------------------------------------------ events

    /** A ZCBS snapshot. {@code createdUs}: when the write side produced it (epoch µs), or 0. */
    void snapshot(byte[] bytes, StaticInfo.Labels hotelLabels, long createdUs) {
        SnapshotCodec.Decoded d;
        try {
            d = SnapshotCodec.decode(bytes);
        } catch (RuntimeException e) {
            rejected++;
            return;
        }
        int id = d.snapshot.hotelId();
        Long gone = tombstoned.get(id);
        if (gone != null && gone >= d.hotelVersion) {
            stale++;
            return;
        }
        Staged cur = current(id);
        if (cur != null && cur.version >= d.hotelVersion) {
            stale++;
            return;
        }
        if (!destinations.contains(d.snapshot.destinationId())) {
            filtered++;
            foreign.add(id);
            parked.remove(id);
            if (cur != null) {
                remove(id);                             // moved out of the destinations served here
            }
            return;
        }
        foreign.remove(id);
        tombstoned.remove(id);
        removed.remove(id);
        staged.put(id, new Staged(d.snapshot, d.hotelVersion, d.hotelVersion, createdUs));
        snapshotsApplied++;
        if (hotelLabels != null) {
            labels.put(id, hotelLabels);
        }
        Parked p = parked.remove(id);
        if (p != null) {
            if (p.base == d.hotelVersion) {
                inventory(p.inventory, p.base, p.createdUs);
            } else if (p.base > d.hotelVersion) {
                parked.put(id, p);
            } else {
                stale++;
            }
        }
    }

    /** A ZCBI inventory computed on the snapshot of version {@code base}. */
    void inventory(byte[] bytes, long base, long createdUs) {
        SnapshotCodec.Inventory inv;
        try {
            inv = SnapshotCodec.decodeInventory(bytes);
        } catch (RuntimeException e) {
            rejected++;
            return;
        }
        inventory(inv, base, createdUs);
    }

    private void inventory(SnapshotCodec.Inventory inv, long base, long createdUs) {
        int id = inv.hotelId;
        if (foreign.contains(id)) {
            filtered++;
            return;
        }
        Long gone = tombstoned.get(id);
        if (gone != null && gone >= inv.hotelVersion) {
            stale++;
            return;
        }
        Staged cur = current(id);
        if (cur == null || cur.snapshotVersion < base) {
            Parked p = parked.get(id);
            if (p == null || p.inventory.hotelVersion < inv.hotelVersion) {
                parked.put(id, new Parked(inv, base, createdUs));
            }
            return;
        }
        if (cur.snapshotVersion > base || cur.version >= inv.hotelVersion) {
            stale++;
            return;
        }
        HotelSnapshot next;
        try {
            next = cur.snapshot.withInventory(inv);
        } catch (IllegalArgumentException e) {
            rejected++;
            return;
        }
        staged.put(id, new Staged(next, inv.hotelVersion, cur.snapshotVersion, createdUs));
        inventoriesApplied++;
    }

    /**
     * A tombstone of {@code hotelId} at {@code version} (the hotel left this partition): removes the
     * hotel if the node holds an older state of it; ignored if it holds a newer one (the hotel's
     * events from its new partition got here first) or does not hold it.
     */
    void tombstone(int hotelId, long version) {
        tombstones++;
        tombstoned.merge(hotelId, version, Math::max);
        Staged cur = current(hotelId);
        if (cur == null) {
            return;
        }
        if (cur.version >= version) {
            stale++;
            return;
        }
        remove(hotelId);
    }

    private void remove(int hotelId) {
        staged.remove(hotelId);
        labels.remove(hotelId);
        if (ref.get().indexOf(hotelId) >= 0) {
            removed.add(hotelId);
        }
    }

    /**
     * Makes the staged events visible: one catalog copy, one swap.
     *
     * @param live record visibility latencies (false while bootstrapping: old events)
     * @return hotels changed
     */
    int flush(boolean live) {
        if (staged.isEmpty() && removed.isEmpty()) {
            return 0;
        }
        HotelSnapshot[] hs = new HotelSnapshot[staged.size()];
        long[] vs = new long[hs.length];
        int k = 0;
        for (Staged s : staged.values()) {
            hs[k] = s.snapshot;
            vs[k] = s.version;
            k++;
        }
        Catalog next = hs.length == 0 ? ref.get() : ref.get().withHotels(hs, vs);
        if (!removed.isEmpty()) {
            int[] ids = removed.stream().mapToInt(Integer::intValue).toArray();
            next = next.without(ids);
            for (int id : ids) {
                snapshotVersions.remove(id);
            }
            removedCount += ids.length;
        }
        if (listener != null) {
            listener.beforeSwap(next, labels);
        }
        ref.swap(next);
        long nowUs = Visibility.nowMicros();
        for (Map.Entry<Integer, Staged> e : staged.entrySet()) {
            snapshotVersions.put(e.getKey(), e.getValue().snapshotVersion);
            if (live && e.getValue().createdUs > 0) {
                visibility.record(e.getKey(), e.getValue().version, nowUs - e.getValue().createdUs);
            }
        }
        int n = staged.size() + removed.size();
        staged.clear();
        removed.clear();
        return n;
    }

    int parkedCount() {
        return parked.size();
    }

    /** Latest state of a hotel: staged in this batch, or in the catalog; null if unknown. */
    private Staged current(int hotelId) {
        if (removed.contains(hotelId)) {
            return null;
        }
        Staged s = staged.get(hotelId);
        if (s != null) {
            return s;
        }
        Catalog cat = ref.get();
        int i = cat.indexOf(hotelId);
        if (i < 0) {
            return null;
        }
        Long sv = snapshotVersions.get(hotelId);
        return new Staged(cat.hotel(i), cat.version(i), sv == null ? cat.version(i) : sv, 0);
    }

    private static final class Staged {
        final HotelSnapshot snapshot;
        final long version;
        final long snapshotVersion;
        final long createdUs;

        Staged(HotelSnapshot snapshot, long version, long snapshotVersion, long createdUs) {
            this.snapshot = snapshot;
            this.version = version;
            this.snapshotVersion = snapshotVersion;
            this.createdUs = createdUs;
        }
    }

    private static final class Parked {
        final SnapshotCodec.Inventory inventory;
        final long base;
        final long createdUs;

        Parked(SnapshotCodec.Inventory inventory, long base, long createdUs) {
            this.inventory = inventory;
            this.base = base;
            this.createdUs = createdUs;
        }
    }
}
