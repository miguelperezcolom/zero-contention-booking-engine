package io.mateu.zcbe.core;

import java.util.Arrays;

/**
 * Immutable read model of one hotel (model v2, docs/design/model-v2.md), packed for locality.
 *
 * <p>A search touches a few hundred bytes of each hotel, spread over its contract. Instead of one
 * small array per concept (dozens of objects scattered over the heap, each a cold cache line), the
 * data a search reads is packed into a handful of arrays:
 * <ul>
 *   <li>{@code hdr} ({@code int[]}): room blocks, plan blocks, the restriction-set table and every
 *       plan's tariff table, contiguous;</li>
 *   <li>{@code cal} ({@code short[]}): per plan × room × day, the tariff index and the restriction
 *       set index side by side ({@code cal[((p*R+r)*D+d)*2]} and {@code +1});</li>
 *   <li>{@code masks} ({@code long[]}): allowed occupancies, plan channels, markets (256 bits,
 *       {@link Limits#MARKET_WORDS} words per plan), agent types and sale scopes, closed channels of
 *       each restriction set;</li>
 *   <li>inventory, kept apart because it changes with every booking: {@code allotment}
 *       ({@code short[L*D]}, one row per inventory line) and {@code bits} ({@code long[]}: hotel stop
 *       sales, room stop sales, then free sale and on request per line). An inventory update copies
 *       only these (see {@link #withInventory}).</li>
 *   <li>pools and uses (model v3 §3, §5): a line is a (pool, room, use) distribution; lines
 *       {@code [0, R)} are the house (pool 0, use 0 = any occupancy), so a hotel without pools has
 *       exactly the v2 inventory layout.</li>
 * </ul>
 * Packages, offers and cancellation tiers keep their own small arrays (absent for many hotels).
 * Fields are package-private and final: the engine reads them directly; nobody mutates them.
 */
public final class HotelSnapshot {

    // ---------------------------------------------------------------- packed layout
    static final int ROOM_STRIDE = 7;
    static final int RM_MIN_ADULTS = 0;
    static final int RM_MAX_ADULTS = 1;
    static final int RM_MAX_CHILDREN = 2;
    static final int RM_MAX_INFANTS = 3;
    static final int RM_MIN_OCC = 4;
    static final int RM_MAX_OCC = 5;
    static final int RM_INCLUDED = 6;

    static final int PLAN_STRIDE = 46;
    static final int PL_MODE = 0;
    static final int PL_COMMERCIAL = 1;
    static final int PL_SELL_FROM = 2;     // epoch minutes, [from, to)
    static final int PL_SELL_TO = 3;
    static final int PL_SLOTS = 4;
    static final int PL_TARIFFS = 5;        // absolute index of the plan's tariff table in hdr
    static final int PL_COMMISSION = 6;
    static final int PL_REFUNDABLE = 7;
    static final int PL_INFANT_PCT = 8;
    static final int PL_INFANT_FACTOR = 9;
    static final int PL_CHILD_PCT = 10;     // + band (MAX_BANDS)
    static final int PL_ADULT_FACTOR = 14;  // + position (5)
    static final int PL_CHILD_FACTOR = 19;  // + band * 2 + position (8)
    static final int PL_TARIFF_COUNT = 27;
    static final int PL_BLOCK_MIN = 28;     // absolute index in hdr of [room][board][block] minimums
    static final int PL_ROOM_ORDER = 29;    // absolute index in hdr of the rooms, cheapest first
    static final int PL_BOARD_ORDER = 30;   // absolute index in hdr of the boards, cheapest first
    static final int PL_CLIENT = 31;        // 0 = any client
    static final int PL_CLIENT_GROUP = 32;  // 0 = any client group
    static final int PL_POOL = 33;          // inventory pool the plan consumes (0 = house)
    static final int PL_SHARE = 34;         // share of the pool's units the plan may sell, bp (BP = all)
    static final int PL_POS_FLAGS = 35;     // positional plans: POS_PER_UNIT, POS_SINGLE_USE
    static final int PL_OWN_BANDS = 36;     // number of the plan's own child bands, 0 = the hotel's
    static final int PL_INFANT_MAX = 37;    // the plan's infant max age (-1 = none) when it has own bands
    static final int PL_BAND_TO = 38;       // + band (MAX_BANDS): last age of each own band
    static final int PL_MARKUP_MIN = 42;    // markup per stay, cents: minimum (0 = none)
    static final int PL_MARKUP_MAX = 43;    //   and maximum (0 = none)
    static final int PL_FX_PPM = 44;        // plan currency -> hotel currency, parts per million (10^6 = same)
    static final int PL_VAT_BP = 45;        // VAT charged on top of the selling price, bp (0 = taxes included)

    static final int POS_PER_UNIT = 1;
    static final int POS_SINGLE_USE = 2;

    static final int RS_STRIDE = 8;
    static final int RS_FLAGS = 0;
    static final int RS_MIN_LOS_ARRIVAL = 1;
    static final int RS_MAX_LOS_ARRIVAL = 2;
    static final int RS_LOS_MASK = 3;
    static final int RS_MIN_THROUGH = 4;
    static final int RS_MAX_THROUGH = 5;
    static final int RS_MIN_ADVANCE = 6;
    static final int RS_MAX_ADVANCE = 7;

    static final int POOL_BOUND_TO_HOUSE = 1;

    static final int RS_CLOSED = 1;
    static final int RS_CTA = 2;
    static final int RS_CTD = 4;
    static final int RS_HAS_CHANNELS = 8;

    private static final OfferType[] OFFER_TYPES = OfferType.values();
    private static final PenaltyType[] PENALTY_TYPES = PenaltyType.values();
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
    final int infantMaxAge;          // -1: no infants
    final byte[] bandFromAge;
    final byte[] bandToAge;

    // ---------------------------------------------------------------- packed contract
    final int[] hdr;
    final short[] cal;
    final long[] masks;
    final int planBase;              // hdr offset of plan 0
    final int rsBase;                // hdr offset of restriction set 0
    final int planOrderBase;         // hdr offset of the plans, cheapest first
    final int boundBlocks;           // 28-day blocks of the price lower bounds
    final int restrictionSets;
    final int maskPlanChannels;      // masks offset of plan channels
    final int maskPlanMarkets;       // MARKET_WORDS words per plan
    final int maskPlanAgentTypes;
    final int maskPlanSaleScopes;
    final int maskClosedChannels;    // masks offset of restriction set closed channels
    final short[] markupBp;          // [p*MAX_CHANNELS + channel]
    final int[] markupFixed;

    // ---------------------------------------------------------------- inventory (shared by plans)
    final short[] allotment;
    final long[] bits;
    final int bitsRoomStop;          // bits offsets; hotel stop sales start at 0
    final int bitsFreeSale;
    final int bitsOnRequest;

    // ---------------------------------------------------------------- pools and uses (model v3 §3, §5)
    final int lines;                 // inventory lines; [0, rooms) are the house lines (pool 0, use 0)
    final int pools;                 // pool 0 is the house
    final short[] lineRoom;
    final short[] lineUse;           // index into useMasks; use 0 = any occupancy (mask 0)
    final short[] lineFallback;      // line tried when this one cannot sell the stay, -1 = none
    final int[] poolRoomStart;       // [pool * rooms + room] -> first index in lineOrder (pools*rooms+1 entries)
    final short[] lineOrder;         // lines of each (pool, room), in matching order (specific uses first)
    final long[] useMasks;           // allowed (adults, children): bit 8*adults + children; 0 = any
    final byte[] poolFlags;          // POOL_BOUND_TO_HOUSE
    // offers v3 (model-v3 §9), one entry per benefit; markets: MARKET_WORDS per offer
    final short[] offGroup;
    final byte[] offWeekdays;
    final int[] offClient;
    final int[] offClientGroup;
    final long[] offAgentTypes;
    final long[] offSaleScopes;
    final long[] offMarkets;
    final int[] offPromo;
    final long[] offLoyalty;
    final byte[] offMinRooms;
    final byte[] offMaxRooms;
    final byte[] offMinGuests;
    final byte[] offMaxGuests;
    final byte[] offGuestType;
    final long[] offOccupancy;
    final byte[] offTarget;
    // model v3 phase 5: package amounts per band (MAX_BANDS per package), infant, per guest and stay,
    // room use, extra code (0 = mandatory); penalty type and payment methods per tier
    final int[] pkgPerBand;
    final int[] pkgPerInfant;
    final int[] pkgFlatPerGuest;
    final long[] pkgOccupancy;
    final int[] pkgExtra;
    final byte[] cxType;
    final long[] cxPayment;
    // derived on construction, not serialized: fast paths that keep v2-shaped data at v2 cost
    final boolean[] offPlain;        // the offer has no v3 condition: only the v2 checks apply
    final short[] poolRoomDirect;    // [pool * rooms + room] -> its first line if that line takes any occupancy, else -1
    final boolean[] lineSpecial;     // the line has a free-sale or on-request night somewhere in the horizon
    final boolean[] roomStops;       // the room has a stop-sale night somewhere in the horizon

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
    final int[] cxPlanStart;
    final byte[] cxFrom;
    final short[] cxDays;
    final int[] cxDate;
    final byte[] cxBasis;
    final int[] cxValue;
    final int taxCents;
    final int taxMinAge;
    final int taxMaxNights;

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

