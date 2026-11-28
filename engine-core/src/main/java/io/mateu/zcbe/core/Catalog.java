package io.mateu.zcbe.core;

import java.util.List;

/**
 * Immutable set of hotel snapshots plus the destination index. A search reads one {@code Catalog}
 * (one volatile read through {@link CatalogRef}) and then only walks arrays.
 *
 * <p>The hotel index is the position in the catalog; destinations map to arrays of hotel indexes.
 */
public final class Catalog {

    private static final int[] NONE = new int[0];

    final HotelSnapshot[] hotels;
    final int[][] byDestination;

    public Catalog(List<HotelSnapshot> hotels) {
        this(hotels.toArray(new HotelSnapshot[0]));
    }

    public Catalog(HotelSnapshot... hotels) {
        this.hotels = hotels.clone();
        int maxDestination = -1;
        for (HotelSnapshot h : this.hotels) {
            maxDestination = Math.max(maxDestination, h.destinationId);
        }
        int[] counts = new int[maxDestination + 1];
        for (HotelSnapshot h : this.hotels) {
            counts[h.destinationId]++;
        }
        this.byDestination = new int[maxDestination + 1][];
        for (int d = 0; d <= maxDestination; d++) {
            byDestination[d] = counts[d] == 0 ? NONE : new int[counts[d]];
            counts[d] = 0;
        }
        for (int i = 0; i < this.hotels.length; i++) {
            int d = this.hotels[i].destinationId;
            byDestination[d][counts[d]++] = i;
        }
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
