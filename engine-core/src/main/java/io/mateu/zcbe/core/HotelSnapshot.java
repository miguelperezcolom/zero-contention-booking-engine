package io.mateu.zcbe.core;

import java.util.Arrays;

/**
 * Immutable read model of one hotel (model v2, docs/design/model-v2.md): everything a search
 * needs as flat primitive arrays. Built by {@link HotelSnapshotBuilder}.
 *
 * <p>Layouts ({@code R} rooms, {@code P} plans, {@code D} days, {@code W} bitset words, {@code B}
 * boards, {@code S} slots of the plan):
 * <ul>
 *   <li>inventory per room × day: {@code allotment[r*D+d]}; bitsets {@code [r*W+word]};</li>
 *   <li>dictionary indexes per plan × room × day: {@code tariffIndex[(p*R+r)*D+d]},
 *       {@code restrictionIndex[(p*R+r)*D+d]};</li>
 *   <li>tariff values of plan {@code p}: {@code tariffValues[tariffOffset[p] + (t*B+b)*S + slot]}, cents;
 *       tariff 0 is all zeros (not for sale);</li>
 *   <li>restriction sets (hotel-wide table): {@code rs*[set]}; set 0 is fully open.</li>
 * </ul>
 * Fields are package-private and final: the engine reads them directly; nobody mutates them.
 */
public final class HotelSnapshot {

    static final byte RS_CLOSED = 1;
    static final byte RS_CTA = 2;
    static final byte RS_CTD = 4;

    private static final OfferType[] OFFER_TYPES = OfferType.values();
    private static final OfferEffect[] OFFER_EFFECTS = OfferEffect.values();
    private static final PricingMode[] MODES = PricingMode.values();
    private static final CommercialModel[] COMMERCIAL = CommercialModel.values();
    private static final PostingRhythm[] RHYTHMS = PostingRhythm.values();
    private static final CancellationBasis[] BASES = CancellationBasis.values();
    private static final DeadlineFrom[] DEADLINES = DeadlineFrom.values();

    // ---------------------------------------------------------------- shape
    final int hotelId;
    final int destinationId;
    final int firstDay;
    final int days;
    final int rooms;
    final int boards;
    final int plans;
    final int words;
    final String currency;

    // ---------------------------------------------------------------- guests and rooms
    final int infantMaxAge;          // -1: no infants
    final byte[] bandFromAge;
    final byte[] bandToAge;
    final byte[] minAdults;
    final byte[] maxAdults;
    final byte[] maxChildren;
    final byte[] maxInfants;
    final byte[] minOccupancy;
    final byte[] maxOccupancy;
    final byte[] includedAdults;
    final long[] allowedOccupancy;   // bit 8*A+C; 0 = any combination within the maxima

    // ---------------------------------------------------------------- inventory (shared by plans)
    final short[] allotment;
    final long[] freeSale;
    final long[] onRequest;
    final long[] roomStopSales;
    final long[] hotelStopSales;

    // ---------------------------------------------------------------- rate plans
    final byte[] planMode;
    final byte[] planCommercial;
    final long[] planChannels;
    final long[] planMarkets;
    final int[] planSellFrom;        // booking day window [from, to)
    final int[] planSellTo;
    final short[] planCommissionBp;
    final short[] markupBp;          // [p*MAX_CHANNELS + channel]
    final int[] markupFixed;         // cents per room and stay
    final short[] childPct;          // per room: [p*MAX_BANDS + band], bp of the extra adult
    final short[] infantPct;         // per room: bp of the extra adult
    final short[] adultFactor;       // per person: [p*5 + position], position 0 = single use
    final short[] childFactor;       // per person: [(p*MAX_BANDS + band)*2 + position(0 first, 1 others)]
    final short[] infantFactor;      // per person
    final byte[] planSlots;
    final int[] tariffOffset;
    final int[] tariffCount;
    final int[] tariffValues;
    final short[] tariffIndex;
    final boolean[] planRefundable;

    // ---------------------------------------------------------------- restrictions
    final short[] restrictionIndex;
    final byte[] rsFlags;
    final byte[] rsMinLosArrival;
    final byte[] rsMaxLosArrival;
    final byte[] rsLosMask;
    final byte[] rsMinThrough;
    final byte[] rsMaxThrough;
    final short[] rsMinAdvance;
    final short[] rsMaxAdvance;
    final long[] rsClosedChannels;