        // hdr: rooms | plans | restriction sets | tariff tables
        restrictionSets = a.rsFlags.length;
        planBase = rooms * ROOM_STRIDE;
        rsBase = planBase + plans * PLAN_STRIDE;
        int tariffBase = rsBase + restrictionSets * RS_STRIDE;
        int boundBase = tariffBase + a.tariffValues.length;
        int orderBase = boundBase + a.blockMin.length;
        boundBlocks = a.boundBlocks;
        planOrderBase = orderBase;
        hdr = new int[orderBase + plans + a.roomOrder.length + a.boardOrder.length];
        for (int r = 0; r < rooms; r++) {
            int o = r * ROOM_STRIDE;
            hdr[o + RM_MIN_ADULTS] = a.minAdults[r];
            hdr[o + RM_MAX_ADULTS] = a.maxAdults[r];
            hdr[o + RM_MAX_CHILDREN] = a.maxChildren[r];
            hdr[o + RM_MAX_INFANTS] = a.maxInfants[r];
            hdr[o + RM_MIN_OCC] = a.minOccupancy[r];
            hdr[o + RM_MAX_OCC] = a.maxOccupancy[r];
            hdr[o + RM_INCLUDED] = a.includedAdults[r];
        }
        for (int p = 0; p < plans; p++) {
            int o = planBase + p * PLAN_STRIDE;
            hdr[o + PL_MODE] = a.planMode[p];
            hdr[o + PL_COMMERCIAL] = a.planCommercial[p];
            hdr[o + PL_SELL_FROM] = a.planSellFrom[p];
            hdr[o + PL_SELL_TO] = a.planSellTo[p];
            hdr[o + PL_SLOTS] = a.planSlots[p];
            hdr[o + PL_TARIFFS] = tariffBase + a.tariffOffset[p];
            hdr[o + PL_COMMISSION] = a.planCommissionBp[p];
            hdr[o + PL_REFUNDABLE] = a.planRefundable[p] ? 1 : 0;
            hdr[o + PL_INFANT_PCT] = a.infantPct[p];
            hdr[o + PL_INFANT_FACTOR] = a.infantFactor[p];
            for (int band = 0; band < Limits.MAX_BANDS; band++) {
                hdr[o + PL_CHILD_PCT + band] = a.childPct[p * Limits.MAX_BANDS + band];
                hdr[o + PL_CHILD_FACTOR + band * 2] = a.childFactor[(p * Limits.MAX_BANDS + band) * 2];
                hdr[o + PL_CHILD_FACTOR + band * 2 + 1] = a.childFactor[(p * Limits.MAX_BANDS + band) * 2 + 1];
            }
            for (int pos = 0; pos < 5; pos++) {
                hdr[o + PL_ADULT_FACTOR + pos] = a.adultFactor[p * 5 + pos];
            }
            hdr[o + PL_TARIFF_COUNT] = a.tariffCount[p];
            hdr[o + PL_BLOCK_MIN] = boundBase + p * rooms * boards * boundBlocks;
            hdr[o + PL_ROOM_ORDER] = orderBase + plans + p * rooms;
            hdr[o + PL_BOARD_ORDER] = orderBase + plans + plans * rooms + p * boards;
            hdr[o + PL_CLIENT] = a.planClient[p];
            hdr[o + PL_CLIENT_GROUP] = a.planClientGroup[p];
            hdr[o + PL_POOL] = a.planPool[p];
            hdr[o + PL_SHARE] = a.planShare[p];
            hdr[o + PL_POS_FLAGS] = a.planPosFlags[p];
            hdr[o + PL_MARKUP_MIN] = a.planMarkupMin[p];
            hdr[o + PL_MARKUP_MAX] = a.planMarkupMax[p];
            hdr[o + PL_FX_PPM] = a.planFxPpm[p];
            hdr[o + PL_VAT_BP] = a.planVatBp[p];
            hdr[o + PL_OWN_BANDS] = a.planBandCount[p];
            hdr[o + PL_INFANT_MAX] = a.planInfantMax[p];
            for (int band = 0; band < Limits.MAX_BANDS; band++) {
                hdr[o + PL_BAND_TO + band] = a.planBandTo[p * Limits.MAX_BANDS + band];
            }
        }
        for (int s = 0; s < restrictionSets; s++) {
            int o = rsBase + s * RS_STRIDE;
            hdr[o + RS_FLAGS] = a.rsFlags[s] | (a.rsClosedChannels[s] != 0 ? RS_HAS_CHANNELS : 0);
            hdr[o + RS_MIN_LOS_ARRIVAL] = a.rsMinLosArrival[s];
            hdr[o + RS_MAX_LOS_ARRIVAL] = a.rsMaxLosArrival[s];
            hdr[o + RS_LOS_MASK] = a.rsLosMask[s] & 0xFF;
            hdr[o + RS_MIN_THROUGH] = a.rsMinThrough[s];
            hdr[o + RS_MAX_THROUGH] = a.rsMaxThrough[s];
            hdr[o + RS_MIN_ADVANCE] = a.rsMinAdvance[s];
            hdr[o + RS_MAX_ADVANCE] = a.rsMaxAdvance[s];
        }
        System.arraycopy(a.tariffValues, 0, hdr, tariffBase, a.tariffValues.length);
        System.arraycopy(a.blockMin, 0, hdr, boundBase, a.blockMin.length);
        System.arraycopy(a.planOrder, 0, hdr, orderBase, plans);
        System.arraycopy(a.roomOrder, 0, hdr, orderBase + plans, a.roomOrder.length);
        System.arraycopy(a.boardOrder, 0, hdr, orderBase + plans + a.roomOrder.length, a.boardOrder.length);

        // cal: tariff and restriction indexes side by side
        int cells = plans * rooms * days;
        cal = new short[cells * 2];
        for (int i = 0; i < cells; i++) {
            cal[2 * i] = a.tariffIndex[i];
            cal[2 * i + 1] = a.restrictionIndex[i];
        }

        // masks: allowed occupancy | plan channels | plan markets | agent types | sale scopes | closed channels per set
        maskPlanChannels = rooms;
        maskPlanMarkets = rooms + plans;
        maskPlanAgentTypes = maskPlanMarkets + plans * Limits.MARKET_WORDS;
        maskPlanSaleScopes = maskPlanAgentTypes + plans;
        maskClosedChannels = maskPlanSaleScopes + plans;
        masks = new long[maskClosedChannels + restrictionSets];
        System.arraycopy(a.allowedOccupancy, 0, masks, 0, rooms);
        System.arraycopy(a.planChannels, 0, masks, maskPlanChannels, plans);
        System.arraycopy(a.planMarkets, 0, masks, maskPlanMarkets, plans * Limits.MARKET_WORDS);
        System.arraycopy(a.planAgentTypes, 0, masks, maskPlanAgentTypes, plans);
        System.arraycopy(a.planSaleScopes, 0, masks, maskPlanSaleScopes, plans);
        System.arraycopy(a.rsClosedChannels, 0, masks, maskClosedChannels, restrictionSets);
        markupBp = a.markupBp;
        markupFixed = a.markupFixed;

