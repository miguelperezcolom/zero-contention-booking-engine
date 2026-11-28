package io.mateu.zcbe.core;

/**
 * Immutable read model of one hotel: everything a search needs, as flat primitive arrays.
 *
 * <p>Layouts (the day is always the innermost dimension, so the nights of a stay are contiguous):
 * <ul>
 *   <li>{@code rate}, {@code extraAdult}: {@code [(room * boards + board) * days + day]}, cents per night;
 *       a rate {@code <= 0} means "not for sale".</li>
 *   <li>{@code allotment}, {@code minStay}, {@code release}: {@code [room * days + day]}.</li>
 *   <li>{@code closedToArrival}: one bitset per room, {@code [room * words + word]}.</li>
 *   <li>{@code stopSales}: one bitset for the hotel.</li>
 * </ul>
 *
 * <p>Fields are package-private and final: the engine reads them directly, nobody can mutate them
 * (the builder hands over private copies). Instances are built by {@link HotelSnapshotBuilder}.
 */
public final class HotelSnapshot {

    private static final OfferType[] OFFER_TYPES = OfferType.values();

    final int hotelId;
    final int destinationId;
    final int firstDay;
    final int days;
    final int rooms;
    final int boards;
    final int words;

    // capacity, per room
    final byte[] maxAdults;
    final byte[] maxChildren;
    final byte[] maxOccupancy;
    final byte[] includedAdults;

    // prices, per room x board x day
    final int[] rate;
    final int[] extraAdult;

    // inventory and rules, per room x day
    final short[] allotment;
    final byte[] minStay;
    final byte[] release;
    final long[] closedToArrival;

    // hotel level
    final long[] stopSales;

    // child age bands (contiguous from age 0), percentage of the extra-adult supplement
    final byte[] bandFromAge;
    final byte[] bandToAge;
    final short[] bandBp;

    // offers
    final byte[] offerType;
    final short[] offerThreshold;
    final short[] offerBp;
    final int[] offerArrivalFrom;   // epoch day, inclusive
    final int[] offerArrivalTo;     // epoch day, exclusive

    HotelSnapshot(int hotelId, int destinationId, int firstDay, int days, int rooms, int boards,
                  byte[] maxAdults, byte[] maxChildren, byte[] maxOccupancy, byte[] includedAdults,
                  int[] rate, int[] extraAdult,
                  short[] allotment, byte[] minStay, byte[] release, long[] closedToArrival,
                  long[] stopSales,
                  byte[] bandFromAge, byte[] bandToAge, short[] bandBp,
                  byte[] offerType, short[] offerThreshold, short[] offerBp,
                  int[] offerArrivalFrom, int[] offerArrivalTo) {
        this.hotelId = hotelId;
        this.destinationId = destinationId;
        this.firstDay = firstDay;
        this.days = days;
        this.rooms = rooms;
        this.boards = boards;
        this.words = Bits.words(days);
        this.maxAdults = maxAdults;
        this.maxChildren = maxChildren;
        this.maxOccupancy = maxOccupancy;
        this.includedAdults = includedAdults;
        this.rate = rate;
        this.extraAdult = extraAdult;
        this.allotment = allotment;
        this.minStay = minStay;
        this.release = release;
        this.closedToArrival = closedToArrival;
        this.stopSales = stopSales;
        this.bandFromAge = bandFromAge;
        this.bandToAge = bandToAge;
        this.bandBp = bandBp;
        this.offerType = offerType;
        this.offerThreshold = offerThreshold;
        this.offerBp = offerBp;
        this.offerArrivalFrom = offerArrivalFrom;
        this.offerArrivalTo = offerArrivalTo;
    }

    public int hotelId() {
        return hotelId;
    }

    public int destinationId() {
        return destinationId;
    }

    /** First day of the horizon, as epoch day. */
    public int firstDay() {
        return firstDay;
    }

