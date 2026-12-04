package io.mateu.zcbe.bench;

import io.mateu.zcbe.core.CommercialModel;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.HotelSnapshotBuilder;
import io.mateu.zcbe.core.HotelSnapshotBuilder.OfferDef;
import io.mateu.zcbe.core.HotelSnapshotBuilder.PackageDef;
import io.mateu.zcbe.core.InventoryMode;
import io.mateu.zcbe.core.Limits;
import io.mateu.zcbe.core.OfferEffect;
import io.mateu.zcbe.core.OfferType;
import io.mateu.zcbe.core.PostingRhythm;
import io.mateu.zcbe.core.PricingMode;
import io.mateu.zcbe.core.SearchRequest;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Hand-built hotels and targeted requests appended to the golden data (ports/README.md, "Edge
 * cases"). The synthetic catalog and {@code RequestMix} leave some rules untested: a port could
 * break them and still match. Each hotel lives alone in its own destination
 * ({@link #FIRST_DESTINATION}+) and is built so that the rule it targets changes the result:
 * usually a cheap option that the rule must discard (so the answer moves to a dearer room or
 * plan, or disappears), or prices chosen so that the rule moves the total by at least one cent.
 *
 * <p>Horizon 2027-01-01 + 365 days, like the synthetic catalog. Default booking day 2026-12-01.
 */
final class GoldenEdgeCases {

    static final int FIRST_DESTINATION = 100;
    static final int FIRST_HOTEL_ID = 1_000_001;

    static final int FIRST_DAY = day(2027, 1, 1);
    static final int DAYS = 365;
    static final int END = FIRST_DAY + DAYS;
    static final int TODAY = day(2026, 12, 1);

    private static final int ALL = HotelSnapshotBuilder.ALL;
    private static final int SA = 0;
    private static final int AD = 1;

    final List<HotelSnapshot> hotels = new ArrayList<>();
    final List<SearchRequest> requests = new ArrayList<>();

    private int destination;
    private int hotelId;

    GoldenEdgeCases() {
        freeNightsTieBreak();
        freeNightsTieWithFixedPerNight();
        weekdayPackages();
        percentHalfUpPerNight();
        restrictions();
        commercial();
        inventory();
        guests();
        offers();
        longStaysAndHorizon();
        audience();
        pools();
        positional();
        offersV3();
        extrasAndMoney();
        mixedOccupancies();
    }

    static int day(int y, int m, int d) {
        return (int) LocalDate.of(y, m, d).toEpochDay();
    }

    // ================================================================ 1. free nights: ties -> latest night

    /**
     * 100.00 every night. Combinable cascade: stay 3 pay 2 first (priority 0), then 10 % on the
     * nights of [W1, W2) only. All nights tie, so WHICH night is free decides whether the free night
     * is one the 10 % would have discounted.
     */
    private void freeNightsTieBreak() {
        int w1 = day(2027, 3, 10);
        int w2 = day(2027, 3, 20);
        HotelSnapshotBuilder b = flat(1, 1, 1, 10_000);
        b.add(OfferDef.freeNights(3, 2).combinable(true).priority(0));
        b.add(new OfferDef(OfferType.OTHER, OfferEffect.PERCENT, 1_000).combinable(true).priority(1).travelWindow(w1, w2));
        HotelSnapshot h = b.build();
        int d = add(h);
        req(d, w1 - 2, 3, TODAY, 2);    // 10 % on the last night only: latest free -> 200.00, earliest -> 190.00
        req(d, w2 - 1, 3, TODAY, 2);    // 10 % on the first night only: latest -> 190.00, earliest -> 200.00
        req(d, w1 - 1, 3, TODAY, 2);    // 10 % on nights 2-3: latest -> 190.00, earliest -> 180.00
        req(d, w1 - 3, 6, TODAY, 2);    // two free nights, 10 % on the last 3
        req(d, w2 - 4, 6, TODAY, 2);    // two free nights, 10 % on the first 4
        req(d, w1 + 1, 7, TODAY, 2);    // all nights discounted: the tie-break does not matter
        req(d, w1 - 1, 9, TODAY, 2);    // three free nights, 10 % on nights 2-9
    }

    /**
     * Two cheapest nights tied at 80.00 inside the free-nights travel window (stay 4 pay 3,
     * combinable), then a combinable 15.00 per-night discount on the last night only. A cheaper
     * night (50.00) just before the window must not be the free one.
     */
    private void freeNightsTieWithFixedPerNight() {
        int t0 = day(2027, 5, 3);
        HotelSnapshotBuilder b = flat(1, 1, 1, 10_000);
        b.price(0, 0, SA, t0 + 1, t0 + 2, 8_000, 0);
        b.price(0, 0, SA, t0 + 3, t0 + 4, 8_000, 0);
        b.price(0, 0, SA, t0 - 1, t0, 5_000, 0);
        b.add(OfferDef.freeNights(4, 3).combinable(true).priority(0).travelWindow(t0, t0 + 4));
        b.add(new OfferDef(OfferType.OTHER, OfferEffect.FIXED_PER_NIGHT, 1_500).combinable(true).priority(1)
                .travelWindow(t0 + 3, t0 + 9));
        int d = add(b.build());
        req(d, t0, 4, TODAY, 2);        // latest free (night 4): 280.00; earliest (night 2): 265.00
        req(d, t0 - 1, 5, TODAY, 2);    // the 50.00 night is outside the free-nights window
        req(d, t0, 4, TODAY, 2, 3, 0, 0);   // same, 3 rooms
    }

    // ================================================================ 2. packages with rhythm WEEKDAYS

    /**
     * One package per weekday, 2^k euros per room (Monday 1.00 ... Sunday 64.00): the package total
     * spells out the weekdays of the stay, so an off-by-one weekday changes every request. Plus a
     * Monday+Friday+Sunday package per adult limited to a date window, and an arrival-night and a
     * last-night package.
     */
    private void weekdayPackages() {
        HotelSnapshotBuilder b = flat(1, 1, 1, 10_000);
        for (int k = 0; k < 7; k++) {
            b.add(new PackageDef().weekdays(1 << k).perRoom(100 << k));
        }
        int from = day(2027, 6, 9);
        b.add(new PackageDef().weekdays(0b1010001).perAdult(50).nights(from, from + 10));
        b.add(new PackageDef().rhythm(PostingRhythm.ARRIVAL_NIGHT).perRoom(7).nights(day(2027, 6, 1), day(2027, 6, 30)));
        b.add(new PackageDef().rhythm(PostingRhythm.LAST_NIGHT).perChild(11).nights(day(2027, 6, 1), day(2027, 6, 30)));
        int d = add(b.build());
        int monday = day(2027, 6, 7);
        for (int k = 0; k < 7; k++) {
            req(d, monday + k, 1, TODAY, 2);            // every arrival weekday, one night
        }
        req(d, monday + 4, 2, TODAY, 2);                // Fri-Sat
        req(d, monday + 5, 3, TODAY, 2, 1, 0, 0, 6);    // Sat-Mon, a child
        req(d, monday + 2, 5, TODAY, 3);                // Wed-Sun, crosses the window start
        req(d, monday + 6, 6, TODAY, 2, 2, 0, 0);       // Sun-Fri, 2 rooms
        req(d, monday + 1, 9, TODAY, 1);                // Tue-Wed of next week
        req(d, monday + 10, 14, TODAY, 2, 1, 0, 0, 4, 9);   // two weeks, window end
    }

    // ================================================================ 3. per-night percent, rounded half up

    /**
     * Per-person plan with adult factors 133.33 % (alone), 100 % and 83.33 % (2nd, 3rd adults), so a
     * night is not a whole number of cents; two combinable percents (12.34 %, then 5 %) are rounded
     * per night at 10^-4 cent, half up. Each request has its own price period, chosen so that the
     * half-up roundings, times nights and rooms, cross a cent boundary of the final rounding.
     */
    private void percentHalfUpPerNight() {
        int[][] cases = {   // adults, nights, rooms, price
                {2, 1, 2, 18_387}, {2, 3, 3, 9_403}, {2, 7, 4, 9_390}, {1, 2, 5, 10_835}, {2, 5, 6, 9_424},
                {3, 4, 7, 9_353}, {2, 14, 8, 9_062}, {2, 2, 9, 10_084}, {1, 10, 3, 9_551}, {2, 6, 2, 10_909}};
        HotelSnapshotBuilder b = new HotelSnapshotBuilder(nextHotel(), nextDestination(), FIRST_DAY, DAYS, 1, 1, 1)
                .room(0, 3, 0, 3, 1)
                .plan(0, PricingMode.PER_PERSON, CommercialModel.NET)
                .adultFactor(0, 0, 13_333)
                .adultFactor(0, 1, 10_000)
                .adultFactor(0, 2, 8_333)
                .adultFactor(0, 3, 8_333)
                .adultFactor(0, 4, 8_333)
                .price(0, ALL, SA, FIRST_DAY, END, 10_000)
                .allotment(ALL, FIRST_DAY, END, 20);
        int start = day(2027, 2, 1);
        for (int i = 0; i < cases.length; i++) {
            b.price(0, ALL, SA, start + 15 * i, start + 15 * (i + 1), cases[i][3]);
        }
        b.add(new OfferDef(OfferType.OTHER, OfferEffect.PERCENT, 1_234).combinable(true).priority(0));
        b.add(new OfferDef(OfferType.OTHER, OfferEffect.PERCENT, 500).combinable(true).priority(1));
        int d = add(b.build());
        for (int i = 0; i < cases.length; i++) {
            req(d, start + 15 * i, cases[i][1], TODAY, cases[i][0], cases[i][2], 0, 0);
        }
    }

    // ================================================================ 4. restrictions

    /**
     * Room 0 at 100.00, room 1 at 150.00; each restriction is set on room 0 in its own 10-day period,
     * so a request it must reject answers room 1 instead (and one where it must not, room 0).
     */
    private void restrictions() {
        HotelSnapshotBuilder b = flat(2, 1, 1, 10_000);
        b.price(0, 1, SA, FIRST_DAY, END, 15_000, 0);
        int base = day(2027, 4, 1);
        int x0 = base + 5;
        b.closedToDeparture(0, 0, x0, x0 + 1, true);
        int x1 = base + 15;
        b.closedToArrival(0, 0, x1, x1 + 1, true);
        b.closedToArrival(0, ALL, x1 + 5, x1 + 6, true);
        int x2 = base + 25;
        b.minLosArrival(0, 0, x2, x2 + 1, 3);
        b.maxLosArrival(0, 0, x2 + 1, x2 + 2, 4);
        int x3 = base + 35;
        b.losNotAvailable(0, 0, x3, x3 + 1, 0b1000_0010);          // 2 and 8 nights
        int x4 = base + 45;
        b.minStayThrough(0, 0, x4 + 2, x4 + 3, 4);
        b.maxStayThrough(0, 0, x4 + 2, x4 + 3, 5);
        int x5 = base + 55;
        b.minAdvance(0, 0, x5, x5 + 3, 10);
        int x6 = base + 65;
        b.maxAdvance(0, 0, x6, x6 + 1, 30);
        int x7 = base + 75;
        b.closedChannels(0, 0, x7, x7 + 2, (1L << 2) | (1L << 40));
        int x8 = base + 85;
        b.closed(0, 0, x8, x8 + 1, true);
        b.closedToDeparture(0, 0, END - 1, END, true);             // last day of the horizon
        int d = add(b.build());
        req(d, x0 - 3, 3, TODAY, 2);            // departs on the CTD day -> room 1
        req(d, x0 - 3, 2, TODAY, 2);            // departs the day before -> room 0
        req(d, x0 - 1, 3, TODAY, 2);            // CTD day is a night of the stay -> room 0
        req(d, x0, 2, TODAY, 2);                // arrives on the CTD day -> room 0
        req(d, x1, 2, TODAY, 2);                // CTA -> room 1
        req(d, x1 - 1, 3, TODAY, 2);            // CTA night inside the stay -> room 0
        req(d, x1 + 5, 2, TODAY, 2);            // CTA on every room -> no result
        req(d, x2, 2, TODAY, 2);                // min LOS 3 on arrival -> room 1
        req(d, x2, 3, TODAY, 2);                // -> room 0
        req(d, x2 + 1, 5, TODAY, 2);            // max LOS 4 on arrival -> room 1
        req(d, x2 + 1, 4, TODAY, 2);            // -> room 0
        req(d, x2, 6, TODAY, 2);                // max LOS of a later night does not apply -> room 0
        req(d, x3, 1, TODAY, 2);                // LOS mask -> room 0
        req(d, x3, 2, TODAY, 2);                // -> room 1
        req(d, x3, 3, TODAY, 2);                // -> room 0
        req(d, x3, 8, TODAY, 2);                // -> room 1
        req(d, x3, 9, TODAY, 2);                // mask covers 1..8 only -> room 0
        req(d, x3 - 1, 2, TODAY, 2);            // mask is for arrivals only -> room 0
        req(d, x4, 3, TODAY, 2);                // min stay-through 4 -> room 1
        req(d, x4, 4, TODAY, 2);                // -> room 0
        req(d, x4, 6, TODAY, 2);                // max stay-through 5 -> room 1
        req(d, x4, 5, TODAY, 2);                // -> room 0
        req(d, x4 + 3, 2, TODAY, 2);            // after the night -> room 0
        req(d, x5 - 2, 3, x5 - 2 - 8, 2);       // release 10: night x5 booked 10 days ahead -> room 0
        req(d, x5 - 2, 3, x5 - 2 - 7, 2);       // 9 days -> room 1
        req(d, x5, 1, x5 - 10, 2);              // -> room 0
        req(d, x5, 1, x5 - 9, 2);               // -> room 1
        req(d, x5 + 2, 2, x5 + 2 - 9, 2);       // last restricted night, 9 days -> room 1
        req(d, x6, 2, x6 - 30, 2);              // max advance 30 -> room 0
        req(d, x6, 2, x6 - 31, 2);              // -> room 1
        req(d, x6 - 1, 3, x6 - 31, 2);          // max advance is for arrivals only -> room 0
        req(d, x7 - 1, 3, TODAY, 2, 1, 2, 0);   // closed for channel 2 -> room 1
        req(d, x7 - 1, 3, TODAY, 2, 1, 1, 0);   // -> room 0
        req(d, x7 - 1, 3, TODAY, 2, 1, 40, 0);  // channel 40 (above the markup channels) -> room 1
        req(d, x7 - 1, 3, TODAY, 2, 1, 41, 0);  // -> room 0
        req(d, x7 + 2, 2, TODAY, 2, 1, 2, 0);   // after the closed nights -> room 0
        req(d, x8 - 2, 3, TODAY, 2);            // closed night -> room 1
        req(d, x8 - 2, 2, TODAY, 2);            // departs on the closed day -> room 0
        req(d, END - 3, 2, TODAY, 2);           // departs on the CTD last day -> room 1
        req(d, END - 2, 2, TODAY, 2);           // departure is past the horizon: no CTD check -> room 0
        req(d, END - 1, 2, TODAY, 2);           // stay beyond the horizon -> no result
        req(d, FIRST_DAY - 1, 2, TODAY, 2);     // stay before the horizon -> no result
    }

    // ================================================================ 5. commercial model and markups

    /**
     * Plan 0 net 100.00 with a markup per channel; plan 1 commissionable (retail) 115.00; plan 2 net
     * 90.00 sold only to market 1, on channels 0-1, booked in [2026-11-01, 2027-01-01). Board AD
     * costs the same as SA (ties keep the lower board).
     */
    private void commercial() {
        HotelSnapshotBuilder b = new HotelSnapshotBuilder(nextHotel(), nextDestination(), FIRST_DAY, DAYS, 1, 2, 3)
                .room(0, 2, 1, 3, 2)
                .plan(0, PricingMode.PER_ROOM, CommercialModel.NET)
                .plan(1, PricingMode.PER_ROOM, CommercialModel.COMMISSIONABLE)
                .plan(2, PricingMode.PER_ROOM, CommercialModel.NET)
                .childPct(0, 0, 5_000)
                .commission(1, 1_500)
                .markup(0, 0, 1_250, 300)
                .markup(0, 3, 2_000, 0)
                .markup(0, 4, 1_250, 0)
                .markup(0, 5, 1_500, 0)
                .markup(0, 6, 0, 1_501)
                .channels(2, 0b11, 1L << 1)
                .sellWindow(2, day(2026, 11, 1), day(2027, 1, 1))
                .childBand(0, 11)
                .allotment(ALL, FIRST_DAY, END, 9);
        for (int board = 0; board < 2; board++) {
            b.price(0, 0, board, FIRST_DAY, END, 10_000, 2_000);
            b.price(1, 0, board, FIRST_DAY, END, 11_500, 2_000);
            b.price(2, 0, board, FIRST_DAY, END, 9_000, 2_000);
        }
        int odd = day(2027, 8, 2);
        b.price(0, 0, SA, odd, odd + 1, 9_996, 2_000);     // 9_996 x 12.5 % = 1_249.5 -> 1_250
        int d = add(b.build());
        int in = day(2027, 8, 10);
        req(d, in, 1, TODAY, 2, 1, 0, 0);       // 100.00 + 12.5 % + 3.00 = 115.50 > 115.00 retail -> plan 1
        req(d, in, 1, TODAY, 2, 1, 1, 0);       // no markup -> plan 0
        req(d, in, 1, TODAY, 2, 1, 3, 0);       // 20 % -> plan 1
        req(d, in, 1, TODAY, 2, 1, 5, 0);       // 15 % = 115.00: tie with plan 1 -> plan 0 (lower plan)
        req(d, in, 1, TODAY, 2, 1, 6, 0);       // fixed 15.01 -> plan 1
        req(d, in, 1, TODAY, 2, 1, 20, 0);      // channel >= 16 has no markup -> plan 0 at net
        req(d, in, 1, TODAY, 2, 2, 0, 0);       // 2 rooms: fixed markup per room
        req(d, in, 3, TODAY, 2, 3, 6, 0);       // 3 rooms, 3 nights: fixed markup per room and stay
        req(d, in, 2, TODAY, 2, 1, 1, 1);       // market 1, channel 1, in the sell window -> plan 2
        req(d, in, 2, TODAY, 2, 1, 2, 1);       // channel 2 is not sold by plan 2
        req(d, in, 2, day(2027, 1, 1), 2, 1, 1, 1);   // booked at the end of the sell window (exclusive)
        req(d, in, 2, TODAY, 2, 1, 1, 0, 5);    // a child in band 0 pays 50 % of the extra slot
        req(d, odd, 1, TODAY, 2, 1, 4, 0);      // markup rounded half up: 112.46
        req(d, odd, 1, TODAY, 2, 1, 0, 0);
    }

    // ================================================================ 6. inventory

    /**
     * Room 0 80.00 with 1 unit, room 1 90.00 with 2 units, room 2 100.00 free sale (0 units),
     * room 3 120.00 with 9 units. Periods: on request, hotel stop sales, room stop sales, a night
     * without allotment, mixed free-sale / on-request nights.
     */
    private void inventory() {
        HotelSnapshotBuilder b = flat(4, 1, 1, 8_000);
        b.price(0, 1, SA, FIRST_DAY, END, 9_000, 0);
        b.price(0, 2, SA, FIRST_DAY, END, 10_000, 0);
        b.price(0, 3, SA, FIRST_DAY, END, 12_000, 0);
        b.allotment(0, FIRST_DAY, END, 1);
        b.allotment(1, FIRST_DAY, END, 2);
        b.allotment(2, FIRST_DAY, END, 0);
        b.inventoryMode(2, FIRST_DAY, END, InventoryMode.FREE_SALE);
        int base = day(2027, 9, 1);
        int onRequest = base + 2;
        b.allotment(1, onRequest, onRequest + 1, 0);
        b.inventoryMode(1, onRequest, onRequest + 1, InventoryMode.ON_REQUEST);
        int stop = base + 12;
        b.stopSales(stop, stop + 1, true);
        int roomStop = base + 22;
        b.roomStopSales(0, roomStop, roomStop + 2, true);
        b.roomStopSales(2, roomStop, roomStop + 2, true);
        int noUnits = base + 32;
        b.allotment(0, noUnits, noUnits + 1, 0);
        int mixed = base + 42;
        b.inventoryMode(2, mixed, mixed + 1, InventoryMode.ON_REQUEST);
        b.inventoryMode(2, mixed + 1, mixed + 2, InventoryMode.ALLOTMENT);
        b.allotment(2, mixed + 1, mixed + 2, 4);
        int d = add(b.build());
        req(d, base + 6, 2, TODAY, 2);                  // room 0
        req(d, base + 6, 2, TODAY, 2, 2, 0, 0);         // 2 rooms: room 0 has 1 unit -> room 1
        req(d, base + 6, 2, TODAY, 2, 3, 0, 0);         // 3 rooms -> room 2 (free sale, no units)
        req(d, base + 6, 2, TODAY, 2, 9, 0, 0);         // 9 rooms -> room 2
        req(d, onRequest - 1, 3, TODAY, 2, 2, 0, 0);    // room 1 on request on a night -> on request
        req(d, onRequest + 1, 2, TODAY, 2, 2, 0, 0);    // after it -> room 1, confirmed
        req(d, stop - 1, 2, TODAY, 2);                  // hotel stop sales -> no result
        req(d, stop - 2, 2, TODAY, 2);                  // departs on the stop day -> room 0
        req(d, roomStop + 1, 3, TODAY, 2);              // rooms 0 and 2 stopped -> room 1
        req(d, roomStop + 1, 3, TODAY, 2, 3, 0, 0);     // -> room 3
        req(d, noUnits - 1, 3, TODAY, 2);               // room 0 without units one night -> room 1
        req(d, mixed, 2, TODAY, 2, 3, 0, 0);            // room 2: on request + 4 units -> room 2 on request
        req(d, mixed, 2, TODAY, 2, 5, 0, 0);            // 5 rooms: only 4 units on the second night -> room 3
        req(d, mixed + 1, 1, TODAY, 2, 4, 0, 0);        // the allotment night alone, 4 rooms -> room 2 confirmed
    }

    // ================================================================ 7. guests, capacity, tourist tax

    /**
     * Infants 0-1, bands 2-6 and 7-11, 12+ count as adults. Room 0: 1-2 adults, up to 2 children,
     * 1 infant, 3 guests, combinations 1A, 2A, 2A1C and 1A2C only. Room 1: 2-4 adults, 3 children,
     * 2 infants, 2-5 guests. Room 2: 5-8 adults, 2 children, 9 guests. Plans: per room in room 0 (child
     * and infant percents), per person in room 1 (lone adult, child positions), occupancy table in room 2.
     * Tourist tax 2.50 per payer (12+) and night, at most 7 nights.
     */
    private void guests() {
        HotelSnapshotBuilder b = new HotelSnapshotBuilder(nextHotel(), nextDestination(), FIRST_DAY, DAYS, 3, 1, 3)
                .infants(1)
                .childBand(2, 6)
                .childBand(7, 11)
                .room(0, 1, 2, 2, 1, 1, 3, 2)
                .room(1, 2, 4, 3, 2, 2, 5, 2)
                .room(2, 5, 8, 2, 0, 5, 9, 2)
                .allowedOccupancies(0, HotelSnapshotBuilder.occupancyBit(1, 0) | HotelSnapshotBuilder.occupancyBit(2, 0)
                        | HotelSnapshotBuilder.occupancyBit(2, 1) | HotelSnapshotBuilder.occupancyBit(1, 2))
                .plan(0, PricingMode.PER_ROOM, CommercialModel.NET)
                .childPct(0, 0, 2_500)
                .childPct(0, 1, 5_000)
                .infantPct(0, 1_000)
                .plan(1, PricingMode.PER_PERSON, CommercialModel.NET)
                .adultFactor(1, 0, 15_000)
                .childFactor(1, 0, 0, 0)
                .childFactor(1, 0, 1, 5_000)
                .childFactor(1, 1, 0, 5_000)
                .childFactor(1, 1, 1, 7_500)
                .infantFactor(1, 0)
                .plan(2, PricingMode.OCCUPANCY_TABLE, CommercialModel.NET)
                .price(0, 0, SA, FIRST_DAY, END, 10_000, 3_000)
                .price(1, 1, SA, FIRST_DAY, END, 6_000)
                .price(2, 2, SA, FIRST_DAY, END, 6_000, 10_000, 14_000, 17_000, 20_000, 3_000, 2_000, 2_500)
                .touristTax(250, 12, 7)
                .allotment(ALL, FIRST_DAY, END, 9);
        b.add(new PackageDef().plans(1L << 1).perChild(500));
        int d = add(b.build());
        int in = day(2027, 10, 4);
        req(d, in, 3, TODAY, 2, 1, 0, 0, 0);            // an infant
        req(d, in, 3, TODAY, 2, 1, 0, 0, 0, 1);         // two infants: room 0 allows 1
        req(d, in, 3, TODAY, 2, 1, 0, 0, 5, 9);         // two children, bands 0 and 1 (oldest first)
        req(d, in, 3, TODAY, 2, 1, 0, 0, 9, 5);         // same, other order
        req(d, in, 3, TODAY, 2, 1, 0, 0, 3, 4, 10);     // three children
        req(d, in, 3, TODAY, 2, 1, 0, 0, 12, 3);        // 12 counts as an adult and pays the tax
        req(d, in, 3, TODAY, 2, 1, 0, 0, 17);           // 17 too
        req(d, in, 3, TODAY, 1, 1, 0, 0, 5);            // 1A1C is not an allowed combination in room 0
        req(d, in, 3, TODAY, 1, 1, 0, 0, 5, 8);         // 1A2C is
        req(d, in, 3, TODAY, 1, 1, 0, 0, 0);            // an infant does not count for the combination
        req(d, in, 10, TODAY, 1, 2, 0, 0);              // lone adult, 10 nights: tax for 7, 2 rooms
        req(d, in, 8, TODAY, 2, 3, 0, 0, 0, 13);        // 3 rooms, tax cap
        req(d, in, 2, TODAY, 7);                        // 7 adults: occupancy table, extra adults
        req(d, in, 2, TODAY, 6, 1, 0, 0, 3, 8);         // 6 adults + 2 children
        req(d, in, 2, TODAY, 5, 2, 0, 0, 1);            // infant in room 2 (no infants allowed)
        req(d, in, 2, TODAY, 9);                        // no room for 9 adults
    }

    // ================================================================ 8. offers

    /**
     * Plan 0 room 0 SA 100.00 / AD 120.00, room 1 (3 adults only) SA 130.00; plan 1 room 0 SA 105.00. Early booking
     * (60+ days), last minute (up to 7 days), long stay (7-10 nights), a combinable pair limited by
     * booking window, channel and board, and a per-stay amount larger than the stay.
     */
    private void offers() {
        HotelSnapshotBuilder b = new HotelSnapshotBuilder(nextHotel(), nextDestination(), FIRST_DAY, DAYS, 2, 2, 2)
                .room(0, 2, 1, 3, 2)
                .room(1, 3, 3, 1, 0, 3, 4, 2)
                .plan(0, PricingMode.PER_ROOM, CommercialModel.NET)
                .plan(1, PricingMode.PER_ROOM, CommercialModel.NET)
                .price(0, 0, SA, FIRST_DAY, END, 10_000, 0)
                .price(0, 0, AD, FIRST_DAY, END, 12_000, 0)
                .price(0, 1, SA, FIRST_DAY, END, 13_000, 0)
                .price(1, 0, SA, FIRST_DAY, END, 10_500, 0)
                .allotment(ALL, FIRST_DAY, END, 9);
        int bw0 = day(2027, 2, 1);
        int bw1 = day(2027, 2, 11);
        int huge = day(2027, 11, 1);
        b.add(new OfferDef(OfferType.EARLY_BOOKING, OfferEffect.PERCENT, 1_500).minAdvance(60).plans(1L));
        b.add(new OfferDef(OfferType.LAST_MINUTE, OfferEffect.PERCENT, 2_000).maxAdvance(7));
        b.add(new OfferDef(OfferType.LONG_STAY, OfferEffect.FIXED_PER_STAY, 5_000).minNights(7).maxNights(10));
        b.add(new OfferDef(OfferType.OTHER, OfferEffect.PERCENT, 1_000).combinable(true).bookingWindow(bw0, bw1)
                .channels(0b11));
        b.add(new OfferDef(OfferType.OTHER, OfferEffect.FIXED_PER_NIGHT, 500).combinable(true).boards(1 << AD));
        b.add(new OfferDef(OfferType.OTHER, OfferEffect.FIXED_PER_STAY, 9_000_000).plans(1L << 1).rooms(1L)
                .travelWindow(huge, huge + 7));
        b.add(new OfferDef(OfferType.OTHER, OfferEffect.PERCENT, 9_999).rooms(1L << 1));
        int d = add(b.build());
        int in = day(2027, 3, 15);
        req(d, in, 3, in - 60, 2);              // early booking, 60 days: 15 % on plan 0
        req(d, in, 3, in - 59, 2);              // 59 days: no offer
        req(d, in, 3, in - 7, 2);               // last minute, 7 days
        req(d, in, 3, in - 8, 2);
        req(d, in, 3, in, 2);                   // booked on the arrival day
        req(d, in, 3, in + 1, 2);               // arrival in the past -> no result
        req(d, in, 6, in - 30, 2);              // long stay needs 7 nights
        req(d, in, 7, in - 30, 2);              // 7: 50.00 per stay
        req(d, in, 10, in - 30, 2, 2, 0, 0);    // 10, 2 rooms
        req(d, in, 11, in - 30, 2);             // 11: too long
        req(d, in, 3, bw0, 2, 1, 1, 0);         // combinable 10 % (+ 5.00 per AD night) in the booking window
        req(d, in, 3, bw1, 2, 1, 1, 0);         // booking window end is exclusive
        req(d, in, 3, bw0, 2, 1, 2, 0);         // channel 2 not eligible
        req(d, in, 7, bw0, 2, 1, 0, 0);         // long stay vs the combinable pair
        req(d, huge - 2, 4, TODAY, 2);          // per-stay amount larger than the stay -> 0.00 on plan 1
        req(d, huge + 6, 3, TODAY, 2, 3, 0, 0); // 3 rooms, last night in the window
        req(d, in, 2, in - 90, 3);              // 3 adults: only room 1, 99.99 % off
    }

    // ================================================================ 9. long stays, price bounds, horizon

    /**
     * Stays of 28-60 nights crossing the 28-day price-bound blocks: two rooms whose order flips
     * from block to block, a free-nights offer (stay 7 pay 6) and a markup.
     */
    private void longStaysAndHorizon() {
        HotelSnapshotBuilder b = flat(2, 2, 1, 10_000);
        b.price(0, 1, SA, FIRST_DAY, END, 9_000, 0);
        b.price(0, 0, AD, FIRST_DAY, END, 11_000, 0);
        b.price(0, 1, AD, FIRST_DAY, END, 12_000, 0);
        for (int k = 0; k < 13; k += 2) {
            b.price(0, 0, SA, FIRST_DAY + 28 * k, FIRST_DAY + 28 * (k + 1), 7_000, 0);
            b.price(0, 1, SA, FIRST_DAY + 28 * k + 3, FIRST_DAY + 28 * k + 5, 0, 0);   // room 1 not for sale
        }
        b.markup(0, ALL, 1_000, 0);
        b.add(OfferDef.freeNights(7, 6).rooms(1L));
        int d = add(b.build());
        req(d, FIRST_DAY, 28, TODAY, 2);
        req(d, FIRST_DAY + 20, 30, TODAY, 2);
        req(d, FIRST_DAY + 27, 2, TODAY, 2);
        req(d, FIRST_DAY + 50, 60, TODAY, 2, 2, 0, 0);
        req(d, FIRST_DAY + 54, 60, TODAY, 2);
        req(d, END - 60, 60, TODAY, 2);          // ends on the last day of the horizon
        req(d, END - 59, 60, TODAY, 2);          // one night too far -> no result
    }

    // ================================================================ 11. audience (model v3, phase 1)

    /**
     * 41 net per-room plans; the cheapest one a buyer may see wins. Plan 0 is public at 100.00 and
     * plans 8-39 public at 120.00; plan 40 (beyond the v2 limit of 16 plans) public at 95.00 is the
     * anonymous answer. Cheaper plans are reserved: plan 1 to client 7 (80.00), plan 2 to client
     * group 3 (85.00), plan 3 to agent type 1 (82.00), plan 4 to sale scope 2 (81.00), plan 5 to
     * market 200 (79.00), plan 6 to bookings made 10:00-18:00 of 2026-12-01 (78.00), plan 7 to
     * client 7 in market 70 (70.00).
     */
    private void audience() {
        int plans = 41;
        HotelSnapshotBuilder b = new HotelSnapshotBuilder(nextHotel(), nextDestination(), FIRST_DAY, DAYS, 1, 1, plans)
                .childBand(0, 11)
                .room(0, 3, 2, 4, 2)
                .allotment(ALL, FIRST_DAY, END, 9);
        int[] price = new int[plans];
        java.util.Arrays.fill(price, 12_000);
        price[0] = 10_000;
        price[1] = 8_000;
        price[2] = 8_500;
        price[3] = 8_200;
        price[4] = 8_100;
        price[5] = 7_900;
        price[6] = 7_800;
        price[7] = 7_000;
        price[40] = 9_500;
        for (int p = 0; p < plans; p++) {
            b.plan(p, PricingMode.PER_ROOM, CommercialModel.NET).childPct(p, 0, 5_000);
            b.price(p, 0, SA, FIRST_DAY, END, price[p], 3_000);
        }
        b.audience(1, 7, 0, -1L, -1L);
        b.audience(2, 0, 3, -1L, -1L);
        b.audience(3, 0, 0, 1L << 1, -1L);
        b.audience(4, 0, 0, -1L, 1L << 2);
        b.markets(5, 200);
        int open = TODAY * 1440 + 10 * 60;
        b.sellWindowMinutes(6, open, open + 8 * 60);
        b.audience(7, 7, 0, -1L, -1L).markets(7, 70);
        int d = add(b.build());
        int in = day(2027, 5, 10);
        buyer(d, in, TODAY * 1440, 0, 0, 0, 0, 0);            // anonymous: plan 40 (95.00)
        buyer(d, in, TODAY * 1440, 7, 0, 0, 0, 0);            // client 7: plan 1 (80.00)
        buyer(d, in, TODAY * 1440, 8, 0, 0, 0, 0);            // another client: plan 40
        buyer(d, in, TODAY * 1440, 8, 3, 0, 0, 0);            // group 3: plan 2 (85.00)
        buyer(d, in, TODAY * 1440, 0, 0, 1, 0, 0);            // agent type 1: plan 3 (82.00)
        buyer(d, in, TODAY * 1440, 0, 0, 0, 2, 0);            // sale scope 2: plan 4 (81.00)
        buyer(d, in, TODAY * 1440, 0, 0, 1, 2, 0);            // both: plan 4
        buyer(d, in, TODAY * 1440, 0, 0, 0, 0, 200);          // market 200: plan 5 (79.00)
        buyer(d, in, TODAY * 1440, 0, 0, 0, 0, 199);          // market 199: plan 40
        buyer(d, in, TODAY * 1440, 0, 0, 0, 0, 63);           // market 63 (v2 range): plan 40
        buyer(d, in, open - 1, 0, 0, 0, 0, 0);                // 09:59: plan 40
        buyer(d, in, open, 0, 0, 0, 0, 0);                    // 10:00: plan 6 (78.00)
        buyer(d, in, open + 8 * 60 - 1, 0, 0, 0, 0, 0);       // 17:59: plan 6
        buyer(d, in, open + 8 * 60, 0, 0, 0, 0, 0);           // 18:00 (exclusive): plan 40
        buyer(d, in, open, 7, 0, 0, 0, 70);                   // client 7 in market 70: plan 7 (70.00)
        buyer(d, in, open, 7, 0, 0, 0, 71);                   // client 7 in market 71, 10:00: plan 6
        buyer(d, in, TODAY * 1440, 7, 3, 1, 2, 200);          // every audience at once: plan 5 (79.00)
        buyer(d, in, (in + 1) * 1440, 0, 0, 0, 0, 0);         // booked after arrival: no result
    }

    // ================================================================ 12. pools and uses (model v3, phase 2)

    /**
     * Rooms DBL (0) and FAM (1), house allotment 2 each. Plan 0 public at 100.00 (DBL) / 150.00
     * (FAM) from the house. Plan 1 for client 7 at 80.00 / 120.00 from pool 1: DBL single use
     * (use 1 = 1 adult) 2 units, DBL any use 1 unit, FAM any use 0 units falling back on the DBL
     * any-use line. Plan 2 for client 8 at 70.00 / 110.00 from pool 2, bound to the house: DBL 4
     * units, FAM 4 units. Plan 3 for client 9 at 60.00 from pool 2 with a 50 % share. Extra adult
     * 30.00. Periods: house DBL full (2027-06-10), pool 1 DBL any-use line on request
     * (2027-06-20), room stop sales of the FAM (2027-06-30).
     */
    private void pools() {
        HotelSnapshotBuilder b = new HotelSnapshotBuilder(nextHotel(), nextDestination(), FIRST_DAY, DAYS, 2, 1, 4)
                .childBand(0, 11)
                .room(0, 2, 1, 3, 2)
                .room(1, 4, 2, 5, 2)
                .allotment(ALL, FIRST_DAY, END, 2)
                .pool(1, false)
                .pool(2, true)
                .use(1, HotelSnapshotBuilder.occupancyBit(1, 0))
                .distribution(1, 0, 1)
                .distribution(1, 0, 0)
                .distribution(1, 1, 0)
                .distribution(2, 0, 0)
                .distribution(2, 1, 0)
                .allotment(1, 0, 1, FIRST_DAY, END, 2)
                .allotment(1, 0, 0, FIRST_DAY, END, 1)
                .allotment(1, 1, 0, FIRST_DAY, END, 0)
                .fallback(1, 1, 0, 0, 0)
                .allotment(2, 0, 0, FIRST_DAY, END, 4)
                .allotment(2, 1, 0, FIRST_DAY, END, 4);
        int[][] prices = {{10_000, 15_000}, {8_000, 12_000}, {7_000, 11_000}, {6_000, 6_000}};
        for (int p = 0; p < 4; p++) {
            b.plan(p, PricingMode.PER_ROOM, CommercialModel.NET).childPct(p, 0, 5_000);
            b.price(p, 0, SA, FIRST_DAY, END, prices[p][0], 3_000);
            b.price(p, 1, SA, FIRST_DAY, END, prices[p][1], 3_000);
        }
        b.audience(1, 7, 0, -1L, -1L).planPool(1, 1, 10_000);
        b.audience(2, 8, 0, -1L, -1L).planPool(2, 2, 10_000);
        b.audience(3, 9, 0, -1L, -1L).planPool(3, 2, 5_000);
        int full = day(2027, 6, 10);
        b.allotment(0, full, full + 1, 0);
        int onRequest = day(2027, 6, 20);
        b.inventoryMode(1, 0, 0, onRequest, onRequest + 1, InventoryMode.ON_REQUEST);
        b.allotment(1, 0, 0, onRequest, onRequest + 1, 0);
        int stop = day(2027, 6, 30);
        b.roomStopSales(1, stop, stop + 1, true);
        int d = add(b.build());
        int in = day(2027, 6, 1);
        for (int client : new int[]{0, 7, 8, 9}) {
            pool(d, in, client, 2, 1);                  // ordinary night
            pool(d, in, client, 1, 1);                  // one adult: pool 1 single-use line
            pool(d, in, client, 1, 3);                  // 3 single rooms: 2 single-use units
            pool(d, in, client, 2, 2);                  // 2 rooms of 2 adults: pool 1 DBL has 1
            pool(d, in, client, 3, 1);                  // 3 adults: FAM, pool 1 falls back on the DBL line
            pool(d, in, client, 2, 3);                  // 3 rooms: house 2, pool 2 bound to the house
            pool(d, full - 1, client, 2, 1);            // house DBL full on one night
            pool(d, onRequest - 1, client, 2, 1);       // pool 1 DBL on request on one night
            pool(d, stop - 1, client, 3, 1);            // FAM stopped: every pool
        }
    }

    private void pool(int destination, int checkIn, int client, int adults, int rooms) {
        SearchRequest r = new SearchRequest().set(destination, checkIn, 3, TODAY, adults).rooms(rooms)
                .buyer(client, 0, 0, 0);
        requests.add(r);
    }

    // ================================================================ 13. positional prices (model v3, phase 3)

    /**
     * Rooms DBL (0: max 2A, 2C, 2 infants, 4 guests) and FAM (1: max 4A, 3C, 5 guests). Infants 0-1,
     * children 2-11. Plan 0 public, per unit with single use: DBL 200.00 (single 150.00), FAM 260.00,
     * 3rd adult 60.00, 4th 55.00, children 1st free / 2nd 40.00 / 3rd 50.00, infant 10.00. Plan 1
     * for client 7, per person: adults 100 / 90 / 70 / 70 (FAM +20.00 each), children 50 / 30. Plan
     * 2 for client 8, per unit with its own bands 2-11 and 12-15: DBL 210.00, FAM 270.00, 3rd adult
     * 90.00, 1st child 40.00 (2-11) or 80.00 (12-15).
     */
    private void positional() {
        HotelSnapshotBuilder b = new HotelSnapshotBuilder(nextHotel(), nextDestination(), FIRST_DAY, DAYS, 2, 1, 3)
                .infants(1)
                .childBand(2, 11)
                .room(0, 1, 2, 2, 2, 1, 4, 2)
                .room(1, 1, 4, 3, 2, 1, 5, 2)
                .allotment(ALL, FIRST_DAY, END, 5);
        for (int p = 0; p < 3; p++) {
            b.plan(p, PricingMode.POSITIONAL, CommercialModel.NET);
        }
        b.positional(0, true, true);
        b.positional(1, false, false).audience(1, 7, 0, -1L, -1L);
        b.positional(2, true, false).planBands(2, 1, 11, 15).audience(2, 8, 0, -1L, -1L);
        for (int room = 0; room < 2; room++) {
            int[] s0 = new int[Limits.MAX_SLOTS];
            s0[HotelSnapshotBuilder.POS_UNIT] = room == 0 ? 20_000 : 26_000;
            s0[HotelSnapshotBuilder.POS_SINGLE] = room == 0 ? 15_000 : 0;
            s0[HotelSnapshotBuilder.posAdult(3)] = 6_000;
            s0[HotelSnapshotBuilder.posAdult(4)] = 5_500;
            s0[HotelSnapshotBuilder.posChild(0, 2)] = 4_000;
            s0[HotelSnapshotBuilder.posChild(0, 3)] = 5_000;
            s0[HotelSnapshotBuilder.POS_INFANT] = 1_000;
            b.price(0, room, SA, FIRST_DAY, END, s0);
            int[] s1 = new int[Limits.MAX_SLOTS];
            int plus = room == 0 ? 0 : 2_000;
            s1[HotelSnapshotBuilder.posAdult(1)] = 10_000 + plus;
            s1[HotelSnapshotBuilder.posAdult(2)] = 9_000 + plus;
            s1[HotelSnapshotBuilder.posAdult(3)] = 7_000 + plus;
            s1[HotelSnapshotBuilder.posAdult(4)] = 7_000 + plus;
            s1[HotelSnapshotBuilder.posChild(0, 1)] = 5_000;
            s1[HotelSnapshotBuilder.posChild(0, 2)] = 3_000;
            b.price(1, room, SA, FIRST_DAY, END, s1);
            int[] s2 = new int[Limits.MAX_SLOTS];
            s2[HotelSnapshotBuilder.POS_UNIT] = room == 0 ? 21_000 : 27_000;
            s2[HotelSnapshotBuilder.posAdult(3)] = 9_000;
            s2[HotelSnapshotBuilder.posChild(0, 1)] = 4_000;
            s2[HotelSnapshotBuilder.posChild(1, 1)] = 8_000;
            b.price(2, room, SA, FIRST_DAY, END, s2);
        }
        int d = add(b.build());
        int in = day(2027, 7, 1);
        int[][] guests = {{1}, {2}, {3}, {4}, {2, 7}, {2, 7, 5}, {2, 9, 7, 4}, {2, 10, 2}, {2, 7, 5, 1}, {2, 13},
                {2, 16}, {4, 13}};
        for (int client : new int[]{0, 7, 8}) {
            for (int[] g : guests) {
                SearchRequest r = new SearchRequest().set(d, in, 2, TODAY, g[0]).buyer(client, 0, 0, 0);
                for (int k = 1; k < g.length; k++) {
                    r.addChild(g[k]);
                }
                requests.add(r);
            }
        }
    }

    // ================================================================ 14. offers v3 (model v3, phase 4)

    /**
     * Rooms DBL (0, 100.00) and FAM (1, 150.00), boards SA and AD (+20.00), per room, 2 included,
     * extra adult 30.00, child 2-11 50 % of it. Offers: 0) 10 % with promo code 5; 1+2) one offer
     * of two benefits for loyalty tiers 2-3: 15 % on Friday and Saturday nights and 10.00 off the
     * stay; 3) 20 % for client 7 with 2+ rooms; 4) DBL upgraded to FAM, combinable, for families;
     * 5) SA upgraded to AD, combinable, adults only; 6) 5 %, combinable; 7) 200 points a night.
     * FAM full on 2027-08-20.
     */
    private void offersV3() {
        HotelSnapshotBuilder b = new HotelSnapshotBuilder(nextHotel(), nextDestination(), FIRST_DAY, DAYS, 2, 2, 1)
                .childBand(0, 11)
                .room(0, 2, 2, 4, 2)
                .room(1, 4, 3, 5, 2)
                .allotment(ALL, FIRST_DAY, END, 3)
                .plan(0, PricingMode.PER_ROOM, CommercialModel.NET)
                .childPct(0, 0, 5_000);
        b.price(0, 0, 0, FIRST_DAY, END, 10_000, 3_000);
        b.price(0, 1, 0, FIRST_DAY, END, 15_000, 3_000);
        b.price(0, 0, 1, FIRST_DAY, END, 12_000, 3_000);
        b.price(0, 1, 1, FIRST_DAY, END, 17_000, 3_000);
        b.add(new OfferDef(OfferType.OTHER, OfferEffect.PERCENT, 1_000).promo(5));
        b.add(new OfferDef(OfferType.OTHER, OfferEffect.PERCENT, 1_500).group(1).loyalty(0b1100).weekdays((1 << 4) | (1 << 5)));
        b.add(new OfferDef(OfferType.OTHER, OfferEffect.FIXED_PER_STAY, 1_000).group(1).loyalty(0b1100));
        b.add(new OfferDef(OfferType.OTHER, OfferEffect.PERCENT, 2_000).audience(7, 0, -1L, -1L).requestRooms(2, 0));
        b.add(OfferDef.roomUpgrade(1).rooms(1L).combinable(true).guestType(OfferDef.WITH_CHILDREN));
        b.add(OfferDef.boardUpgrade(1).boards(1).combinable(true).guestType(OfferDef.ADULTS_ONLY));
        b.add(new OfferDef(OfferType.OTHER, OfferEffect.PERCENT, 500).combinable(true));
        b.add(OfferDef.points(200));
        int full = day(2027, 8, 20);
        b.allotment(1, full, full + 1, 0);
        int d = add(b.build());
        int monday = day(2027, 8, 2);
        int[][] cases = {
                // checkIn offset, nights, adults, rooms, client, promo, loyalty, child ages...
                {0, 3, 2, 1, 0, 0, 0}, {0, 3, 2, 1, 0, 5, 0}, {0, 7, 2, 1, 0, 0, 2}, {0, 7, 2, 1, 0, 5, 3},
                {0, 3, 2, 2, 7, 0, 0}, {0, 3, 2, 1, 7, 0, 0}, {0, 3, 2, 1, 0, 0, 0, 6}, {0, 3, 1, 1, 0, 0, 0, 6},
                {17, 3, 2, 1, 0, 0, 0, 6}, {0, 7, 2, 1, 0, 0, 2, 6}, {4, 2, 2, 1, 0, 0, 3}, {0, 3, 3, 1, 0, 5, 0},
        };
        for (int[] c : cases) {
            SearchRequest r = new SearchRequest().set(d, monday + c[0], c[1], TODAY, c[2]).rooms(c[3])
                    .buyer(c[4], 0, 0, 0).promo(c[5]).loyalty(c[6]);
            for (int k = 7; k < c.length; k++) {
                r.addChild(c[k]);
            }
            requests.add(r);
        }
    }

    // ================================================================ 15. extras, money, VAT (model v3, phase 5)

    /**
     * Rooms DBL (0) and FAM (1), one board, children 2-11 (band 0) and 12-15 (band 1). Plan 0: DBL
     * 100.00, FAM 150.00, 10 % markup on channel 0 limited to 15.00..25.00 per stay. Plan 1 for
     * client 7: the same prices in a currency worth 0.95, + 10 % VAT. Packages: a cot (extra 1, DBL
     * only, 10.00 a night), a parking space (extra 2, 15.00 a stay, plan 0 only), a gala dinner on
     * 2027-09-10 (adults 40.00, children 10.00 + 5.00 more for band 1), a single-use supplement of
     * 12.00 a night.
     */
    private void extrasAndMoney() {
        HotelSnapshotBuilder b = new HotelSnapshotBuilder(nextHotel(), nextDestination(), FIRST_DAY, DAYS, 2, 1, 2)
                .infants(1)
                .childBand(2, 11)
                .childBand(12, 15)
                .room(0, 2, 2, 4, 2)
                .room(1, 4, 3, 5, 2)
                .allotment(ALL, FIRST_DAY, END, 3);
        for (int p = 0; p < 2; p++) {
            b.plan(p, PricingMode.PER_ROOM, CommercialModel.NET).childPct(p, 0, 5_000).childPct(p, 1, 7_000);
            b.price(p, 0, SA, FIRST_DAY, END, 10_000, 3_000);
            b.price(p, 1, SA, FIRST_DAY, END, 15_000, 3_000);
        }
        b.markup(0, 0, 1_000, 0).markupLimits(0, 1_500, 2_500);
        b.audience(1, 7, 0, -1L, -1L).exchangeRate(1, 950_000).vat(1, 1_000);
        b.add(new HotelSnapshotBuilder.PackageDef().perRoom(1_000).extra(1).rooms(1L));
        b.add(new HotelSnapshotBuilder.PackageDef().flat(1_500).extra(2).plans(1L));
        int gala = day(2027, 9, 10);
        b.add(new HotelSnapshotBuilder.PackageDef().nights(gala, gala + 1).perAdult(4_000).perChild(1_000).perBand(0, 500));
        b.add(new HotelSnapshotBuilder.PackageDef().perRoom(1_200).occupancy(HotelSnapshotBuilder.occupancyBit(1, 0)));
        int d = add(b.build());
        int in = day(2027, 9, 8);
        int[][] cases = {
                // nights, adults, client, channel, extra code, quantity, child ages...
                {1, 2, 0, 0, 0, 0}, {3, 2, 0, 0, 0, 0}, {5, 2, 0, 0, 0, 0}, {1, 2, 0, 1, 0, 0},
                {3, 2, 7, 0, 0, 0}, {3, 2, 0, 0, 1, 1}, {3, 2, 0, 0, 1, 2}, {3, 3, 0, 0, 1, 1},
                {3, 2, 0, 0, 2, 1}, {3, 2, 7, 0, 2, 1}, {3, 1, 0, 0, 0, 0}, {3, 2, 0, 0, 0, 0, 6, 14},
        };
        for (int[] c : cases) {
            SearchRequest r = new SearchRequest().set(d, in, c[0], TODAY, c[1]).buyer(c[2], 0, 0, 0).channel(c[3], 0);
            if (c[4] != 0) {
                r.extra(c[4], c[5]);
            }
            for (int k = 6; k < c.length; k++) {
                r.addChild(c[k]);
            }
            requests.add(r);
        }
    }

    // ================================================================ 16. mixed occupancies (model v3, phase 6)

    /**
     * Rooms DBL (0: max 2 adults, 1 child) and FAM (1: max 4 adults, 2 children), 2 included, extra
     * adult 30.00, children 2-11 50 % of it. Plan 0: DBL 100.00, FAM 150.00, markup 10 % capped at
     * 40.00 per booking. Plan 1 for client 7: DBL 80.00, FAM 190.00. Offer: 10 % with 2+ rooms, plan
     * 0. House: 2 DBL, 2 FAM; DBL 1 on 2027-10-20; FAM 0 on 2027-10-25.
     */
    private void mixedOccupancies() {
        HotelSnapshotBuilder b = new HotelSnapshotBuilder(nextHotel(), nextDestination(), FIRST_DAY, DAYS, 2, 1, 2)
                .childBand(0, 11)
                .room(0, 2, 1, 3, 2)
                .room(1, 4, 2, 5, 2)
                .allotment(ALL, FIRST_DAY, END, 2);
        int[][] rates = {{10_000, 15_000}, {8_000, 19_000}};
        for (int p = 0; p < 2; p++) {
            b.plan(p, PricingMode.PER_ROOM, CommercialModel.NET).childPct(p, 0, 5_000);
            b.price(p, 0, SA, FIRST_DAY, END, rates[p][0], 3_000);
            b.price(p, 1, SA, FIRST_DAY, END, rates[p][1], 3_000);
        }
        b.markup(0, 0, 1_000, 0).markupLimits(0, 0, 4_000);
        b.audience(1, 7, 0, -1L, -1L);
        b.add(new OfferDef(OfferType.OTHER, OfferEffect.PERCENT, 1_000).requestRooms(2, 0).plans(1L));
        int oneDbl = day(2027, 10, 20);
        b.allotment(0, oneDbl, oneDbl + 1, 1);
        int noFam = day(2027, 10, 25);
        b.allotment(1, noFam, noFam + 1, 0);
        int d = add(b.build());
        int in = day(2027, 10, 4);
        int[][][] cases = {
                // {checkIn offset, nights, client}, then rooms: {adults, child ages...}
                {{0, 2, 0}, {2}, {3}},
                {{0, 2, 0}, {2}, {2, 5}},
                {{0, 2, 0}, {2}, {1}, {3}},
                {{0, 2, 7}, {2}, {2}},
                {{0, 2, 7}, {2}, {3}},
                {{0, 2, 7}, {2}, {1}},
                {{16, 2, 0}, {2}, {1}},
                {{16, 2, 0}, {2}, {1}, {2}},
                {{21, 2, 0}, {2}, {3}},
                {{21, 2, 0}, {2}, {1}, {2}},
                {{0, 2, 0}, {2, 5}, {2, 9, 3}, {4}},
                {{0, 2, 0}, {2}, {2, 5}, {2}},
        };
        for (int[][] c : cases) {
            SearchRequest r = new SearchRequest().set(d, in + c[0][0], c[0][1], TODAY, c[1][0]).buyer(c[0][2], 0, 0, 0);
            for (int k = 1; k < c[1].length; k++) {
                r.addChild(c[1][k]);
            }
            for (int room = 2; room < c.length; room++) {
                r.room(c[room][0], java.util.Arrays.copyOfRange(c[room], 1, c[room].length));
            }
            requests.add(r);
        }
    }

    // ================================================================ helpers

    /** {@code rooms} x {@code boards} hotel, one net per-room plan at {@code price} (room 0 board 0; others too until overridden). */
    private HotelSnapshotBuilder flat(int rooms, int boards, int plans, int price) {
        HotelSnapshotBuilder b = new HotelSnapshotBuilder(nextHotel(), nextDestination(), FIRST_DAY, DAYS, rooms, boards, plans)
                .childBand(0, 11)
                .plan(0, PricingMode.PER_ROOM, CommercialModel.NET)
                .childPct(0, 0, 5_000)
                .allotment(ALL, FIRST_DAY, END, 9);
        for (int r = 0; r < rooms; r++) {
            b.room(r, 3, 2, 4, 2);
            for (int board = 0; board < boards; board++) {
                b.price(0, r, board, FIRST_DAY, END, price, 3_000);
            }
        }
        return b;
    }

    private int nextHotel() {
        return FIRST_HOTEL_ID + hotelId++;
    }

    private int nextDestination() {
        return FIRST_DESTINATION + destination++;
    }

    private int add(HotelSnapshot h) {
        hotels.add(h);
        return h.destinationId();
    }

    private void buyer(int destination, int checkIn, int bookingMinute, int client, int group, int agentType, int saleScope,
                       int market) {
        SearchRequest r = new SearchRequest().set(destination, checkIn, 2, TODAY, 2).bookingTime(bookingMinute)
                .buyer(client, group, agentType, saleScope).channel(0, market);
        requests.add(r);
    }

    private void req(int destination, int checkIn, int nights, int bookingDay, int adults) {
        req(destination, checkIn, nights, bookingDay, adults, 1, 0, 0);
    }

    private void req(int destination, int checkIn, int nights, int bookingDay, int adults, int rooms, int channel,
                     int market, int... childAges) {
        SearchRequest r = new SearchRequest().set(destination, checkIn, nights, bookingDay, adults).rooms(rooms)
                .channel(channel, market);
        for (int age : childAges) {
            r.addChild(age);
        }
        requests.add(r);
    }
}