        // inventory: lines [0, rooms) are the house; with no pools this is the v2 layout
        lines = a.lines;
        pools = a.pools;
        allotment = a.allotment;
        bitsRoomStop = words;
        bitsFreeSale = words + rooms * words;
        bitsOnRequest = bitsFreeSale + lines * words;
        bits = new long[bitsOnRequest + lines * words];
        System.arraycopy(a.hotelStopSales, 0, bits, 0, words);
        System.arraycopy(a.roomStopSales, 0, bits, bitsRoomStop, rooms * words);
        System.arraycopy(a.freeSale, 0, bits, bitsFreeSale, lines * words);
        System.arraycopy(a.onRequest, 0, bits, bitsOnRequest, lines * words);
        lineRoom = a.lineRoom;
        lineUse = a.lineUse;
        lineFallback = a.lineFallback;
        poolRoomStart = a.poolRoomStart;
        lineOrder = a.lineOrder;
        useMasks = a.useMasks;
        poolFlags = a.poolFlags;
        offGroup = a.offGroup;
        offWeekdays = a.offWeekdays;
        offClient = a.offClient;
        offClientGroup = a.offClientGroup;
        offAgentTypes = a.offAgentTypes;
        offSaleScopes = a.offSaleScopes;
        offMarkets = a.offMarkets;
        offPromo = a.offPromo;
        offLoyalty = a.offLoyalty;
        offMinRooms = a.offMinRooms;
        offMaxRooms = a.offMaxRooms;
        offMinGuests = a.offMinGuests;
        offMaxGuests = a.offMaxGuests;
        offGuestType = a.offGuestType;
        offOccupancy = a.offOccupancy;
        offTarget = a.offTarget;
        pkgPerBand = a.pkgPerBand;
        pkgPerInfant = a.pkgPerInfant;
        pkgFlatPerGuest = a.pkgFlatPerGuest;
        pkgOccupancy = a.pkgOccupancy;
        pkgExtra = a.pkgExtra;
        cxType = a.cxType;
        cxPayment = a.cxPayment;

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
        offPlain = plainOffers();
        poolRoomDirect = directLines();
        lineSpecial = lineSpecial(bits);
        roomStops = roomStops(bits);
    }

    /** Copy-on-write of the inventory only: every contract array is shared with {@code base}. */
    private HotelSnapshot(HotelSnapshot base, short[] allotment, long[] bits) {
        hotelId = base.hotelId;
        destinationId = base.destinationId;
        firstDay = base.firstDay;
        days = base.days;
        rooms = base.rooms;
        boards = base.boards;
        plans = base.plans;
        words = base.words;
        currency = base.currency;
        infantMaxAge = base.infantMaxAge;
        bandFromAge = base.bandFromAge;
        bandToAge = base.bandToAge;
        hdr = base.hdr;
        cal = base.cal;
        masks = base.masks;
        planBase = base.planBase;
        rsBase = base.rsBase;
        planOrderBase = base.planOrderBase;
        boundBlocks = base.boundBlocks;
        restrictionSets = base.restrictionSets;
        maskPlanChannels = base.maskPlanChannels;
        maskPlanMarkets = base.maskPlanMarkets;
        maskPlanAgentTypes = base.maskPlanAgentTypes;
        maskPlanSaleScopes = base.maskPlanSaleScopes;
        maskClosedChannels = base.maskClosedChannels;
        markupBp = base.markupBp;
        markupFixed = base.markupFixed;
        this.allotment = allotment;
        this.bits = bits;
        bitsRoomStop = base.bitsRoomStop;
        bitsFreeSale = base.bitsFreeSale;
        bitsOnRequest = base.bitsOnRequest;
        lines = base.lines;
        pools = base.pools;
        lineRoom = base.lineRoom;
        lineUse = base.lineUse;
        lineFallback = base.lineFallback;
        poolRoomStart = base.poolRoomStart;
        lineOrder = base.lineOrder;
        useMasks = base.useMasks;
        poolFlags = base.poolFlags;
        offGroup = base.offGroup;
        offWeekdays = base.offWeekdays;
        offClient = base.offClient;
        offClientGroup = base.offClientGroup;
        offAgentTypes = base.offAgentTypes;
        offSaleScopes = base.offSaleScopes;
        offMarkets = base.offMarkets;
        offPromo = base.offPromo;
        offLoyalty = base.offLoyalty;
        offMinRooms = base.offMinRooms;
        offMaxRooms = base.offMaxRooms;
        offMinGuests = base.offMinGuests;
        offMaxGuests = base.offMaxGuests;
        offGuestType = base.offGuestType;
        offOccupancy = base.offOccupancy;
        offTarget = base.offTarget;
        pkgPerBand = base.pkgPerBand;
        pkgPerInfant = base.pkgPerInfant;
        pkgFlatPerGuest = base.pkgFlatPerGuest;
        pkgOccupancy = base.pkgOccupancy;
        offPlain = base.offPlain;
        poolRoomDirect = base.poolRoomDirect;
        pkgExtra = base.pkgExtra;
        cxType = base.cxType;
        cxPayment = base.cxPayment;
        pkgPlans = base.pkgPlans;
        pkgRooms = base.pkgRooms;
        pkgBoards = base.pkgBoards;
        pkgFrom = base.pkgFrom;
        pkgTo = base.pkgTo;
        pkgRhythm = base.pkgRhythm;
        pkgWeekdays = base.pkgWeekdays;
        pkgPerRoom = base.pkgPerRoom;
        pkgPerAdult = base.pkgPerAdult;
        pkgPerChild = base.pkgPerChild;
        pkgFlat = base.pkgFlat;
        offType = base.offType;
        offEffect = base.offEffect;
        offCombinable = base.offCombinable;
        offPlans = base.offPlans;
        offRooms = base.offRooms;
        offBoards = base.offBoards;
        offChannels = base.offChannels;
        offBookFrom = base.offBookFrom;
        offBookTo = base.offBookTo;
        offTravelFrom = base.offTravelFrom;
        offTravelTo = base.offTravelTo;
        offMinNights = base.offMinNights;
        offMaxNights = base.offMaxNights;
        offMinAdvance = base.offMinAdvance;
        offMaxAdvance = base.offMaxAdvance;
        offValue = base.offValue;
        offStay = base.offStay;
        offPay = base.offPay;
        cxPlanStart = base.cxPlanStart;
        cxFrom = base.cxFrom;
        cxDays = base.cxDays;
        cxDate = base.cxDate;
        cxBasis = base.cxBasis;
        cxValue = base.cxValue;
        taxCents = base.taxCents;
        taxMinAge = base.taxMinAge;
        taxMaxNights = base.taxMaxNights;
        lineSpecial = lineSpecial(bits);                // the inventory changed: recomputed (lines × words)
        roomStops = roomStops(bits);
    }

    /**
     * New snapshot with a changed inventory, sharing every contract array with this one: the cheap
     * copy-on-write path for bookings, allotment changes and stop sales (a few KB per update).
     * The arrays passed in become owned by the snapshot.
     */
    HotelSnapshot withInventory(short[] allotment, long[] bits) {
        return new HotelSnapshot(this, allotment, bits);
    }

    /** Applies an inventory decoded from the wire (it must be for this hotel and its shape). */
    public HotelSnapshot withInventory(SnapshotCodec.Inventory inventory) {
        if (inventory.hotelId != hotelId || inventory.allotment.length != allotment.length || inventory.bits.length != bits.length) {
            throw new IllegalArgumentException("inventory does not match hotel " + hotelId);
        }
        return withInventory(inventory.allotment, inventory.bits);
    }

    /** Allotment of a room set to {@code units} for epoch days {@code [from, to)} (clipped to the horizon). */
    public HotelSnapshot withAllotment(int room, int from, int to, int units) {
        short[] a = allotment.clone();
        int f = Math.max(0, from - firstDay);
        int t = Math.min(days, to - firstDay);
        for (int d = f; d < t; d++) {
            a[room * days + d] = (short) Math.max(0, Math.min(Limits.MAX_ALLOTMENT, units));
        }
        return withInventory(a, bits);
    }

    /** Allotment of a room changed by {@code delta} (a booking: negative) for epoch days {@code [from, to)}. */
    public HotelSnapshot withAllotmentDelta(int room, int from, int to, int delta) {
        short[] a = allotment.clone();
        int f = Math.max(0, from - firstDay);
        int t = Math.min(days, to - firstDay);
        for (int d = f; d < t; d++) {
            int i = room * days + d;
            a[i] = (short) Math.max(0, Math.min(Limits.MAX_ALLOTMENT, a[i] + delta));
        }
        return withInventory(a, bits);
    }

    /**
     * Availability after bookings (phase 5): the allotment minus {@code used[line * days() + dayIndex]}
     * (units sold plus held), clamped at 0, in one copy. {@code used} has {@code lines() * days()}
     * entries, or {@code rooms() * days()} for the house lines only; the contract allotment is the
     * snapshot this is called on.
     */
    public HotelSnapshot minusUsage(int[] used) {
        if (used.length != allotment.length && used.length != rooms * days) {
            throw new IllegalArgumentException("usage does not match hotel " + hotelId);
        }
        short[] a = allotment.clone();
        for (int i = 0; i < used.length; i++) {
            if (used[i] != 0) {
                a[i] = (short) Math.max(0, Math.min(Limits.MAX_ALLOTMENT, a[i] - used[i]));
            }
        }
        return withInventory(a, bits);
    }

    /** Allotment of an inventory line changed by {@code delta} (a booking: negative) for epoch days {@code [from, to)}. */
    public HotelSnapshot withLineAllotmentDelta(int line, int from, int to, int delta) {
        if (line < 0 || line >= lines) {
            throw new IllegalArgumentException("line out of range");
        }
        return withAllotmentDelta(line, from, to, delta);
    }

    /** Hotel ({@code room} = -1) or room stop sales on or off for epoch days {@code [from, to)}. */
    public HotelSnapshot withStopSales(int room, int from, int to, boolean stopped) {
        long[] b = bits.clone();
        int base = room < 0 ? 0 : bitsRoomStop + room * words;
        int f = Math.max(0, from - firstDay);
        int t = Math.min(days, to - firstDay);
        for (int d = f; d < t; d++) {
            Bits.set(b, base, d, stopped);
        }
        return withInventory(allotment, b);
    }

    // ---------------------------------------------------------------- binary format (SnapshotCodec)
    // generated from the field list above: write and read keep the same order by construction

    void writeTo(SnapshotCodec.Out out) {
        out.writeInt(hotelId);
        out.writeInt(destinationId);
        out.writeInt(firstDay);
        out.writeInt(days);
        out.writeInt(rooms);
        out.writeInt(boards);
        out.writeInt(plans);
        out.writeInt(words);
        out.writeString(currency);
        out.writeInt(infantMaxAge);
        out.writeBytes(bandFromAge);
        out.writeBytes(bandToAge);
        out.writeInts(hdr);
        out.writeShorts(cal);
        out.writeLongs(masks);
        out.writeInt(planBase);
        out.writeInt(rsBase);
        out.writeInt(planOrderBase);
        out.writeInt(boundBlocks);
        out.writeInt(restrictionSets);
        out.writeInt(maskPlanChannels);
        out.writeInt(maskPlanMarkets);
        out.writeInt(maskPlanAgentTypes);
        out.writeInt(maskPlanSaleScopes);
        out.writeInt(maskClosedChannels);
        out.writeShorts(markupBp);
        out.writeInts(markupFixed);
        out.writeShorts(allotment);
        out.writeLongs(bits);
        out.writeInt(bitsRoomStop);
        out.writeInt(bitsFreeSale);
        out.writeInt(bitsOnRequest);
        out.writeLongs(pkgPlans);
        out.writeLongs(pkgRooms);
        out.writeBytes(pkgBoards);
        out.writeInts(pkgFrom);
        out.writeInts(pkgTo);
        out.writeBytes(pkgRhythm);
        out.writeBytes(pkgWeekdays);
        out.writeInts(pkgPerRoom);
        out.writeInts(pkgPerAdult);
        out.writeInts(pkgPerChild);
        out.writeInts(pkgFlat);
        out.writeBytes(offType);
        out.writeBytes(offEffect);
        out.writeBooleans(offCombinable);
        out.writeLongs(offPlans);
        out.writeLongs(offRooms);
        out.writeBytes(offBoards);
        out.writeLongs(offChannels);
        out.writeInts(offBookFrom);
        out.writeInts(offBookTo);
        out.writeInts(offTravelFrom);
        out.writeInts(offTravelTo);
        out.writeBytes(offMinNights);
        out.writeBytes(offMaxNights);
        out.writeShorts(offMinAdvance);
        out.writeShorts(offMaxAdvance);
        out.writeInts(offValue);
        out.writeBytes(offStay);
        out.writeBytes(offPay);
        out.writeInts(cxPlanStart);
        out.writeBytes(cxFrom);
        out.writeShorts(cxDays);
        out.writeInts(cxDate);
        out.writeBytes(cxBasis);
        out.writeInts(cxValue);
        out.writeInt(taxCents);
        out.writeInt(taxMinAge);
        out.writeInt(taxMaxNights);
        out.writeInt(lines);
        out.writeInt(pools);
        out.writeShorts(lineRoom);
        out.writeShorts(lineUse);
        out.writeShorts(lineFallback);
        out.writeInts(poolRoomStart);
        out.writeShorts(lineOrder);
        out.writeLongs(useMasks);
        out.writeBytes(poolFlags);
        out.writeShorts(offGroup);
        out.writeBytes(offWeekdays);
        out.writeInts(offClient);
        out.writeInts(offClientGroup);
        out.writeLongs(offAgentTypes);
        out.writeLongs(offSaleScopes);
        out.writeLongs(offMarkets);
        out.writeInts(offPromo);
        out.writeLongs(offLoyalty);
        out.writeBytes(offMinRooms);
        out.writeBytes(offMaxRooms);
        out.writeBytes(offMinGuests);
        out.writeBytes(offMaxGuests);
        out.writeBytes(offGuestType);
        out.writeLongs(offOccupancy);
        out.writeBytes(offTarget);
        out.writeInts(pkgPerBand);
        out.writeInts(pkgPerInfant);
        out.writeInts(pkgFlatPerGuest);
        out.writeLongs(pkgOccupancy);
        out.writeInts(pkgExtra);
        out.writeBytes(cxType);
        out.writeLongs(cxPayment);
    }

    HotelSnapshot(SnapshotCodec.In in) {
        hotelId = in.readInt();
        destinationId = in.readInt();
        firstDay = in.readInt();
        days = in.readInt();
        rooms = in.readInt();
        boards = in.readInt();
        plans = in.readInt();
        words = in.readInt();
        currency = in.readString();
        infantMaxAge = in.readInt();
        bandFromAge = in.readBytes();
        bandToAge = in.readBytes();
        hdr = in.readInts();
        cal = in.readShorts();
        masks = in.readLongs();
        planBase = in.readInt();
        rsBase = in.readInt();
        planOrderBase = in.readInt();
        boundBlocks = in.readInt();
        restrictionSets = in.readInt();
        maskPlanChannels = in.readInt();
        maskPlanMarkets = in.readInt();
        maskPlanAgentTypes = in.readInt();
        maskPlanSaleScopes = in.readInt();
        maskClosedChannels = in.readInt();
        markupBp = in.readShorts();
        markupFixed = in.readInts();
        allotment = in.readShorts();
        bits = in.readLongs();
        bitsRoomStop = in.readInt();
        bitsFreeSale = in.readInt();
        bitsOnRequest = in.readInt();
        pkgPlans = in.readLongs();
        pkgRooms = in.readLongs();
        pkgBoards = in.readBytes();
        pkgFrom = in.readInts();
        pkgTo = in.readInts();
        pkgRhythm = in.readBytes();
        pkgWeekdays = in.readBytes();
        pkgPerRoom = in.readInts();
        pkgPerAdult = in.readInts();
        pkgPerChild = in.readInts();
        pkgFlat = in.readInts();
        offType = in.readBytes();
        offEffect = in.readBytes();
        offCombinable = in.readBooleans();
        offPlans = in.readLongs();
        offRooms = in.readLongs();
        offBoards = in.readBytes();
        offChannels = in.readLongs();
        offBookFrom = in.readInts();
        offBookTo = in.readInts();
        offTravelFrom = in.readInts();
        offTravelTo = in.readInts();
        offMinNights = in.readBytes();
        offMaxNights = in.readBytes();
        offMinAdvance = in.readShorts();
        offMaxAdvance = in.readShorts();
        offValue = in.readInts();
        offStay = in.readBytes();
        offPay = in.readBytes();
        cxPlanStart = in.readInts();
        cxFrom = in.readBytes();
        cxDays = in.readShorts();
        cxDate = in.readInts();
        cxBasis = in.readBytes();
        cxValue = in.readInts();
        taxCents = in.readInt();
        taxMinAge = in.readInt();
        taxMaxNights = in.readInt();
        lines = in.readInt();
        pools = in.readInt();
        lineRoom = in.readShorts();
        lineUse = in.readShorts();
        lineFallback = in.readShorts();
        poolRoomStart = in.readInts();
        lineOrder = in.readShorts();
        useMasks = in.readLongs();
        poolFlags = in.readBytes();
        offGroup = in.readShorts();
        offWeekdays = in.readBytes();
        offClient = in.readInts();
        offClientGroup = in.readInts();
        offAgentTypes = in.readLongs();
        offSaleScopes = in.readLongs();
        offMarkets = in.readLongs();
        offPromo = in.readInts();
        offLoyalty = in.readLongs();
        offMinRooms = in.readBytes();
        offMaxRooms = in.readBytes();
        offMinGuests = in.readBytes();
        offMaxGuests = in.readBytes();
        offGuestType = in.readBytes();
        offOccupancy = in.readLongs();
        offTarget = in.readBytes();
        pkgPerBand = in.readInts();
        pkgPerInfant = in.readInts();
        pkgFlatPerGuest = in.readInts();
        pkgOccupancy = in.readLongs();
        pkgExtra = in.readInts();
        cxType = in.readBytes();
        cxPayment = in.readLongs();
        offPlain = plainOffers();
        poolRoomDirect = directLines();
        lineSpecial = lineSpecial(bits);
        roomStops = roomStops(bits);
    }

    private boolean[] lineSpecial(long[] bits) {
        boolean[] special = new boolean[Math.max(0, lines)];
        for (int line = 0; line < special.length; line++) {
            special[line] = anyWord(bits, bitsFreeSale + (long) line * words) || anyWord(bits, bitsOnRequest + (long) line * words);
        }
        return special;
    }

    private boolean[] roomStops(long[] bits) {
        boolean[] stops = new boolean[Math.max(0, rooms)];
        for (int r = 0; r < stops.length; r++) {
            stops[r] = anyWord(bits, bitsRoomStop + (long) r * words);
        }
        return stops;
    }

    /** Any bit set in the {@code words} words from {@code base}; true (the slow, checked path) when out of range. */
    private boolean anyWord(long[] bits, long base) {   // long: a corrupt words must not overflow
        if (base < 0 || words < 0 || base + words > bits.length) {
            return true;
        }
        for (int k = 0; k < words; k++) {
            if (bits[(int) base + k] != 0) {
                return true;
            }
        }
        return false;
    }

    /** Offers whose v3 conditions are all at their defaults (any client, audience, guests, promo, loyalty). */
    private boolean[] plainOffers() {
        int n = offClient.length;
        boolean[] plain = new boolean[n];
        if (offClientGroup.length != n || offAgentTypes.length != n || offSaleScopes.length != n || offPromo.length != n
                || offLoyalty.length != n || offMinRooms.length != n || offMaxRooms.length != n || offMinGuests.length != n
                || offMaxGuests.length != n || offGuestType.length != n || offOccupancy.length != n) {
            return plain;                               // malformed: validate() rejects it
        }
        for (int o = 0; o < n; o++) {
            boolean markets = true;
            for (int k = 0; k < Limits.MARKET_WORDS && markets; k++) {
                int at = o * Limits.MARKET_WORDS + k;
                markets = at < offMarkets.length && offMarkets[at] == -1L;
            }
            plain[o] = markets && offClient[o] == 0 && offClientGroup[o] == 0 && offAgentTypes[o] == -1L
                    && offSaleScopes[o] == -1L && offPromo[o] == 0 && offLoyalty[o] == -1L
                    && offMinRooms[o] == 0 && offMaxRooms[o] == 0 && offMinGuests[o] == 0 && offMaxGuests[o] == 0
                    && offGuestType[o] == 0 && offOccupancy[o] == 0;
        }
        return plain;
    }

    /**
     * Per (pool, room), the line {@code Rules.matchingLine} returns for every occupancy when the first
     * line in matching order takes any occupancy; -1 when the use must be looked up. Defensive on
     * malformed input: {@link #validate} rejects it afterwards.
     */
    private short[] directLines() {
        int n = Math.max(0, poolRoomStart.length - 1);
        short[] direct = new short[n];
        for (int at = 0; at < n; at++) {
            direct[at] = -1;
            int k = poolRoomStart[at];
            if (k >= 0 && k < poolRoomStart[at + 1] && k < lineOrder.length) {
                int line = lineOrder[k];
                if (line >= 0 && line < lineUse.length) {
                    int use = lineUse[line];
                    if (use >= 0 && use < useMasks.length && useMasks[use] == 0) {
                        direct[at] = (short) line;
                    }
                }
            }
        }
        return direct;
    }

    // ---------------------------------------------------------------- index helpers (package)

    int room(int r, int field) {
        return hdr[r * ROOM_STRIDE + field];
    }

    int plan(int p, int field) {
        return hdr[planBase + p * PLAN_STRIDE + field];
    }

    int rs(int set, int field) {
        return hdr[rsBase + set * RS_STRIDE + field];
    }

    int tariffIndexAt(int p, int r, int d) {
        return cal[((p * rooms + r) * days + d) * 2];
    }

    int restrictionSetAt(int p, int r, int d) {
        return cal[((p * rooms + r) * days + d) * 2 + 1];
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
        return room(room, RM_MIN_ADULTS);
    }

    public int maxAdults(int room) {
        return room(room, RM_MAX_ADULTS);
    }

    public int maxChildren(int room) {
        return room(room, RM_MAX_CHILDREN);
    }

    public int maxInfants(int room) {
        return room(room, RM_MAX_INFANTS);
    }

    public int minOccupancy(int room) {
        return room(room, RM_MIN_OCC);
    }

    public int maxOccupancy(int room) {
        return room(room, RM_MAX_OCC);
    }

    public int includedAdults(int room) {
        return room(room, RM_INCLUDED);
    }

    public long allowedOccupancy(int room) {
        return masks[room];
    }

    // ---------------------------------------------------------------- inventory

    public int allotment(int room, int day) {
        return allotment[room * days + day];
    }

    public InventoryMode inventoryMode(int room, int day) {
        if (Bits.get(bits, bitsFreeSale + room * words, day)) {
            return InventoryMode.FREE_SALE;
        }
        return Bits.get(bits, bitsOnRequest + room * words, day) ? InventoryMode.ON_REQUEST : InventoryMode.ALLOTMENT;
    }

    /** Inventory lines: {@code [0, rooms())} are the house lines of each room. */
    public int lines() {
        return lines;
    }

    public int pools() {
        return pools;
    }

    public int uses() {
        return useMasks.length;
    }

    /** Occupancies a use allows (bit {@code 8*adults + children}); 0 = any. Use 0 is always "any". */
    public long useMask(int use) {
        return useMasks[use];
    }

    public int lineRoom(int line) {
        return lineRoom[line];
    }

    public int lineUse(int line) {
        return lineUse[line];
    }

    public int linePool(int line) {
        for (int p = 0; p < pools; p++) {
            for (int k = poolRoomStart[p * rooms]; k < poolRoomStart[(p + 1) * rooms]; k++) {
                if (lineOrder[k] == line) {
                    return p;
                }
            }
        }
        throw new IllegalStateException("line " + line + " in no pool");
    }

    /** Line tried when {@code line} cannot sell the stay, or -1. */
    public int lineFallback(int line) {
        return lineFallback[line];
    }

    /** Lines of a pool and room in matching order (specific uses first). */
    public int[] poolRoomLines(int pool, int room) {
        int from = poolRoomStart[pool * rooms + room];
        int to = poolRoomStart[pool * rooms + room + 1];
        int[] out = new int[to - from];
        for (int k = from; k < to; k++) {
            out[k - from] = lineOrder[k];
        }
        return out;
    }

    public boolean poolBoundToHouse(int pool) {
        return (poolFlags[pool] & POOL_BOUND_TO_HOUSE) != 0;
    }

    public int lineAllotment(int line, int day) {
        return allotment[line * days + day];
    }

    public InventoryMode lineInventoryMode(int line, int day) {
        if (Bits.get(bits, bitsFreeSale + line * words, day)) {
            return InventoryMode.FREE_SALE;
        }
        return Bits.get(bits, bitsOnRequest + line * words, day) ? InventoryMode.ON_REQUEST : InventoryMode.ALLOTMENT;
    }

    public boolean roomStopSales(int room, int day) {
        return Bits.get(bits, bitsRoomStop + room * words, day);
    }

    public boolean stopSales(int day) {
        return Bits.get(bits, 0, day);
    }

    // ---------------------------------------------------------------- plans

    public PricingMode pricingMode(int plan) {
        return MODES[plan(plan, PL_MODE)];
    }

    public CommercialModel commercialModel(int plan) {
        return COMMERCIAL[plan(plan, PL_COMMERCIAL)];
    }

    public long planChannels(int plan) {
        return masks[maskPlanChannels + plan];
    }

    /** Markets {@code 64*word .. 64*word+63} the plan is sold to ({@code word} in {@code [0, MARKET_WORDS)}). */
    public long planMarkets(int plan, int word) {
        return masks[maskPlanMarkets + plan * Limits.MARKET_WORDS + word];
    }

    public long planAgentTypes(int plan) {
        return masks[maskPlanAgentTypes + plan];
    }

    public long planSaleScopes(int plan) {
        return masks[maskPlanSaleScopes + plan];
    }

    /** Inventory pool the plan sells from (0 = house). */
    public int planPool(int plan) {
        return plan(plan, PL_POOL);
    }

    /** Share of its pool's units the plan may sell, basis points ({@link Money#BP} = all). */
    public int planShareBp(int plan) {
        return plan(plan, PL_SHARE);
    }

    /** Positional plans: priced per unit (true) or per person. */
    public boolean positionalPerUnit(int plan) {
        return (plan(plan, PL_POS_FLAGS) & POS_PER_UNIT) != 0;
    }

    /** Positional plans: a single adult pays the single-use slot. */
    public boolean positionalSingleUse(int plan) {
        return (plan(plan, PL_POS_FLAGS) & POS_SINGLE_USE) != 0;
    }

    /** Child bands of the plan itself, 0 = it uses the hotel's. */
    public int planBands(int plan) {
        return plan(plan, PL_OWN_BANDS);
    }

    public int planInfantMaxAge(int plan) {
        return plan(plan, PL_INFANT_MAX);
    }

    public int planBandToAge(int plan, int band) {
        return plan(plan, PL_BAND_TO + band);
    }

    /** Client the plan is reserved to; 0 = any client. */
    public int planClient(int plan) {
        return plan(plan, PL_CLIENT);
    }

    /** Client group the plan is reserved to; 0 = any group. */
    public int planClientGroup(int plan) {
        return plan(plan, PL_CLIENT_GROUP);
    }

    /** Sell window, epoch minutes {@code [from, to)}; unbounded ends are MIN/MAX_VALUE. */
    public int planSellFromMinute(int plan) {
        return plan(plan, PL_SELL_FROM);
    }

    public int planSellToMinute(int plan) {
        return plan(plan, PL_SELL_TO);
    }

    /** First booking day touched by the sell window (MIN_VALUE if unbounded). */
    public int planSellFrom(int plan) {
        int m = planSellFromMinute(plan);
        return m == Integer.MIN_VALUE ? m : Math.floorDiv(m, Limits.MINUTES_PER_DAY);
    }

    /** Day after the last booking day touched by the sell window (MAX_VALUE if unbounded). */
    public int planSellTo(int plan) {
        int m = planSellToMinute(plan);
        return m == Integer.MAX_VALUE ? m : Math.floorDiv(m + Limits.MINUTES_PER_DAY - 1, Limits.MINUTES_PER_DAY);
    }

    public int commissionBp(int plan) {
        return plan(plan, PL_COMMISSION);
    }

    public int markupBp(int plan, int channel) {
        return markupBp[plan * Limits.MAX_CHANNELS + channel];
    }

    public int markupFixedCents(int plan, int channel) {
        return markupFixed[plan * Limits.MAX_CHANNELS + channel];
    }

    public int childPct(int plan, int band) {
        return plan(plan, PL_CHILD_PCT + band);
    }

    public int infantPct(int plan) {
        return plan(plan, PL_INFANT_PCT);
    }

    public int adultFactor(int plan, int position) {
        return plan(plan, PL_ADULT_FACTOR + position);
    }

    public int childFactor(int plan, int band, int position) {
        return plan(plan, PL_CHILD_FACTOR + band * 2 + position);
    }

    public int infantFactor(int plan) {
        return plan(plan, PL_INFANT_FACTOR);
    }

    public boolean refundable(int plan) {
        return plan(plan, PL_REFUNDABLE) != 0;
    }

    /** Number of price slots per board in this plan's tariffs. */
    public int slots(int plan) {
        return plan(plan, PL_SLOTS);
    }

    /** Distinct tariffs of a plan (dictionary size, including the empty tariff 0). */
    public int tariffs(int plan) {
        return plan(plan, PL_TARIFF_COUNT);
    }

    /** Price slot of a plan, room, board and day, in cents (0 = not for sale on the main slot). */
    public int price(int plan, int room, int board, int day, int slot) {
        int slots = plan(plan, PL_SLOTS);
        return hdr[plan(plan, PL_TARIFFS) + (tariffIndexAt(plan, room, day) * boards + board) * slots + slot];
    }

    // ---------------------------------------------------------------- restrictions

    /** Distinct restriction sets of the hotel (dictionary size, including the open set 0). */
    public int restrictionSets() {
        return restrictionSets;
    }

    public boolean closed(int plan, int room, int day) {
        return (rs(restrictionSetAt(plan, room, day), RS_FLAGS) & RS_CLOSED) != 0;
    }

    public boolean closedToArrival(int plan, int room, int day) {
        return (rs(restrictionSetAt(plan, room, day), RS_FLAGS) & RS_CTA) != 0;
    }

    public boolean closedToDeparture(int plan, int room, int day) {
        return (rs(restrictionSetAt(plan, room, day), RS_FLAGS) & RS_CTD) != 0;
    }

    public long closedChannels(int plan, int room, int day) {
        return masks[maskClosedChannels + restrictionSetAt(plan, room, day)];
    }

    public int minLosArrival(int plan, int room, int day) {
        return rs(restrictionSetAt(plan, room, day), RS_MIN_LOS_ARRIVAL);
    }

    public int maxLosArrival(int plan, int room, int day) {
        return rs(restrictionSetAt(plan, room, day), RS_MAX_LOS_ARRIVAL);
    }

    public int losNotAvailable(int plan, int room, int day) {
        return rs(restrictionSetAt(plan, room, day), RS_LOS_MASK);
    }

    public int minStayThrough(int plan, int room, int day) {
        return rs(restrictionSetAt(plan, room, day), RS_MIN_THROUGH);
    }

    public int maxStayThrough(int plan, int room, int day) {
        return rs(restrictionSetAt(plan, room, day), RS_MAX_THROUGH);
    }

    public int minAdvance(int plan, int room, int day) {
        return rs(restrictionSetAt(plan, room, day), RS_MIN_ADVANCE);
    }

    public int maxAdvance(int plan, int room, int day) {
        return rs(restrictionSetAt(plan, room, day), RS_MAX_ADVANCE);
    }

    // ---------------------------------------------------------------- packages

    public int packages() {
        return pkgPlans.length;
    }

    public HotelSnapshotBuilder.PackageDef packageDef(int i) {
        return new HotelSnapshotBuilder.PackageDef(pkgPlans[i], pkgRooms[i], pkgBoards[i], pkgFrom[i], pkgTo[i],
                RHYTHMS[pkgRhythm[i]], pkgWeekdays[i], pkgPerRoom[i], pkgPerAdult[i], pkgPerChild[i], pkgFlat[i])
                .perInfant(pkgPerInfant[i]).perGuestAndStay(pkgFlatPerGuest[i]).occupancy(pkgOccupancy[i])
                .extra(pkgExtra[i]).perBand(java.util.Arrays.copyOfRange(pkgPerBand, i * Limits.MAX_BANDS,
                        (i + 1) * Limits.MAX_BANDS));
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
        HotelSnapshotBuilder.OfferDef o = new HotelSnapshotBuilder.OfferDef(OFFER_TYPES[offType[i]],
                OFFER_EFFECTS[offEffect[i]], offValue[i],
                offStay[i], offPay[i], offCombinable[i], offGroup[i], offPlans[i], offRooms[i], offBoards[i], offChannels[i],
                offBookFrom[i], offBookTo[i], offTravelFrom[i], offTravelTo[i], offMinNights[i], offMaxNights[i],
                offMinAdvance[i], offMaxAdvance[i]);
        long[] markets = new long[Limits.MARKET_WORDS];
        System.arraycopy(offMarkets, i * Limits.MARKET_WORDS, markets, 0, Limits.MARKET_WORDS);
        return o.group(offGroup[i]).weekdays(offWeekdays[i]).audience(offClient[i], offClientGroup[i], offAgentTypes[i],
                        offSaleScopes[i]).marketWords(markets).promo(offPromo[i]).loyalty(offLoyalty[i])
                .requestRooms(offMinRooms[i], offMaxRooms[i]).guestsPerRoom(offMinGuests[i], offMaxGuests[i])
                .guestType(offGuestType[i]).occupancy(offOccupancy[i]).target(offTarget[i]);
    }

    /** Offer entries that are benefits of the same offer share a group. */
    public int offerGroup(int offer) {
        return offGroup[offer];
    }

    /** Room or board an upgrade benefit sells. */
    public int offerTarget(int offer) {
        return offTarget[offer];
    }

    // ---------------------------------------------------------------- cancellation and taxes

    public int cancellationTiers(int plan) {
        return cxPlanStart[plan + 1] - cxPlanStart[plan];
    }

    public HotelSnapshotBuilder.CancellationTier cancellationTier(int plan, int tier) {
        int i = cxPlanStart[plan] + tier;
        return new HotelSnapshotBuilder.CancellationTier(DEADLINES[cxFrom[i]], cxDays[i], cxDate[i], BASES[cxBasis[i]], cxValue[i])
                .type(PENALTY_TYPES[cxType[i]]).paymentMethods(cxPayment[i]);
    }

    /** Markup per stay of a net plan, cents: minimum and maximum (0 = none). */
    public int markupMinCents(int plan) {
        return plan(plan, PL_MARKUP_MIN);
    }

    public int markupMaxCents(int plan) {
        return plan(plan, PL_MARKUP_MAX);
    }

    /** Exchange rate from the plan's currency to the hotel's, parts per million (1,000,000 = same currency). */
    public int exchangeRatePpm(int plan) {
        return plan(plan, PL_FX_PPM);
    }

    /** VAT charged on top of the selling price, bp; 0 = the plan's prices include taxes. */
    public int vatBp(int plan) {
        return plan(plan, PL_VAT_BP);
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
        return new Object[]{bandFromAge, bandToAge, hdr, cal, masks, markupBp, markupFixed, allotment, bits,
                pkgPlans, pkgRooms, pkgBoards, pkgFrom, pkgTo, pkgRhythm, pkgWeekdays, pkgPerRoom, pkgPerAdult,
                pkgPerChild, pkgFlat, offType, offEffect, offCombinable, offPlans, offRooms, offBoards, offChannels,
                offBookFrom, offBookTo, offTravelFrom, offTravelTo, offMinNights, offMaxNights, offMinAdvance,
                offMaxAdvance, offValue, offStay, offPay, cxPlanStart, cxFrom, cxDays, cxDate, cxBasis, cxValue,
                lineRoom, lineUse, lineFallback, poolRoomStart, lineOrder, useMasks, poolFlags,
                offGroup, offWeekdays, offClient, offClientGroup, offAgentTypes, offSaleScopes, offMarkets, offPromo, offLoyalty, offMinRooms, offMaxRooms, offMinGuests, offMaxGuests, offGuestType, offOccupancy, offTarget,
                pkgPerBand, pkgPerInfant, pkgFlatPerGuest, pkgOccupancy, pkgExtra, cxType, cxPayment};
    }

    /**
     * Retained size in bytes, computed analytically for HotSpot with compressed oops and class
     * pointers (12-byte object header, 16-byte array header, 8-byte alignment).
     */
    public long footprintBytes() {
        Object[] all = arrays();
        long total = align(12 + 31 * 4 + (all.length + 1) * 4L);   // shell: ints + references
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
                taxMinAge, taxMaxNights, lines, pools, currency.hashCode()};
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

    // ================================================================ validation of decoded snapshots

    /**
     * Checks every offset, index and value range the search reads, so that a corrupt or hostile
     * snapshot is rejected when it is decoded instead of failing (or pricing wrongly) inside a search.
     * Built snapshots satisfy it by construction; {@link SnapshotCodec#decode} calls it. The same
     * checks guard the C port's decoder (ports/c/src/codec.c).
     *
     * @throws IllegalArgumentException naming the first check that fails
     */
    void validate() {
        check(destinationId >= 0 && destinationId < Limits.MAX_DESTINATION_ID, "destination id");
        check(days >= 1 && days <= 1 << 14, "days");
        check(rooms >= 1 && rooms <= Limits.MAX_ROOM_TYPES, "rooms");
        check(boards >= 1 && boards <= Board.values().length, "boards");
        check(plans >= 1 && plans <= Limits.MAX_PLANS, "plans");
        check(words == (days + 63) / 64, "words");
        check(bandFromAge.length == bandToAge.length && bandFromAge.length <= Limits.MAX_BANDS, "age bands");

        final long r = rooms;
        final long p = plans;
        final long d = days;
        final long w = words;
        final long n = hdr.length;
        check(planBase == r * ROOM_STRIDE && rsBase == planBase + p * PLAN_STRIDE, "hdr layout");
        check(restrictionSets >= 1 && restrictionSets <= Short.MAX_VALUE
                && region(n, rsBase, (long) restrictionSets * RS_STRIDE), "restriction sets");
        for (int k = 0; k < rooms; k++) {
            int o = k * ROOM_STRIDE;
            int maxAdults = hdr[o + RM_MAX_ADULTS];
            check(in(maxAdults, 1, Limits.MAX_ADULTS) && in(hdr[o + RM_MIN_ADULTS], 1, maxAdults), "room adults");
            check(in(hdr[o + RM_MAX_CHILDREN], 0, Limits.MAX_CHILDREN) && in(hdr[o + RM_MAX_INFANTS], 0, Limits.MAX_CHILDREN),
                    "room children");
            check(in(hdr[o + RM_MAX_OCC], hdr[o + RM_MIN_ADULTS], (long) maxAdults + hdr[o + RM_MAX_CHILDREN])
                    && in(hdr[o + RM_MIN_OCC], 1, hdr[o + RM_MAX_OCC]), "room occupancy");
            check(in(hdr[o + RM_INCLUDED], 1, maxAdults), "room included adults");
        }
        check(boundBlocks == (days + HotelSnapshotBuilder.BOUND_BLOCK - 1) / HotelSnapshotBuilder.BOUND_BLOCK, "bound blocks");
        check(region(n, planOrderBase, p) && valuesIn(planOrderBase, plans, 0, plans - 1), "plan order");
        for (int k = 0; k < plans; k++) {
            int o = planBase + k * PLAN_STRIDE;
            int mode = hdr[o + PL_MODE];
            check(in(mode, 0, PricingMode.values().length - 1)
                    && hdr[o + PL_SLOTS] == HotelSnapshotBuilder.slotsOf(PricingMode.values()[mode]), "plan mode");
            check(in(hdr[o + PL_INFANT_PCT], 0, Money.BP) && in(hdr[o + PL_INFANT_FACTOR], 0, Money.BP), "plan infants");
            check(hdr[o + PL_CLIENT] >= 0 && hdr[o + PL_CLIENT_GROUP] >= 0, "plan client");
            check(in(hdr[o + PL_POS_FLAGS], 0, 3) && in(hdr[o + PL_OWN_BANDS], 0, Limits.MAX_BANDS)
                    && in(hdr[o + PL_INFANT_MAX], -1, 5), "plan positional and bands");
            for (int band = 0, from = hdr[o + PL_INFANT_MAX] + 1; band < hdr[o + PL_OWN_BANDS]; band++) {
                check(in(hdr[o + PL_BAND_TO + band], from, 17), "plan band ages");
                from = hdr[o + PL_BAND_TO + band] + 1;
            }
            check(hdr[o + PL_SELL_FROM] < hdr[o + PL_SELL_TO], "plan sell window");
            check(valuesIn(o + PL_CHILD_PCT, Limits.MAX_BANDS, 0, Money.BP), "plan child %");
            check(valuesIn(o + PL_ADULT_FACTOR, 5, 0, 3 * Money.BP), "plan adult factors");
            check(valuesIn(o + PL_CHILD_FACTOR, 2 * Limits.MAX_BANDS, 0, Money.BP), "plan child factors");
            long width = (long) boards * hdr[o + PL_SLOTS];
            int tariffs = hdr[o + PL_TARIFF_COUNT];
            check(in(tariffs, 1, Short.MAX_VALUE) && region(n, hdr[o + PL_TARIFFS], tariffs * width)
                    && valuesIn(hdr[o + PL_TARIFFS], (int) (tariffs * width), -Limits.MAX_PRICE_CENTS, Limits.MAX_PRICE_CENTS),
                    "plan tariffs");
            long bounds = r * boards * boundBlocks;
            check(region(n, hdr[o + PL_BLOCK_MIN], bounds), "plan bounds");
            for (int b = 0; b < bounds; b++) {
                int v = hdr[hdr[o + PL_BLOCK_MIN] + b];
                check(v == HotelSnapshotBuilder.NOT_SELLABLE || in(v, 1, Limits.MAX_PRICE_CENTS), "plan bound value");
            }
            check(region(n, hdr[o + PL_ROOM_ORDER], r) && valuesIn(hdr[o + PL_ROOM_ORDER], rooms, 0, rooms - 1), "room order");
            check(region(n, hdr[o + PL_BOARD_ORDER], boards) && valuesIn(hdr[o + PL_BOARD_ORDER], boards, 0, boards - 1),
                    "board order");
        }
        check(cal.length == p * r * d * 2, "cal length");
        for (int k = 0; k < plans; k++) {
            int tariffs = hdr[planBase + k * PLAN_STRIDE + PL_TARIFF_COUNT];
            for (long i = k * r * d, end = (k + 1) * r * d; i < end; i++) {
                check(in(cal[(int) (2 * i)], 0, tariffs - 1) && in(cal[(int) (2 * i + 1)], 0, restrictionSets - 1), "cal index");
            }
        }
        long planMaskWords = p * (3 + Limits.MARKET_WORDS);
        check(maskPlanChannels == r && maskPlanMarkets == r + p && maskPlanAgentTypes == r + p + p * Limits.MARKET_WORDS
                && maskPlanSaleScopes == maskPlanAgentTypes + p && maskClosedChannels == r + planMaskWords
                && masks.length == r + planMaskWords + restrictionSets, "masks layout");
        check(markupBp.length == p * Limits.MAX_CHANNELS && markupFixed.length == p * Limits.MAX_CHANNELS, "markups");
        for (int k = 0; k < markupBp.length; k++) {
            check(in(markupBp[k], 0, Money.BP) && in(markupFixed[k], 0, Limits.MAX_PRICE_CENTS), "markup value");
        }
        final long l = lines;
        check(lines >= rooms && lines <= Limits.MAX_LINES && pools >= 1 && pools <= Limits.MAX_POOLS, "lines and pools");
        check(allotment.length == l * d && bits.length == w + r * w + 2 * l * w, "inventory length");
        check(bitsRoomStop == w && bitsFreeSale == w + r * w && bitsOnRequest == w + r * w + l * w, "bits layout");
        check(lineRoom.length == lines && lineUse.length == lines && lineFallback.length == lines
                && poolFlags.length == pools && useMasks.length >= 1 && useMasks.length <= Limits.MAX_USES
                && useMasks[0] == 0 && poolRoomStart.length == pools * rooms + 1 && lineOrder.length == lines, "pool arrays");
        for (int k = 0; k < lines; k++) {
            check(in(lineRoom[k], 0, rooms - 1) && in(lineUse[k], 0, useMasks.length - 1)
                    && (lineFallback[k] == -1 || (in(lineFallback[k], 0, lines - 1) && lineFallback[k] != k)), "line");
            check(k >= rooms || (lineRoom[k] == k && lineUse[k] == 0), "house line");
        }
        check(poolRoomStart[0] == 0 && poolRoomStart[pools * rooms] == lines, "pool index");
        for (int k = 0; k < pools * rooms; k++) {
            check(poolRoomStart[k] <= poolRoomStart[k + 1] && poolRoomStart[k + 1] <= lines, "pool index order");
            for (int j = poolRoomStart[k]; j < poolRoomStart[k + 1]; j++) {
                check(in(lineOrder[j], 0, lines - 1) && lineRoom[lineOrder[j]] == k % rooms, "pool line");
            }
        }
        for (int k = 0; k < plans; k++) {
            int o = planBase + k * PLAN_STRIDE;
            check(in(hdr[o + PL_POOL], 0, pools - 1) && in(hdr[o + PL_SHARE], 1, Money.BP), "plan pool");
        }
        int np = pkgPlans.length;
        check(np <= Limits.MAX_PACKAGES && pkgRooms.length == np && pkgBoards.length == np && pkgFrom.length == np
                && pkgTo.length == np && pkgRhythm.length == np && pkgWeekdays.length == np && pkgPerRoom.length == np
                && pkgPerAdult.length == np && pkgPerChild.length == np && pkgFlat.length == np, "packages");
        for (int k = 0; k < np; k++) {
            check(in(pkgRhythm[k], 0, PostingRhythm.values().length - 1) && in(pkgPerRoom[k], 0, Limits.MAX_PRICE_CENTS)
                    && in(pkgPerAdult[k], 0, Limits.MAX_PRICE_CENTS) && in(pkgPerChild[k], 0, Limits.MAX_PRICE_CENTS)
                    && in(pkgFlat[k], 0, Limits.MAX_PRICE_CENTS), "package value");
        }
        int no = offType.length;
        check(no <= Limits.MAX_OFFERS && offEffect.length == no && offCombinable.length == no && offPlans.length == no
                && offRooms.length == no && offBoards.length == no && offChannels.length == no && offBookFrom.length == no
                && offBookTo.length == no && offTravelFrom.length == no && offTravelTo.length == no
                && offMinNights.length == no && offMaxNights.length == no && offMinAdvance.length == no
                && offMaxAdvance.length == no && offValue.length == no && offStay.length == no && offPay.length == no, "offers");
        check(offGroup.length == no && offWeekdays.length == no && offClient.length == no && offClientGroup.length == no
                && offAgentTypes.length == no && offSaleScopes.length == no && offMarkets.length == no * Limits.MARKET_WORDS
                && offPromo.length == no && offLoyalty.length == no && offMinRooms.length == no && offMaxRooms.length == no
                && offMinGuests.length == no && offMaxGuests.length == no && offGuestType.length == no
                && offOccupancy.length == no && offTarget.length == no, "offers v3");
        for (int k = 0; k < no; k++) {
            check(in(offType[k], 0, OfferType.values().length - 1) && in(offEffect[k], 0, OfferEffect.values().length - 1),
                    "offer kind");
            check(in(offGroup[k], 0, no - 1) && in(offWeekdays[k], 0, 127) && offClient[k] >= 0 && offClientGroup[k] >= 0
                    && offPromo[k] >= 0 && in(offMinRooms[k], 0, Limits.MAX_ROOMS)
                    && in(offMaxRooms[k], 0, Limits.MAX_ROOMS) && in(offMinGuests[k], 0, 127)
                    && in(offMaxGuests[k], 0, 127) && in(offGuestType[k], 0, 2), "offer conditions");
            if (offEffect[k] == OfferEffect.ROOM_UPGRADE.ordinal()) {
                check(in(offTarget[k], 0, rooms - 1), "offer upgrade room");
            } else if (offEffect[k] == OfferEffect.BOARD_UPGRADE.ordinal()) {
                check(in(offTarget[k], 0, boards - 1), "offer upgrade board");
            }
            if (offEffect[k] == OfferEffect.PERCENT.ordinal()) {
                check(in(offValue[k], 0, Money.BP), "offer percent");
            } else if (offEffect[k] >= OfferEffect.ROOM_UPGRADE.ordinal()) {
                check(in(offValue[k], 0, Limits.MAX_PRICE_CENTS), "offer points");
            } else if (offEffect[k] == OfferEffect.FREE_NIGHTS.ordinal()) {
                check(in(offStay[k], 1, Limits.MAX_NIGHTS) && in(offPay[k], 0, offStay[k]), "offer free nights");
            } else {
                check(in(offValue[k], 0, Limits.MAX_PRICE_CENTS), "offer amount");
            }
        }
        int nc = cxFrom.length;
        check(cxPlanStart.length == p + 1 && cxDays.length == nc && cxDate.length == nc && cxBasis.length == nc
                && cxValue.length == nc && cxType.length == nc && cxPayment.length == nc, "cancellation");
        for (int k = 0; k < nc; k++) {
            check(in(cxType[k], 0, PENALTY_TYPES.length - 1), "penalty type");
        }
        check(pkgPerBand.length == np * Limits.MAX_BANDS && pkgPerInfant.length == np && pkgFlatPerGuest.length == np
                && pkgOccupancy.length == np && pkgExtra.length == np, "packages v3");
        for (int k = 0; k < np; k++) {
            check(in(pkgPerInfant[k], 0, Limits.MAX_PRICE_CENTS) && in(pkgFlatPerGuest[k], 0, Limits.MAX_PRICE_CENTS)
                    && pkgExtra[k] >= 0, "package v3 value");
            for (int band = 0; band < Limits.MAX_BANDS; band++) {
                check(in(pkgPerBand[k * Limits.MAX_BANDS + band], 0, Limits.MAX_PRICE_CENTS), "package band value");
            }
        }
        for (int q = 0; q < plans; q++) {
            int o = planBase + q * PLAN_STRIDE;
            check(hdr[o + PL_MARKUP_MIN] >= 0 && hdr[o + PL_MARKUP_MAX] >= 0
                    && (hdr[o + PL_MARKUP_MAX] == 0 || hdr[o + PL_MARKUP_MAX] >= hdr[o + PL_MARKUP_MIN])
                    && in(hdr[o + PL_FX_PPM], 1, 1_000_000_000) && in(hdr[o + PL_VAT_BP], 0, (int) Money.BP), "plan money");
        }
        for (int k = 0; k <= plans; k++) {
            check(in(cxPlanStart[k], k == 0 ? 0 : cxPlanStart[k - 1], nc), "cancellation index");
        }
        check(in(taxCents, 0, 100_000) && in(taxMinAge, 0, 18) && in(taxMaxNights, 0, 127), "tourist tax");
    }

    private boolean valuesIn(long from, long count, long min, long max) {
        for (long i = from; i < from + count; i++) {
            if (!in(hdr[(int) i], min, max)) {
                return false;
            }
        }
        return true;
    }

    private static boolean region(long length, long from, long count) {
        return from >= 0 && count >= 0 && from + count <= length;
    }

    private static boolean in(long v, long min, long max) {
        return v >= min && v <= max;
    }

    private void check(boolean ok, String what) {
        if (!ok) {
            throw new IllegalArgumentException("corrupt snapshot of hotel " + hotelId + ": " + what);
        }
    }
}