    /** Length of the horizon in days. */
    public int days() {
        return days;
    }

    public int rooms() {
        return rooms;
    }

    public int boards() {
        return boards;
    }

    public int offers() {
        return offerType.length;
    }

    public OfferType offerType(int offer) {
        return OFFER_TYPES[offerType[offer]];
    }

    public int offerDiscountBp(int offer) {
        return offerBp[offer];
    }

    /** Index of the age band for {@code age}, or -1 if the child is older than every band (counts as adult). */
    int bandOf(int age) {
        for (int i = 0; i < bandFromAge.length; i++) {
            if (age >= bandFromAge[i] && age <= bandToAge[i]) {
                return i;
            }
        }
        return -1;
    }

    // ---------------------------------------------------------------- introspection (never in the hot path)

    /**
     * Retained size of this snapshot in bytes, computed analytically for HotSpot with compressed
     * oops and compressed class pointers: 12-byte object header, 16-byte array header, 8-byte
     * alignment. With {@code -XX:+UseCompactObjectHeaders} the real size is slightly smaller.
     */
    public long footprintBytes() {
        long shell = align(12 + 7 * 4 + 25 * 4);
        return shell
                + array(maxAdults.length, 1) + array(maxChildren.length, 1)
                + array(maxOccupancy.length, 1) + array(includedAdults.length, 1)
                + array(rate.length, 4) + array(extraAdult.length, 4)
                + array(allotment.length, 2) + array(minStay.length, 1) + array(release.length, 1)
                + array(closedToArrival.length, 8) + array(stopSales.length, 8)
                + array(bandFromAge.length, 1) + array(bandToAge.length, 1) + array(bandBp.length, 2)
                + array(offerType.length, 1) + array(offerThreshold.length, 2) + array(offerBp.length, 2)
                + array(offerArrivalFrom.length, 4) + array(offerArrivalTo.length, 4);
    }

    private static long array(int length, int elementBytes) {
        return align(16L + (long) length * elementBytes);
    }

    private static long align(long bytes) {
        return (bytes + 7) & ~7L;
    }

    /** Hash of the whole content: equal snapshots have equal hashes. For reproducibility checks. */
    public long contentHash() {
        long h = 1125899906842597L;
        h = mix(h, hotelId);
        h = mix(h, destinationId);
        h = mix(h, firstDay);
        h = mix(h, days);
        h = mix(h, rooms);
        h = mix(h, boards);
        h = mix(h, java.util.Arrays.hashCode(maxAdults));
        h = mix(h, java.util.Arrays.hashCode(maxChildren));
        h = mix(h, java.util.Arrays.hashCode(maxOccupancy));
        h = mix(h, java.util.Arrays.hashCode(includedAdults));
        h = mix(h, java.util.Arrays.hashCode(rate));
        h = mix(h, java.util.Arrays.hashCode(extraAdult));
        h = mix(h, java.util.Arrays.hashCode(allotment));
        h = mix(h, java.util.Arrays.hashCode(minStay));
        h = mix(h, java.util.Arrays.hashCode(release));
        h = mix(h, java.util.Arrays.hashCode(closedToArrival));
        h = mix(h, java.util.Arrays.hashCode(stopSales));
        h = mix(h, java.util.Arrays.hashCode(bandFromAge));
        h = mix(h, java.util.Arrays.hashCode(bandToAge));
        h = mix(h, java.util.Arrays.hashCode(bandBp));
        h = mix(h, java.util.Arrays.hashCode(offerType));
        h = mix(h, java.util.Arrays.hashCode(offerThreshold));
        h = mix(h, java.util.Arrays.hashCode(offerBp));
        h = mix(h, java.util.Arrays.hashCode(offerArrivalFrom));
        h = mix(h, java.util.Arrays.hashCode(offerArrivalTo));
        return h;
    }

    private static long mix(long h, int v) {
        return (h ^ v) * 0x100000001B3L;
    }
}
