package io.mateu.zcbe.core;

/**
 * A search: {@code rooms} identical rooms with the same occupancy, for a buyer (client, client
 * group, agent type, sale scope), a channel and a market (docs/design/model-v3.md §1).
 * Mutable and reusable: owned by the caller, one per thread, never shared by concurrent searches.
 *
 * <p>It also carries the per-hotel working state of the search (guest classification, eligible
 * offers, night buffers), so the engine stays stateless and allocation-free.
 */
public final class SearchRequest {

    int destinationId;
    int checkIn;
    int nights;
    int bookingDay;
    /** Booking instant in epoch minutes; {@code bookingDay} is its day. */
    int bookingMinute;
    int adults;
    final int[] childAges = new int[Limits.MAX_CHILDREN];
    int childCount;
    int roomsRequested = 1;
    /** Rooms of the whole request, for offer conditions (a room of a mixed request is priced alone). */
    int roomsInRequest = 1;
    /** Mixed occupancies (model-v3 §1): the rooms after the first, given with {@link #room}. */
    int extraRoomCount;
    final int[] extraRoomAdults = new int[Limits.MAX_ROOMS - 1];
    final int[] extraRoomChildren = new int[Limits.MAX_ROOMS - 1];
    final int[] extraRoomAges = new int[(Limits.MAX_ROOMS - 1) * Limits.MAX_CHILDREN];
    /** Per room of a mixed request: its own request and the search's scratch (allocated by {@link #room}). */
    SearchRequest[] roomRequests;
    MixedScratch mixed;
    int channel;
    int market;
    /** Buyer: client and client group ids (0 = anonymous / none), agent type and sale scope (0..63). */
    int client;
    int clientGroup;
    int agentType;
    int saleScope;
    /** Promo code (its index, 0 = none) and loyalty tier (0 = not a member, 1..63). */
    int promo;
    int loyaltyTier;
    /** Optional extras asked for: code (≥ 1) and quantity. */
    final int[] extraCodes = new int[Limits.MAX_REQUESTED_EXTRAS];
    final int[] extraQuantities = new int[Limits.MAX_REQUESTED_EXTRAS];
    int extraCount;

    // ---------------------------------------------------------------- working state (per hotel)
    int effAdults;
    int effChildren;
    int effInfants;
    int taxPayers;
    /** Bands of the (non-infant) children, oldest first: position 0 is the "first child". */
    final int[] childBands = new int[Limits.MAX_CHILDREN];
    /**
     * The same classification for prices: the hotel's, or that of a plan with its own bands
     * ({@code priceClassOf} = that plan, -1 = the hotel's).
     */
    int priceAdults;
    int priceChildren;
    int priceInfants;
    final int[] priceBands = new int[Limits.MAX_CHILDREN];
    int priceClassOf;
    final long[] weights = new long[Limits.MAX_SLOTS];
    final int[] nonZeroSlots = new int[Limits.MAX_SLOTS];
    int nonZeroCount;
    long roomOnRequest;
    /** Status of the last line chosen by {@code Rules.poolRoomLine}. */
    int lineStatus;
    /** Per pool, memo of one hotel's inventory (rooms available, on request, line per room). */
    int hotelStamp;
    final int[] poolStamp = new int[Limits.MAX_POOLS];
    final long[] poolOk = new long[Limits.MAX_POOLS];
    final long[] poolOnRequest = new long[Limits.MAX_POOLS];
    final short[] poolLine = new short[Limits.MAX_POOLS * Limits.MAX_ROOM_TYPES];
    /** The same for a plan limited to a share of its pool (not memoized: shares are per plan). */
    final short[] shareLine = new short[Limits.MAX_ROOM_TYPES];

    final int[] eligibleOffers = new int[Limits.MAX_OFFERS];
    /** Nights of the stay (bit i = night i) each eligible offer applies to: travel window and weekdays. */
    final long[] offerNights = new long[Limits.MAX_OFFERS];
    int eligibleCount;
    /** Rooms the plan of the candidate can sell (upgrades need their room available). */
    long offerRoomsOk;
    /** Room and board the best offer outcome sells (-1 = the requested ones). */
    int upgradeRoom;
    int upgradeBoard;
    long boundBp;
    long boundFixed;

