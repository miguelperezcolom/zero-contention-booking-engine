package io.mateu.zcbe.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Mutable, single-threaded builder of {@link HotelSnapshot}. Never used in the hot path.
 *
 * <p>All day ranges are epoch days, {@code [from, to)}. {@link #from(HotelSnapshot)} starts from an
 * existing snapshot: this is the copy-on-write path used by update events.
 */
public final class HotelSnapshotBuilder {

    private final int hotelId;
    private final int destinationId;
    private final int firstDay;
    private final int days;
    private final int rooms;
    private final int boards;
    private final int words;

    private final byte[] maxAdults;
    private final byte[] maxChildren;
    private final byte[] maxOccupancy;
    private final byte[] includedAdults;
    private final int[] rate;
    private final int[] extraAdult;
    private final short[] allotment;
    private final byte[] minStay;
    private final byte[] release;
    private final long[] closedToArrival;
    private final long[] stopSales;

    private final List<int[]> bands = new ArrayList<>();   // {fromAge, toAge, bp}
    private final List<int[]> offers = new ArrayList<>();  // {type, threshold, bp, from, to}

    public HotelSnapshotBuilder(int hotelId, int destinationId, int firstDay, int days, int rooms, int boards) {
        require(destinationId >= 0 && destinationId < Limits.MAX_DESTINATION_ID, "destinationId out of range");
        require(days > 0, "days must be > 0");
        require(rooms > 0 && rooms <= 64, "rooms must be in [1, 64]");
        require(boards > 0 && boards <= 16, "boards must be in [1, 16]");
        this.hotelId = hotelId;
        this.destinationId = destinationId;
        this.firstDay = firstDay;
        this.days = days;
        this.rooms = rooms;
        this.boards = boards;
        this.words = Bits.words(days);
        this.maxAdults = new byte[rooms];
        this.maxChildren = new byte[rooms];
        this.maxOccupancy = new byte[rooms];
        this.includedAdults = new byte[rooms];
        this.rate = new int[rooms * boards * days];
        this.extraAdult = new int[rooms * boards * days];
        this.allotment = new short[rooms * days];
        this.minStay = new byte[rooms * days];
        this.release = new byte[rooms * days];
        this.closedToArrival = new long[rooms * words];
        this.stopSales = new long[words];
    }

    /** Builder initialised with a copy of {@code s}. */
    public static HotelSnapshotBuilder from(HotelSnapshot s) {
        HotelSnapshotBuilder b = new HotelSnapshotBuilder(s.hotelId, s.destinationId, s.firstDay, s.days, s.rooms, s.boards);
        System.arraycopy(s.maxAdults, 0, b.maxAdults, 0, s.rooms);
        System.arraycopy(s.maxChildren, 0, b.maxChildren, 0, s.rooms);
        System.arraycopy(s.maxOccupancy, 0, b.maxOccupancy, 0, s.rooms);
        System.arraycopy(s.includedAdults, 0, b.includedAdults, 0, s.rooms);
        System.arraycopy(s.rate, 0, b.rate, 0, s.rate.length);
        System.arraycopy(s.extraAdult, 0, b.extraAdult, 0, s.extraAdult.length);
        System.arraycopy(s.allotment, 0, b.allotment, 0, s.allotment.length);
        System.arraycopy(s.minStay, 0, b.minStay, 0, s.minStay.length);
        System.arraycopy(s.release, 0, b.release, 0, s.release.length);
        System.arraycopy(s.closedToArrival, 0, b.closedToArrival, 0, s.closedToArrival.length);
        System.arraycopy(s.stopSales, 0, b.stopSales, 0, s.stopSales.length);
        for (int i = 0; i < s.bandBp.length; i++) {
            b.bands.add(new int[]{s.bandFromAge[i], s.bandToAge[i], s.bandBp[i]});
        }
        for (int i = 0; i < s.offerType.length; i++) {
            b.offers.add(new int[]{s.offerType[i], s.offerThreshold[i], s.offerBp[i],
                    s.offerArrivalFrom[i], s.offerArrivalTo[i]});
        }
        return b;
    }

    // ---------------------------------------------------------------- rooms

    public HotelSnapshotBuilder room(int room, int maxAdults, int maxChildren, int maxOccupancy, int includedAdults) {
        checkRoom(room);
        require(maxAdults >= 1 && maxAdults <= Limits.MAX_ADULTS, "maxAdults out of range");
        require(maxChildren >= 0 && maxChildren <= Limits.MAX_CHILDREN, "maxChildren out of range");
        require(maxOccupancy >= 1 && maxOccupancy <= maxAdults + maxChildren, "maxOccupancy out of range");
        require(includedAdults >= 1 && includedAdults <= maxAdults, "includedAdults out of range");
        this.maxAdults[room] = (byte) maxAdults;
        this.maxChildren[room] = (byte) maxChildren;
        this.maxOccupancy[room] = (byte) maxOccupancy;
        this.includedAdults[room] = (byte) includedAdults;
        return this;
    }

    // ---------------------------------------------------------------- prices

    /** Rate per room and night, in cents. {@code <= 0} closes the board for sale. */
    public HotelSnapshotBuilder rate(int room, int board, int from, int to, int cents) {
        checkRoom(room);
        checkBoard(board);
        require(cents <= Limits.MAX_PRICE_CENTS, "rate above MAX_PRICE_CENTS");
        int base = (room * boards + board) * days;
        Arrays.fill(rate, base + day(from), base + dayEnd(from, to), Math.max(cents, 0));
        return this;
    }

    /** Supplement per extra adult (above the room's included adults) and night, in cents. */
    public HotelSnapshotBuilder extraAdult(int room, int board, int from, int to, int cents) {
        checkRoom(room);
        checkBoard(board);
        require(cents >= 0 && cents <= Limits.MAX_PRICE_CENTS, "extraAdult out of range");
        int base = (room * boards + board) * days;
        Arrays.fill(extraAdult, base + day(from), base + dayEnd(from, to), cents);
        return this;
    }

    // ---------------------------------------------------------------- inventory and rules

    public HotelSnapshotBuilder allotment(int room, int from, int to, int units) {
        checkRoom(room);
        require(units >= 0 && units <= Limits.MAX_ALLOTMENT, "allotment out of range");
        int base = room * days;
        Arrays.fill(allotment, base + day(from), base + dayEnd(from, to), (short) units);
        return this;
    }

    /** Minimum stay required by each night in the range (0 or 1 = no restriction). */
    public HotelSnapshotBuilder minStay(int room, int from, int to, int nights) {
        checkRoom(room);
        require(nights >= 0 && nights <= Limits.MAX_DAY_RULE, "minStay out of range");
        int base = room * days;
        Arrays.fill(minStay, base + day(from), base + dayEnd(from, to), (byte) nights);
        return this;
    }

    /** Minimum days between booking and each night in the range. */
    public HotelSnapshotBuilder release(int room, int from, int to, int daysBefore) {
        checkRoom(room);
        require(daysBefore >= 0 && daysBefore <= Limits.MAX_DAY_RULE, "release out of range");
        int base = room * days;
        Arrays.fill(release, base + day(from), base + dayEnd(from, to), (byte) daysBefore);
        return this;
    }

    public HotelSnapshotBuilder closedToArrival(int room, int from, int to, boolean closed) {
        checkRoom(room);
        int end = dayEnd(from, to);
        for (int d = day(from); d < end; d++) {
            Bits.set(closedToArrival, room * words, d, closed);
        }
        return this;
    }

    public HotelSnapshotBuilder stopSales(int from, int to, boolean stopped) {
        int end = dayEnd(from, to);
        for (int d = day(from); d < end; d++) {
            Bits.set(stopSales, 0, d, stopped);
        }
        return this;
    }

    // ---------------------------------------------------------------- children and offers

    /**
     * Adds a child age band. Bands must be added in order and be contiguous starting at age 0;
     * a child older than the last band counts as an adult. {@code bp} is the percentage of the
     * extra-adult supplement the child pays, in basis points (0 = free, 5000 = 50 %).
     */
    public HotelSnapshotBuilder childBand(int fromAge, int toAge, int bp) {
        int expectedFrom = bands.isEmpty() ? 0 : bands.get(bands.size() - 1)[1] + 1;
        require(fromAge == expectedFrom, "child bands must be contiguous from age 0; expected fromAge " + expectedFrom);
        require(toAge >= fromAge && toAge <= 17, "toAge out of range");
        require(bp >= 0 && bp <= Money.BP, "child bp out of range");
        bands.add(new int[]{fromAge, toAge, bp});
        return this;
    }

    /**
     * Adds an offer: {@code discountBp} off the whole stay when eligible and the arrival day is
     * in {@code [arrivalFrom, arrivalTo)}.
     */
    public HotelSnapshotBuilder offer(OfferType type, int threshold, int discountBp, int arrivalFrom, int arrivalTo) {
        require(threshold >= 0 && threshold <= Short.MAX_VALUE, "threshold out of range");
        require(discountBp > 0 && discountBp < Money.BP, "discountBp must be in (0, 10000)");
        require(arrivalFrom < arrivalTo, "empty arrival window");
        offers.add(new int[]{type.ordinal(), threshold, discountBp, arrivalFrom, arrivalTo});
        return this;
    }

    public HotelSnapshotBuilder offer(OfferType type, int threshold, int discountBp) {
        return offer(type, threshold, discountBp, Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    // ---------------------------------------------------------------- build

    public HotelSnapshot build() {
        for (int r = 0; r < rooms; r++) {
            require(maxOccupancy[r] > 0, "room " + r + " has no capacity defined");
        }
        int nb = bands.size();
        byte[] bFrom = new byte[nb];
        byte[] bTo = new byte[nb];
        short[] bBp = new short[nb];
        for (int i = 0; i < nb; i++) {
            int[] b = bands.get(i);
            bFrom[i] = (byte) b[0];
            bTo[i] = (byte) b[1];
            bBp[i] = (short) b[2];
        }
        int no = offers.size();
        byte[] oType = new byte[no];
        short[] oThr = new short[no];
        short[] oBp = new short[no];
        int[] oFrom = new int[no];
        int[] oTo = new int[no];
        for (int i = 0; i < no; i++) {
            int[] o = offers.get(i);
            oType[i] = (byte) o[0];
            oThr[i] = (short) o[1];
            oBp[i] = (short) o[2];
            oFrom[i] = o[3];
            oTo[i] = o[4];
        }
        return new HotelSnapshot(hotelId, destinationId, firstDay, days, rooms, boards,
                maxAdults.clone(), maxChildren.clone(), maxOccupancy.clone(), includedAdults.clone(),
                rate.clone(), extraAdult.clone(),
                allotment.clone(), minStay.clone(), release.clone(), closedToArrival.clone(),
                stopSales.clone(),
                bFrom, bTo, bBp,
                oType, oThr, oBp, oFrom, oTo);
    }

    // ---------------------------------------------------------------- helpers

    private int day(int epochDay) {
        int d = epochDay - firstDay;
        require(d >= 0 && d <= days, "day outside horizon");
        return d;
    }

    private int dayEnd(int from, int to) {
        require(to >= from, "range end before start");
        return day(to);
    }

    private void checkRoom(int room) {
        require(room >= 0 && room < rooms, "room out of range");
    }

    private void checkBoard(int board) {
        require(board >= 0 && board < boards, "board out of range");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }
}
