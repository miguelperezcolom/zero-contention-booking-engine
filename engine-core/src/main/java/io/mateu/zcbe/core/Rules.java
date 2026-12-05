package io.mateu.zcbe.core;

import static io.mateu.zcbe.core.HotelSnapshot.*;

/**
 * Rules shared by search, valuation and diagnostics, so they always agree
 * (docs/design/model-v2.md). Static, allocation-free; working state lives in the request.
 * They read the packed layout of {@link HotelSnapshot}.
 */
final class Rules {

    static final int UNAVAILABLE = -1;
    static final int AVAILABLE = 0;
    static final int AVAILABLE_ON_REQUEST = 1;

    private Rules() {
    }

    // ================================================================ hotel level

    /** Stay inside the horizon and no hotel stop sales on any night. Returns the day index or -1. */
    static int openDayIndex(HotelSnapshot h, int checkIn, int nights) {
        int d0 = checkIn - h.firstDay;
        if (d0 < 0 || d0 + nights > h.days) {
            return -1;
        }
        if (Bits.anySet(h.bits, 0, d0, d0 + nights)) {
            return -1;
        }
        return d0;
    }

    /**
     * Classifies guests with the hotel's age policy into {@code effAdults}, {@code effChildren}
     * (bands oldest first in {@code childBands}), {@code effInfants}, and counts tourist-tax payers.
     */
    static void classify(HotelSnapshot h, SearchRequest req) {
        int adults = req.adults;
        int children = 0;
        int infants = 0;
        int payers = req.adults;
        int[] bands = req.childBands;
        for (int i = 0; i < req.childCount; i++) {
            int age = req.childAges[i];
            if (age >= h.taxMinAge) {
                payers++;
            }
            int c = h.ageClass(age);
            if (c == -2) {
                adults++;
            } else if (c == -1) {
                infants++;
            } else {
                int j = children++;                     // keep oldest (highest band) first
                while (j > 0 && bands[j - 1] < c) {
                    bands[j] = bands[j - 1];
                    j--;
                }
                bands[j] = c;
            }
        }
        req.effAdults = adults;
        req.effChildren = children;
        req.effInfants = infants;
        req.taxPayers = payers;
        hotelPriceClasses(req);
    }

    /** Prices use the hotel's classification (plans without their own bands). */
    private static void hotelPriceClasses(SearchRequest req) {
        req.priceAdults = req.effAdults;
        req.priceChildren = req.effChildren;
        req.priceInfants = req.effInfants;
        System.arraycopy(req.childBands, 0, req.priceBands, 0, req.effChildren);
        req.priceClassOf = -1;
    }

    /**
     * Classification for the prices of plan {@code p} (model v3 §2): the plan's own bands if it has
     * them, else the hotel's. Occupancy and inventory always use the hotel's.
     */
    static void priceClasses(HotelSnapshot h, int p, SearchRequest req) {
        int o = h.planBase + p * PLAN_STRIDE;
        int[] hdr = h.hdr;
        int own = hdr[o + PL_OWN_BANDS];
        if (own == 0) {
            if (req.priceClassOf != -1) {
                hotelPriceClasses(req);
            }
            return;
        }
        if (req.priceClassOf == p) {
            return;
        }
        int infantMax = hdr[o + PL_INFANT_MAX];
        int adults = req.adults;
        int children = 0;
        int infants = 0;
        int[] bands = req.priceBands;
        for (int i = 0; i < req.childCount; i++) {
            int age = req.childAges[i];
            int c = -2;
            if (age <= infantMax) {
                c = -1;
            } else {
                for (int k = 0; k < own; k++) {
                    if (age <= hdr[o + PL_BAND_TO + k]) {
                        c = k;
                        break;
                    }
                }
            }
            if (c == -2) {
                adults++;
            } else if (c == -1) {
                infants++;
            } else {
                int j = children++;                     // keep oldest (highest band) first
                while (j > 0 && bands[j - 1] < c) {
                    bands[j] = bands[j - 1];
                    j--;
                }
                bands[j] = c;
            }
        }
        req.priceAdults = adults;
        req.priceChildren = children;
        req.priceInfants = infants;
        req.priceClassOf = p;
    }

    // ================================================================ room level (shared by plans)

    static boolean occupancyFits(HotelSnapshot h, int r, int adults, int children, int infants) {
        int[] hdr = h.hdr;
        int o = r * ROOM_STRIDE;
        if (adults < hdr[o + RM_MIN_ADULTS] || adults > hdr[o + RM_MAX_ADULTS] || children > hdr[o + RM_MAX_CHILDREN]
                || infants > hdr[o + RM_MAX_INFANTS]) {
            return false;
        }
        int occupancy = adults + children;
        if (occupancy < hdr[o + RM_MIN_OCC] || occupancy > hdr[o + RM_MAX_OCC]) {
            return false;
        }
        long allowed = h.masks[r];
        return allowed == 0 || (adults < 8 && children < 8 && (allowed & (1L << (8 * adults + children))) != 0);
    }

