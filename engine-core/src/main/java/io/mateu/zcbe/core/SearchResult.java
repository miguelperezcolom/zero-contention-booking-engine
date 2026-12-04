package io.mateu.zcbe.core;

/**
 * Cheapest option (by selling price before taxes) per available hotel, as parallel primitive
 * arrays. Mutable and reusable: owned by the caller. It remembers the {@link Catalog} the search
 * ran against, so a later valuation of an option sees exactly the same data.
 */
public final class SearchResult {

    public static final int ON_REQUEST = 1;
    public static final int REFUNDABLE = 2;

    private final int[] hotelIndex;
    private final int[] hotelId;
    private final byte[] plan;
    private final byte[] room;
    private final byte[] board;
    private final short[] line;
    private final byte[] pricedRoom;
    private final byte[] pricedBoard;
    private final long[] offers;
    private final long[] netCents;
    private final long[] sellingCents;
    private final long[] taxCents;
    private final byte[] flags;
    /** Mixed occupancies: rooms of the option (0 = identical rooms) and, per room, room sold and priced, board, line. */
    private final byte[] roomCount;
    private final byte[] roomsSold;
    private final byte[] roomsPriced;
    private final byte[] roomsBoard;
    private final short[] roomsLine;
    private int size;
    Catalog catalog;

    public SearchResult(int capacity) {
        hotelIndex = new int[capacity];
        hotelId = new int[capacity];
        plan = new byte[capacity];
        room = new byte[capacity];
        board = new byte[capacity];
        line = new short[capacity];
        pricedRoom = new byte[capacity];
        pricedBoard = new byte[capacity];
        offers = new long[capacity];
        netCents = new long[capacity];
        sellingCents = new long[capacity];
        taxCents = new long[capacity];
        flags = new byte[capacity];
        roomCount = new byte[capacity];
        roomsSold = new byte[capacity * Limits.MAX_ROOMS];
        roomsPriced = new byte[capacity * Limits.MAX_ROOMS];
        roomsBoard = new byte[capacity * Limits.MAX_ROOMS];
        roomsLine = new short[capacity * Limits.MAX_ROOMS];
    }

    void clear(Catalog catalog) {
        this.catalog = catalog;
        this.size = 0;
    }

    void add(int hotelIndex, int hotelId, int plan, int room, int board, int pricedRoom, int pricedBoard, int line,
             long offers,
             long netCents, long sellingCents, long taxCents, int flags) {
        int i = size;
        if (i == this.hotelIndex.length) {
            throw new IllegalStateException("SearchResult capacity exceeded: size it with Catalog.maxHotelsPerDestination()");
        }
        this.hotelIndex[i] = hotelIndex;
        this.hotelId[i] = hotelId;
        this.plan[i] = (byte) plan;
        this.room[i] = (byte) room;
        this.board[i] = (byte) board;
        this.roomCount[i] = 0;
        this.line[i] = (short) line;
        this.pricedRoom[i] = (byte) pricedRoom;
        this.pricedBoard[i] = (byte) pricedBoard;
        this.offers[i] = offers;
        this.netCents[i] = netCents;
        this.sellingCents[i] = sellingCents;
        this.taxCents[i] = taxCents;
        this.flags[i] = (byte) flags;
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

    public int plan(int i) {
        return plan[i];
    }

    public int room(int i) {
        return room[i];
    }

    public int board(int i) {
        return board[i];
    }

    /** Records the per-room assignment of the option just added (mixed occupancies). */
    void setRooms(int count, int[] sold, int[] priced, int[] board, int[] line) {
        int i = size - 1;
        roomCount[i] = (byte) count;
        for (int k = 0; k < count; k++) {
            roomsSold[i * Limits.MAX_ROOMS + k] = (byte) sold[k];
            roomsPriced[i * Limits.MAX_ROOMS + k] = (byte) priced[k];
            roomsBoard[i * Limits.MAX_ROOMS + k] = (byte) board[k];
            roomsLine[i * Limits.MAX_ROOMS + k] = (short) line[k];
        }
    }

    /** Rooms with their own assignment (mixed occupancies), 0 when every room is the same. */
    public int mixedRooms(int i) {
        return roomCount[i];
    }

    /** Room type sold for room {@code k} of the request (mixed occupancies). */
    public int room(int i, int k) {
        return roomCount[i] == 0 ? room(i) : roomsSold[i * Limits.MAX_ROOMS + k];
    }

    /** Room type room {@code k} is priced as. */
    public int pricedRoom(int i, int k) {
        return roomCount[i] == 0 ? pricedRoom(i) : roomsPriced[i * Limits.MAX_ROOMS + k];
    }

    /** Board sold for room {@code k} (differs from {@link #board(int)} only with a board upgrade of that room). */
    public int board(int i, int k) {
        return roomCount[i] == 0 ? board(i) : roomsBoard[i * Limits.MAX_ROOMS + k];
    }

    /** Inventory line room {@code k} sells from. */
    public int line(int i, int k) {
        return roomCount[i] == 0 ? line(i) : roomsLine[i * Limits.MAX_ROOMS + k];
    }

    /** Room the option is priced as: {@link #room} unless a room upgrade applies. */
    public int pricedRoom(int i) {
        return pricedRoom[i];
    }

    /** Board the option is priced as: {@link #board} unless a board upgrade applies. */
    public int pricedBoard(int i) {
        return pricedBoard[i];
    }

    /** Inventory line the option sells from (the room's house line when the plan uses no pool). */
    public int line(int i) {
        return line[i];
    }

    /** Applied offers: bit {@code o} = offer index {@code o} of the hotel (0 = none). */
    public long offers(int i) {
        return offers[i];
    }

    /** Cost of the stay for all rooms: accommodation after offers plus packages. */
    public long netCents(int i) {
        return netCents[i];
    }

    /** Price to the customer before taxes (net + markup for net plans; retail for commissionable plans). */
    public long sellingCents(int i) {
        return sellingCents[i];
    }

    /** Tourist tax for all rooms, on top of the selling price. */
    public long taxCents(int i) {
        return taxCents[i];
    }

    public long totalCents(int i) {
        return sellingCents[i] + taxCents[i];
    }

    public boolean onRequest(int i) {
        return (flags[i] & ON_REQUEST) != 0;
    }

    public boolean refundable(int i) {
        return (flags[i] & REFUNDABLE) != 0;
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
