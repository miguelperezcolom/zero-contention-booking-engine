package io.mateu.zcbe.core;

/**
 * A search for one room. Mutable and reusable: owned by the caller, one per thread.
 *
 * <p>It also carries the per-hotel working state of the search (occupancy after classifying
 * children by the hotel's age bands), so the engine itself stays stateless and allocation-free.
 * A request must not be used by two searches at the same time.
 */
public final class SearchRequest {

    int destinationId;
    int checkIn;
    int nights;
    int bookingDay;
    int adults;
    final int[] childAges = new int[Limits.MAX_CHILDREN];
    int childCount;

    // working state, recomputed per hotel
    int effAdults;
    int effChildren;
    long childBp;

    /**
     * @param checkInEpochDay arrival, epoch day
     * @param nights          length of stay, {@code [1, MAX_NIGHTS]}
     * @param bookingEpochDay day the booking is made ("today"), for release and early booking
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
        return this;
    }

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
}