    final int[] packageNights = new int[Limits.MAX_PACKAGES];
    /** Per package: times it is charged (0 = not, 1 = mandatory, n = extra asked n times), amount per night and per stay (cents). */
    final int[] packageQty = new int[Limits.MAX_PACKAGES];
    final long[] packagePerNight = new long[Limits.MAX_PACKAGES];
    final long[] packagePerStay = new long[Limits.MAX_PACKAGES];

    final int[] nightOffsets = new int[Limits.MAX_NIGHTS];
    /** Nights of the stay in each 28-day bound block, from {@code firstBlock}. */
    final int[] blockNights = new int[Limits.MAX_NIGHTS / 28 + 2];
    int firstBlock;
    int blockCount;
    final long[] nightUnits = new long[Limits.MAX_NIGHTS];
    final long[] work = new long[Limits.MAX_NIGHTS];
    final long[] bestNights = new long[Limits.MAX_NIGHTS];
    long offerMask;
    long stayDiscount;

    /**
     * @param checkInEpochDay arrival, epoch day
     * @param nights          length of stay, {@code [1, MAX_NIGHTS]}
     * @param bookingEpochDay day the booking is made ("today"): release, advance, booking windows
     * @param adults          adults per room
     */
    public SearchRequest set(int destinationId, int checkInEpochDay, int nights, int bookingEpochDay, int adults) {
        if (nights < 1 || nights > Limits.MAX_NIGHTS) {
            throw new IllegalArgumentException("nights out of range");
        }
        if (adults < 1 || adults > Limits.MAX_ADULTS) {
            throw new IllegalArgumentException("adults out of range");
        }
        this.destinationId = destinationId;
        this.checkIn = checkInEpochDay;
        this.nights = nights;
        this.bookingDay = bookingEpochDay;
        this.bookingMinute = bookingEpochDay * Limits.MINUTES_PER_DAY;
        this.adults = adults;
        this.childCount = 0;
        this.roomsRequested = 1;
        this.roomsInRequest = 1;
        this.extraRoomCount = 0;
        this.channel = 0;
        this.market = 0;
        this.client = 0;
        this.clientGroup = 0;
        this.agentType = 0;
        this.saleScope = 0;
        this.promo = 0;
        this.loyaltyTier = 0;
        this.extraCount = 0;
        return this;
    }

    /**
     * Asks for an optional extra (e.g. a cot) by its code, {@code quantity} times. Only options that
     * can provide every extra asked for are returned, with the extras priced in.
     */
    public SearchRequest extra(int code, int quantity) {
        if (code < 1 || quantity < 1 || quantity > 99) {
            throw new IllegalArgumentException("extra code must be >= 1 and quantity in 1..99");
        }
        for (int i = 0; i < extraCount; i++) {
            if (extraCodes[i] == code) {
                extraQuantities[i] = quantity;
                return this;
            }
        }
        if (extraCount == Limits.MAX_REQUESTED_EXTRAS) {
            throw new IllegalArgumentException("at most " + Limits.MAX_REQUESTED_EXTRAS + " different extras");
        }
        extraCodes[extraCount] = code;
        extraQuantities[extraCount] = quantity;
        extraCount++;
        return this;
    }

    public int extraCount() {
        return extraCount;
    }

    public int extraCode(int i) {
        return extraCodes[i];
    }

    public int extraQuantity(int i) {
        return extraQuantities[i];
    }

    /** Promo code the request carries, as its index (0 = none; unknown codes map to 0). */
    public SearchRequest promo(int code) {
        if (code < 0) {
            throw new IllegalArgumentException("promo code index must be >= 0");
        }
        this.promo = code;
        return this;
    }

    /** Loyalty tier of the buyer: 0 = not a member, 1..63. */
    public SearchRequest loyalty(int tier) {
        if (tier < 0 || tier > 63) {
            throw new IllegalArgumentException("loyalty tier must be in 0..63");
        }
        this.loyaltyTier = tier;
        return this;
    }

    public int promo() {
        return promo;
    }

    public int loyaltyTier() {
        return loyaltyTier;
    }

    /**
     * Booking instant in epoch minutes (sell windows have a time); also sets the booking day. Without
     * it the booking is made at midnight of the booking day given to {@link #set}.
     */
    public SearchRequest bookingTime(int epochMinute) {
        this.bookingMinute = epochMinute;
        this.bookingDay = Math.floorDiv(epochMinute, Limits.MINUTES_PER_DAY);
        return this;
    }