    /** Inventory of a room type's house line over the stay for {@code units} rooms (v2 behaviour). */
    static int inventory(HotelSnapshot h, int r, int d0, int nights, int units) {
        if (Bits.anySet(h.bits, h.bitsRoomStop + r * h.words, d0, d0 + nights)) {
            return UNAVAILABLE;
        }
        return lineInventory(h, r, d0, nights, units, (int) Money.BP);
    }

    /**
     * Inventory of one line over the stay for {@code units} rooms (range checks on the bitsets
     * first). A plan limited to a share of the pool sees {@code units * shareBp / BP} (rounded down).
     */
    static int lineInventory(HotelSnapshot h, int line, int d0, int nights, int units, int shareBp) {
        long[] bits = h.bits;
        int w = line * h.words;
        int end = d0 + nights;
        short[] allotment = h.allotment;
        int base = line * h.days + d0;
        boolean special = h.lineSpecial[line];          // most lines are plain allotment every night
        boolean freeSale = special && Bits.anySet(bits, h.bitsFreeSale + w, d0, end);
        boolean onRequest = special && Bits.anySet(bits, h.bitsOnRequest + w, d0, end);
        boolean share = shareBp < Money.BP;
        if (!freeSale && !onRequest) {
            for (int i = 0; i < nights; i++) {          // the common case: plain allotment
                int a = share ? (int) (allotment[base + i] * shareBp / Money.BP) : allotment[base + i];
                if (a < units) {
                    return UNAVAILABLE;
                }
            }
            return AVAILABLE;
        }
        int status = AVAILABLE;
        for (int i = 0; i < nights; i++) {
            int d = d0 + i;
            if (freeSale && Bits.get(bits, h.bitsFreeSale + w, d)) {
                continue;
            }
            if (onRequest && Bits.get(bits, h.bitsOnRequest + w, d)) {
                status = AVAILABLE_ON_REQUEST;
                continue;
            }
            int a = share ? (int) (allotment[base + i] * shareBp / Money.BP) : allotment[base + i];
            if (a < units) {
                return UNAVAILABLE;
            }
        }
        return status;
    }

    /**
     * The inventory line that sells room {@code r} to plan {@code p} for the classified occupancy
     * (docs/design/model-v3.md §5), or -1; its status goes to {@code req.lineStatus}.
     */
    static int planRoomLine(HotelSnapshot h, int p, int r, SearchRequest req, int d0, int nights, int units) {
        int o = h.planBase + p * PLAN_STRIDE;
        return poolRoomLine(h, h.hdr[o + PL_POOL], r, req, d0, nights, units, h.hdr[o + PL_SHARE]);
    }

    /**
     * The line of {@code pool} that sells room {@code r}: the first of the pool's lines for the room
     * whose use allows the occupancy; if it cannot sell the stay, its fallbacks in turn. A pool bound
     * to the house also needs the house to have the room. Room stop sales close every pool.
     */
    static int poolRoomLine(HotelSnapshot h, int pool, int r, SearchRequest req, int d0, int nights, int units, int shareBp) {
        if (h.roomStops[r] && Bits.anySet(h.bits, h.bitsRoomStop + r * h.words, d0, d0 + nights)) {
            req.lineStatus = UNAVAILABLE;
            return -1;
        }
        int line = matchingLine(h, pool, r, req.effAdults, req.effChildren);
        for (int hop = 0; line >= 0 && hop <= Limits.MAX_FALLBACK_HOPS; hop++) {
            int status = lineInventory(h, line, d0, nights, units, shareBp);
            if (status != UNAVAILABLE) {
                if (pool != 0 && (h.poolFlags[pool] & POOL_BOUND_TO_HOUSE) != 0) {
                    int house = matchingLine(h, 0, r, req.effAdults, req.effChildren);
                    int houseStatus = house < 0 ? UNAVAILABLE : lineInventory(h, house, d0, nights, units, (int) Money.BP);
                    if (houseStatus == UNAVAILABLE) {
                        break;
                    }
                    status = Math.max(status, houseStatus);
                }
                req.lineStatus = status;
                return line;
            }
            line = h.lineFallback[line];
        }
        req.lineStatus = UNAVAILABLE;
        return -1;
    }

