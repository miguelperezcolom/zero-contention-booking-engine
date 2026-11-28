package io.mateu.zcbe.core;

import java.util.Arrays;
import java.util.List;

/**
 * Immutable set of hotel snapshots, split in one chunk per destination. A search reads one
 * {@code Catalog} (one volatile read through {@link CatalogRef}), picks the chunk of its destination
 * and then only walks that chunk's arrays.
 *
 * <p><b>Hotel index.</b> Every hotel has a dense, stable catalog index {@code 0..size()-1} (the
 * order the hotels were given in, new hotels appended at the end). It is what {@link SearchResult}
 * stores and what {@link #hotel(int)}, {@link #version(int)} and {@link #indexOf(int)} speak; callers
 * may keep arrays indexed by it. Internally index {@code i} lives at
 * {@code chunks[chunkOf[i]].hotels[slotOf[i]]}; inside a chunk, slots follow ascending catalog index,
 * so a destination's hotels are searched in catalog order.
 *
 * <p><b>Updates.</b> Each hotel carries a version (the write side's event sequence) so that updates
 * arriving out of order can be discarded. Replacing a hotel in its destination ({@link #withHotel})
 * copies only that destination's chunk (references and versions) and the small top-level array of
 * chunk references; every other chunk, every snapshot and the index maps are shared. Adding a hotel
 * or moving it to another destination rebuilds the catalog (O(hotels)): rare events.
 */
public final class Catalog {

    /** The hotels of one destination. Immutable; replaced as a whole on update. */
    static final class Chunk {

        static final Chunk EMPTY = new Chunk(new HotelSnapshot[0], new long[0], new int[0]);

        final HotelSnapshot[] hotels;
        final long[] versions;
        /** Catalog index of each slot, ascending. */
        final int[] indexes;

        Chunk(HotelSnapshot[] hotels, long[] versions, int[] indexes) {
            this.hotels = hotels;
            this.versions = versions;
            this.indexes = indexes;
        }
    }

    /** One chunk per destination id ({@link Chunk#EMPTY} for ids without hotels). */
    final Chunk[] chunks;
    private final int[] chunkOf;         // catalog index -> destination id
    private final int[] slotOf;          // catalog index -> slot in its chunk
    private final int[] sortedIds;       // hotel ids ascending
    private final int[] sortedIndexes;   // their catalog index
    private final int maxPerDestination;

    public Catalog(List<HotelSnapshot> hotels) {
        this(hotels.toArray(new HotelSnapshot[0]));
    }

    public Catalog(HotelSnapshot... hotels) {
        this(hotels.clone(), new long[hotels.length]);
    }