    // ---------------------------------------------------------------- packages
    final long[] pkgPlans;
    final long[] pkgRooms;
    final byte[] pkgBoards;
    final int[] pkgFrom;             // nights [from, to)
    final int[] pkgTo;
    final byte[] pkgRhythm;
    final byte[] pkgWeekdays;
    final int[] pkgPerRoom;
    final int[] pkgPerAdult;
    final int[] pkgPerChild;
    final int[] pkgFlat;

    // ---------------------------------------------------------------- offers (index order = priority)
    final byte[] offType;
    final byte[] offEffect;
    final boolean[] offCombinable;
    final long[] offPlans;
    final long[] offRooms;
    final byte[] offBoards;
    final long[] offChannels;
    final int[] offBookFrom;         // booking day [from, to)
    final int[] offBookTo;
    final int[] offTravelFrom;       // nights [from, to)
    final int[] offTravelTo;
    final byte[] offMinNights;
    final byte[] offMaxNights;       // 0 = no max
    final short[] offMinAdvance;
    final short[] offMaxAdvance;     // -1 = no max
    final int[] offValue;            // bp or cents
    final byte[] offStay;
    final byte[] offPay;

    // ---------------------------------------------------------------- cancellation and taxes
    final int[] cxPlanStart;         // tiers of plan p: [cxPlanStart[p], cxPlanStart[p+1])
    final byte[] cxFrom;
    final short[] cxDays;
    final int[] cxDate;
    final byte[] cxBasis;
    final int[] cxValue;
    final int taxCents;              // per payer and night
    final int taxMinAge;
    final int taxMaxNights;          // 0 = every night

    HotelSnapshot(HotelSnapshotBuilder.Arrays a) {
        hotelId = a.hotelId;
        destinationId = a.destinationId;
        firstDay = a.firstDay;
        days = a.days;
        rooms = a.rooms;
        boards = a.boards;
        plans = a.plans;
        words = Bits.words(a.days);
        currency = a.currency;
        infantMaxAge = a.infantMaxAge;
        bandFromAge = a.bandFromAge;
        bandToAge = a.bandToAge;
        minAdults = a.minAdults;
        maxAdults = a.maxAdults;
        maxChildren = a.maxChildren;
        maxInfants = a.maxInfants;
        minOccupancy = a.minOccupancy;
        maxOccupancy = a.maxOccupancy;
        includedAdults = a.includedAdults;
        allowedOccupancy = a.allowedOccupancy;
        allotment = a.allotment;
        freeSale = a.freeSale;
        onRequest = a.onRequest;
        roomStopSales = a.roomStopSales;
        hotelStopSales = a.hotelStopSales;
        planMode = a.planMode;
        planCommercial = a.planCommercial;
        planChannels = a.planChannels;
        planMarkets = a.planMarkets;
        planSellFrom = a.planSellFrom;
        planSellTo = a.planSellTo;
        planCommissionBp = a.planCommissionBp;
        markupBp = a.markupBp;
        markupFixed = a.markupFixed;
        childPct = a.childPct;
        infantPct = a.infantPct;
        adultFactor = a.adultFactor;
        childFactor = a.childFactor;
        infantFactor = a.infantFactor;
        planSlots = a.planSlots;
        tariffOffset = a.tariffOffset;
        tariffCount = a.tariffCount;
        tariffValues = a.tariffValues;
        tariffIndex = a.tariffIndex;
        planRefundable = a.planRefundable;
        restrictionIndex = a.restrictionIndex;
        rsFlags = a.rsFlags;
        rsMinLosArrival = a.rsMinLosArrival;
        rsMaxLosArrival = a.rsMaxLosArrival;
        rsLosMask = a.rsLosMask;
        rsMinThrough = a.rsMinThrough;
        rsMaxThrough = a.rsMaxThrough;
        rsMinAdvance = a.rsMinAdvance;
        rsMaxAdvance = a.rsMaxAdvance;
        rsClosedChannels = a.rsClosedChannels;
        pkgPlans = a.pkgPlans;
        pkgRooms = a.pkgRooms;
        pkgBoards = a.pkgBoards;
        pkgFrom = a.pkgFrom;
        pkgTo = a.pkgTo;
        pkgRhythm = a.pkgRhythm;
        pkgWeekdays = a.pkgWeekdays;
        pkgPerRoom = a.pkgPerRoom;
        pkgPerAdult = a.pkgPerAdult;
        pkgPerChild = a.pkgPerChild;
        pkgFlat = a.pkgFlat;
        offType = a.offType;
        offEffect = a.offEffect;
        offCombinable = a.offCombinable;
        offPlans = a.offPlans;
        offRooms = a.offRooms;
        offBoards = a.offBoards;
        offChannels = a.offChannels;
        offBookFrom = a.offBookFrom;
        offBookTo = a.offBookTo;
        offTravelFrom = a.offTravelFrom;
        offTravelTo = a.offTravelTo;
        offMinNights = a.offMinNights;
        offMaxNights = a.offMaxNights;
        offMinAdvance = a.offMinAdvance;
        offMaxAdvance = a.offMaxAdvance;
        offValue = a.offValue;
        offStay = a.offStay;
        offPay = a.offPay;
        cxPlanStart = a.cxPlanStart;
        cxFrom = a.cxFrom;
        cxDays = a.cxDays;
        cxDate = a.cxDate;
        cxBasis = a.cxBasis;
        cxValue = a.cxValue;
        taxCents = a.taxCents;
        taxMinAge = a.taxMinAge;
        taxMaxNights = a.taxMaxNights;
    }

