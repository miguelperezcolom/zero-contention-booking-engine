package io.mateu.zcbe.core;

/**
 * Breakdown of one option (model v2): nights × {base occupancy, extra adults, children, offer,
 * packages}, plus stay-level amounts (per-stay offer, flat packages, markup, tourist tax).
 * Computed on demand, only for what is shown. Mutable and reusable.
 *
 * <p>Per-night cells are exact, in units of 10^-4 cent, for all the requested rooms. The net is
 * rounded once from the exact sum and equals the search's net; markup and tax equal the search's.
 * Cells rounded one by one for display ({@link #cents(long)}) may differ from the total by a cent.
 */
public final class ValuationGrid {

    final int[] day = new int[Limits.MAX_NIGHTS];
    final long[] base = new long[Limits.MAX_NIGHTS];
    final long[] extraAdults = new long[Limits.MAX_NIGHTS];
    final long[] children = new long[Limits.MAX_NIGHTS];
    final long[] offer = new long[Limits.MAX_NIGHTS];
    final long[] packages = new long[Limits.MAX_NIGHTS];
    int nights;
    int rooms;
    int hotelId;
    int plan;
    int room;
    int board;
    int pricedRoom;
    int pricedBoard;
    long points;
    long vatCents;
    int line;
    long offers;
    int extraAdultCount;
    long stayOffer;
    long stayPackages;
    long netCents;
    long markupCents;
    long sellingCents;
    long taxCents;
    boolean onRequest;
    boolean refundable;

    public int nights() {
        return nights;
    }

    /** Number of identical rooms the amounts are for. */
    public int rooms() {
        return rooms;
    }

    public int hotelId() {
        return hotelId;
    }

    public int plan() {
        return plan;
    }

    public int room() {
        return room;
    }

    public int board() {
        return board;
    }

    /** Room the option is priced as ({@link #room()} is the room sold, after a room upgrade). */
    public int pricedRoom() {
        return pricedRoom;
    }

    /** Board the option is priced as ({@link #board()} is the board sold, after a board upgrade). */
    public int pricedBoard() {
        return pricedBoard;
    }

    /** VAT on top of the selling price (plans priced without taxes); included in {@link #taxCents()}. */
    public long vatCents() {
        return vatCents;
    }

    /** Informative price in loyalty points (0 = none). */
    public long points() {
        return points;
    }

    /** Inventory line the option sells from. */
    public int line() {
        return line;
    }

    /** Applied offers: bit {@code o} = offer index {@code o} of the hotel. */
    public long offers() {
        return offers;
    }

    public int extraAdultCount() {
        return extraAdultCount;
    }

    public int day(int n) {
        return day[n];
    }

    public long baseUnits(int n) {
        return base[n];
    }

    public long extraAdultsUnits(int n) {
        return extraAdults[n];
    }

    public long childrenUnits(int n) {
        return children[n];
    }

    /** Offer effect on night {@code n}: zero or negative. */
    public long offerUnits(int n) {
        return offer[n];
    }

    public long packagesUnits(int n) {
        return packages[n];
    }

    public long nightUnits(int n) {
        return base[n] + extraAdults[n] + children[n] + offer[n] + packages[n];
    }

    /** Per-stay offer (fixed amount): zero or negative. */
    public long stayOfferUnits() {
        return stayOffer;
    }

    /** Flat (per stay) package amounts. */
    public long stayPackagesUnits() {
        return stayPackages;
    }

    public long netCents() {
        return netCents;
    }

    public long markupCents() {
        return markupCents;
    }

    public long sellingCents() {
        return sellingCents;
    }

    public long taxCents() {
        return taxCents;
    }

    public long totalCents() {
        return sellingCents + taxCents;
    }

    public boolean onRequest() {
        return onRequest;
    }

    public boolean refundable() {
        return refundable;
    }

    /** Display helper: units of 10^-4 cent rounded half-up to cents (may be negative). */
    public static long cents(long units) {
        return Math.floorDiv(units + Money.BP / 2, Money.BP);
    }
}
