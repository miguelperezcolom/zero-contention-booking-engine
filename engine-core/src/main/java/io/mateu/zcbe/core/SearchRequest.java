package io.mateu.zcbe.core;

/**
 * A search: {@code rooms} identical rooms with the same occupancy, for a channel and market.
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
    int adults;
    final int[] childAges = new int[Limits.MAX_CHILDREN];
    int childCount;
    int roomsRequested = 1;
    int channel;
    int market;

    // ---------------------------------------------------------------- working state (per hotel)
    int effAdults;
    int effChildren;
    int effInfants;
    int taxPayers;
    /** Bands of the (non-infant) children, oldest first: position 0 is the "first child". */
    final int[] childBands = new int[Limits.MAX_CHILDREN];
    final long[] weights = new long[Limits.MAX_SLOTS];
    final int[] nonZeroSlots = new int[Limits.MAX_SLOTS];
    int nonZeroCount;
    long roomOnRequest;

    final int[] eligibleOffers = new int[Limits.MAX_OFFERS];
    final int[] offerFirstNight = new int[Limits.MAX_OFFERS];
    final int[] offerEndNight = new int[Limits.MAX_OFFERS];
    int eligibleCount;
    long boundBp;
    long boundFixed;

    final int[] packageNights = new int[Limits.MAX_PACKAGES];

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
        this.adults = adults;
        this.childCount = 0;
        this.roomsRequested = 1;
        this.channel = 0;
        this.market = 0;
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
        this.roomsRequested = n;
        return this;
    }

    /** Sales channel (0..63; markup is defined for 0..15) and market (0..63). */
    public SearchRequest channel(int channel, int market) {
        if (channel < 0 || channel > 63 || market < 0 || market > 63) {
            throw new IllegalArgumentException("channel and market must be in 0..63");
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
}
