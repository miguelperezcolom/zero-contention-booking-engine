package io.mateu.zcbe.core;

import java.util.SplittableRandom;

/**
 * Test data, not used by the engine. Random hotels that mix every feature of the model (pricing modes, child bands, pools, uses and
 * fallbacks, free sale and on request, stop sales, restrictions, markups, VAT, exchange rates,
 * packages and extras, offers and offer groups, horizon edges, ties) and random requests over them.
 * Used by the brute-force and oracle tests of engine-core and by the golden data of the ports
 * ({@code GoldenExport}): the ports are checked on the same scenarios the oracle certifies.
 */
public final class RandomHotels {

    public static final int DEST = 7;
    public static final int FIRST_DAY = (int) java.time.LocalDate.of(2027, 3, 1).toEpochDay();
    public static final int DAYS = 60;
    public static final int TODAY = FIRST_DAY - 30;
    static final PricingMode[] MODES = PricingMode.values();

    private RandomHotels() {
    }

    public static HotelSnapshot randomHotel(SplittableRandom rnd, int id) {
        return randomHotel(rnd, id, DEST);
    }

    public static HotelSnapshot randomHotel(SplittableRandom rnd, int id, int destination) {
        int rooms = 1 + rnd.nextInt(3);
        int boards = 1 + rnd.nextInt(3);
        int plans = 1 + rnd.nextInt(5);
        int days = rnd.nextInt(4) == 0 ? DAYS + 120 : DAYS;// past 64 days: bitsets of several words
        int end = FIRST_DAY + days;
        boolean flat = rnd.nextInt(6) == 0;             // the same prices everywhere: ties decide
        boolean tight = rnd.nextInt(5) == 0;            // one unit per line: rooms of a booking collide
        HotelSnapshotBuilder b = new HotelSnapshotBuilder(id, destination, FIRST_DAY, days, rooms, boards, plans).infants(1);
        int bands = 1 + rnd.nextInt(2);
        b.childBand(2, bands == 1 ? 11 : 6);
        if (bands == 2) {
            b.childBand(7, 11);
        }
        for (int r = 0; r < rooms; r++) {
            int maxAdults = rnd.nextInt(6) == 0 ? 6 + rnd.nextInt(2) : 2 + rnd.nextInt(3);
            int maxChildren = rnd.nextInt(4);
            int maxOcc = maxAdults + Math.max(0, maxChildren - rnd.nextInt(2));
            b.room(r, 1, maxAdults, maxChildren, 2, 1, maxOcc, 1 + rnd.nextInt(Math.min(2, maxAdults)));
        }

        // house inventory: allotment by periods, sometimes free sale or on request
        for (int r = 0; r < rooms; r++) {
            for (int d = FIRST_DAY; d < end; d += 10) {
                b.allotment(r, d, d + 10, tight ? 1 : rnd.nextInt(10) == 0 ? 0 : rnd.nextInt(4));
                int mode = rnd.nextInt(12);
                if (mode == 0) {
                    b.inventoryMode(r, d, d + 3, InventoryMode.FREE_SALE);
                } else if (mode == 1) {
                    b.inventoryMode(r, d, d + 3, InventoryMode.ON_REQUEST);
                }
            }
        }
        if (rnd.nextInt(8) == 0) {
            b.roomStopSales(rnd.nextInt(rooms), FIRST_DAY + rnd.nextInt(days), FIRST_DAY + days, true);
        }
        if (rnd.nextInt(10) == 0) {
            int from = FIRST_DAY + rnd.nextInt(days);
            b.stopSales(from, Math.min(end, from + 1 + rnd.nextInt(3)), true);
        }
        if (rnd.nextInt(3) == 0) {
            b.touristTax(50 + rnd.nextInt(300), rnd.nextInt(17), rnd.nextBoolean() ? 0 : 2 + rnd.nextInt(6));
        }
        if (rnd.nextInt(5) == 0) {                      // a room that takes only some occupancies
            long mask = 0;
            for (int a = 1; a <= 3; a++) {
                for (int c = 0; c <= 2; c++) {
                    if (rnd.nextInt(3) != 0) {
                        mask |= HotelSnapshotBuilder.occupancyBit(a, c);
                    }
                }
            }
            b.allowedOccupancies(rnd.nextInt(rooms), mask);
        }

        // a contract pool, sometimes bound to the house, with a single-use line and a fallback
        boolean pool = rnd.nextBoolean();
        if (pool) {
            b.pool(1, rnd.nextInt(3) == 0);
            boolean single = rnd.nextBoolean();
            if (single) {
                b.use(1, HotelSnapshotBuilder.occupancyBit(1, 0)).distribution(1, 0, 1)
                        .allotment(1, 0, 1, FIRST_DAY, end, rnd.nextInt(3));
            }
            boolean onlySingle = single && rnd.nextInt(3) == 0;  // room 0 of the pool: single use only
            for (int r = onlySingle ? 1 : 0; r < rooms; r++) {
                b.distribution(1, r, 0);
                for (int d = FIRST_DAY; d < end; d += 15) {
                    b.allotment(1, r, 0, d, d + 15, tight ? 1 : rnd.nextInt(4));
                }
            }
            if (rnd.nextInt(3) == 0) {                 // a use for couples on another room: lines tried in order
                int r = rnd.nextInt(rooms);
                int couples = single ? 2 : 1;           // uses are declared in order
                b.use(couples, HotelSnapshotBuilder.occupancyBit(2, 0) | HotelSnapshotBuilder.occupancyBit(2, 1))
                        .distribution(1, r, couples).allotment(1, r, couples, FIRST_DAY, end, rnd.nextInt(3));
            }
            if (rooms > 1 && !onlySingle && rnd.nextBoolean()) {
                b.fallback(1, rooms - 1, 0, 0, 0);
            }
            if (!onlySingle && rnd.nextInt(4) == 0) {
                b.inventoryMode(1, 0, 0, FIRST_DAY + 5, FIRST_DAY + 9, InventoryMode.ON_REQUEST);
            }
        }

        for (int p = 0; p < plans; p++) {
            PricingMode mode = MODES[rnd.nextInt(MODES.length)];
            b.plan(p, mode, rnd.nextInt(4) == 0 ? CommercialModel.COMMISSIONABLE : CommercialModel.NET);
            switch (mode) {
                case PER_ROOM: {
                    for (int band = 0; band < bands; band++) {
                        b.childPct(p, band, rnd.nextInt(3) * 5_000);
                    }
                    b.infantPct(p, rnd.nextInt(2) * 1_000);
                    break;
                }
                case PER_PERSON: {
                    b.adultFactor(p, 0, 12_000 + rnd.nextInt(5_000));
                    b.adultFactor(p, 3, 6_000 + rnd.nextInt(4_000));
                    b.childFactor(p, 0, 1, rnd.nextInt(2) * 5_000);
                    for (int k = rnd.nextInt(3); k > 0; k--) {
                        b.childFactor(p, rnd.nextInt(bands), rnd.nextInt(2), rnd.nextInt(4) * 2_500);
                    }
                    if (rnd.nextBoolean()) {
                        b.infantFactor(p, rnd.nextInt(3) * 1_000);
                    }
                    break;
                }
                case POSITIONAL: {
                    b.positional(p, rnd.nextBoolean(), rnd.nextBoolean());
                    if (rnd.nextInt(3) == 0) {
                        b.planBands(p, 1, 11, 15);
                    }
                    break;
                }
                default: {
                    break;
                }
            }
            int slots = mode == PricingMode.PER_ROOM ? 2 : mode == PricingMode.PER_PERSON ? 1
                    : mode == PricingMode.OCCUPANCY_TABLE ? 6 + bands : Limits.MAX_SLOTS;
            int level = 5_000 + rnd.nextInt(20_000);
            for (int r = 0; r < rooms; r++) {
                for (int board = 0; board < boards; board++) {
                    for (int d = FIRST_DAY; d < end; d += 20) {
                        int[] s = new int[slots];
                        for (int k = 0; k < slots; k++) {
                            s[k] = flat ? level / (k == 0 ? 1 : 3)
                                    : rnd.nextInt(10) == 0 ? 0 : level / (k == 0 ? 1 : 3) + rnd.nextInt(3_000) + board * 2_000;
                        }
                        if (rnd.nextInt(25) == 0) {
                            s[0] = 0;                   // not for sale in this period
                        }
                        b.price(p, r, board, d, d + 20, s);
                    }
                }
            }
            if (pool && rnd.nextInt(3) != 0) {
                b.planPool(p, 1, rnd.nextInt(3) == 0 ? 5_000 : (int) Money.BP);
            } else if (rnd.nextInt(6) == 0) {
                b.planPool(p, 0, 5_000);               // a share of the house
            }
            if (p > 0 && rnd.nextInt(3) == 0) {
                b.audience(p, 1 + rnd.nextInt(3), 0, -1L, -1L);
            } else if (p > 0 && rnd.nextInt(3) == 0) {
                b.audience(p, 0, rnd.nextInt(3), rnd.nextBoolean() ? -1L : 1L | 1L << rnd.nextInt(3),
                        rnd.nextBoolean() ? -1L : 1L << rnd.nextInt(3));
            }
            switch (rnd.nextInt(6)) {
                case 0:
                    b.channels(p, 1L | 1L << rnd.nextInt(3), -1L);
                    break;
                case 1:
                    b.channels(p, -1L, 1L | 1L << rnd.nextInt(4));
                    break;
                case 2:
                    b.markets(p, rnd.nextInt(4), 65 + rnd.nextInt(3));
                    break;
                default: {
                    break;
                }
            }
            if (rnd.nextInt(5) == 0) {                  // sell window: by day, or to the minute
                int from = TODAY + rnd.nextInt(20);
                if (rnd.nextBoolean()) {
                    b.sellWindow(p, from, from + 1 + rnd.nextInt(10));
                } else {
                    int m = from * Limits.MINUTES_PER_DAY + rnd.nextInt(Limits.MINUTES_PER_DAY);
                    b.sellWindowMinutes(p, m, m + 60 + rnd.nextInt(3 * Limits.MINUTES_PER_DAY));
                }
            }
            if (rnd.nextInt(4) == 0) {
                b.commission(p, rnd.nextInt(2_500));
            }
            if (rnd.nextInt(3) == 0) {
                b.cancellation(p, rnd.nextBoolean() ? HotelSnapshotBuilder.CancellationTier.nonRefundable()
                        : HotelSnapshotBuilder.CancellationTier.beforeArrival(1 + rnd.nextInt(10), CancellationBasis.NIGHTS, 1));
            }
            if (rnd.nextInt(3) == 0) {
                b.markup(p, rnd.nextInt(3), rnd.nextInt(2_000), rnd.nextInt(2) * 500);
                if (rnd.nextBoolean()) {
                    b.markupLimits(p, rnd.nextInt(3_000), rnd.nextBoolean() ? 0 : 3_000 + rnd.nextInt(5_000));
                }
            }
            if (rnd.nextInt(5) == 0) {
                b.exchangeRate(p, 800_000 + rnd.nextInt(400_000));
            }
            if (rnd.nextInt(5) == 0) {
                b.vat(p, rnd.nextInt(2_200));
            }
            // restrictions on random rooms and windows
            for (int k = rnd.nextInt(4); k > 0; k--) {
                int room = rnd.nextInt(rooms);
                int from = FIRST_DAY + rnd.nextInt(days - 5);
                int to = Math.min(end, from + 2 + rnd.nextInt(10));
                switch (rnd.nextInt(13)) {
                    case 0:
                        b.minStayThrough(p, room, from, Math.min(end, from + 5), 2 + rnd.nextInt(4));
                        break;
                    case 1:
                        b.closedToArrival(p, room, from, from + 3, true);
                        break;
                    case 2:
                        b.closed(p, room, from, from + 2, true);
                        break;
                    case 3:
                        b.minAdvance(p, room, from, Math.min(end, from + 10), 25 + rnd.nextInt(20));
                        break;
                    case 4:
                        b.closedToDeparture(p, room, from, from + 3, true);
                        break;
                    case 5:
                        b.maxAdvance(p, room, from, to, 20 + rnd.nextInt(30));
                        break;
                    case 6:
                        b.minLosArrival(p, room, from, to, 2 + rnd.nextInt(4));
                        break;
                    case 7:
                        b.maxLosArrival(p, room, from, to, 1 + rnd.nextInt(5));
                        break;
                    case 8:
                        b.losNotAvailable(p, room, from, to, 1 << rnd.nextInt(7) | 1 << rnd.nextInt(7));
                        break;
                    case 9:
                        b.maxStayThrough(p, room, from, to, 2 + rnd.nextInt(5));
                        break;
                    case 10:
                        b.closedChannels(p, room, from, to, 1L << rnd.nextInt(3));
                        break;
                    default: {
                        break;
                    }
                }
            }
        }

        // supplements and optional extras (codes 1 and 2)
        for (int k = rnd.nextInt(4); k > 0; k--) {
            HotelSnapshotBuilder.PackageDef pk = new HotelSnapshotBuilder.PackageDef()
                    .perRoom(rnd.nextInt(2) * 1_000).perAdult(rnd.nextInt(3) * 500).perChild(rnd.nextInt(2) * 300)
                    .perBand(rnd.nextInt(400), rnd.nextInt(400)).perInfant(rnd.nextInt(2) * 200)
                    .perGuestAndStay(rnd.nextInt(2) * 700).flat(rnd.nextInt(2) * 1_500)
                    .plans(rnd.nextBoolean() ? -1L : 1L << rnd.nextInt(plans))
                    .rooms(rnd.nextBoolean() ? -1L : 1L << rnd.nextInt(rooms))
                    .boards(rnd.nextBoolean() ? 0xFF : 1 << rnd.nextInt(boards));
            if (rnd.nextBoolean()) {
                pk.extra(1 + rnd.nextInt(2));
            }
            switch (rnd.nextInt(5)) {
                case 0:
                    pk.rhythm(PostingRhythm.ARRIVAL_NIGHT);
                    break;
                case 1:
                    pk.rhythm(PostingRhythm.LAST_NIGHT);
                    break;
                case 2:
                    pk.weekdays(1 + rnd.nextInt(127));
                    break;
                default: {
                    break;
                }
            }
            if (rnd.nextInt(4) == 0) {
                pk.occupancy(HotelSnapshotBuilder.occupancyBit(2, 0));
            }
            if (rnd.nextInt(3) == 0) {
                int from = FIRST_DAY + rnd.nextInt(days - 1);
                pk.nights(from, Math.min(end, from + 1 + rnd.nextInt(10)));
            }
            b.add(pk);
        }

        // offers that the bounds must account for; some with several benefits (a group)
        int groupOf = -1;
        boolean groupCombinable = false;
        int groupPriority = 0;
        for (int o = rnd.nextInt(5); o > 0; o--) {
            HotelSnapshotBuilder.OfferDef offer;
            int kind = rnd.nextInt(9);
            if (kind == 7) {
                offer = HotelSnapshotBuilder.OfferDef.points(10 + rnd.nextInt(50));
            } else if (kind == 8) {
                offer = HotelSnapshotBuilder.OfferDef.freeNights(4, 3).stayPay(2 + rnd.nextInt(3), 1);
            } else if (kind == 0) {
                offer = HotelSnapshotBuilder.OfferDef.freeNights(3 + rnd.nextInt(3), 2);
            } else if (kind == 1) {
                offer = HotelSnapshotBuilder.OfferDef.roomUpgrade(rnd.nextInt(rooms));
            } else if (kind == 2) {
                offer = HotelSnapshotBuilder.OfferDef.boardUpgrade(rnd.nextInt(boards));
            } else if (kind == 3) {
                offer = new HotelSnapshotBuilder.OfferDef(OfferType.OTHER, OfferEffect.FIXED_PER_NIGHT, 500 + rnd.nextInt(3_000));
            } else if (kind == 4) {
                offer = new HotelSnapshotBuilder.OfferDef(OfferType.OTHER, OfferEffect.FIXED_PER_STAY, 1_000 + rnd.nextInt(5_000));
            } else {
                offer = new HotelSnapshotBuilder.OfferDef(OfferType.OTHER, OfferEffect.PERCENT, 500 + rnd.nextInt(2_000));
            }
            boolean sameOffer = groupOf >= 0 && rnd.nextBoolean();
            if (!sameOffer) {
                groupOf = rnd.nextInt(3) == 0 ? -1 : o;
                groupCombinable = rnd.nextBoolean();
                groupPriority = rnd.nextInt(3);
            }
            offer.plans(rnd.nextBoolean() ? -1L : 1L << rnd.nextInt(plans)).combinable(groupCombinable)
                    .priority(groupPriority).group(groupOf);
            if (rnd.nextInt(3) == 0) {
                offer.rooms(1L << rnd.nextInt(rooms));
            }
            if (rnd.nextInt(4) == 0) {
                offer.weekdays(rnd.nextInt(128));
            }
            for (int k = rnd.nextInt(3); k > 0; k--) {
                switch (rnd.nextInt(16)) {
                    case 0:
                        offer.promo(1);
                        break;
                    case 1:
                        offer.loyalty(1L << 1 | 1L << 2);
                        break;
                    case 2:
                        offer.audience(1 + rnd.nextInt(3), 0, -1L, -1L);
                        break;
                    case 3:
                        offer.guestType(1 + rnd.nextInt(2));
                        break;
                    case 4:
                        offer.requestRooms(2, 0);
                        break;
                    case 5:
                        offer.guestsPerRoom(1, 2);
                        break;
                    case 6:
                        offer.audience(0, 1 + rnd.nextInt(2), 1L | 1L << rnd.nextInt(3), 1L << rnd.nextInt(3));
                        break;
                    case 7:
                        offer.markets(rnd.nextInt(4), 70);
                        break;
                    case 8:
                        offer.occupancy(HotelSnapshotBuilder.occupancyBit(2, 0) | HotelSnapshotBuilder.occupancyBit(1, 0));
                        break;
                    case 9:
                        offer.channels(1L << rnd.nextInt(3));
                        break;
                    case 10: {
                        int from = TODAY + rnd.nextInt(15);
                        offer.bookingWindow(from, from + 1 + rnd.nextInt(20));
                        break;
                    }
                    case 11:
                        offer.maxNights(2 + rnd.nextInt(5));
                        break;
                    case 12:
                        offer.minAdvance(20 + rnd.nextInt(20));
                        break;
                    case 13:
                        offer.maxAdvance(25 + rnd.nextInt(30));
                        break;
                    case 14:
                        offer.boards(1 << rnd.nextInt(boards));
                        break;
                    default:
                        offer.requestRooms(1, 1 + rnd.nextInt(2));
                        break;
                }
            }
            if (rnd.nextBoolean()) {
                offer.minNights(2 + rnd.nextInt(4));
            }
            if (rnd.nextBoolean()) {
                int from = FIRST_DAY + rnd.nextInt(days);
                offer.travelWindow(from, Math.min(end, from + 1 + rnd.nextInt(10)));
            }
            b.add(offer);
        }
        return b.build();
    }