    /**
     * Who buys: client and client group ids (0 = anonymous, sees only plans open to any client),
     * agent type and sale scope (0..63).
     */
    public SearchRequest buyer(int client, int clientGroup, int agentType, int saleScope) {
        if (client < 0 || clientGroup < 0) {
            throw new IllegalArgumentException("client ids must be >= 0");
        }
        if (agentType < 0 || agentType >= Limits.MAX_AGENT_TYPES || saleScope < 0 || saleScope >= Limits.MAX_SALE_SCOPES) {
            throw new IllegalArgumentException("agent type and sale scope must be in 0..63");
        }
        this.client = client;
        this.clientGroup = clientGroup;
        this.agentType = agentType;
        this.saleScope = saleScope;
        return this;
    }

    /** Child (or infant) per room, by age. */
    public SearchRequest addChild(int age) {
        if (childCount == Limits.MAX_CHILDREN) {
            throw new IllegalArgumentException("too many children");
        }
        if (age < 0 || age > 17) {
            throw new IllegalArgumentException("child age out of range");
        }
        childAges[childCount++] = age;
        return this;
    }

    /** Number of identical rooms, each with the occupancy above. */
    public SearchRequest rooms(int n) {
        if (n < 1 || n > Limits.MAX_ROOMS) {
            throw new IllegalArgumentException("rooms out of range");
        }
        if (extraRoomCount > 0) {
            throw new IllegalArgumentException("rooms(n) is for identical rooms: do not combine it with room(...)");
        }
        this.roomsRequested = n;
        this.roomsInRequest = n;
        return this;
    }

    /**
     * Adds another room with its own occupancy (model-v3 §1): {@code adults} and the children's ages.
     * The first room is the one given to {@link #set} and {@link #addChild}. Every room of the
     * booking goes in the same rate plan and board; each gets its own room type.
     */
    public SearchRequest room(int adults, int... childAges) {
        if (roomsRequested != 1 + extraRoomCount) {
            throw new IllegalArgumentException("room(...) cannot be combined with rooms(n)");
        }
        if (roomsRequested == Limits.MAX_ROOMS) {
            throw new IllegalArgumentException("at most " + Limits.MAX_ROOMS + " rooms");
        }
        if (adults < 1 || adults > Limits.MAX_ADULTS || childAges.length > Limits.MAX_CHILDREN) {
            throw new IllegalArgumentException("room occupancy out of range");
        }
        for (int age : childAges) {
            if (age < 0 || age > 17) {
                throw new IllegalArgumentException("child age out of range");
            }
        }
        int k = extraRoomCount++;
        extraRoomAdults[k] = adults;
        extraRoomChildren[k] = childAges.length;
        System.arraycopy(childAges, 0, extraRoomAges, k * Limits.MAX_CHILDREN, childAges.length);
        roomsRequested++;
        roomsInRequest++;
        if (roomRequests == null) {                     // building the request, not searching: may allocate
            roomRequests = new SearchRequest[Limits.MAX_ROOMS];
            mixed = new MixedScratch();
        }
        for (int i = 0; i < roomsRequested; i++) {
            if (roomRequests[i] == null) {
                roomRequests[i] = new SearchRequest();
            }
        }
        return this;
    }

    /** Rooms given with {@link #room} after the first (0 for {@code rooms(n)} requests). */
    public int extraRooms() {
        return extraRoomCount;
    }

    /** Rooms of the request (identical or not). */
    public int roomCount() {
        return roomsRequested;
    }

    /** Adults of room {@code k} (0 = the first room). */
    public int roomAdults(int k) {
        return k == 0 ? adults : extraRoomAdults[k - 1];
    }

    /** Children of room {@code k}. */
    public int roomChildCount(int k) {
        return k == 0 ? childCount : extraRoomChildren[k - 1];
    }

    public int roomChildAge(int k, int i) {
        return k == 0 ? childAges[i] : extraRoomAges[(k - 1) * Limits.MAX_CHILDREN + i];
    }