    // ---------------------------------------------------------------- shape accessors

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

    public int plans() {
        return plans;
    }

    public String currency() {
        return currency;
    }

    // ---------------------------------------------------------------- guests and rooms

    public int infantMaxAge() {
        return infantMaxAge;
    }

    public int childBands() {
        return bandFromAge.length;
    }

    public int childBandFromAge(int band) {
        return bandFromAge[band];
    }

    public int childBandToAge(int band) {
        return bandToAge[band];
    }

    public int minAdults(int room) {
        return minAdults[room];
    }

    public int maxAdults(int room) {
        return maxAdults[room];
    }

    public int maxChildren(int room) {
        return maxChildren[room];
    }

    public int maxInfants(int room) {
        return maxInfants[room];
    }

    public int minOccupancy(int room) {
        return minOccupancy[room];
    }

    public int maxOccupancy(int room) {
        return maxOccupancy[room];
    }

    public int includedAdults(int room) {
        return includedAdults[room];
    }

    public long allowedOccupancy(int room) {
        return allowedOccupancy[room];
    }

    // ---------------------------------------------------------------- inventory

    public int allotment(int room, int day) {
        return allotment[room * days + day];
    }

    public InventoryMode inventoryMode(int room, int day) {
        if (Bits.get(freeSale, room * words, day)) {
            return InventoryMode.FREE_SALE;
        }
        return Bits.get(onRequest, room * words, day) ? InventoryMode.ON_REQUEST : InventoryMode.ALLOTMENT;
    }

    public boolean roomStopSales(int room, int day) {
        return Bits.get(roomStopSales, room * words, day);
    }

    public boolean stopSales(int day) {
        return Bits.get(hotelStopSales, 0, day);
    }

    // ---------------------------------------------------------------- plans

    public PricingMode pricingMode(int plan) {
        return MODES[planMode[plan]];
    }

    public CommercialModel commercialModel(int plan) {
        return COMMERCIAL[planCommercial[plan]];
    }

    public long planChannels(int plan) {
        return planChannels[plan];
    }

    public long planMarkets(int plan) {
        return planMarkets[plan];
    }

    /** Booking-day window, epoch days {@code [from, to)}; unbounded ends are MIN/MAX_VALUE. */
    public int planSellFrom(int plan) {
        return planSellFrom[plan];
    }

    public int planSellTo(int plan) {
        return planSellTo[plan];
    }

    public int commissionBp(int plan) {
        return planCommissionBp[plan];
    }

    public int markupBp(int plan, int channel) {
        return markupBp[plan * Limits.MAX_CHANNELS + channel];
    }

    public int markupFixedCents(int plan, int channel) {
        return markupFixed[plan * Limits.MAX_CHANNELS + channel];
    }

    public int childPct(int plan, int band) {
        return childPct[plan * Limits.MAX_BANDS + band];
    }

    public int infantPct(int plan) {
        return infantPct[plan];
    }

    public int adultFactor(int plan, int position) {
        return adultFactor[plan * 5 + position];
    }

    public int childFactor(int plan, int band, int position) {
        return childFactor[(plan * Limits.MAX_BANDS + band) * 2 + position];
    }