    /** Stay dates: usually inside the 60-day horizon; sometimes across its edges or past it, and same-day or late bookings. */
    private static SearchRequest dates(SplittableRandom rnd, int adults) {
        int nights = rnd.nextInt(6) == 0 ? 8 + rnd.nextInt(7) : 1 + rnd.nextInt(7);   // past the 8-night LOS mask too
        int checkIn = rnd.nextInt(8) == 0 ? FIRST_DAY - 3 + rnd.nextInt(DAYS + 126) : FIRST_DAY + rnd.nextInt(DAYS - nights);
        int when = rnd.nextInt(20);
        int booking = when == 0 ? checkIn                       // lead 0
                : when == 1 ? checkIn + 1                       // arrival in the past
                : when == 2 ? checkIn - 1 - rnd.nextInt(3)
                : TODAY + rnd.nextInt(25);
        return new SearchRequest().set(DEST, checkIn, nights, booking, adults);
    }

    private static void extras(SplittableRandom rnd, SearchRequest r) {
        if (rnd.nextInt(5) == 0) {
            r.extra(1, 1 + rnd.nextInt(2));
            if (rnd.nextBoolean()) {
                r.extra(2, 1);
            }
        } else if (rnd.nextInt(5) == 0) {
            r.extra(2, 1 + rnd.nextInt(2));
        }
    }

