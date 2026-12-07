package io.mateu.zcbe.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Mutable, single-threaded builder of {@link HotelSnapshot} (model v2). Never used in the hot path.
 *
 * <p>The builder keeps plain per-day arrays; {@link #build()} dictionary-encodes prices (per plan)
 * and restriction sets (per hotel). All day ranges are epoch days {@code [from, to)}.
 * {@link #from(HotelSnapshot)} starts from an existing snapshot: the copy-on-write path of updates.
 * Plan and room arguments of restriction setters accept {@link #ALL}.
 */
public final class HotelSnapshotBuilder {

    public static final int ALL = -1;
    public static final int OPEN_START = Integer.MIN_VALUE;
    public static final int OPEN_END = Integer.MAX_VALUE;

    private final int hotelId;
    private final int destinationId;
    private final int firstDay;
    private final int days;
    private final int rooms;
    private final int boards;
    private final int plans;
    private final int words;
    private String currency = "EUR";

    private int infantMaxAge = -1;
    private final List<int[]> bands = new ArrayList<>();
    private final byte[] minAdults;
    private final byte[] maxAdults;
    private final byte[] maxChildren;
    private final byte[] maxInfants;
    private final byte[] minOccupancy;
    private final byte[] maxOccupancy;
    private final byte[] includedAdults;
    private final long[] allowedOccupancy;

    private final short[] allotment;       // house lines (pool 0, use 0), one per room
    private final long[] freeSale;
    private final long[] onRequest;
    private final long[] roomStopSales;
    private final long[] hotelStopSales;

    // pools and uses (model v3 §3, §5): pool 0 and use 0 always exist
    private final List<Boolean> poolBound = new ArrayList<>(java.util.Collections.singletonList(false));
    private final List<Long> uses = new ArrayList<>(java.util.Collections.singletonList(0L));
    private final List<LineDef> extraLines = new ArrayList<>();

    private final boolean[] planDefined;
    private final byte[] planMode;
    private final byte[] planCommercial;
    private final long[] planChannels;
    private final long[] planMarkets;      // MARKET_WORDS per plan
    private final long[] planAgentTypes;
    private final long[] planSaleScopes;
    private final int[] planClient;
    private final int[] planClientGroup;
    private final int[] planPool;
    private final int[] planShare;
    private final int[] planPosFlags;
    private final int[] planMarkupMin;
    private final int[] planMarkupMax;
    private final int[] planFxPpm;
    private final int[] planVatBp;
    private final int[] planBandCount;
    private final int[] planInfantMax;
    private final int[] planBandTo;
    private final int[] planSellFrom;      // epoch minutes
    private final int[] planSellTo;
    private final short[] planCommissionBp;
    private final short[] markupBp;
    private final int[] markupFixed;
    private final short[] childPct;
    private final short[] infantPct;
    private final short[] adultFactor;
    private final short[] childFactor;
    private final short[] infantFactor;
    private final int[][] prices;          // per plan: [(r*D + d)*B*S + b*S + slot]

    // restriction fields per plan x room x day
    private final byte[] rFlags;
    private final byte[] rMinLosArrival;
    private final byte[] rMaxLosArrival;
    private final byte[] rLosMask;
    private final byte[] rMinThrough;
    private final byte[] rMaxThrough;
    private final short[] rMinAdvance;
    private final short[] rMaxAdvance;
    private final long[] rClosedChannels;

    private final List<PackageDef> packages = new ArrayList<>();
    private final List<OfferDef> offers = new ArrayList<>();
    private final List<List<CancellationTier>> cancellation = new ArrayList<>();
    private int taxCents;
    private int taxMinAge;
    private int taxMaxNights;

    public HotelSnapshotBuilder(int hotelId, int destinationId, int firstDay, int days, int rooms, int boards, int plans) {
        require(destinationId >= 0 && destinationId < Limits.MAX_DESTINATION_ID, "destinationId out of range");
        require(days > 0, "days must be > 0");
        require(rooms > 0 && rooms <= Limits.MAX_ROOM_TYPES, "rooms must be in [1, 64]");
        require(boards > 0 && boards <= 8, "boards must be in [1, 8]");
        require(plans > 0 && plans <= Limits.MAX_PLANS, "plans must be in [1, " + Limits.MAX_PLANS + "]");
        this.hotelId = hotelId;
        this.destinationId = destinationId;
        this.firstDay = firstDay;
        this.days = days;
        this.rooms = rooms;
        this.boards = boards;
        this.plans = plans;
        this.words = Bits.words(days);
        minAdults = new byte[rooms];
        maxAdults = new byte[rooms];
        maxChildren = new byte[rooms];
        maxInfants = new byte[rooms];
        minOccupancy = new byte[rooms];
        maxOccupancy = new byte[rooms];
        includedAdults = new byte[rooms];
        allowedOccupancy = new long[rooms];
        allotment = new short[rooms * days];
        freeSale = new long[rooms * words];
        onRequest = new long[rooms * words];
        roomStopSales = new long[rooms * words];
        hotelStopSales = new long[words];
        planDefined = new boolean[plans];
        planMode = new byte[plans];
        planCommercial = new byte[plans];
        planChannels = new long[plans];
        planMarkets = new long[plans * Limits.MARKET_WORDS];
        planAgentTypes = new long[plans];
        planSaleScopes = new long[plans];
        planClient = new int[plans];
        planClientGroup = new int[plans];
        planPool = new int[plans];
        planShare = new int[plans];
        planPosFlags = new int[plans];
        planMarkupMin = new int[plans];
        planMarkupMax = new int[plans];
        planFxPpm = new int[plans];
        java.util.Arrays.fill(planFxPpm, 1_000_000);
        planVatBp = new int[plans];
        planBandCount = new int[plans];
        planInfantMax = new int[plans];
        planBandTo = new int[plans * Limits.MAX_BANDS];
        planSellFrom = new int[plans];
        planSellTo = new int[plans];
        planCommissionBp = new short[plans];
        markupBp = new short[plans * Limits.MAX_CHANNELS];
        markupFixed = new int[plans * Limits.MAX_CHANNELS];
        childPct = new short[plans * Limits.MAX_BANDS];
        infantPct = new short[plans];
        adultFactor = new short[plans * 5];
        childFactor = new short[plans * Limits.MAX_BANDS * 2];
        infantFactor = new short[plans];
        prices = new int[plans][];
        int cells = plans * rooms * days;
        rFlags = new byte[cells];
        rMinLosArrival = new byte[cells];
        rMaxLosArrival = new byte[cells];
        rLosMask = new byte[cells];
        rMinThrough = new byte[cells];
        rMaxThrough = new byte[cells];
        rMinAdvance = new short[cells];
        rMaxAdvance = new short[cells];
        rClosedChannels = new long[cells];
        for (int p = 0; p < plans; p++) {
            cancellation.add(new ArrayList<>());
        }
    }

    // ================================================================ hotel, guests and rooms

    public HotelSnapshotBuilder currency(String isoCode) {
        require(isoCode != null && isoCode.length() == 3, "currency must be an ISO 4217 code");
        this.currency = isoCode;
        return this;
    }

    /** Children up to this age (inclusive) are infants: they do not count for occupancy. -1 = none. */
    public HotelSnapshotBuilder infants(int maxAge) {
        require(maxAge >= -1 && maxAge <= 5, "infant max age out of range");
        require(bands.isEmpty(), "set infants before child bands");
        this.infantMaxAge = maxAge;
        return this;
    }

    /**
     * Adds a child age band. Bands are contiguous, from {@code infantMaxAge + 1}; a child older than
     * the last band counts as an adult.
     */
    public HotelSnapshotBuilder childBand(int fromAge, int toAge) {
        int expected = bands.isEmpty() ? infantMaxAge + 1 : bands.get(bands.size() - 1)[1] + 1;
        require(fromAge == expected, "child bands must be contiguous; expected fromAge " + expected);
        require(toAge >= fromAge && toAge <= 17, "toAge out of range");
        require(bands.size() < Limits.MAX_BANDS, "too many child bands");
        bands.add(new int[]{fromAge, toAge});
        return this;
    }

    public HotelSnapshotBuilder room(int room, int minAdults, int maxAdults, int maxChildren, int maxInfants,
                                     int minOccupancy, int maxOccupancy, int includedAdults) {
        checkRoom(room);
        require(maxAdults >= 1 && maxAdults <= Limits.MAX_ADULTS, "maxAdults out of range");
        require(minAdults >= 1 && minAdults <= maxAdults, "minAdults out of range");
        require(maxChildren >= 0 && maxChildren <= Limits.MAX_CHILDREN, "maxChildren out of range");
        require(maxInfants >= 0 && maxInfants <= Limits.MAX_CHILDREN, "maxInfants out of range");
        require(maxOccupancy >= minAdults && maxOccupancy <= maxAdults + maxChildren, "maxOccupancy out of range");
        require(minOccupancy >= 1 && minOccupancy <= maxOccupancy, "minOccupancy out of range");
        require(includedAdults >= 1 && includedAdults <= maxAdults, "includedAdults out of range");
        this.minAdults[room] = (byte) minAdults;
        this.maxAdults[room] = (byte) maxAdults;
        this.maxChildren[room] = (byte) maxChildren;
        this.maxInfants[room] = (byte) maxInfants;
        this.minOccupancy[room] = (byte) minOccupancy;
        this.maxOccupancy[room] = (byte) maxOccupancy;
        this.includedAdults[room] = (byte) includedAdults;
        return this;
    }

    /** Shorthand: no minimums beyond one adult, no infants. */
    public HotelSnapshotBuilder room(int room, int maxAdults, int maxChildren, int maxOccupancy, int includedAdults) {
        return room(room, 1, maxAdults, maxChildren, 0, 1, maxOccupancy, includedAdults);
    }

    /** Allowed adult/child combinations: bit {@code 8*adults + children}. 0 = any within the maxima. */
    public HotelSnapshotBuilder allowedOccupancies(int room, long mask) {
        checkRoom(room);
        allowedOccupancy[room] = mask;
        return this;
    }

    public static long occupancyBit(int adults, int children) {
        return 1L << (8 * adults + children);
    }

    // ================================================================ inventory

    public HotelSnapshotBuilder allotment(int room, int from, int to, int units) {
        require(units >= 0 && units <= Limits.MAX_ALLOTMENT, "allotment out of range");
        forRooms(room, r -> java.util.Arrays.fill(allotment, r * days + day(from), r * days + dayEnd(from, to), (short) units));
        return this;
    }

    public HotelSnapshotBuilder inventoryMode(int room, int from, int to, InventoryMode mode) {
        int a = day(from);
        int e = dayEnd(from, to);
        forRooms(room, r -> {
            for (int d = a; d < e; d++) {
                Bits.set(freeSale, r * words, d, mode == InventoryMode.FREE_SALE);
                Bits.set(onRequest, r * words, d, mode == InventoryMode.ON_REQUEST);
            }
        });
        return this;
    }

    public HotelSnapshotBuilder stopSales(int from, int to, boolean stopped) {
        for (int d = day(from), e = dayEnd(from, to); d < e; d++) {
            Bits.set(hotelStopSales, 0, d, stopped);
        }
        return this;
    }

    public HotelSnapshotBuilder roomStopSales(int room, int from, int to, boolean stopped) {
        int a = day(from);
        int e = dayEnd(from, to);
        forRooms(room, r -> {
            for (int d = a; d < e; d++) {
                Bits.set(roomStopSales, r * words, d, stopped);
            }
        });
        return this;
    }

    // ================================================================ pools and uses (model v3 §3, §5)

    /** Declares inventory pool {@code pool} (1, 2, ... in order; pool 0 is the house). */
    public HotelSnapshotBuilder pool(int pool, boolean boundToHouse) {
        require(pool == poolBound.size(), "pools must be declared in order, next is " + poolBound.size());
        require(pool < Limits.MAX_POOLS, "too many pools");
        poolBound.add(boundToHouse);
        return this;
    }

    /**
     * Declares use {@code use} (1, 2, ... in order; use 0 is "any occupancy"): the (adults, children)
     * combinations it allows, bit {@link #occupancyBit}.
     */
    public HotelSnapshotBuilder use(int use, long occupancyMask) {
        require(use == uses.size(), "uses must be declared in order, next is " + uses.size());
        require(use < Limits.MAX_USES, "too many uses");
        require(occupancyMask != 0, "a use must allow some occupancy (use 0 allows any)");
        uses.add(occupancyMask);
        return this;
    }

    /**
     * Declares a distribution: the inventory line of {@code room} and {@code use} in {@code pool}.
     * The house line of each room (pool 0, use 0) exists already. Within a pool and room, lines are
     * matched against the occupancy in declaration order, specific uses before use 0.
     */
    public HotelSnapshotBuilder distribution(int pool, int room, int use) {
        checkPool(pool);
        checkRoom(room);
        require(use >= 0 && use < uses.size(), "use not declared");
        require(findLine(pool, room, use) == null && !(pool == 0 && use == 0), "distribution already declared");
        require(rooms + extraLines.size() < Limits.MAX_LINES, "too many inventory lines");
        extraLines.add(new LineDef(pool, room, use, days, words));
        return this;
    }

    /** Units of a distribution for epoch days {@code [from, to)}. */
    public HotelSnapshotBuilder allotment(int pool, int room, int use, int from, int to, int units) {
        if (pool == 0 && use == 0) {
            return allotment(room, from, to, units);
        }
        require(units >= 0 && units <= Limits.MAX_ALLOTMENT, "allotment out of range");
        LineDef l = line(pool, room, use);
        java.util.Arrays.fill(l.allotment, day(from), dayEnd(from, to), (short) units);
        return this;
    }

    public HotelSnapshotBuilder inventoryMode(int pool, int room, int use, int from, int to, InventoryMode mode) {
        if (pool == 0 && use == 0) {
            return inventoryMode(room, from, to, mode);
        }
        LineDef l = line(pool, room, use);
        for (int d = day(from), e = dayEnd(from, to); d < e; d++) {
            Bits.set(l.freeSale, 0, d, mode == InventoryMode.FREE_SALE);
            Bits.set(l.onRequest, 0, d, mode == InventoryMode.ON_REQUEST);
        }
        return this;
    }

    /**
     * When the distribution of ({@code room}, {@code use}) in {@code pool} cannot sell a stay, the
     * stay is sold from the distribution of ({@code toRoom}, {@code toUse}) of the same pool (a base
     * room). The guest still gets {@code room}; the units come from the fallback.
     */
    public HotelSnapshotBuilder fallback(int pool, int room, int use, int toRoom, int toUse) {
        require(!(pool == 0 && use == 0), "the house lines have no fallback; declare a distribution");
        LineDef l = line(pool, room, use);
        require(toRoom != room || toUse != use, "a distribution cannot fall back on itself");
        require((pool == 0 && toUse == 0) || findLine(pool, toRoom, toUse) != null, "fallback distribution not declared");
        l.fallbackRoom = toRoom;
        l.fallbackUse = toUse;
        return this;
    }

    // ================================================================ positional prices and plan bands (model v3 §2, §6)

    /** Slot of the unit price in a positional tariff. */
    public static final int POS_UNIT = 0;
    /** Slot of the single-use unit price. */
    public static final int POS_SINGLE = 1;
    /** Slot of the per-infant price. */
    public static final int POS_INFANT = 2 + Limits.POS_ADULTS + Limits.MAX_BANDS * Limits.POS_CHILDREN;

    /** Slot of the adult in {@code position} (1..POS_ADULTS) of a positional tariff. */
    public static int posAdult(int position) {
        require(position >= 1 && position <= Limits.POS_ADULTS, "adult position out of range");
        return 1 + position;
    }

    /** Slot of the child of {@code band} in {@code position} (1..POS_CHILDREN) of a positional tariff. */
    public static int posChild(int band, int position) {
        require(band >= 0 && band < Limits.MAX_BANDS && position >= 1 && position <= Limits.POS_CHILDREN,
                "child band or position out of range");
        return 2 + Limits.POS_ADULTS + band * Limits.POS_CHILDREN + position - 1;
    }

    /**
     * A positional plan is priced per unit (slot {@link #POS_UNIT} is the room and positions add to
     * it) or per person (the unit slot is 0 and the first adult is the main price); with
     * {@code singleUse} a lone adult pays slot {@link #POS_SINGLE} instead.
     */
    public HotelSnapshotBuilder positional(int plan, boolean perUnit, boolean singleUse) {
        checkDeclared(plan);
        require(planMode[plan] == PricingMode.POSITIONAL.ordinal(), "plan is not positional");
        planPosFlags[plan] = (perUnit ? HotelSnapshot.POS_PER_UNIT : 0) | (singleUse ? HotelSnapshot.POS_SINGLE_USE : 0);
        return this;
    }

    /**
     * Child bands of the plan itself (prices only; occupancy uses the hotel's): infants up to
     * {@code infantMaxAge} (-1 = none), then contiguous bands ending at each of {@code bandToAges}.
     */
    public HotelSnapshotBuilder planBands(int plan, int infantMaxAge, int... bandToAges) {
        checkDeclared(plan);
        require(infantMaxAge >= -1 && infantMaxAge <= 5, "infant max age out of range");
        require(bandToAges.length >= 1 && bandToAges.length <= Limits.MAX_BANDS, "1 to " + Limits.MAX_BANDS + " bands");
        int from = infantMaxAge + 1;
        for (int k = 0; k < bandToAges.length; k++) {
            require(bandToAges[k] >= from && bandToAges[k] <= 17, "band ages must grow and end by 17");
            planBandTo[plan * Limits.MAX_BANDS + k] = bandToAges[k];
            from = bandToAges[k] + 1;
        }
        planBandCount[plan] = bandToAges.length;
        planInfantMax[plan] = infantMaxAge;
        return this;
    }

    /** The plan sells from {@code pool}, at most {@code shareBp} of its units each night ({@link Money#BP} = all). */
    public HotelSnapshotBuilder planPool(int plan, int pool, int shareBp) {
        checkDeclared(plan);
        checkPool(pool);
        require(shareBp >= 1 && shareBp <= Money.BP, "share out of range (1..10000 bp)");
        planPool[plan] = pool;
        planShare[plan] = shareBp;
        return this;
    }

    private void checkPool(int pool) {
        require(pool >= 0 && pool < poolBound.size(), "pool not declared");
    }

    private LineDef findLine(int pool, int room, int use) {
        for (LineDef l : extraLines) {
            if (l.pool == pool && l.room == room && l.use == use) {
                return l;
            }
        }
        return null;
    }

    private LineDef line(int pool, int room, int use) {
        LineDef l = findLine(pool, room, use);
        require(l != null, "distribution not declared: pool " + pool + ", room " + room + ", use " + use);
        return l;
    }

    private static final class LineDef {
        final int pool;
        final int room;
        final int use;
        final short[] allotment;
        final long[] freeSale;
        final long[] onRequest;
        int fallbackRoom = -1;
        int fallbackUse = -1;

        LineDef(int pool, int room, int use, int days, int words) {
            this.pool = pool;
            this.room = room;
            this.use = use;
            this.allotment = new short[days];
            this.freeSale = new long[words];
            this.onRequest = new long[words];
        }
    }

    // ================================================================ rate plans

    /** Declares a rate plan. Must precede its prices. Sold on every channel and market by default. */
    public HotelSnapshotBuilder plan(int plan, PricingMode mode, CommercialModel commercial) {
        checkPlan(plan);
        require(!planDefined[plan], "plan already declared");
        planDefined[plan] = true;
        planMode[plan] = (byte) mode.ordinal();
        planCommercial[plan] = (byte) commercial.ordinal();
        planChannels[plan] = -1L;
        java.util.Arrays.fill(planMarkets, plan * Limits.MARKET_WORDS, (plan + 1) * Limits.MARKET_WORDS, -1L);
        planAgentTypes[plan] = -1L;
        planSaleScopes[plan] = -1L;
        planPool[plan] = 0;
        planShare[plan] = (int) Money.BP;
        planPosFlags[plan] = mode == PricingMode.POSITIONAL ? HotelSnapshot.POS_PER_UNIT : 0;
        planBandCount[plan] = 0;
        planInfantMax[plan] = -1;
        planSellFrom[plan] = OPEN_START;
        planSellTo[plan] = OPEN_END;
        prices[plan] = new int[rooms * days * boards * slotsOf(mode)];
        if (mode == PricingMode.PER_PERSON) {
            for (int pos = 0; pos < 5; pos++) {
                adultFactor[plan * 5 + pos] = (short) Money.BP;     // default: every adult pays 100 %
            }
        }
        return this;
    }

    /**
     * Channels and markets 0..63 of a plan. A market mask of -1 means every market (0..255);
     * otherwise markets 64..255 are closed (see {@link #markets} for those).
     */
    public HotelSnapshotBuilder channels(int plan, long channelMask, long marketMask) {
        checkDeclared(plan);
        planChannels[plan] = channelMask;
        int o = plan * Limits.MARKET_WORDS;
        planMarkets[o] = marketMask;
        for (int w = 1; w < Limits.MARKET_WORDS; w++) {
            planMarkets[o + w] = marketMask == -1L ? -1L : 0L;
        }
        return this;
    }

    /** Markets (0..255) the plan is sold to, replacing the current ones. */
    public HotelSnapshotBuilder markets(int plan, int... markets) {
        checkDeclared(plan);
        int o = plan * Limits.MARKET_WORDS;
        java.util.Arrays.fill(planMarkets, o, o + Limits.MARKET_WORDS, 0L);
        for (int m : markets) {
            require(m >= 0 && m < Limits.MAX_MARKETS, "market out of range (0..255)");
            planMarkets[o + (m >>> 6)] |= 1L << (m & 63);
        }
        return this;
    }

    /**
     * Who can buy the plan (docs/design/model-v3.md §4): a client id and a client group id
     * (0 = any), and masks of agent types and sale scopes (-1 = all).
     */
    public HotelSnapshotBuilder audience(int plan, int client, int clientGroup, long agentTypes, long saleScopes) {
        checkDeclared(plan);
        require(client >= 0 && clientGroup >= 0, "client ids must be >= 0");
        planClient[plan] = client;
        planClientGroup[plan] = clientGroup;
        planAgentTypes[plan] = agentTypes;
        planSaleScopes[plan] = saleScopes;
        return this;
    }

    /** Booking days on which the plan is sold, {@code [from, to)} (from midnight to midnight). */
    public HotelSnapshotBuilder sellWindow(int plan, int from, int to) {
        require(from < to, "empty sell window");
        return sellWindowMinutes(plan, from == OPEN_START ? OPEN_START : dayToMinute(from),
                to == OPEN_END ? OPEN_END : dayToMinute(to));
    }

    /** Booking instants (epoch minutes) at which the plan is sold, {@code [from, to)}. */
    public HotelSnapshotBuilder sellWindowMinutes(int plan, int from, int to) {
        checkDeclared(plan);
        require(from < to, "empty sell window");
        planSellFrom[plan] = from;
        planSellTo[plan] = to;
        return this;
    }

    private static int dayToMinute(int epochDay) {
        long m = (long) epochDay * Limits.MINUTES_PER_DAY;
        require(m > Integer.MIN_VALUE && m < Integer.MAX_VALUE, "sell window day out of range");
        return (int) m;
    }

    public HotelSnapshotBuilder commission(int plan, int bp) {
        checkDeclared(plan);
        require(bp >= 0 && bp < Money.BP, "commission out of range");
        planCommissionBp[plan] = (short) bp;
        return this;
    }

    /** Markup per stay of a net plan, in cents: at least {@code minCents}, at most {@code maxCents} (0 = no limit). */
    public HotelSnapshotBuilder markupLimits(int plan, int minCents, int maxCents) {
        checkDeclared(plan);
        require(minCents >= 0 && maxCents >= 0 && (maxCents == 0 || maxCents >= minCents)
                && maxCents <= Limits.MAX_PRICE_CENTS && minCents <= Limits.MAX_PRICE_CENTS, "markup limits out of range");
        planMarkupMin[plan] = minCents;
        planMarkupMax[plan] = maxCents;
        return this;
    }

    /**
     * The plan is priced in another currency: {@code ppm} hotel-currency units per million plan units
     * (e.g. 1,100,000 = 1 plan unit is 1.10 of the hotel's). Results are in the hotel's currency.
     */
    public HotelSnapshotBuilder exchangeRate(int plan, int ppm) {
        checkDeclared(plan);
        require(ppm >= 1 && ppm <= 1_000_000_000, "exchange rate out of range");
        planFxPpm[plan] = ppm;
        return this;
    }

    /** The plan's prices exclude taxes: {@code bp} of VAT is charged on top (0 = taxes included). */
    public HotelSnapshotBuilder vat(int plan, int bp) {
        checkDeclared(plan);
        require(bp >= 0 && bp <= Money.BP, "VAT out of range");
        planVatBp[plan] = bp;
        return this;
    }

    /** Markup of a net plan for a channel ({@link #ALL} channels): basis points plus cents per room and stay. */
    public HotelSnapshotBuilder markup(int plan, int channel, int bp, int fixedCents) {
        require(bp >= 0 && bp <= Money.BP, "markup out of range (0..100 %)");
        require(fixedCents >= 0 && fixedCents <= Limits.MAX_PRICE_CENTS, "fixed markup out of range");
        forPlans(plan, p -> {
            for (int c = 0; c < Limits.MAX_CHANNELS; c++) {
                if (channel == ALL || channel == c) {
                    markupBp[p * Limits.MAX_CHANNELS + c] = (short) bp;
                    markupFixed[p * Limits.MAX_CHANNELS + c] = fixedCents;
                }
            }
        });
        return this;
    }

    /** Per-room plans: a child of {@code band} pays {@code bp} of the extra-adult slot. */
    public HotelSnapshotBuilder childPct(int plan, int band, int bp) {
        checkDeclared(plan);
        require(band >= 0 && band < Limits.MAX_BANDS && bp >= 0 && bp <= Money.BP, "child pct out of range");
        childPct[plan * Limits.MAX_BANDS + band] = (short) bp;
        return this;
    }

    public HotelSnapshotBuilder infantPct(int plan, int bp) {
        checkDeclared(plan);
        require(bp >= 0 && bp <= Money.BP, "infant pct out of range");
        infantPct[plan] = (short) bp;
        return this;
    }

    /**
     * Per-person plans: factor of the adult price paid by the adult in {@code position}
     * (1 = first, ..., 4 = fourth and next), or by a lone adult ({@code position} 0, single use).
     */
    public HotelSnapshotBuilder adultFactor(int plan, int position, int bp) {
        checkDeclared(plan);
        require(position >= 0 && position < 5 && bp >= 0 && bp <= 3 * Money.BP, "adult factor out of range");
        adultFactor[plan * 5 + position] = (short) bp;
        return this;
    }

    /** Per-person plans: factor paid by a child of {@code band}; position 0 = first child, 1 = the others. */
    public HotelSnapshotBuilder childFactor(int plan, int band, int position, int bp) {
        checkDeclared(plan);
        require(band >= 0 && band < Limits.MAX_BANDS && (position == 0 || position == 1)
                && bp >= 0 && bp <= Money.BP, "child factor out of range");
        childFactor[(plan * Limits.MAX_BANDS + band) * 2 + position] = (short) bp;
        return this;
    }

    public HotelSnapshotBuilder infantFactor(int plan, int bp) {
        checkDeclared(plan);
        require(bp >= 0 && bp <= Money.BP, "infant factor out of range");
        infantFactor[plan] = (short) bp;
        return this;
    }

    /**
     * Price slots for a plan, room ({@link #ALL}), board and days, in cents. The number and meaning of
     * the slots depend on the plan's {@link PricingMode}; a main slot {@code <= 0} = not for sale.
     */
    public HotelSnapshotBuilder price(int plan, int room, int board, int from, int to, int... slots) {
        checkDeclared(plan);
        checkBoard(board);
        int s = slotsOf(PricingMode.values()[planMode[plan]]);
        require(slots.length >= 1 && slots.length <= s, "expected up to " + s + " slots for this plan");
        for (int v : slots) {
            require(v >= 0 && v <= Limits.MAX_PRICE_CENTS, "price must be between 0 and MAX_PRICE_CENTS (0 = not for sale)");
        }
        int a = day(from);
        int e = dayEnd(from, to);
        int[] pr = prices[plan];
        forRooms(room, r -> {
            for (int d = a; d < e; d++) {
                int base = ((r * days + d) * boards + board) * s;
                for (int k = 0; k < s; k++) {
                    pr[base + k] = k < slots.length ? slots[k] : 0;
                }
            }
        });
        return this;
    }

    // ================================================================ restrictions (per plan x room x day)

    public HotelSnapshotBuilder closed(int plan, int room, int from, int to, boolean value) {
        return flag(plan, room, from, to, HotelSnapshot.RS_CLOSED, value);
    }

    public HotelSnapshotBuilder closedToArrival(int plan, int room, int from, int to, boolean value) {
        return flag(plan, room, from, to, HotelSnapshot.RS_CTA, value);
    }

    public HotelSnapshotBuilder closedToDeparture(int plan, int room, int from, int to, boolean value) {
        return flag(plan, room, from, to, HotelSnapshot.RS_CTD, value);
    }

    /** Closed for the channels in the mask (bit = channel id). */
    public HotelSnapshotBuilder closedChannels(int plan, int room, int from, int to, long mask) {
        cells(plan, room, from, to, i -> rClosedChannels[i] = mask);
        return this;
    }

    public HotelSnapshotBuilder minLosArrival(int plan, int room, int from, int to, int nights) {
        byteRule(nights);
        cells(plan, room, from, to, i -> rMinLosArrival[i] = (byte) nights);
        return this;
    }

    /** 0 = no maximum. */
    public HotelSnapshotBuilder maxLosArrival(int plan, int room, int from, int to, int nights) {
        byteRule(nights);
        cells(plan, room, from, to, i -> rMaxLosArrival[i] = (byte) nights);
        return this;
    }

    /** Lengths of stay not available when arriving on these days: bit {@code n-1} for n = 1..8. */
    public HotelSnapshotBuilder losNotAvailable(int plan, int room, int from, int to, int mask) {
        require(mask >= 0 && mask <= 0xFF, "LOS mask covers lengths 1..8");
        cells(plan, room, from, to, i -> rLosMask[i] = (byte) mask);
        return this;
    }

    public HotelSnapshotBuilder minStayThrough(int plan, int room, int from, int to, int nights) {
        byteRule(nights);
        cells(plan, room, from, to, i -> rMinThrough[i] = (byte) nights);
        return this;
    }

    /** 0 = no maximum. */
    public HotelSnapshotBuilder maxStayThrough(int plan, int room, int from, int to, int nights) {
        byteRule(nights);
        cells(plan, room, from, to, i -> rMaxThrough[i] = (byte) nights);
        return this;
    }

    /** Release: minimum days between booking and each night. */
    public HotelSnapshotBuilder minAdvance(int plan, int room, int from, int to, int daysBefore) {
        shortRule(daysBefore);
        cells(plan, room, from, to, i -> rMinAdvance[i] = (short) daysBefore);
        return this;
    }

    /** Maximum days between booking and arrival when arriving on these days. 0 = no maximum. */
    public HotelSnapshotBuilder maxAdvance(int plan, int room, int from, int to, int daysBefore) {
        shortRule(daysBefore);
        cells(plan, room, from, to, i -> rMaxAdvance[i] = (short) daysBefore);
        return this;
    }

    // ================================================================ packages, offers, cancellation, taxes

    public HotelSnapshotBuilder add(PackageDef p) {
        require(packages.size() < Limits.MAX_PACKAGES, "too many packages");
        p.validate();
        packages.add(p.copy());
        return this;
    }

    public HotelSnapshotBuilder add(OfferDef o) {
        require(offers.size() < Limits.MAX_OFFERS, "too many offers");
        o.validate();
        offers.add(o.copy());
        return this;
    }

    public HotelSnapshotBuilder cancellation(int plan, CancellationTier... tiers) {
        checkPlan(plan);
        cancellation.get(plan).clear();
        for (CancellationTier t : tiers) {
            cancellation.get(plan).add(t);
        }
        return this;
    }

    /** Tourist tax per payer (guests from {@code minAge}, adults always) and night, capped at {@code maxNights} (0 = no cap). */
    public HotelSnapshotBuilder touristTax(int cents, int minAge, int maxNights) {
        require(cents >= 0 && cents <= 100_000 && minAge >= 0 && minAge <= 18 && maxNights >= 0 && maxNights <= 127,
                "tourist tax out of range");
        taxCents = cents;
        taxMinAge = minAge;
        taxMaxNights = maxNights;
        return this;
    }

    // ================================================================ build

    public HotelSnapshot build() {
        for (int r = 0; r < rooms; r++) {
            require(maxOccupancy[r] > 0, "room " + r + " has no capacity defined");
        }
        for (int p = 0; p < plans; p++) {
            require(planDefined[p], "plan " + p + " not declared");
        }
        Arrays a = new Arrays();
        a.hotelId = hotelId;
        a.destinationId = destinationId;
        a.firstDay = firstDay;
        a.days = days;
        a.rooms = rooms;
        a.boards = boards;
        a.plans = plans;
        a.currency = currency;
        a.infantMaxAge = infantMaxAge;
        a.bandFromAge = new byte[bands.size()];
        a.bandToAge = new byte[bands.size()];
        for (int i = 0; i < bands.size(); i++) {
            a.bandFromAge[i] = (byte) bands.get(i)[0];
            a.bandToAge[i] = (byte) bands.get(i)[1];
        }
        a.minAdults = minAdults.clone();
        a.maxAdults = maxAdults.clone();
        a.maxChildren = maxChildren.clone();
        a.maxInfants = maxInfants.clone();
        a.minOccupancy = minOccupancy.clone();
        a.maxOccupancy = maxOccupancy.clone();
        a.includedAdults = includedAdults.clone();
        a.allowedOccupancy = allowedOccupancy.clone();
        encodeLines(a);
        a.roomStopSales = roomStopSales.clone();
        a.hotelStopSales = hotelStopSales.clone();
        a.planMode = planMode.clone();
        a.planCommercial = planCommercial.clone();
        a.planChannels = planChannels.clone();
        a.planMarkets = planMarkets.clone();
        a.planAgentTypes = planAgentTypes.clone();
        a.planSaleScopes = planSaleScopes.clone();
        a.planClient = planClient.clone();
        a.planClientGroup = planClientGroup.clone();
        a.planPool = planPool.clone();
        a.planShare = planShare.clone();
        a.planPosFlags = planPosFlags.clone();
        a.planMarkupMin = planMarkupMin.clone();
        a.planMarkupMax = planMarkupMax.clone();
        a.planFxPpm = planFxPpm.clone();
        a.planVatBp = planVatBp.clone();
        a.planBandCount = planBandCount.clone();
        a.planInfantMax = planInfantMax.clone();
        a.planBandTo = planBandTo.clone();
        a.planSellFrom = planSellFrom.clone();
        a.planSellTo = planSellTo.clone();
        a.planCommissionBp = planCommissionBp.clone();
        a.markupBp = markupBp.clone();
        a.markupFixed = markupFixed.clone();
        a.childPct = childPct.clone();
        a.infantPct = infantPct.clone();
        a.adultFactor = adultFactor.clone();
        a.childFactor = childFactor.clone();
        a.infantFactor = infantFactor.clone();
        encodeTariffs(a);
        encodeBoundsAndOrders(a);
        encodeRestrictions(a);
        encodePackages(a);
        encodeOffers(a);
        encodeCancellation(a);
        a.taxCents = taxCents;
        a.taxMinAge = taxMinAge;
        a.taxMaxNights = taxMaxNights;
        return new HotelSnapshot(a);
    }

    /**
     * Inventory lines: the house lines first (line r = room r), then the declared distributions in
     * declaration order; per (pool, room) the matching order puts specific uses first, use 0 last.
     */
    private void encodeLines(Arrays a) {
        int n = rooms + extraLines.size();
        a.lines = n;
        a.pools = poolBound.size();
        a.allotment = java.util.Arrays.copyOf(allotment, n * days);
        a.freeSale = java.util.Arrays.copyOf(freeSale, n * words);
        a.onRequest = java.util.Arrays.copyOf(onRequest, n * words);
        a.lineRoom = new short[n];
        a.lineUse = new short[n];
        a.lineFallback = new short[n];
        java.util.Arrays.fill(a.lineFallback, (short) -1);
        int[] linePool = new int[n];
        for (int r = 0; r < rooms; r++) {
            a.lineRoom[r] = (short) r;
        }
        for (int k = 0; k < extraLines.size(); k++) {
            LineDef l = extraLines.get(k);
            int line = rooms + k;
            a.lineRoom[line] = (short) l.room;
            a.lineUse[line] = (short) l.use;
            linePool[line] = l.pool;
            System.arraycopy(l.allotment, 0, a.allotment, line * days, days);
            System.arraycopy(l.freeSale, 0, a.freeSale, line * words, words);
            System.arraycopy(l.onRequest, 0, a.onRequest, line * words, words);
        }
        for (int k = 0; k < extraLines.size(); k++) {
            LineDef l = extraLines.get(k);
            if (l.fallbackRoom >= 0) {
                int target = l.pool == 0 && l.fallbackUse == 0 ? l.fallbackRoom
                        : rooms + extraLines.indexOf(findLine(l.pool, l.fallbackRoom, l.fallbackUse));
                a.lineFallback[rooms + k] = (short) target;
            }
        }
        for (int line = 0; line < n; line++) {          // chains end within MAX_FALLBACK_HOPS hops, no cycles
            int at = a.lineFallback[line];
            int hops = 0;
            while (at >= 0) {
                require(++hops <= Limits.MAX_FALLBACK_HOPS && at != line, "fallback chain too long or cyclic");
                at = a.lineFallback[at];
            }
        }
        int pools = poolBound.size();
        a.poolRoomStart = new int[pools * rooms + 1];
        a.lineOrder = new short[n];
        int pos = 0;
        for (int p = 0; p < pools; p++) {
            for (int r = 0; r < rooms; r++) {
                a.poolRoomStart[p * rooms + r] = pos;
                for (int line = rooms; line < n; line++) {      // specific uses, in declaration order
                    if (linePool[line] == p && a.lineRoom[line] == r && a.lineUse[line] != 0) {
                        a.lineOrder[pos++] = (short) line;
                    }
                }
                if (p == 0) {
                    a.lineOrder[pos++] = (short) r;              // the house line: any occupancy, last
                } else {
                    for (int line = rooms; line < n; line++) {
                        if (linePool[line] == p && a.lineRoom[line] == r && a.lineUse[line] == 0) {
                            a.lineOrder[pos++] = (short) line;
                        }
                    }
                }
            }
        }
        a.poolRoomStart[pools * rooms] = pos;
        a.useMasks = new long[uses.size()];
        for (int u = 0; u < uses.size(); u++) {
            a.useMasks[u] = uses.get(u);
        }
        a.poolFlags = new byte[pools];
        for (int p = 0; p < pools; p++) {
            a.poolFlags[p] = (byte) (poolBound.get(p) ? HotelSnapshot.POOL_BOUND_TO_HOUSE : 0);
        }
    }

    private void encodeTariffs(Arrays a) {
        a.planSlots = new byte[plans];
        a.tariffOffset = new int[plans];
        a.tariffCount = new int[plans];
        a.tariffIndex = new short[plans * rooms * days];
        List<int[]> values = new ArrayList<>();
        int offset = 0;
        for (int p = 0; p < plans; p++) {
            int s = slotsOf(PricingMode.values()[planMode[p]]);
            int width = boards * s;
            a.planSlots[p] = (byte) s;
            a.tariffOffset[p] = offset;
            Map<Key, Integer> dictionary = new HashMap<>();
            int[] empty = new int[width];
            dictionary.put(new Key(empty), 0);
            values.add(empty);
            int[] pr = prices[p];
            for (int r = 0; r < rooms; r++) {
                for (int d = 0; d < days; d++) {
                    int[] v = java.util.Arrays.copyOfRange(pr, (r * days + d) * width, (r * days + d + 1) * width);
                    Integer idx = dictionary.get(new Key(v));
                    if (idx == null) {
                        idx = dictionary.size();
                        require(idx <= Limits.MAX_DICTIONARY, "too many distinct tariffs in plan " + p);
                        dictionary.put(new Key(v), idx);
                        values.add(v);
                    }
                    a.tariffIndex[(p * rooms + r) * days + d] = (short) (int) idx;
                }
            }
            a.tariffCount[p] = dictionary.size();
            offset += dictionary.size() * width;
        }
        a.tariffValues = new int[offset];
        int pos = 0;
        for (int[] v : values) {
            System.arraycopy(v, 0, a.tariffValues, pos, v.length);
            pos += v.length;
        }
    }

    /** Days per block of the precomputed price lower bounds. */
    static final int BOUND_BLOCK = 28;
    /** Block minimum when no night of the block is for sale: any stay touching it is not sellable. */
    static final int NOT_SELLABLE = Integer.MAX_VALUE;

    /**
     * Lower bounds for pruning: per plan, room, board and 28-day block, the cheapest main-slot price
     * of a night for sale (occupancy tables: the cheapest of the 1..5-adult slots). And evaluation
     * orders (plans, rooms and boards by typical price, cheapest first) so that a good winner shows
     * up early and the bounds discard the rest.
     */
    private void encodeBoundsAndOrders(Arrays a) {
        int blocks = (days + BOUND_BLOCK - 1) / BOUND_BLOCK;
        a.boundBlocks = blocks;
        a.blockMin = new int[plans * rooms * boards * blocks];
        double[] planTypical = new double[plans];
        a.roomOrder = new int[plans * rooms];
        a.boardOrder = new int[plans * boards];
        for (int p = 0; p < plans; p++) {
            int s = a.planSlots[p];
            // slots that can be the main one: the 1..5-adult prices, or unit / single use / first adult
            int mains = planMode[p] == PricingMode.OCCUPANCY_TABLE.ordinal() ? 5
                    : planMode[p] == PricingMode.POSITIONAL.ordinal() ? 3 : 1;
            int[] pr = prices[p];
            double[] roomSum = new double[rooms];
            double[] boardSum = new double[boards];
            long planSum = 0;
            long planCount = 0;
            for (int r = 0; r < rooms; r++) {
                for (int b = 0; b < boards; b++) {
                    for (int k = 0; k < blocks; k++) {
                        int min = NOT_SELLABLE;
                        for (int d = k * BOUND_BLOCK, e = Math.min(days, d + BOUND_BLOCK); d < e; d++) {
                            int base = ((r * days + d) * boards + b) * s;
                            for (int m = 0; m < mains; m++) {
                                int v = pr[base + m];
                                if (v > 0 && v < min) {
                                    min = v;
                                }
                            }
                        }
                        a.blockMin[((p * rooms + r) * boards + b) * blocks + k] = min;
                        if (min != NOT_SELLABLE) {
                            roomSum[r] += min;
                            boardSum[b] += min;
                            planSum += min;
                            planCount++;
                        }
                    }
                }
            }
            planTypical[p] = planCount == 0 ? Double.MAX_VALUE : (double) planSum / planCount;
            a.roomOrder[p * rooms] = 0;
            sortIndexes(roomSum, a.roomOrder, p * rooms);
            sortIndexes(boardSum, a.boardOrder, p * boards);
        }
        a.planOrder = new int[plans];
        sortIndexes(planTypical, a.planOrder, 0);
    }

    /** Writes into {@code out[from..]} the indexes of {@code keys} sorted by key (stable). */
    private static void sortIndexes(double[] keys, int[] out, int from) {
        Integer[] idx = new Integer[keys.length];
        for (int i = 0; i < idx.length; i++) {
            idx[i] = i;
        }
        java.util.Arrays.sort(idx, (x, y) -> Double.compare(keys[x], keys[y]));
        for (int i = 0; i < idx.length; i++) {
            out[from + i] = idx[i];
        }
    }

    private void encodeRestrictions(Arrays a) {
        int cells = plans * rooms * days;
        a.restrictionIndex = new short[cells];
        Map<Key, Integer> dictionary = new HashMap<>();
        List<long[]> sets = new ArrayList<>();
        long[] open = new long[9];
        dictionary.put(new Key(open), 0);
        sets.add(open);
        for (int i = 0; i < cells; i++) {
            long[] v = {rFlags[i], rMinLosArrival[i], rMaxLosArrival[i], rLosMask[i], rMinThrough[i], rMaxThrough[i],
                    rMinAdvance[i], rMaxAdvance[i], rClosedChannels[i]};
            Integer idx = dictionary.get(new Key(v));
            if (idx == null) {
                idx = dictionary.size();
                require(idx <= Limits.MAX_DICTIONARY, "too many distinct restriction sets");
                dictionary.put(new Key(v), idx);
                sets.add(v);
            }
            a.restrictionIndex[i] = (short) (int) idx;
        }
        int n = sets.size();
        a.rsFlags = new byte[n];
        a.rsMinLosArrival = new byte[n];
        a.rsMaxLosArrival = new byte[n];
        a.rsLosMask = new byte[n];
        a.rsMinThrough = new byte[n];
        a.rsMaxThrough = new byte[n];
        a.rsMinAdvance = new short[n];
        a.rsMaxAdvance = new short[n];
        a.rsClosedChannels = new long[n];
        for (int i = 0; i < n; i++) {
            long[] v = sets.get(i);
            a.rsFlags[i] = (byte) v[0];
            a.rsMinLosArrival[i] = (byte) v[1];
            a.rsMaxLosArrival[i] = (byte) v[2];
            a.rsLosMask[i] = (byte) v[3];
            a.rsMinThrough[i] = (byte) v[4];
            a.rsMaxThrough[i] = (byte) v[5];
            a.rsMinAdvance[i] = (short) v[6];
            a.rsMaxAdvance[i] = (short) v[7];
            a.rsClosedChannels[i] = v[8];
        }
    }

    private void encodePackages(Arrays a) {
        int n = packages.size();
        a.pkgPlans = new long[n];
        a.pkgRooms = new long[n];
        a.pkgBoards = new byte[n];
        a.pkgFrom = new int[n];
        a.pkgTo = new int[n];
        a.pkgRhythm = new byte[n];
        a.pkgWeekdays = new byte[n];
        a.pkgPerRoom = new int[n];
        a.pkgPerAdult = new int[n];
        a.pkgPerChild = new int[n];
        a.pkgFlat = new int[n];
        a.pkgPerBand = new int[n * Limits.MAX_BANDS];
        a.pkgPerInfant = new int[n];
        a.pkgFlatPerGuest = new int[n];
        a.pkgOccupancy = new long[n];
        a.pkgExtra = new int[n];
        for (int i = 0; i < n; i++) {
            PackageDef p = packages.get(i);
            a.pkgPlans[i] = p.plans;
            a.pkgRooms[i] = p.rooms;
            a.pkgBoards[i] = (byte) p.boards;
            a.pkgFrom[i] = p.from;
            a.pkgTo[i] = p.to;
            a.pkgRhythm[i] = (byte) p.rhythm.ordinal();
            a.pkgWeekdays[i] = (byte) p.weekdays;
            a.pkgPerRoom[i] = p.perRoom;
            a.pkgPerAdult[i] = p.perAdult;
            a.pkgPerChild[i] = p.perChild;
            a.pkgFlat[i] = p.flat;
            System.arraycopy(p.perBand, 0, a.pkgPerBand, i * Limits.MAX_BANDS, Limits.MAX_BANDS);
            a.pkgPerInfant[i] = p.perInfant;
            a.pkgFlatPerGuest[i] = p.perGuestAndStay;
            a.pkgOccupancy[i] = p.occupancy;
            a.pkgExtra[i] = p.extra;
        }
    }

    private void encodeOffers(Arrays a) {
        // benefits of one offer are kept together, at the place of the first one: stable sort by
        // (priority, first declaration of the group); index order = priority
        int[] rank = new int[offers.size()];
        Integer[] order = new Integer[offers.size()];
        for (int i = 0; i < order.length; i++) {
            order[i] = i;
        }
        // a group ranks by its first member's declaration index
        Map<Integer, Integer> groupFirst = new HashMap<>();
        for (int i = 0; i < offers.size(); i++) {
            OfferDef o = offers.get(i);
            rank[i] = i;
            if (o.group >= 0) {
                groupFirst.putIfAbsent(o.group, i);
                OfferDef head = offers.get(groupFirst.get(o.group));
                require(head.priority == o.priority && head.combinable == o.combinable,
                        "benefits of one offer must share priority and combinability");
                rank[i] = groupFirst.get(o.group);
            }
        }
        java.util.Arrays.sort(order, (x, y) -> {
            int c = Integer.compare(offers.get(x).priority, offers.get(y).priority);
            return c != 0 ? c : Integer.compare(rank[x], rank[y]);
        });
        List<OfferDef> sorted = new ArrayList<>();
        for (Integer i : order) {
            sorted.add(offers.get(i));
        }
        int n = sorted.size();
        a.offGroup = new short[n];
        a.offWeekdays = new byte[n];
        a.offClient = new int[n];
        a.offClientGroup = new int[n];
        a.offAgentTypes = new long[n];
        a.offSaleScopes = new long[n];
        a.offMarkets = new long[n * Limits.MARKET_WORDS];
        a.offPromo = new int[n];
        a.offLoyalty = new long[n];
        a.offMinRooms = new byte[n];
        a.offMaxRooms = new byte[n];
        a.offMinGuests = new byte[n];
        a.offMaxGuests = new byte[n];
        a.offGuestType = new byte[n];
        a.offOccupancy = new long[n];
        a.offTarget = new byte[n];
        Map<Integer, Integer> groupIndex = new HashMap<>();     // group id -> index of its first benefit
        for (int i = 0; i < n; i++) {
            OfferDef o = sorted.get(i);
            final int first = i;
            a.offGroup[i] = (short) (o.group < 0 ? i : groupIndex.computeIfAbsent(o.group, g -> first));
            a.offWeekdays[i] = (byte) o.weekdays;
            a.offClient[i] = o.client;
            a.offClientGroup[i] = o.clientGroup;
            a.offAgentTypes[i] = o.agentTypes;
            a.offSaleScopes[i] = o.saleScopes;
            System.arraycopy(o.markets, 0, a.offMarkets, i * Limits.MARKET_WORDS, Limits.MARKET_WORDS);
            a.offPromo[i] = o.promo;
            a.offLoyalty[i] = o.loyalty;
            a.offMinRooms[i] = (byte) o.minRooms;
            a.offMaxRooms[i] = (byte) o.maxRooms;
            a.offMinGuests[i] = (byte) o.minGuests;
            a.offMaxGuests[i] = (byte) o.maxGuests;
            a.offGuestType[i] = (byte) o.guestType;
            a.offOccupancy[i] = o.occupancy;
            a.offTarget[i] = (byte) o.target;
            if (o.effect == OfferEffect.ROOM_UPGRADE) {
                require(o.target < rooms, "upgrade room out of range");
            } else if (o.effect == OfferEffect.BOARD_UPGRADE) {
                require(o.target < boards, "upgrade board out of range");
            }
        }
        a.offType = new byte[n];
        a.offEffect = new byte[n];
        a.offCombinable = new boolean[n];
        a.offPlans = new long[n];
        a.offRooms = new long[n];
        a.offBoards = new byte[n];
        a.offChannels = new long[n];
        a.offBookFrom = new int[n];
        a.offBookTo = new int[n];
        a.offTravelFrom = new int[n];
        a.offTravelTo = new int[n];
        a.offMinNights = new byte[n];
        a.offMaxNights = new byte[n];
        a.offMinAdvance = new short[n];
        a.offMaxAdvance = new short[n];
        a.offValue = new int[n];
        a.offStay = new byte[n];
        a.offPay = new byte[n];
        for (int i = 0; i < n; i++) {
            OfferDef o = sorted.get(i);
            a.offType[i] = (byte) o.type.ordinal();
            a.offEffect[i] = (byte) o.effect.ordinal();
            a.offCombinable[i] = o.combinable;
            a.offPlans[i] = o.plans;
            a.offRooms[i] = o.rooms;
            a.offBoards[i] = (byte) o.boards;
            a.offChannels[i] = o.channels;
            a.offBookFrom[i] = o.bookFrom;
            a.offBookTo[i] = o.bookTo;
            a.offTravelFrom[i] = o.travelFrom;
            a.offTravelTo[i] = o.travelTo;
            a.offMinNights[i] = (byte) o.minNights;
            a.offMaxNights[i] = (byte) o.maxNights;
            a.offMinAdvance[i] = (short) o.minAdvance;
            a.offMaxAdvance[i] = (short) o.maxAdvance;
            a.offValue[i] = o.value;
            a.offStay[i] = (byte) o.stayNights;
            a.offPay[i] = (byte) o.payNights;
        }
    }

    private void encodeCancellation(Arrays a) {
        a.cxPlanStart = new int[plans + 1];
        a.planRefundable = new boolean[plans];
        int n = 0;
        for (int p = 0; p < plans; p++) {
            a.cxPlanStart[p] = n;
            n += cancellation.get(p).size();
        }
        a.cxPlanStart[plans] = n;
        a.cxFrom = new byte[n];
        a.cxDays = new short[n];
        a.cxDate = new int[n];
        a.cxBasis = new byte[n];
        a.cxValue = new int[n];
        a.cxType = new byte[n];
        a.cxPayment = new long[n];
        int i = 0;
        for (int p = 0; p < plans; p++) {
            boolean refundable = true;
            for (CancellationTier t : cancellation.get(p)) {
                a.cxFrom[i] = (byte) t.from.ordinal();
                a.cxDays[i] = (short) t.days;
                a.cxDate[i] = t.date;
                a.cxBasis[i] = (byte) t.basis.ordinal();
                a.cxValue[i] = t.value;
                a.cxType[i] = (byte) t.type.ordinal();
                a.cxPayment[i] = t.paymentMethods;
                if (t.type == PenaltyType.CANCELLATION && t.paymentMethods == -1L && t.from == DeadlineFrom.BOOKING && t.days == 0
                        && (t.basis == CancellationBasis.FULL || (t.basis == CancellationBasis.PERCENT && t.value >= Money.BP))) {
                    refundable = false;
                }
                i++;
            }
            a.planRefundable[p] = refundable;
        }
    }

    // ================================================================ copy-on-write

    /** Builder initialised with the content of {@code s} (dictionaries expanded back to days). */
    public static HotelSnapshotBuilder from(HotelSnapshot s) {
        HotelSnapshotBuilder b = new HotelSnapshotBuilder(s.hotelId, s.destinationId, s.firstDay, s.days, s.rooms, s.boards, s.plans);
        b.currency = s.currency;
        b.infantMaxAge = s.infantMaxAge;
        for (int i = 0; i < s.bandFromAge.length; i++) {
            b.bands.add(new int[]{s.bandFromAge[i], s.bandToAge[i]});
        }
        for (int r = 0; r < s.rooms; r++) {
            b.minAdults[r] = (byte) s.minAdults(r);
            b.maxAdults[r] = (byte) s.maxAdults(r);
            b.maxChildren[r] = (byte) s.maxChildren(r);
            b.maxInfants[r] = (byte) s.maxInfants(r);
            b.minOccupancy[r] = (byte) s.minOccupancy(r);
            b.maxOccupancy[r] = (byte) s.maxOccupancy(r);
            b.includedAdults[r] = (byte) s.includedAdults(r);
            b.allowedOccupancy[r] = s.allowedOccupancy(r);
            for (int d = 0; d < s.days; d++) {
                b.allotment[r * s.days + d] = (short) s.allotment(r, d);
                Bits.set(b.freeSale, r * s.words, d, s.inventoryMode(r, d) == InventoryMode.FREE_SALE);
                Bits.set(b.onRequest, r * s.words, d, s.inventoryMode(r, d) == InventoryMode.ON_REQUEST);
                Bits.set(b.roomStopSales, r * s.words, d, s.roomStopSales(r, d));
            }
        }
        for (int d = 0; d < s.days; d++) {
            Bits.set(b.hotelStopSales, 0, d, s.stopSales(d));
        }
        for (int p = 1; p < s.pools; p++) {
            b.pool(p, s.poolBoundToHouse(p));
        }
        for (int u = 1; u < s.uses(); u++) {
            b.use(u, s.useMask(u));
        }
        for (int line = s.rooms; line < s.lines; line++) {
            int pool = s.linePool(line);
            int room = s.lineRoom(line);
            int use = s.lineUse(line);
            b.distribution(pool, room, use);
            LineDef l = b.line(pool, room, use);
            for (int d = 0; d < s.days; d++) {
                l.allotment[d] = (short) s.lineAllotment(line, d);
                Bits.set(l.freeSale, 0, d, s.lineInventoryMode(line, d) == InventoryMode.FREE_SALE);
                Bits.set(l.onRequest, 0, d, s.lineInventoryMode(line, d) == InventoryMode.ON_REQUEST);
            }
        }
        for (int line = s.rooms; line < s.lines; line++) {
            int to = s.lineFallback(line);
            if (to >= 0) {
                b.fallback(s.linePool(line), s.lineRoom(line), s.lineUse(line), s.lineRoom(to), s.lineUse(to));
            }
        }
        for (int p = 0; p < s.plans; p++) {
            b.plan(p, s.pricingMode(p), s.commercialModel(p));
            b.planChannels[p] = s.planChannels(p);
            for (int w = 0; w < Limits.MARKET_WORDS; w++) {
                b.planMarkets[p * Limits.MARKET_WORDS + w] = s.planMarkets(p, w);
            }
            b.planAgentTypes[p] = s.planAgentTypes(p);
            b.planSaleScopes[p] = s.planSaleScopes(p);
            b.planClient[p] = s.planClient(p);
            b.planClientGroup[p] = s.planClientGroup(p);
            b.planPool[p] = s.planPool(p);
            b.planShare[p] = s.planShareBp(p);
            b.planPosFlags[p] = s.plan(p, HotelSnapshot.PL_POS_FLAGS);
            b.planMarkupMin[p] = s.markupMinCents(p);
            b.planMarkupMax[p] = s.markupMaxCents(p);
            b.planFxPpm[p] = s.exchangeRatePpm(p);
            b.planVatBp[p] = s.vatBp(p);
            b.planBandCount[p] = s.planBands(p);
            b.planInfantMax[p] = s.planInfantMaxAge(p);
            for (int band = 0; band < Limits.MAX_BANDS; band++) {
                b.planBandTo[p * Limits.MAX_BANDS + band] = s.planBandToAge(p, band);
            }
            b.planSellFrom[p] = s.planSellFromMinute(p);
            b.planSellTo[p] = s.planSellToMinute(p);
            b.planCommissionBp[p] = (short) s.commissionBp(p);
            b.infantPct[p] = (short) s.infantPct(p);
            b.infantFactor[p] = (short) s.infantFactor(p);
            for (int band = 0; band < Limits.MAX_BANDS; band++) {
                b.childPct[p * Limits.MAX_BANDS + band] = (short) s.childPct(p, band);
                b.childFactor[(p * Limits.MAX_BANDS + band) * 2] = (short) s.childFactor(p, band, 0);
                b.childFactor[(p * Limits.MAX_BANDS + band) * 2 + 1] = (short) s.childFactor(p, band, 1);
            }
            for (int pos = 0; pos < 5; pos++) {
                b.adultFactor[p * 5 + pos] = (short) s.adultFactor(p, pos);
            }
            int sl = s.slots(p);
            int[] pr = b.prices[p];
            for (int r = 0; r < s.rooms; r++) {
                for (int d = 0; d < s.days; d++) {
                    for (int board = 0; board < s.boards; board++) {
                        for (int k = 0; k < sl; k++) {
                            pr[((r * s.days + d) * s.boards + board) * sl + k] = s.price(p, r, board, d, k);
                        }
                    }
                    int i = (p * s.rooms + r) * s.days + d;
                    b.rFlags[i] = (byte) ((s.closed(p, r, d) ? HotelSnapshot.RS_CLOSED : 0)
                            | (s.closedToArrival(p, r, d) ? HotelSnapshot.RS_CTA : 0)
                            | (s.closedToDeparture(p, r, d) ? HotelSnapshot.RS_CTD : 0));
                    b.rMinLosArrival[i] = (byte) s.minLosArrival(p, r, d);
                    b.rMaxLosArrival[i] = (byte) s.maxLosArrival(p, r, d);
                    b.rLosMask[i] = (byte) s.losNotAvailable(p, r, d);
                    b.rMinThrough[i] = (byte) s.minStayThrough(p, r, d);
                    b.rMaxThrough[i] = (byte) s.maxStayThrough(p, r, d);
                    b.rMinAdvance[i] = (short) s.minAdvance(p, r, d);
                    b.rMaxAdvance[i] = (short) s.maxAdvance(p, r, d);
                    b.rClosedChannels[i] = s.closedChannels(p, r, d);
                }
            }
        }
        System.arraycopy(s.markupBp, 0, b.markupBp, 0, s.markupBp.length);
        System.arraycopy(s.markupFixed, 0, b.markupFixed, 0, s.markupFixed.length);
        for (int i = 0; i < s.packages(); i++) {
            b.packages.add(s.packageDef(i));
        }
        for (int i = 0; i < s.offers(); i++) {
            b.offers.add(s.offerDef(i));
        }
        for (int p = 0; p < s.plans; p++) {
            for (int t = 0; t < s.cancellationTiers(p); t++) {
                b.cancellation.get(p).add(s.cancellationTier(p, t));
            }
        }
        b.taxCents = s.taxCents;
        b.taxMinAge = s.taxMinAge;
        b.taxMaxNights = s.taxMaxNights;
        return b;
    }

    // ================================================================ helpers

    public static int slotsOf(PricingMode mode) {
        switch (mode) {
            case PER_ROOM:
                return 2;
            case PER_PERSON:
                return 1;
            case POSITIONAL:
                return Limits.MAX_SLOTS;
            default:
                return 6 + Limits.MAX_BANDS;
        }
    }

    private interface IntAction {
        void apply(int value);
    }

    private void forRooms(int room, IntAction action) {
        if (room == ALL) {
            for (int r = 0; r < rooms; r++) {
                action.apply(r);
            }
        } else {
            checkRoom(room);
            action.apply(room);
        }
    }

    private void forPlans(int plan, IntAction action) {
        if (plan == ALL) {
            for (int p = 0; p < plans; p++) {
                action.apply(p);
            }
        } else {
            checkPlan(plan);
            action.apply(plan);
        }
    }

    private void cells(int plan, int room, int from, int to, IntAction action) {
        int a = day(from);
        int e = dayEnd(from, to);
        forPlans(plan, p -> forRooms(room, r -> {
            for (int d = a; d < e; d++) {
                action.apply((p * rooms + r) * days + d);
            }
        }));
    }

    private HotelSnapshotBuilder flag(int plan, int room, int from, int to, int bit, boolean value) {
        cells(plan, room, from, to, i -> rFlags[i] = (byte) (value ? rFlags[i] | bit : rFlags[i] & ~bit));
        return this;
    }

    private static void byteRule(int v) {
        require(v >= 0 && v <= 127, "rule value out of range (0..127)");
    }

    private static void shortRule(int v) {
        require(v >= 0 && v <= 3650, "advance out of range (0..3650 days)");
    }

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

    private void checkPlan(int plan) {
        require(plan >= 0 && plan < plans, "plan out of range");
    }

    private void checkDeclared(int plan) {
        checkPlan(plan);
        require(planDefined[plan], "plan " + plan + " not declared");
    }

    static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }

    /** Array content as a map key. */
    private static final class Key {
        private final Object array;
        private final int hash;

        Key(int[] a) {
            this.array = a;
            this.hash = java.util.Arrays.hashCode(a);
        }

        Key(long[] a) {
            this.array = a;
            this.hash = java.util.Arrays.hashCode(a);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof Key)) {
                return false;
            }
            Object other = ((Key) o).array;
            if (array instanceof int[] && other instanceof int[]) {
                return java.util.Arrays.equals((int[]) array, (int[]) other);
            }
            if (array instanceof long[] && other instanceof long[]) {
                return java.util.Arrays.equals((long[]) array, (long[]) other);
            }
            return false;
        }
    }

    /** Hand-over of the built arrays to the snapshot constructor. */
    static final class Arrays {
        int hotelId;
        int destinationId;
        int firstDay;
        int days;
        int rooms;
        int boards;
        int plans;
        String currency;
        int infantMaxAge;
        byte[] bandFromAge;
        byte[] bandToAge;
        byte[] minAdults;
        byte[] maxAdults;
        byte[] maxChildren;
        byte[] maxInfants;
        byte[] minOccupancy;
        byte[] maxOccupancy;
        byte[] includedAdults;
        long[] allowedOccupancy;
        short[] allotment;
        long[] freeSale;
        long[] onRequest;
        long[] roomStopSales;
        long[] hotelStopSales;
        byte[] planMode;
        byte[] planCommercial;
        long[] planChannels;
        long[] planMarkets;
        int[] planPool;
        int[] planShare;
        int[] planPosFlags;
        int[] planMarkupMin;
        int[] planMarkupMax;
        int[] planFxPpm;
        int[] planVatBp;
        int[] pkgPerBand;
        int[] pkgPerInfant;
        int[] pkgFlatPerGuest;
        long[] pkgOccupancy;
        int[] pkgExtra;
        byte[] cxType;
        long[] cxPayment;

        int[] planBandCount;
        int[] planInfantMax;
        int[] planBandTo;
        int lines;
        int pools;
        short[] lineRoom;
        short[] lineUse;
        short[] lineFallback;
        int[] poolRoomStart;
        short[] lineOrder;
        long[] useMasks;
        byte[] poolFlags;
        short[] offGroup;
        byte[] offWeekdays;
        int[] offClient;
        int[] offClientGroup;
        long[] offAgentTypes;
        long[] offSaleScopes;
        long[] offMarkets;
        int[] offPromo;
        long[] offLoyalty;
        byte[] offMinRooms;
        byte[] offMaxRooms;
        byte[] offMinGuests;
        byte[] offMaxGuests;
        byte[] offGuestType;
        long[] offOccupancy;
        byte[] offTarget;

        long[] planAgentTypes;
        long[] planSaleScopes;
        int[] planClient;
        int[] planClientGroup;
        int[] planSellFrom;
        int[] planSellTo;
        short[] planCommissionBp;
        short[] markupBp;
        int[] markupFixed;
        short[] childPct;
        short[] infantPct;
        short[] adultFactor;
        short[] childFactor;
        short[] infantFactor;
        byte[] planSlots;
        int[] tariffOffset;
        int[] tariffCount;
        int[] tariffValues;
        short[] tariffIndex;
        int boundBlocks;
        int[] blockMin;
        int[] planOrder;
        int[] roomOrder;
        int[] boardOrder;
        boolean[] planRefundable;
        short[] restrictionIndex;
        byte[] rsFlags;
        byte[] rsMinLosArrival;
        byte[] rsMaxLosArrival;
        byte[] rsLosMask;
        byte[] rsMinThrough;
        byte[] rsMaxThrough;
        short[] rsMinAdvance;
        short[] rsMaxAdvance;
        long[] rsClosedChannels;
        long[] pkgPlans;
        long[] pkgRooms;
        byte[] pkgBoards;
        int[] pkgFrom;
        int[] pkgTo;
        byte[] pkgRhythm;
        byte[] pkgWeekdays;
        int[] pkgPerRoom;
        int[] pkgPerAdult;
        int[] pkgPerChild;
        int[] pkgFlat;
        byte[] offType;
        byte[] offEffect;
        boolean[] offCombinable;
        long[] offPlans;
        long[] offRooms;
        byte[] offBoards;
        long[] offChannels;
        int[] offBookFrom;
        int[] offBookTo;
        int[] offTravelFrom;
        int[] offTravelTo;
        byte[] offMinNights;
        byte[] offMaxNights;
        short[] offMinAdvance;
        short[] offMaxAdvance;
        int[] offValue;
        byte[] offStay;
        byte[] offPay;
        int[] cxPlanStart;
        byte[] cxFrom;
        short[] cxDays;
        int[] cxDate;
        byte[] cxBasis;
        int[] cxValue;
        int taxCents;
        int taxMinAge;
        int taxMaxNights;
    }

    // ================================================================ definitions

    /**
     * A mandatory package: charged on the nights of {@code [from, to)} selected by the rhythm, for
     * the plans/rooms/boards in the masks; not discounted by offers.
     */
    public static final class PackageDef {
        long plans = -1L;
        long rooms = -1L;
        int boards = 0xFF;
        int from = OPEN_START;
        int to = OPEN_END;
        PostingRhythm rhythm = PostingRhythm.EVERY_NIGHT;
        int weekdays = 0x7F;
        int perRoom;
        int perAdult;
        int perChild;
        int flat;
        int[] perBand = new int[Limits.MAX_BANDS];
        int perInfant;
        int perGuestAndStay;
        long occupancy;
        int extra;

        public PackageDef() {
        }

        PackageDef(long plans, long rooms, int boards, int from, int to, PostingRhythm rhythm, int weekdays,
                   int perRoom, int perAdult, int perChild, int flat) {
            this.plans = plans;
            this.rooms = rooms;
            this.boards = boards & 0xFF;
            this.from = from;
            this.to = to;
            this.rhythm = rhythm;
            this.weekdays = weekdays & 0x7F;
            this.perRoom = perRoom;
            this.perAdult = perAdult;
            this.perChild = perChild;
            this.flat = flat;
        }

        public PackageDef plans(long mask) { this.plans = mask; return this; }
        public PackageDef rooms(long mask) { this.rooms = mask; return this; }
        public PackageDef boards(int mask) { this.boards = mask; return this; }
        public PackageDef nights(int from, int to) { this.from = from; this.to = to; return this; }
        public PackageDef rhythm(PostingRhythm r) { this.rhythm = r; return this; }
        /** Weekday mask, bit 0 = Monday ... bit 6 = Sunday; implies rhythm WEEKDAYS. */
        public PackageDef weekdays(int mask) { this.weekdays = mask; this.rhythm = PostingRhythm.WEEKDAYS; return this; }
        public PackageDef perRoom(int cents) { this.perRoom = cents; return this; }
        public PackageDef perAdult(int cents) { this.perAdult = cents; return this; }
        public PackageDef perChild(int cents) { this.perChild = cents; return this; }
        public PackageDef flat(int cents) { this.flat = cents; return this; }
        /** Children of each band pay this on top of {@code perChild} (model-v3 §8). */
        public PackageDef perBand(int... cents) {
            require(cents.length <= Limits.MAX_BANDS, "too many bands");
            this.perBand = java.util.Arrays.copyOf(cents, Limits.MAX_BANDS);
            return this;
        }
        public PackageDef perInfant(int cents) { this.perInfant = cents; return this; }
        /** Per adult and child, once per stay. */
        public PackageDef perGuestAndStay(int cents) { this.perGuestAndStay = cents; return this; }
        /** Only for these adult/child combinations, bit {@code 8*adults + children} (0 = any). */
        public PackageDef occupancy(long mask) { this.occupancy = mask; return this; }
        /**
         * An optional extra with this code (≥ 1): charged only when the request asks for it, times
         * the quantity asked. 0 = mandatory (v2).
         */
        public PackageDef extra(int code) { this.extra = code; return this; }
        public int perBand(int band) { return perBand[band]; }
        public int perInfant() { return perInfant; }
        public int perGuestAndStay() { return perGuestAndStay; }
        public long occupancy() { return occupancy; }
        public int extra() { return extra; }

        public long plans() { return plans; }
        public long rooms() { return rooms; }
        public int boards() { return boards; }
        public int from() { return from; }
        public int to() { return to; }
        public PostingRhythm rhythm() { return rhythm; }
        public int weekdays() { return weekdays; }
        public int perRoom() { return perRoom; }
        public int perAdult() { return perAdult; }
        public int perChild() { return perChild; }
        public int flat() { return flat; }

        void validate() {
            require(from < to, "empty package window");
            require(perRoom >= 0 && perAdult >= 0 && perChild >= 0 && flat >= 0, "negative package amount");
            require(perRoom <= Limits.MAX_PRICE_CENTS && perAdult <= Limits.MAX_PRICE_CENTS
                    && perChild <= Limits.MAX_PRICE_CENTS && flat <= Limits.MAX_PRICE_CENTS, "package amount too high");
            for (int v : perBand) {
                require(v >= 0 && v <= Limits.MAX_PRICE_CENTS, "package band amount out of range");
            }
            require(perInfant >= 0 && perInfant <= Limits.MAX_PRICE_CENTS && perGuestAndStay >= 0
                    && perGuestAndStay <= Limits.MAX_PRICE_CENTS && extra >= 0, "package v3 amount out of range");
        }

        PackageDef copy() {
            return new PackageDef(plans, rooms, boards, from, to, rhythm, weekdays, perRoom, perAdult, perChild, flat)
                    .perBand(perBand).perInfant(perInfant).perGuestAndStay(perGuestAndStay).occupancy(occupancy).extra(extra);
        }
    }

    /** An offer: conditions, effect and combinability (docs/design/model-v2.md §8). */
    public static final class OfferDef {
        OfferType type;
        OfferEffect effect;
        int value;
        int stayNights;
        int payNights;
        boolean combinable;
        int priority;
        long plans = -1L;
        long rooms = -1L;
        int boards = 0xFF;
        long channels = -1L;
        int bookFrom = OPEN_START;
        int bookTo = OPEN_END;
        int travelFrom = OPEN_START;
        int travelTo = OPEN_END;
        int minNights;
        int maxNights;
        int minAdvance;
        int maxAdvance = -1;
        // model v3 §9
        int group = -1;                     // -1 = its own offer
        int weekdays = 0x7F;
        int client;
        int clientGroup;
        long agentTypes = -1L;
        long saleScopes = -1L;
        long[] markets = {-1L, -1L, -1L, -1L};
        int promo;
        long loyalty = -1L;
        int minRooms;
        int maxRooms;
        int minGuests;
        int maxGuests;
        int guestType;
        long occupancy;
        int target;

        public static final int WITH_CHILDREN = 1;
        public static final int ADULTS_ONLY = 2;

        /** Percent ({@code value} bp) or fixed ({@code value} cents) offer. */
        public OfferDef(OfferType type, OfferEffect effect, int value) {
            this.type = type;
            this.effect = effect;
            this.value = value;
        }

        /** Stay {@code stay} nights, pay {@code pay}. */
        public static OfferDef freeNights(int stay, int pay) {
            OfferDef o = new OfferDef(OfferType.FREE_NIGHTS, OfferEffect.FREE_NIGHTS, 0);
            o.stayNights = stay;
            o.payNights = pay;
            return o;
        }

        OfferDef(OfferType type, OfferEffect effect, int value, int stayNights, int payNights, boolean combinable,
                 int priority, long plans, long rooms, int boards, long channels, int bookFrom, int bookTo,
                 int travelFrom, int travelTo, int minNights, int maxNights, int minAdvance, int maxAdvance) {
            this.type = type;
            this.effect = effect;
            this.value = value;
            this.stayNights = stayNights;
            this.payNights = payNights;
            this.combinable = combinable;
            this.priority = priority;
            this.plans = plans;
            this.rooms = rooms;
            this.boards = boards & 0xFF;
            this.channels = channels;
            this.bookFrom = bookFrom;
            this.bookTo = bookTo;
            this.travelFrom = travelFrom;
            this.travelTo = travelTo;
            this.minNights = minNights;
            this.maxNights = maxNights;
            this.minAdvance = minAdvance;
            this.maxAdvance = maxAdvance;
        }

        /** Room upgrade: priced as the requested room, sold as {@code room} (model-v3 §9). */
        public static OfferDef roomUpgrade(int room) {
            return new OfferDef(OfferType.OTHER, OfferEffect.ROOM_UPGRADE, 0).target(room);
        }

        /** Board upgrade: priced as the requested board, sold as {@code board}. */
        public static OfferDef boardUpgrade(int board) {
            return new OfferDef(OfferType.OTHER, OfferEffect.BOARD_UPGRADE, 0).target(board);
        }

        /** Informative price in loyalty points per night of the window. */
        public static OfferDef points(int perNight) {
            return new OfferDef(OfferType.OTHER, OfferEffect.POINTS, perNight);
        }

        /**
         * Benefits of one offer share a group (any id ≥ 0, the same for all of them; they must share
         * priority and combinability): they apply together. Default: an offer of its own.
         */
        public OfferDef group(int g) { this.group = g; return this; }
        /** Nights on these weekdays only (bit 0 = Monday). */
        public OfferDef weekdays(int mask) { this.weekdays = mask & 0x7F; return this; }
        /** Client (0 = any), client group (0 = any), agent types and sale scopes masks. */
        public OfferDef audience(int client, int clientGroup, long agentTypes, long saleScopes) {
            this.client = client;
            this.clientGroup = clientGroup;
            this.agentTypes = agentTypes;
            this.saleScopes = saleScopes;
            return this;
        }
        /** Only these markets (0..255). */
        public OfferDef markets(int... list) {
            markets = new long[Limits.MARKET_WORDS];
            for (int m : list) {
                require(m >= 0 && m < Limits.MAX_MARKETS, "market out of range (0..255)");
                markets[m >>> 6] |= 1L << (m & 63);
            }
            return this;
        }
        OfferDef marketWords(long[] words) { this.markets = words.clone(); return this; }
        /** Only requests carrying this promo code (its index; 0 = no code needed). */
        public OfferDef promo(int code) { this.promo = code; return this; }
        /** Loyalty tiers (bit 0 = not a member). */
        public OfferDef loyalty(long tiers) { this.loyalty = tiers; return this; }
        /** Rooms in the request, min and max (0 = no max). */
        public OfferDef requestRooms(int min, int max) { this.minRooms = min; this.maxRooms = max; return this; }
        /** Guests per room (adults and children, not infants), min and max (0 = no max). */
        public OfferDef guestsPerRoom(int min, int max) { this.minGuests = min; this.maxGuests = max; return this; }
        /** 0 = any, {@link #WITH_CHILDREN}, {@link #ADULTS_ONLY}. */
        public OfferDef guestType(int type) { this.guestType = type; return this; }
        /** Room use: allowed adult/child combinations, bit {@code 8*adults + children} (0 = any). */
        public OfferDef occupancy(long mask) { this.occupancy = mask; return this; }
        public OfferDef target(int t) { this.target = t; return this; }

        public int group() { return group; }
        public int weekdays() { return weekdays; }
        public int client() { return client; }
        public int clientGroup() { return clientGroup; }
        public long agentTypes() { return agentTypes; }
        public long saleScopes() { return saleScopes; }
        public long marketWord(int word) { return markets[word]; }
        public int promo() { return promo; }
        public long loyalty() { return loyalty; }
        public int minRooms() { return minRooms; }
        public int maxRooms() { return maxRooms; }
        public int minGuests() { return minGuests; }
        public int maxGuests() { return maxGuests; }
        public int guestType() { return guestType; }
        public long occupancy() { return occupancy; }
        public int target() { return target; }

        /** Free-nights effect: stay {@code stay} nights, pay {@code pay}. */
        public OfferDef stayPay(int stay, int pay) { this.stayNights = stay; this.payNights = pay; return this; }
        public OfferDef combinable(boolean c) { this.combinable = c; return this; }
        /** Lower = applied first in a cascade; ties keep declaration order. */
        public OfferDef priority(int p) { this.priority = p; return this; }
        public OfferDef plans(long mask) { this.plans = mask; return this; }
        public OfferDef rooms(long mask) { this.rooms = mask; return this; }
        public OfferDef boards(int mask) { this.boards = mask; return this; }
        public OfferDef channels(long mask) { this.channels = mask; return this; }
        /** Booking days {@code [from, to)}. */
        public OfferDef bookingWindow(int from, int to) { this.bookFrom = from; this.bookTo = to; return this; }
        /** Nights {@code [from, to)} the effect applies to. */
        public OfferDef travelWindow(int from, int to) { this.travelFrom = from; this.travelTo = to; return this; }
        public OfferDef minNights(int n) { this.minNights = n; return this; }
        public OfferDef maxNights(int n) { this.maxNights = n; return this; }
        /** Early booking: booked at least {@code days} before arrival. */
        public OfferDef minAdvance(int days) { this.minAdvance = days; return this; }
        /** Last minute: booked at most {@code days} before arrival. */
        public OfferDef maxAdvance(int days) { this.maxAdvance = days; return this; }

        public OfferType type() { return type; }
        public OfferEffect effect() { return effect; }
        public int value() { return value; }
        public int stayNights() { return stayNights; }
        public int payNights() { return payNights; }
        public boolean combinable() { return combinable; }
        public int priority() { return priority; }
        public long plans() { return plans; }
        public long rooms() { return rooms; }
        public int boards() { return boards; }
        public long channels() { return channels; }
        public int bookFrom() { return bookFrom; }
        public int bookTo() { return bookTo; }
        public int travelFrom() { return travelFrom; }
        public int travelTo() { return travelTo; }
        public int minNights() { return minNights; }
        public int maxNights() { return maxNights; }
        public int minAdvance() { return minAdvance; }
        public int maxAdvance() { return maxAdvance; }

        void validate() {
            require(type != null && effect != null, "offer type and effect required");
            switch (effect) {
                case PERCENT:
                    require(value > 0 && value < Money.BP, "percent must be in (0, 10000) bp");
                    break;
                case FREE_NIGHTS:
                    require(stayNights >= 2 && payNights >= 1 && payNights < stayNights && stayNights <= Limits.MAX_NIGHTS,
                            "free nights: stay > pay >= 1");
                    break;
                case ROOM_UPGRADE:
                    require(target >= 0 && target < Limits.MAX_ROOM_TYPES, "upgrade room out of range");
                    break;
                case BOARD_UPGRADE:
                    require(target >= 0 && target < 8, "upgrade board out of range");
                    break;
                case POINTS:
                    require(value > 0 && value <= Limits.MAX_PRICE_CENTS, "points out of range");
                    break;
                default:
                    require(value > 0 && value <= Limits.MAX_PRICE_CENTS, "fixed amount out of range");
            }
            require(bookFrom < bookTo && travelFrom < travelTo, "empty offer window");
            require(minNights >= 0 && minNights <= Limits.MAX_NIGHTS && maxNights >= 0 && maxNights <= Limits.MAX_NIGHTS,
                    "offer nights out of range");
            require(minAdvance >= 0 && minAdvance <= 3650 && maxAdvance >= -1 && maxAdvance <= 3650, "offer advance out of range");
            require(client >= 0 && clientGroup >= 0 && promo >= 0, "offer client, group and promo must be >= 0");
            require(minRooms >= 0 && minRooms <= Limits.MAX_ROOMS && maxRooms >= 0 && maxRooms <= Limits.MAX_ROOMS
                    && minGuests >= 0 && minGuests <= 127 && maxGuests >= 0 && maxGuests <= 127, "offer rooms or guests out of range");
            require(guestType >= 0 && guestType <= 2, "offer guest type out of range");
        }

        OfferDef copy() {
            return new OfferDef(type, effect, value, stayNights, payNights, combinable, priority, plans, rooms, boards,
                    channels, bookFrom, bookTo, travelFrom, travelTo, minNights, maxNights, minAdvance, maxAdvance)
                    .group(group).weekdays(weekdays).audience(client, clientGroup, agentTypes, saleScopes)
                    .marketWords(markets).promo(promo).loyalty(loyalty).requestRooms(minRooms, maxRooms)
                    .guestsPerRoom(minGuests, maxGuests).guestType(guestType).occupancy(occupancy).target(target);
        }
    }

    /** One tier of a cancellation policy. */
    public static final class CancellationTier {
        final DeadlineFrom from;
        final int days;
        final int date;
        final CancellationBasis basis;
        final int value;
        PenaltyType type = PenaltyType.CANCELLATION;
        long paymentMethods = -1L;

        public CancellationTier(DeadlineFrom from, int days, int date, CancellationBasis basis, int value) {
            require(from != null && basis != null, "cancellation tier incomplete");
            require(days >= 0 && days <= 3650, "cancellation days out of range");
            this.from = from;
            this.days = days;
            this.date = date;
            this.basis = basis;
            this.value = value;
        }

        /** Cancelling less than {@code days} before arrival costs {@code basis/value}. */
        public static CancellationTier beforeArrival(int days, CancellationBasis basis, int value) {
            return new CancellationTier(DeadlineFrom.ARRIVAL, days, 0, basis, value);
        }

        /** Non-refundable from the moment of booking. */
        public static CancellationTier nonRefundable() {
            return new CancellationTier(DeadlineFrom.BOOKING, 0, 0, CancellationBasis.FULL, 0);
        }

        public DeadlineFrom from() { return from; }
        public int days() { return days; }
        public int date() { return date; }
        public CancellationBasis basis() { return basis; }
        public int value() { return value; }
        public PenaltyType type() { return type; }
        public long paymentMethods() { return paymentMethods; }

        /** What the tier charges for (model-v3 §12); default cancellation. */
        public CancellationTier type(PenaltyType t) {
            require(t != null, "penalty type required");
            this.type = t;
            return this;
        }

        /** Only for bookings paid with these methods (bit = method 0..63); default all. */
        public CancellationTier paymentMethods(long mask) {
            this.paymentMethods = mask;
            return this;
        }
    }
}