    public int infantFactor(int plan) {
        return infantFactor[plan];
    }

    public boolean refundable(int plan) {
        return planRefundable[plan];
    }

    /** Number of price slots per board in this plan's tariffs. */
    public int slots(int plan) {
        return planSlots[plan];
    }

    /** Distinct tariffs of a plan (dictionary size, including the empty tariff 0). */
    public int tariffs(int plan) {
        return tariffCount[plan];
    }

    /** Price slot of a plan, room, board and day, in cents (0 = not for sale on the main slot). */
    public int price(int plan, int room, int board, int day, int slot) {
        int t = tariffIndex[(plan * rooms + room) * days + day];
        return tariffValues[tariffOffset[plan] + (t * boards + board) * planSlots[plan] + slot];
    }

    // ---------------------------------------------------------------- restrictions

    /** Distinct restriction sets of the hotel (dictionary size, including the open set 0). */
    public int restrictionSets() {
        return rsFlags.length;
    }

    private int rs(int plan, int room, int day) {
        return restrictionIndex[(plan * rooms + room) * days + day];
    }

    public boolean closed(int plan, int room, int day) {
        return (rsFlags[rs(plan, room, day)] & RS_CLOSED) != 0;
    }

    public boolean closedToArrival(int plan, int room, int day) {
        return (rsFlags[rs(plan, room, day)] & RS_CTA) != 0;
    }

    public boolean closedToDeparture(int plan, int room, int day) {
        return (rsFlags[rs(plan, room, day)] & RS_CTD) != 0;
    }

    public long closedChannels(int plan, int room, int day) {
        return rsClosedChannels[rs(plan, room, day)];
    }

    public int minLosArrival(int plan, int room, int day) {
        return rsMinLosArrival[rs(plan, room, day)];
    }

    public int maxLosArrival(int plan, int room, int day) {
        return rsMaxLosArrival[rs(plan, room, day)];
    }

    public int losNotAvailable(int plan, int room, int day) {
        return rsLosMask[rs(plan, room, day)] & 0xFF;
    }

    public int minStayThrough(int plan, int room, int day) {
        return rsMinThrough[rs(plan, room, day)];
    }

    public int maxStayThrough(int plan, int room, int day) {
        return rsMaxThrough[rs(plan, room, day)];
    }

    public int minAdvance(int plan, int room, int day) {
        return rsMinAdvance[rs(plan, room, day)];
    }

    public int maxAdvance(int plan, int room, int day) {
        return rsMaxAdvance[rs(plan, room, day)];
    }

    // ---------------------------------------------------------------- packages

    public int packages() {
        return pkgPlans.length;
    }

    public HotelSnapshotBuilder.PackageDef packageDef(int i) {
        return new HotelSnapshotBuilder.PackageDef(pkgPlans[i], pkgRooms[i], pkgBoards[i], pkgFrom[i], pkgTo[i],
                RHYTHMS[pkgRhythm[i]], pkgWeekdays[i], pkgPerRoom[i], pkgPerAdult[i], pkgPerChild[i], pkgFlat[i]);
    }

    // ---------------------------------------------------------------- offers

    public int offers() {
        return offType.length;
    }

    public OfferType offerType(int offer) {
        return OFFER_TYPES[offType[offer]];
    }

    public OfferEffect offerEffect(int offer) {
        return OFFER_EFFECTS[offEffect[offer]];
    }

    /** Percent offers: basis points; fixed offers: cents. */
    public int offerValue(int offer) {
        return offValue[offer];
    }

    public HotelSnapshotBuilder.OfferDef offerDef(int i) {
        return new HotelSnapshotBuilder.OfferDef(OFFER_TYPES[offType[i]], OFFER_EFFECTS[offEffect[i]], offValue[i],
                offStay[i], offPay[i], offCombinable[i], i, offPlans[i], offRooms[i], offBoards[i], offChannels[i],
                offBookFrom[i], offBookTo[i], offTravelFrom[i], offTravelTo[i], offMinNights[i], offMaxNights[i],
                offMinAdvance[i], offMaxAdvance[i]);
    }

    // ---------------------------------------------------------------- cancellation and taxes

    public int cancellationTiers(int plan) {
        return cxPlanStart[plan + 1] - cxPlanStart[plan];
    }