    /** First line of (pool, room) whose use allows the occupancy, or -1. */
    static int matchingLine(HotelSnapshot h, int pool, int r, int adults, int children) {
        int direct = h.poolRoomDirect[pool * h.rooms + r];
        if (direct >= 0) {
            return direct;                              // the first line takes any occupancy (always, in v2-shaped data)
        }
        long bit = adults < 8 && children < 8 ? 1L << (8 * adults + children) : 0;
        int at = pool * h.rooms + r;
        for (int k = h.poolRoomStart[at], end = h.poolRoomStart[at + 1]; k < end; k++) {
            int line = h.lineOrder[k];
            long mask = h.useMasks[h.lineUse[line]];
            if (mask == 0 || (mask & bit) != 0) {
                return line;
            }
        }
        return -1;
    }

    // ================================================================ plan level

    /**
     * Audience of a plan (docs/design/model-v3.md §4): client and client group (0 = any), agent
     * type, sale scope, channel, market and sell window (epoch minutes).
     */
    static boolean planSellable(HotelSnapshot h, int p, SearchRequest req) {
        int o = h.planBase + p * PLAN_STRIDE;
        int[] hdr = h.hdr;
        long[] masks = h.masks;
        int client = hdr[o + PL_CLIENT];
        int group = hdr[o + PL_CLIENT_GROUP];
        return (masks[h.maskPlanChannels + p] & (1L << req.channel)) != 0
                && (masks[h.maskPlanMarkets + p * Limits.MARKET_WORDS + (req.market >>> 6)] & (1L << (req.market & 63))) != 0
                && (client == 0 || client == req.client) && (group == 0 || group == req.clientGroup)
                && (masks[h.maskPlanAgentTypes + p] & (1L << req.agentType)) != 0
                && (masks[h.maskPlanSaleScopes + p] & (1L << req.saleScope)) != 0
                && req.bookingMinute >= hdr[o + PL_SELL_FROM] && req.bookingMinute < hdr[o + PL_SELL_TO];
    }

    /**
     * All restrictions of a plan and room for the stay (docs/design/model-v2.md §6). Consecutive
     * nights usually share a restriction set: a set is checked once per run (release grows with the
     * night, so passing it on the first night of a run passes the rest).
     */
    static boolean restrictionsOk(HotelSnapshot h, int p, int r, int d0, int nights, int lead, int channel) {
        short[] cal = h.cal;
        int[] hdr = h.hdr;
        int rsBase = h.rsBase;
        int at = ((p * h.rooms + r) * h.days + d0) * 2 + 1;
        int arrival = cal[at];
        if (arrival != 0) {
            int o = rsBase + arrival * RS_STRIDE;
            if ((hdr[o + RS_FLAGS] & RS_CTA) != 0) {
                return false;
            }
            int max = hdr[o + RS_MAX_LOS_ARRIVAL];
            if (nights < hdr[o + RS_MIN_LOS_ARRIVAL] || (max != 0 && nights > max)) {
                return false;
            }
            if (nights <= 8 && (hdr[o + RS_LOS_MASK] & (1 << (nights - 1))) != 0) {
                return false;
            }
            int maxAdv = hdr[o + RS_MAX_ADVANCE];
            if (maxAdv != 0 && lead > maxAdv) {
                return false;
            }
        }
        long channelBit = 1L << channel;
        int previous = -1;
        for (int i = 0; i < nights; i++, at += 2) {
            int s = cal[at];
            if (s == previous || s == 0) {
                previous = s;
                continue;                               // same set as the night before, or fully open
            }
            previous = s;
            int o = rsBase + s * RS_STRIDE;
            int flags = hdr[o + RS_FLAGS];
            if ((flags & RS_CLOSED) != 0
                    || ((flags & RS_HAS_CHANNELS) != 0 && (h.masks[h.maskClosedChannels + s] & channelBit) != 0)) {
                return false;
            }
            int max = hdr[o + RS_MAX_THROUGH];
            if (nights < hdr[o + RS_MIN_THROUGH] || (max != 0 && nights > max)) {
                return false;
            }
            if (lead + i < hdr[o + RS_MIN_ADVANCE]) {
                return false;
            }
        }
        int departure = d0 + nights;
        if (departure < h.days) {
            int s = cal[((p * h.rooms + r) * h.days + departure) * 2 + 1];
            if ((hdr[rsBase + s * RS_STRIDE + RS_FLAGS] & RS_CTD) != 0) {
                return false;
            }
        }
        return true;
    }

    // ================================================================ prices

