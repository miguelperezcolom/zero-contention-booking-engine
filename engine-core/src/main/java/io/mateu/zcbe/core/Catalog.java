package io.mateu.zcbe.core;

import java.util.Arrays;
import java.util.List;

/**
 * Immutable set of hotel snapshots plus the destination index. A search reads one {@code Catalog}
 * (one volatile read through {@link CatalogRef}) and then only walks arrays.
 *
 * <p>The hotel index is the position in the catalog; destinations map to arrays of hotel indexes.
 * Each hotel carries a version (the write side's event sequence) so that updates arriving out of
 * order can be discarded. Replacing a hotel ({@link #withHotel}) copies only the array of
 * references and shares every snapshot and the destination index.
 */
public final class Catalog {

    private static final int[] NONE = new int[0];

    final HotelSnapshot[] hotels;
    final long[] versions;
    final int[][] byDestination;
    private final int[] sortedIds;       // hotel ids ascending
    private final int[] sortedIndexes;   // their catalog index

    public Catalog(List<HotelSnapshot> hotels) {
        this(hotels.toArray(new HotelSnapshot[0]));
    }

    public Catalog(HotelSnapshot... hotels) {
        this(hotels.clone(), new long[hotels.length]);
    }

    private Catalog(HotelSnapshot[] hotels, long[] versions) {
        this.hotels = hotels;
        this.versions = versions;
        this.byDestination = destinationIndex(hotels);
        Integer[] order = new Integer[hotels.length];
        for (int i = 0; i < order.length; i++) {
            order[i] = i;
        }
        Arrays.sort(order, (a, b) -> Integer.compare(hotels[a].hotelId, hotels[b].hotelId));
        sortedIds = new int[hotels.length];
        sortedIndexes = new int[hotels.length];
        for (int i = 0; i < order.length; i++) {
            sortedIds[i] = hotels[order[i]].hotelId;
            sortedIndexes[i] = order[i];
        }
    }

    private Catalog(Catalog base, HotelSnapshot[] hotels, long[] versions) {
        this.hotels = hotels;
        this.versions = versions;
        this.byDestination = base.byDestination;
        this.sortedIds = base.sortedIds;
        this.sortedIndexes = base.sortedIndexes;
    }

    private static int[][] destinationIndex(HotelSnapshot[] hotels) {
        int maxDestination = -1;
        for (HotelSnapshot h : hotels) {
            maxDestination = Math.max(maxDestination, h.destinationId);
        }
        int[] counts = new int[maxDestination + 1];
        for (HotelSnapshot h : hotels) {
            counts[h.destinationId]++;
        }
        int[][] index = new int[maxDestination + 1][];
        for (int d = 0; d <= maxDestination; d++) {
            index[d] = counts[d] == 0 ? NONE : new int[counts[d]];
            counts[d] = 0;
        }
        for (int i = 0; i < hotels.length; i++) {
            int d = hotels[i].destinationId;
            index[d][counts[d]++] = i;
        }
        return index;
    }

    /**
     * Catalog with {@code snapshot} replacing (or adding) its hotel at {@code version}. If the
     * catalog already holds a newer or equal version of the hotel, returns {@code this}: late or
     * duplicated events are harmless. A replacement shares everything but the reference arrays.
     */
    public Catalog withHotel(HotelSnapshot snapshot, long version) {
        int i = indexOf(snapshot.hotelId);
        if (i < 0) {
            HotelSnapshot[] hs = Arrays.copyOf(hotels, hotels.length + 1);
            long[] vs = Arrays.copyOf(versions, versions.length + 1);
            hs[hotels.length] = snapshot;
            vs[hotels.length] = version;
            return new Catalog(hs, vs);
        }
        if (versions[i] >= version) {
            return this;
        }
        HotelSnapshot[] hs = hotels.clone();
        long[] vs = versions.clone();
        hs[i] = snapshot;
        vs[i] = version;
        return hotels[i].destinationId == snapshot.destinationId ? new Catalog(this, hs, vs) : new Catalog(hs, vs);
    }

    /** Catalog index of a hotel id, or -1. Binary search, no allocation. */
    public int indexOf(int hotelId) {
        int i = Arrays.binarySearch(sortedIds, hotelId);
        return i < 0 ? -1 : sortedIndexes[i];
    }

    public long version(int index) {
        return versions[index];
    }

    public int size() {
        return hotels.length;
    }

    public HotelSnapshot hotel(int index) {
        return hotels[index];
    }

    /** Number of hotels in a destination (0 if unknown): the result capacity a caller needs. */
    public int hotelsIn(int destinationId) {
        return hotelsOf(destinationId).length;
    }

    /** Largest destination: a {@link SearchResult} of this capacity fits any search. */
    public int maxHotelsPerDestination() {
        int max = 0;
        for (int[] d : byDestination) {
            max = Math.max(max, d.length);
        }
        return max;
    }

    int[] hotelsOf(int destinationId) {
        return destinationId >= 0 && destinationId < byDestination.length ? byDestination[destinationId] : NONE;
    }
}