    public HotelSnapshotBuilder.CancellationTier cancellationTier(int plan, int tier) {
        int i = cxPlanStart[plan] + tier;
        return new HotelSnapshotBuilder.CancellationTier(DEADLINES[cxFrom[i]], cxDays[i], cxDate[i], BASES[cxBasis[i]], cxValue[i]);
    }

    public int touristTaxCents() {
        return taxCents;
    }

    public int touristTaxMinAge() {
        return taxMinAge;
    }

    public int touristTaxMaxNights() {
        return taxMaxNights;
    }

    // ---------------------------------------------------------------- engine helpers

    /** Classification of a child age: -2 adult, -1 infant, else band index. */
    int ageClass(int age) {
        if (age <= infantMaxAge) {
            return -1;
        }
        for (int i = 0; i < bandFromAge.length; i++) {
            if (age >= bandFromAge[i] && age <= bandToAge[i]) {
                return i;
            }
        }
        return -2;
    }

    // ---------------------------------------------------------------- introspection (never in the hot path)

    private Object[] arrays() {
        return new Object[]{bandFromAge, bandToAge, minAdults, maxAdults, maxChildren, maxInfants, minOccupancy,
                maxOccupancy, includedAdults, allowedOccupancy, allotment, freeSale, onRequest, roomStopSales,
                hotelStopSales, planMode, planCommercial, planChannels, planMarkets, planSellFrom, planSellTo,
                planCommissionBp, markupBp, markupFixed, childPct, infantPct, adultFactor, childFactor, infantFactor,
                planSlots, tariffOffset, tariffCount, tariffValues, tariffIndex, planRefundable, restrictionIndex,
                rsFlags, rsMinLosArrival, rsMaxLosArrival, rsLosMask, rsMinThrough, rsMaxThrough, rsMinAdvance,
                rsMaxAdvance, rsClosedChannels, pkgPlans, pkgRooms, pkgBoards, pkgFrom, pkgTo, pkgRhythm, pkgWeekdays,
                pkgPerRoom, pkgPerAdult, pkgPerChild, pkgFlat, offType, offEffect, offCombinable, offPlans, offRooms,
                offBoards, offChannels, offBookFrom, offBookTo, offTravelFrom, offTravelTo, offMinNights, offMaxNights,
                offMinAdvance, offMaxAdvance, offValue, offStay, offPay, cxPlanStart, cxFrom, cxDays, cxDate, cxBasis,
                cxValue};
    }

    /**
     * Retained size in bytes, computed analytically for HotSpot with compressed oops and class
     * pointers (12-byte object header, 16-byte array header, 8-byte alignment).
     */
    public long footprintBytes() {
        Object[] all = arrays();
        long total = align(12 + 16 * 4 + (all.length + 1) * 4L);   // shell: ints + references
        total += align(16 + 2L * currency.length()) + align(24);   // currency String
        for (Object o : all) {
            total += align(16 + (long) java.lang.reflect.Array.getLength(o) * elementBytes(o));
        }
        return total;
    }

    private static int elementBytes(Object o) {
        if (o instanceof long[]) {
            return 8;
        }
        if (o instanceof int[]) {
            return 4;
        }
        if (o instanceof short[]) {
            return 2;
        }
        return 1;
    }

    private static long align(long bytes) {
        return (bytes + 7) & ~7L;
    }

    /** Hash of the whole content: equal snapshots have equal hashes. For reproducibility checks. */
    public long contentHash() {
        long h = 1125899906842597L;
        int[] scalars = {hotelId, destinationId, firstDay, days, rooms, boards, plans, infantMaxAge, taxCents,
                taxMinAge, taxMaxNights, currency.hashCode()};
        for (int v : scalars) {
            h = (h ^ v) * 0x100000001B3L;
        }
        for (Object o : arrays()) {
            int ah;   // classic casts: the core also builds with --release 11 (ARMv6 boards)
            if (o instanceof long[]) {
                ah = Arrays.hashCode((long[]) o);
            } else if (o instanceof int[]) {
                ah = Arrays.hashCode((int[]) o);
            } else if (o instanceof short[]) {
                ah = Arrays.hashCode((short[]) o);
            } else if (o instanceof byte[]) {
                ah = Arrays.hashCode((byte[]) o);
            } else {
                ah = Arrays.hashCode((boolean[]) o);
            }
            h = (h ^ ah) * 0x100000001B3L;
        }
        return h;
    }
}