    /**
     * Computes the slot weights (basis points) of plan {@code p}, room {@code r} for the classified
     * occupancy into {@code req.weights} / {@code req.nonZeroSlots}.
     *
     * @return the main slot (not for sale when its price is {@code <= 0}), or -1 if this plan cannot
     *         price the occupancy
     */
    static int weights(HotelSnapshot h, int p, int r, SearchRequest req) {
        priceClasses(h, p, req);
        int[] hdr = h.hdr;
        int o = h.planBase + p * PLAN_STRIDE;
        long[] w = req.weights;
        int slots = hdr[o + PL_SLOTS];
        for (int k = 0; k < slots; k++) {
            w[k] = 0;
        }
        int adults = req.priceAdults;
        int children = req.priceChildren;
        int infants = req.priceInfants;
        int[] bands = req.priceBands;
        int main;
        switch (hdr[o + PL_MODE]) {
            case 0: { // PER_ROOM
                main = 0;
                w[0] = Money.BP;
                long extra = (long) Math.max(0, adults - hdr[r * ROOM_STRIDE + RM_INCLUDED]) * Money.BP;
                for (int c = 0; c < children; c++) {
                    extra += hdr[o + PL_CHILD_PCT + bands[c]];
                }
                extra += (long) infants * hdr[o + PL_INFANT_PCT];
                w[1] = extra;
                break;
            }
            case 1: { // PER_PERSON
                main = 0;
                long f = 0;
                if (adults == 1) {
                    f += hdr[o + PL_ADULT_FACTOR];
                } else {
                    for (int a = 1; a <= adults; a++) {
                        f += hdr[o + PL_ADULT_FACTOR + Math.min(a, 4)];
                    }
                }
                for (int c = 0; c < children; c++) {
                    f += hdr[o + PL_CHILD_FACTOR + bands[c] * 2 + (c == 0 ? 0 : 1)];
                }
                f += (long) infants * hdr[o + PL_INFANT_FACTOR];
                w[0] = f;
                break;
            }
            case 3: { // POSITIONAL: every occupied position weighs 1
                int flags = hdr[o + PL_POS_FLAGS];
                if ((flags & POS_SINGLE_USE) != 0 && adults == 1 && children == 0) {
                    main = 1;                           // a lone adult pays the single-use price
                    w[1] = Money.BP;
                } else {
                    main = (flags & POS_PER_UNIT) != 0 ? 0 : 2;
                    if (main == 0) {
                        w[0] = Money.BP;
                    }
                    for (int a = 1; a <= adults; a++) {
                        w[1 + Math.min(a, Limits.POS_ADULTS)] += Money.BP;
                    }
                    for (int c = 0; c < children; c++) {
                        w[2 + Limits.POS_ADULTS + bands[c] * Limits.POS_CHILDREN + Math.min(c, Limits.POS_CHILDREN - 1)] += Money.BP;
                    }
                }
                if (infants > 0) {
                    w[slots - 1] += (long) infants * Money.BP;
                }
                break;
            }
            default: { // OCCUPANCY_TABLE
                main = Math.min(adults, 5) - 1;
                w[main] = Money.BP;
                if (adults > 5) {
                    w[5] = (long) (adults - 5) * Money.BP;
                }
                for (int c = 0; c < children; c++) {
                    w[6 + bands[c]] += Money.BP;
                }
                break;
            }
        }
        int n = 0;
        for (int k = 0; k < slots; k++) {
            if (w[k] != 0) {
                req.nonZeroSlots[n++] = k;
            }
        }
        req.nonZeroCount = n;
        return main;
    }

    /**
     * hdr offset of the tariff of each night for a plan and room, board 0, into
     * {@code req.nightOffsets}: read once, reused by every board.
     */
    static void nightOffsets(HotelSnapshot h, int p, int r, int d0, int nights, SearchRequest req) {
        int o = h.planBase + p * PLAN_STRIDE;
        int tariffs = h.hdr[o + PL_TARIFFS];
        int width = h.boards * h.hdr[o + PL_SLOTS];
        short[] cal = h.cal;
        int at = ((p * h.rooms + r) * h.days + d0) * 2;
        int[] out = req.nightOffsets;
        for (int i = 0; i < nights; i++, at += 2) {
            out[i] = tariffs + cal[at] * width;
        }
    }

    /** Weekday of an epoch day, Monday = 0. */
    static int weekday(int epochDay) {
        return Math.floorMod(epochDay + 3, 7);
    }