    public static SearchRequest randomRequest(SplittableRandom rnd) {
        SearchRequest r = dates(rnd, rnd.nextInt(8) == 0 ? 5 + rnd.nextInt(3) : 1 + rnd.nextInt(4));
        for (int c = rnd.nextInt(4); c > 0; c--) {
            r.addChild(rnd.nextInt(18));
        }
        r.rooms(rnd.nextInt(5) == 0 ? 2 + rnd.nextInt(2) : 1);
        buyer(rnd, r);
        r.promo(rnd.nextInt(2));
        r.loyalty(rnd.nextInt(3));
        extras(rnd, r);
        return r;
    }

    /** Client, group, agent type, sale scope, channel, market and, sometimes, the booking minute. */
    private static void buyer(SplittableRandom rnd, SearchRequest r) {
        r.buyer(rnd.nextInt(4), rnd.nextInt(3), rnd.nextInt(3), rnd.nextInt(3));
        int channel = rnd.nextInt(20) == 0 ? Limits.MAX_CHANNELS - 1 + rnd.nextInt(3) : rnd.nextInt(3);  // past the markup channels too
        r.channel(channel, rnd.nextInt(5) == 0 ? 65 + rnd.nextInt(6) : rnd.nextInt(4));
        if (rnd.nextInt(4) == 0) {
            r.bookingTime(r.bookingDay() * Limits.MINUTES_PER_DAY + rnd.nextInt(Limits.MINUTES_PER_DAY));
        }
    }