    /** Full build from hotels and versions by catalog index (arrays owned by the new catalog). */
    private Catalog(HotelSnapshot[] hotels, long[] versions) {
        int n = hotels.length;
        int maxDestination = -1;
        for (HotelSnapshot h : hotels) {
            maxDestination = Math.max(maxDestination, h.destinationId);
        }
        int[] counts = new int[maxDestination + 1];
        for (HotelSnapshot h : hotels) {
            counts[h.destinationId]++;
        }
        HotelSnapshot[][] hs = new HotelSnapshot[maxDestination + 1][];
        long[][] vs = new long[maxDestination + 1][];
        int[][] is = new int[maxDestination + 1][];
        int max = 0;
        for (int d = 0; d <= maxDestination; d++) {
            hs[d] = new HotelSnapshot[counts[d]];
            vs[d] = new long[counts[d]];
            is[d] = new int[counts[d]];
            max = Math.max(max, counts[d]);
            counts[d] = 0;
        }
        chunkOf = new int[n];
        slotOf = new int[n];
        for (int i = 0; i < n; i++) {
            int d = hotels[i].destinationId;
            int s = counts[d]++;
            hs[d][s] = hotels[i];
            vs[d][s] = versions[i];
            is[d][s] = i;
            chunkOf[i] = d;
            slotOf[i] = s;
        }
        chunks = new Chunk[maxDestination + 1];
        for (int d = 0; d <= maxDestination; d++) {
            chunks[d] = hs[d].length == 0 ? Chunk.EMPTY : new Chunk(hs[d], vs[d], is[d]);
        }
        maxPerDestination = max;

        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            order[i] = i;
        }
        Arrays.sort(order, (a, b) -> Integer.compare(hotels[a].hotelId, hotels[b].hotelId));
        sortedIds = new int[n];
        sortedIndexes = new int[n];
        for (int i = 0; i < n; i++) {
            sortedIds[i] = hotels[order[i]].hotelId;
            sortedIndexes[i] = order[i];
        }
    }

    /** Same hotels in the same places, with other chunk references: shares every index map. */
    private Catalog(Catalog base, Chunk[] chunks) {
        this.chunks = chunks;
        this.chunkOf = base.chunkOf;
        this.slotOf = base.slotOf;
        this.sortedIds = base.sortedIds;
        this.sortedIndexes = base.sortedIndexes;
        this.maxPerDestination = base.maxPerDestination;
    }

    /**
     * Catalog with {@code snapshot} replacing (or adding) its hotel at {@code version}. If the
     * catalog already holds a newer or equal version of the hotel, returns {@code this}: late or
     * duplicated events are harmless. A replacement within the same destination copies only that
     * destination's chunk and the top-level chunk array; adding a hotel or moving it to another
     * destination rebuilds the catalog and keeps every catalog index.
     */
    public Catalog withHotel(HotelSnapshot snapshot, long version) {
        int i = indexOf(snapshot.hotelId);
        if (i < 0) {
            int n = size();
            HotelSnapshot[] hs = new HotelSnapshot[n + 1];
            long[] vs = new long[n + 1];
            flatten(hs, vs);
            hs[n] = snapshot;
            vs[n] = version;
            return new Catalog(hs, vs);
        }
        int d = chunkOf[i];
        int s = slotOf[i];
        Chunk chunk = chunks[d];
        if (chunk.versions[s] >= version) {
            return this;
        }
        if (snapshot.destinationId != d) {
            HotelSnapshot[] hs = new HotelSnapshot[size()];
            long[] vs = new long[hs.length];
            flatten(hs, vs);
            hs[i] = snapshot;
            vs[i] = version;
            return new Catalog(hs, vs);
        }
        HotelSnapshot[] hs = chunk.hotels.clone();
        long[] vs = chunk.versions.clone();
        hs[s] = snapshot;
        vs[s] = version;
        Chunk[] top = chunks.clone();
        top[d] = new Chunk(hs, vs, chunk.indexes);
        return new Catalog(this, top);
    }

    private void flatten(HotelSnapshot[] hs, long[] vs) {
        for (Chunk c : chunks) {
            for (int k = 0; k < c.indexes.length; k++) {
                hs[c.indexes[k]] = c.hotels[k];
                vs[c.indexes[k]] = c.versions[k];
            }
        }
    }

    /**
     * Batch form of {@link #withHotel}: applies {@code snapshots[k]} at {@code versions[k]} (each
     * one only if newer than what the catalog, or an earlier entry of the batch, holds) with a
     * single copy of the reference arrays. A feed applies one batch per poll, so a burst of events
     * costs one swap and one array copy instead of one per event (and a bootstrap of n hotels is
     * O(n log n), not O(n²)). Replacements copy only the touched destinations' chunks; a batch with
     * a new hotel or a move between destinations rebuilds once. Returns {@code this} if nothing is newer.
     */
    public Catalog withHotels(HotelSnapshot[] snapshots, long[] versions) {
        if (snapshots.length != versions.length) {
            throw new IllegalArgumentException("snapshots and versions differ in length");
        }
        for (HotelSnapshot s : snapshots) {
            int i = indexOf(s.hotelId);
            if (i < 0 || chunkOf[i] != s.destinationId) {
                return rebuiltWith(snapshots, versions);     // a new hotel or a move: rare
            }
        }
        // the usual batch: replacements in place, each touched destination copied once
        Chunk[] top = null;
        boolean[] copied = null;
        for (int k = 0; k < snapshots.length; k++) {
            int i = indexOf(snapshots[k].hotelId);
            int d = chunkOf[i];
            int slot = slotOf[i];
            Chunk c = top == null ? chunks[d] : top[d];
            if (c.versions[slot] >= versions[k]) {
                continue;                                     // stale or duplicate
            }
            if (top == null) {
                top = chunks.clone();
                copied = new boolean[chunks.length];
            }
            if (!copied[d]) {
                c = new Chunk(c.hotels.clone(), c.versions.clone(), c.indexes);
                top[d] = c;
                copied[d] = true;
            }
            c.hotels[slot] = snapshots[k];
            c.versions[slot] = versions[k];
        }
        return top == null ? this : new Catalog(this, top);
    }

    /** Batch with additions or moves between destinations: one full rebuild for the whole batch. */
    private Catalog rebuiltWith(HotelSnapshot[] snapshots, long[] versions) {
        int n = size();
        HotelSnapshot[] hs = new HotelSnapshot[n + snapshots.length];
        long[] vs = new long[n + snapshots.length];
        flatten(hs, vs);
        java.util.HashMap<Integer, Integer> added = null;
        int size = n;
        boolean changed = false;
        for (int k = 0; k < snapshots.length; k++) {
            HotelSnapshot s = snapshots[k];
            int i = indexOf(s.hotelId);
            if (i < 0 && added != null) {
                Integer a = added.get(s.hotelId);
                i = a == null ? -1 : a;
            }
            if (i < 0) {
                if (added == null) {
                    added = new java.util.HashMap<>();
                }
                added.put(s.hotelId, size);
                hs[size] = s;
                vs[size] = versions[k];
                size++;
                changed = true;
            } else if (vs[i] < versions[k]) {
                hs[i] = s;
                vs[i] = versions[k];
                changed = true;
            }
        }
        if (!changed) {
            return this;
        }
        return new Catalog(Arrays.copyOf(hs, size), Arrays.copyOf(vs, size));
    }

    /**
     * Catalog without the given hotels (ids it does not hold are ignored); {@code this} if it holds
     * none of them. Rebuilds the catalog (O(hotels)): used when a hotel leaves the destinations a
     * node holds, a rare event. The remaining hotels keep their relative order, so catalog indexes
     * after a removed hotel shift down by one: arrays indexed by the old catalog must be rebuilt.
     */
    public Catalog without(int... hotelIds) {
        boolean[] drop = null;
        for (int id : hotelIds) {
            int i = indexOf(id);
            if (i >= 0) {
                if (drop == null) {
                    drop = new boolean[size()];
                }
                drop[i] = true;
            }
        }
        if (drop == null) {
            return this;
        }
        int n = size();
        HotelSnapshot[] hs = new HotelSnapshot[n];
        long[] vs = new long[n];
        flatten(hs, vs);
        int k = 0;
        for (int i = 0; i < n; i++) {
            if (!drop[i]) {
                hs[k] = hs[i];
                vs[k] = vs[i];
                k++;
            }
        }
        return new Catalog(Arrays.copyOf(hs, k), Arrays.copyOf(vs, k));
    }

    /** Catalog index of a hotel id, or -1. Binary search, no allocation. */
    public int indexOf(int hotelId) {
        int i = Arrays.binarySearch(sortedIds, hotelId);
        return i < 0 ? -1 : sortedIndexes[i];
    }

    public long version(int index) {
        return chunks[chunkOf[index]].versions[slotOf[index]];
    }

    public int size() {
        return chunkOf.length;
    }

    public HotelSnapshot hotel(int index) {
        return chunks[chunkOf[index]].hotels[slotOf[index]];
    }

    /** Number of hotels in a destination (0 if unknown): the result capacity a caller needs. */
    public int hotelsIn(int destinationId) {
        return chunk(destinationId).hotels.length;
    }

    /** Largest destination: a {@link SearchResult} of this capacity fits any search. */
    public int maxHotelsPerDestination() {
        return maxPerDestination;
    }

    /** The chunk of a destination ({@link Chunk#EMPTY} if unknown). */
    Chunk chunk(int destinationId) {
        return destinationId >= 0 && destinationId < chunks.length ? chunks[destinationId] : Chunk.EMPTY;
    }
}