    /** Nights of the stay each package is charged on (independent of plan, room and board). */
    static void preparePackages(HotelSnapshot h, SearchRequest req) {
        int n = req.nights;
        long occupancyBit = req.effAdults < 8 && req.effChildren < 8 ? 1L << (8 * req.effAdults + req.effChildren) : 0;
        for (int k = 0; k < h.pkgPlans.length; k++) {
            int qty = 1;
            int extra = h.pkgExtra[k];
            if (extra != 0) {
                qty = 0;
                for (int i = 0; i < req.extraCount; i++) {
                    if (req.extraCodes[i] == extra) {
                        qty = req.extraQuantities[i];
                    }
                }
            }
            int count = 0;
            if (qty > 0 && (h.pkgOccupancy[k] == 0 || (h.pkgOccupancy[k] & occupancyBit) != 0)) {
                for (int i = 0; i < n; i++) {
                    if (packageOnNight(h, k, req.checkIn + i, i, n)) {
                        count++;
                    }
                }
            }
            req.packageNights[k] = count;
            req.packageQty[k] = qty;
            long perNight = h.pkgPerRoom[k] + (long) req.effAdults * h.pkgPerAdult[k] + (long) req.effChildren * h.pkgPerChild[k]
                    + (long) req.effInfants * h.pkgPerInfant[k];
            for (int c = 0; c < req.effChildren; c++) {
                perNight += h.pkgPerBand[k * Limits.MAX_BANDS + req.childBands[c]];
            }
            req.packagePerNight[k] = perNight;
            req.packagePerStay[k] = h.pkgFlat[k] + (long) (req.effAdults + req.effChildren) * h.pkgFlatPerGuest[k];
        }
    }

    /** Whether package {@code k} is charged to (plan, room, board): offered in the stay, mandatory or asked for, in scope. */
    static boolean packageActive(HotelSnapshot h, SearchRequest req, int k, int p, int r, int b) {
        return req.packageNights[k] > 0 && packageApplies(h, k, p, r, b);
    }

    /** Every extra the request asks for can be provided with (plan, room, board). */
    static boolean extrasAvailable(HotelSnapshot h, SearchRequest req, int p, int r, int b) {
        for (int i = 0; i < req.extraCount; i++) {
            int code = req.extraCodes[i];
            boolean found = false;
            for (int k = 0; k < h.pkgPlans.length && !found; k++) {
                found = h.pkgExtra[k] == code && packageActive(h, req, k, p, r, b);
            }
            if (!found) {
                return false;
            }
        }
        return true;
    }

    static boolean packageOnNight(HotelSnapshot h, int k, int date, int i, int nights) {
        if (date < h.pkgFrom[k] || date >= h.pkgTo[k]) {
            return false;
        }
        switch (h.pkgRhythm[k]) {
            case 1:
                return i == 0;                              // ARRIVAL_NIGHT
            case 2:
                return i == nights - 1;                     // LAST_NIGHT
            case 3:
                return (h.pkgWeekdays[k] & (1 << weekday(date))) != 0;
            default:
                return true;                                // EVERY_NIGHT
        }
    }

    static boolean packageApplies(HotelSnapshot h, int k, int p, int r, int b) {
        return (h.pkgPlans[k] & (1L << p)) != 0 && (h.pkgRooms[k] & (1L << r)) != 0 && (h.pkgBoards[k] & (1 << b)) != 0;
    }

    /** Package amount for one room of the stay, in units of 10^-4 cent. */
    static long packageUnits(HotelSnapshot h, SearchRequest req, int p, int r, int b) {
        long total = 0;
        for (int k = 0; k < h.pkgPlans.length; k++) {
            if (!packageActive(h, req, k, p, r, b)) {
                continue;
            }
            total += (req.packagePerNight[k] * req.packageNights[k] + req.packagePerStay[k]) * req.packageQty[k];
        }
        return total * Money.BP;
    }

    // ================================================================ offers