    /**
     * A request with rooms of different occupancies (model-v3 §1): 2 or 3 rooms, each with its own
     * adults and children.
     */
    public static SearchRequest randomMixedRequest(SplittableRandom rnd) {
        SearchRequest r = randomRequestWithoutRooms(rnd);
        for (int k = 1 + rnd.nextInt(2); k > 0; k--) {
            int[] ages = new int[rnd.nextInt(3)];
            for (int i = 0; i < ages.length; i++) {
                ages[i] = rnd.nextInt(18);
            }
            r.room(1 + rnd.nextInt(3), ages);
        }
        return r;
    }

    /** {@link #randomRequest(SplittableRandom)} for another destination. */
    public static SearchRequest randomRequest(SplittableRandom rnd, int destination) {
        SearchRequest r = randomRequest(rnd);
        r.destinationId = destination;
        return r;
    }

    /** {@link #randomMixedRequest(SplittableRandom)} for another destination. */
    public static SearchRequest randomMixedRequest(SplittableRandom rnd, int destination) {
        SearchRequest r = randomMixedRequest(rnd);
        r.destinationId = destination;
        return r;
    }

    private static SearchRequest randomRequestWithoutRooms(SplittableRandom rnd) {
        SearchRequest r = dates(rnd, 1 + rnd.nextInt(3));
        for (int c = rnd.nextInt(3); c > 0; c--) {
            r.addChild(rnd.nextInt(18));
        }
        buyer(rnd, r);
        r.promo(rnd.nextInt(2));
        r.loyalty(rnd.nextInt(3));
        extras(rnd, r);
        return r;
    }
}
