package io.mateu.zcbe.core;

/**
 * Cheapest option per hotel, as parallel primitive arrays. Mutable and reusable: owned by the
 * caller. It remembers the {@link Catalog} the search ran against, so a later valuation of an
 * option sees exactly the same data.
 */
public final class SearchResult {

    private final int[] hotelIndex;
    private final int[] hotelId;
    private final int[] room;
    private final int[] board;
    private final int[] offer;
    private final long[] totalCents;
    private int size;
    Catalog catalog;

    public SearchResult(int capacity) {
        hotelIndex = new int[capacity];
        hotelId = new int[capacity];
        room = new int[capacity];
        board = new int[capacity];
        offer = new int[capacity];
        totalCents = new long[capacity];
    }

    void clear(Catalog catalog) {
        this.catalog = catalog;
        this.size = 0;
    }

    void add(int hotelIndex, int hotelId, int room, int board, int offer, long totalCents) {
        int i = size;
        if (i == this.hotelIndex.length) {
            throw new IllegalStateException("SearchResult capacity exceeded: size it with Catalog.maxHotelsPerDestination()");
        }
        this.hotelIndex[i] = hotelIndex;
        this.hotelId[i] = hotelId;
        this.room[i] = room;
        this.board[i] = board;
        this.offer[i] = offer;
        this.totalCents[i] = totalCents;
        size = i + 1;
    }

    public int capacity() {
        return hotelIndex.length;
    }

    public int size() {
        return size;
    }

    public int hotelIndex(int i) {
        return hotelIndex[i];
    }

    public int hotelId(int i) {
        return hotelId[i];
    }

    public int room(int i) {
        return room[i];
    }

    public int board(int i) {
        return board[i];
    }

    /** Index of the applied offer in the hotel, or -1. */
    public int offer(int i) {
        return offer[i];
    }

    public long totalCents(int i) {
        return totalCents[i];
    }

    /** Position of {@code hotelId} in this result, or -1. Linear; for tests and edges. */
    public int indexOfHotelId(int hotelId) {
        for (int i = 0; i < size; i++) {
            if (this.hotelId[i] == hotelId) {
                return i;
            }
        }
        return -1;
    }
}