    /**
     * Offers eligible for this request (channel, booking window, nights, advance, travel window
     * overlapping the stay), their night ranges, and an upper bound of the possible discount.
     */
    static void prepareOffers(HotelSnapshot h, SearchRequest req, int lead) {
        int n = req.nights;
        int count = 0;
        long bestSingleBp = 0;
        long bestSingleFixed = 0;
        long comboRemaining = Money.BP;
        long comboFixed = 0;
        int startWeekday = weekday(req.checkIn);
        long groupBp = 0;                               // the non-combinable group being summed
        long groupFixed = 0;
        int group = -1;
        for (int o = 0; o < h.offType.length; o++) {
            if (!offerConditions(h, o, req, lead)) {
                continue;
            }
            long from = Math.max(0L, (long) h.offTravelFrom[o] - req.checkIn);
            long to = Math.min((long) n, (long) h.offTravelTo[o] - req.checkIn);
            if (from >= to) {
                continue;
            }
            long nightsMask = (to - from == 64 ? -1L : (1L << (to - from)) - 1) << from;
            int weekdays = h.offWeekdays[o];
            if (weekdays != 0x7F) {
                for (long left = nightsMask; left != 0; left &= left - 1) {
                    int i = Long.numberOfTrailingZeros(left);
                    if ((weekdays & (1 << ((startWeekday + i) % 7))) == 0) {
                        nightsMask &= ~(1L << i);
                    }
                }
                if (nightsMask == 0) {
                    continue;
                }
            }
            int effect = h.offEffect[o];
            if (effect == 6) {                          // POINTS: informative, only the valuation reads it
                continue;
            }
            req.eligibleOffers[count] = o;
            req.offerNights[count] = nightsMask;
            count++;
            long bp = 0;
            long fixed = 0;
            int window = Long.bitCount(nightsMask);
            switch (effect) {
                case 0:
                    bp = h.offValue[o];
                    break;
                case 1: {
                    int free = window / h.offStay[o] * (h.offStay[o] - h.offPay[o]);
                    bp = (long) free * Money.BP / window;
                    break;
                }
                case 2:
                    fixed = (long) h.offValue[o] * Money.BP * window;
                    break;
                case 3:
                    fixed = (long) h.offValue[o] * Money.BP;
                    break;
                default:                                // upgrades do not change the price
            }
            if (h.offCombinable[o]) {
                comboRemaining = comboRemaining * (Money.BP - bp) / Money.BP;
                comboFixed += fixed;
            } else {
                // the benefits of one offer add up: bound the group by the sum of its benefits
                if (h.offGroup[o] != group) {
                    group = h.offGroup[o];
                    groupBp = 0;
                    groupFixed = 0;
                }
                groupBp = Math.min(Money.BP, groupBp + bp);
                groupFixed += fixed;
                bestSingleBp = Math.max(bestSingleBp, groupBp);
                bestSingleFixed = Math.max(bestSingleFixed, groupFixed);
            }
        }
        req.eligibleCount = count;
        req.boundBp = Math.max(bestSingleBp, Money.BP - comboRemaining);
        req.boundFixed = Math.max(bestSingleFixed, comboFixed);
    }

    /**
     * Request-level conditions of an offer (model-v3 §9): channel, booking window, nights, advance,
     * buyer (client, group, agent type, sale scope, market), promo code, loyalty tier, rooms in the
     * request, guests per room, guest type and room use.
     */
    static boolean offerConditions(HotelSnapshot h, int o, SearchRequest req, int lead) {
        int n = req.nights;
        if ((h.offChannels[o] & (1L << req.channel)) == 0
                || req.bookingDay < h.offBookFrom[o] || req.bookingDay >= h.offBookTo[o]
                || n < h.offMinNights[o] || (h.offMaxNights[o] != 0 && n > h.offMaxNights[o])
                || lead < h.offMinAdvance[o] || (h.offMaxAdvance[o] >= 0 && lead > h.offMaxAdvance[o])) {
            return false;                               // the v2 conditions
        }
        if (h.offPlain[o]) {
            return true;                                // no v3 condition: nothing else to check
        }
        int guests = req.effAdults + req.effChildren;
        boolean kids = req.effChildren + req.effInfants > 0;
        long occupancyBit = req.effAdults < 8 && req.effChildren < 8 ? 1L << (8 * req.effAdults + req.effChildren) : 0;
        return req.roomsInRequest >= h.offMinRooms[o] && (h.offMaxRooms[o] == 0 || req.roomsInRequest <= h.offMaxRooms[o])
                && guests >= h.offMinGuests[o] && (h.offMaxGuests[o] == 0 || guests <= h.offMaxGuests[o])
                && !(h.offGuestType[o] == 1 && !kids) && !(h.offGuestType[o] == 2 && kids)
                && (h.offOccupancy[o] == 0 || (h.offOccupancy[o] & occupancyBit) != 0)
                && (h.offClient[o] == 0 || h.offClient[o] == req.client)
                && (h.offClientGroup[o] == 0 || h.offClientGroup[o] == req.clientGroup)
                && (h.offAgentTypes[o] & (1L << req.agentType)) != 0
                && (h.offSaleScopes[o] & (1L << req.saleScope)) != 0
                && (h.offMarkets[o * Limits.MARKET_WORDS + (req.market >>> 6)] & (1L << (req.market & 63))) != 0
                && (h.offPromo[o] == 0 || h.offPromo[o] == req.promo)
                && (h.offLoyalty[o] & (1L << req.loyaltyTier)) != 0;
    }