    /** Whether the rooms have different occupancies (the children compared as sorted ages). */
    public boolean mixedOccupancies() {
        for (int k = 0; k < extraRoomCount; k++) {
            if (extraRoomAdults[k] != adults || extraRoomChildren[k] != childCount) {
                return true;
            }
            for (int age = 0; age <= 17; age++) {
                int a = 0;
                int b = 0;
                for (int i = 0; i < childCount; i++) {
                    a += childAges[i] == age ? 1 : 0;
                    b += extraRoomAges[k * Limits.MAX_CHILDREN + i] == age ? 1 : 0;
                }
                if (a != b) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Copies the request into one request per room (rooms of one unit; offers still see every room). */
    void prepareRooms() {
        for (int k = 0; k < roomsRequested; k++) {
            SearchRequest r = roomRequests[k];
            r.set(destinationId, checkIn, nights, bookingDay, roomAdults(k));
            for (int i = 0, n = roomChildCount(k); i < n; i++) {
                r.childAges[r.childCount++] = roomChildAge(k, i);
            }
            r.bookingMinute = bookingMinute;
            r.channel = channel;
            r.market = market;
            r.client = client;
            r.clientGroup = clientGroup;
            r.agentType = agentType;
            r.saleScope = saleScope;
            r.promo = promo;
            r.loyaltyTier = loyaltyTier;
            for (int i = 0; i < extraCount; i++) {
                r.extraCodes[i] = extraCodes[i];
                r.extraQuantities[i] = extraQuantities[i];
            }
            r.extraCount = extraCount;
            r.roomsInRequest = roomsRequested;
        }
    }

    /** Scratch of the mixed-occupancy search: per room and room type, the valuation of the option. */
    static final class MixedScratch {
        final ValuationGrid grid = new ValuationGrid();
        final long[] net = new long[Limits.MAX_ROOMS * Limits.MAX_ROOM_TYPES];
        final long[] tax = new long[Limits.MAX_ROOMS * Limits.MAX_ROOM_TYPES];
        final long[] offers = new long[Limits.MAX_ROOMS * Limits.MAX_ROOM_TYPES];
        final short[] line = new short[Limits.MAX_ROOMS * Limits.MAX_ROOM_TYPES];
        final short[] houseLine = new short[Limits.MAX_ROOMS * Limits.MAX_ROOM_TYPES];
        final byte[] sold = new byte[Limits.MAX_ROOMS * Limits.MAX_ROOM_TYPES];
        final boolean[] onRequest = new boolean[Limits.MAX_ROOMS * Limits.MAX_ROOM_TYPES];
        /** Per room: room types that can take it, cheapest first, and how many. */
        final byte[] order = new byte[Limits.MAX_ROOMS * Limits.MAX_ROOM_TYPES];
        final int[] count = new int[Limits.MAX_ROOMS];
        /** Cheapest net of the rooms from k on (lower bound of the rest of an assignment). */
        final long[] restMin = new long[Limits.MAX_ROOMS + 1];
        /** Current and best assignment: room type per room. */
        final int[] pick = new int[Limits.MAX_ROOMS];
        final int[] best = new int[Limits.MAX_ROOMS];
        long bestNet;
        /** Units taken per line by the current partial assignment (at most 2 lines per room). */
        final int[] usedLine = new int[2 * Limits.MAX_ROOMS];
        final int[] usedCount = new int[2 * Limits.MAX_ROOMS];
        int used;
        /** The winner so far of this hotel: per room, room sold, room priced, board sold, line. */
        final int[] winRoom = new int[Limits.MAX_ROOMS];
        final int[] winPriced = new int[Limits.MAX_ROOMS];
        final int[] winBoard = new int[Limits.MAX_ROOMS];
        final int[] winLine = new int[Limits.MAX_ROOMS];
        final byte[] soldBoard = new byte[Limits.MAX_ROOMS * Limits.MAX_ROOM_TYPES];
    }

    /** Sales channel (0..63; markup is defined for 0..15) and market (0..255). */
    public SearchRequest channel(int channel, int market) {
        if (channel < 0 || channel > 63 || market < 0 || market >= Limits.MAX_MARKETS) {
            throw new IllegalArgumentException("channel must be in 0..63 and market in 0..255");
        }
        this.channel = channel;
        this.market = market;
        return this;
    }

    public int destinationId() {
        return destinationId;
    }

    public int checkIn() {
        return checkIn;
    }

    public int nights() {
        return nights;
    }

    public int bookingDay() {
        return bookingDay;
    }

    public int bookingMinute() {
        return bookingMinute;
    }

    public int adults() {
        return adults;
    }

    public int childCount() {
        return childCount;
    }

    public int childAge(int i) {
        return childAges[i];
    }

    public int rooms() {
        return roomsRequested;
    }

    public int channel() {
        return channel;
    }

    public int market() {
        return market;
    }

    public int client() {
        return client;
    }

    public int clientGroup() {
        return clientGroup;
    }

    public int agentType() {
        return agentType;
    }

    public int saleScope() {
        return saleScope;
    }
}