    /**
     * Applies the eligible offers to the accommodation nights in {@code req.nightUnits}: every
     * non-combinable offer alone (all its benefits together), and all combinable ones in cascade;
     * keeps the cheapest outcome (on a tie, the one with more upgrades) in {@code req.offerMask},
     * {@code req.stayDiscount}, {@code req.upgradeRoom}, {@code req.upgradeBoard} and (if
     * {@code keepNights}) {@code req.bestNights}. A room upgrade needs its room in
     * {@code req.offerRoomsOk}; otherwise that benefit is skipped.
     *
     * @return accommodation units after the best offer outcome (never below zero)
     */
    static long applyOffers(HotelSnapshot h, SearchRequest req, int p, int r, int b, long baseTotal, boolean keepNights) {
        int n = req.nights;
        long[] u = req.nightUnits;
        long[] work = req.work;
        long best = baseTotal;
        long bestMask = 0;
        long bestStay = 0;
        int bestUpgrades = 0;
        int bestRoom = -1;
        int bestBoard = -1;
        if (keepNights) {
            System.arraycopy(u, 0, req.bestNights, 0, n);
        }
        long planBit = 1L << p;
        long roomBit = 1L << r;
        int boardBit = 1 << b;
        boolean anyCombinable = false;
        int count = req.eligibleCount;
        for (int e = 0; e < count; ) {
            int o = req.eligibleOffers[e];
            if (h.offCombinable[o]) {
                anyCombinable = true;
                e++;
                continue;
            }
            // one non-combinable offer: its eligible benefits are consecutive entries of one group
            int group = h.offGroup[o];
            System.arraycopy(u, 0, work, 0, n);
            long stay = 0;
            long mask = 0;
            int upgrades = 0;
            int room = -1;
            int board = -1;
            for (; e < count && h.offGroup[req.eligibleOffers[e]] == group; e++) {
                int k = req.eligibleOffers[e];
                if ((h.offPlans[k] & planBit) == 0 || (h.offRooms[k] & roomBit) == 0 || (h.offBoards[k] & boardBit) == 0) {
                    continue;
                }
                int effect = h.offEffect[k];
                if (effect == 4) {
                    if (room >= 0 || h.offTarget[k] == r || ((req.offerRoomsOk >>> h.offTarget[k]) & 1L) == 0) {
                        continue;
                    }
                    room = h.offTarget[k];
                    upgrades++;
                } else if (effect == 5) {
                    if (board >= 0 || h.offTarget[k] == b) {
                        continue;
                    }
                    board = h.offTarget[k];
                    upgrades++;
                } else {
                    stay += apply(h, k, work, req.offerNights[e]);
                }
                mask |= 1L << k;
            }
            if (mask == 0) {
                continue;
            }
            long total = Math.max(0, sum(work, n) - stay);
            if (total < best || (total == best && upgrades > bestUpgrades)) {
                best = total;
                bestMask = mask;
                bestStay = stay;
                bestUpgrades = upgrades;
                bestRoom = room;
                bestBoard = board;
                if (keepNights) {
                    System.arraycopy(work, 0, req.bestNights, 0, n);
                }
            }
        }
        if (anyCombinable) {
            System.arraycopy(u, 0, work, 0, n);
            long stay = 0;
            long mask = 0;
            int upgrades = 0;
            int room = -1;
            int board = -1;
            for (int e = 0; e < count; e++) {
                int o = req.eligibleOffers[e];
                if (!h.offCombinable[o] || (h.offPlans[o] & planBit) == 0 || (h.offRooms[o] & roomBit) == 0
                        || (h.offBoards[o] & boardBit) == 0) {
                    continue;
                }
                int effect = h.offEffect[o];
                if (effect == 4) {
                    if (room >= 0 || h.offTarget[o] == r || ((req.offerRoomsOk >>> h.offTarget[o]) & 1L) == 0) {
                        continue;
                    }
                    room = h.offTarget[o];
                    upgrades++;
                } else if (effect == 5) {
                    if (board >= 0 || h.offTarget[o] == b) {
                        continue;
                    }
                    board = h.offTarget[o];
                    upgrades++;
                } else {
                    stay += apply(h, o, work, req.offerNights[e]);
                }
                mask |= 1L << o;
            }
            long total = Math.max(0, sum(work, n) - stay);
            if (mask != 0 && (total < best || (total == best && upgrades > bestUpgrades))) {
                best = total;
                bestMask = mask;
                bestStay = stay;
                bestUpgrades = upgrades;
                bestRoom = room;
                bestBoard = board;
                if (keepNights) {
                    System.arraycopy(work, 0, req.bestNights, 0, n);
                }
            }
        }
        req.offerMask = bestMask;
        req.stayDiscount = bestStay;
        req.upgradeRoom = bestRoom;
        req.upgradeBoard = bestBoard;
        return best;
    }

    /** Applies one offer to the nights of {@code work} in {@code nights}; returns its per-stay discount (units). */
    private static long apply(HotelSnapshot h, int o, long[] work, long nights) {
        switch (h.offEffect[o]) {
            case 0: { // PERCENT, rounded at 10^-4 cent
                long bp = h.offValue[o];
                for (long left = nights; left != 0; left &= left - 1) {
                    int i = Long.numberOfTrailingZeros(left);
                    work[i] -= (work[i] * bp + Money.BP / 2) / Money.BP;
                }
                return 0;
            }
            case 1: { // FREE_NIGHTS: the cheapest nights of the window, ties -> the latest
                int stay = h.offStay[o];
                int free = Long.bitCount(nights) / stay * (stay - h.offPay[o]);
                long freed = 0;
                for (int k = 0; k < free; k++) {
                    int pick = -1;
                    for (long left = nights; left != 0; left &= left - 1) {
                        int i = Long.numberOfTrailingZeros(left);
                        if ((freed & (1L << i)) == 0 && (pick < 0 || work[i] <= work[pick])) {
                            pick = i;
                        }
                    }
                    freed |= 1L << pick;
                    work[pick] = 0;
                }
                return 0;
            }
            case 2: { // FIXED_PER_NIGHT
                long off = (long) h.offValue[o] * Money.BP;
                for (long left = nights; left != 0; left &= left - 1) {
                    int i = Long.numberOfTrailingZeros(left);
                    work[i] = Math.max(0, work[i] - off);
                }
                return 0;
            }
            default:  // FIXED_PER_STAY
                return (long) h.offValue[o] * Money.BP;
        }
    }

    /**
     * Informative price in loyalty points of (plan, room, board): every eligible points benefit for it,
     * value × nights of its window (valuation only). Call after {@link #prepareOffers}'s inputs are set.
     */
    static long points(HotelSnapshot h, SearchRequest req, int p, int r, int b, int lead) {
        long points = 0;
        int n = req.nights;
        for (int o = 0; o < h.offType.length; o++) {
            if (h.offEffect[o] != 6 || (h.offPlans[o] & (1L << p)) == 0 || (h.offRooms[o] & (1L << r)) == 0
                    || (h.offBoards[o] & (1 << b)) == 0 || !offerConditions(h, o, req, lead)) {
                continue;
            }
            int startWeekday = weekday(req.checkIn);
            for (int i = 0; i < n; i++) {
                int d = req.checkIn + i;
                if (d >= h.offTravelFrom[o] && d < h.offTravelTo[o] && (h.offWeekdays[o] & (1 << ((startWeekday + i) % 7))) != 0) {
                    points += h.offValue[o];
                }
            }
        }
        return points;
    }

    private static long sum(long[] a, int n) {
        long s = 0;
        for (int i = 0; i < n; i++) {
            s += a[i];
        }
        return s;
    }

    // ================================================================ money

    /** Units of 10^-4 cent to cents, half up (non-negative). */
    /** 10⁻⁴ cent units to cents, rounding half up (also below zero, where plain division would round toward zero). */
    static long toCents(long units) {
        return Math.floorDiv(units + Money.BP / 2, Money.BP);
    }

    /** Selling price before taxes, in cents, for a net total in cents. */
    static long selling(HotelSnapshot h, int p, int channel, long netCents, int rooms) {
        int o = h.planBase + p * PLAN_STRIDE;
        if (h.hdr[o + PL_COMMERCIAL] != 0 || channel >= Limits.MAX_CHANNELS) {
            return netCents;                                // commissionable: price is retail
        }
        int k = p * Limits.MAX_CHANNELS + channel;
        long markup = (netCents * h.markupBp[k] + Money.BP / 2) / Money.BP + (long) h.markupFixed[k] * rooms;
        int min = h.hdr[o + PL_MARKUP_MIN];
        int max = h.hdr[o + PL_MARKUP_MAX];
        if (markup < min) {                                 // limits per stay (model-v3 §10)
            markup = min;
        }
        if (max != 0 && markup > max) {
            markup = max;
        }
        return netCents + markup;
    }

    /** Net of the stay in the hotel's currency: units of the plan's currency to cents, then the exchange rate. */
    static long netCents(HotelSnapshot h, int p, long units) {
        long cents = toCents(units);
        int ppm = h.hdr[h.planBase + p * PLAN_STRIDE + PL_FX_PPM];
        return ppm == 1_000_000 ? cents : (cents * ppm + 500_000) / 1_000_000;
    }

    /** VAT on top of the selling price for plans priced without taxes (0 when included). */
    static long vat(HotelSnapshot h, int p, long sellingCents) {
        int bp = h.hdr[h.planBase + p * PLAN_STRIDE + PL_VAT_BP];
        return bp == 0 ? 0 : (sellingCents * bp + Money.BP / 2) / Money.BP;
    }

    /** Tourist tax in cents for the stay and all rooms. */
    static long touristTax(HotelSnapshot h, SearchRequest req) {
        if (h.taxCents == 0) {
            return 0;
        }
        int nights = h.taxMaxNights == 0 ? req.nights : Math.min(req.nights, h.taxMaxNights);
        return (long) h.taxCents * req.taxPayers * nights * req.roomsRequested;
    }
}
