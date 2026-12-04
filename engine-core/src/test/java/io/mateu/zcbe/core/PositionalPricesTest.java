package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static io.mateu.zcbe.core.HotelSnapshotBuilder.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Positional prices (model-v3 §6): a contract priced by person position, type and age band, per
 * board, as a contract states them. Amounts are written per night and checked by hand.
 *
 * <pre>
 * Rooms: DBL (max 2 adults, 2 children, 4 guests), FAM (max 4 adults, 3 children, 5 guests).
 * Hotel ages: infants 0-1, children 2-11, 12+ adults. Allotment 5.
 *
 * Contract (per unit, breakfast AD; half board MP = AD + 25.00 per adult, + 12.00 per child):
 *   DBL unit 200.00 for 2 adults        FAM unit 260.00 for 2 adults
 *   single use of the DBL 150.00
 *   3rd adult 60.00, 4th adult 55.00
 *   children 2-11: 1st free, 2nd 40.00, 3rd and later 50.00
 *   infant (cot) 10.00
 * </pre>
 */
class PositionalPricesTest {

    static final int ADB = 0;   // boards of this hotel: 0 = AD, 1 = MP
    static final int MPB = 1;

    /** Slots of one board: unit, single, adults 1-4, children by band and position, infant. */
    private static int[] slots(int unit, int single, int adult3, int adult4, int child1, int child2, int child3, int infant) {
        int[] s = new int[Limits.MAX_SLOTS];
        s[POS_UNIT] = unit;
        s[POS_SINGLE] = single;
        s[posAdult(3)] = adult3;
        s[posAdult(4)] = adult4;
        s[posChild(1, 1)] = child1;      // band 1 = 2-11 (band 0 is unused: hotel bands start at 2 via infants)
        s[posChild(1, 2)] = child2;
        s[posChild(1, 3)] = child3;
        s[POS_INFANT] = infant;
        return s;
    }

    private static HotelSnapshotBuilder contract() {
        HotelSnapshotBuilder b = new HotelSnapshotBuilder(1, DEST, FIRST_DAY, DAYS, 2, 2, 1)
                .infants(1)
                .childBand(2, 2)                 // band 0: age 2 only (keeps band 1 = 3-11 below)
                .childBand(3, 11)
                .room(DBL, 1, 2, 2, 2, 1, 4, 2)
                .room(FAM, 1, 4, 3, 2, 1, 5, 2)
                .plan(0, PricingMode.POSITIONAL, CommercialModel.NET)
                .positional(0, true, true)
                .allotment(Fixtures.ALL, FIRST_DAY, LAST_DAY_EXCL, 5);
        // AD
        b.price(0, DBL, ADB, FIRST_DAY, LAST_DAY_EXCL, slots(20_000, 15_000, 6_000, 5_500, 0, 4_000, 5_000, 1_000));
        b.price(0, FAM, ADB, FIRST_DAY, LAST_DAY_EXCL, slots(26_000, 0, 6_000, 5_500, 0, 4_000, 5_000, 1_000));
        // MP = AD + 25.00 per adult (unit covers 2 adults: +50.00) + 12.00 per child; infants unchanged
        b.price(0, DBL, MPB, FIRST_DAY, LAST_DAY_EXCL, slots(25_000, 17_500, 8_500, 8_000, 1_200, 5_200, 6_200, 1_000));
        b.price(0, FAM, MPB, FIRST_DAY, LAST_DAY_EXCL, slots(31_000, 0, 8_500, 8_000, 1_200, 5_200, 6_200, 1_000));
        return b;
    }

    /** Child ages 3-11 fall in band 1 of this hotel; make the band-0 slots equal so age 2 prices the same. */
    private static HotelSnapshot hotelWithAge2LikeBand1() {
        HotelSnapshotBuilder b = contract();
        int[] ad = slots(20_000, 15_000, 6_000, 5_500, 0, 4_000, 5_000, 1_000);
        ad[posChild(0, 1)] = 0;
        ad[posChild(0, 2)] = 4_000;
        ad[posChild(0, 3)] = 5_000;
        b.price(0, DBL, ADB, FIRST_DAY, LAST_DAY_EXCL, ad);
        return b.build();
    }

    private static long perNight(HotelSnapshot h, int adults, int... ages) {
        return price(h, requestAt(CHECK_IN, 1, adults, ages));
    }

    @Test
    void twoAdultsPayTheUnit() {
        assertEquals(20_000, perNight(contract().build(), 2));
    }

    @Test
    void aLoneAdultPaysTheSingleUsePrice() {
        assertEquals(15_000, perNight(contract().build(), 1));
    }

    @Test
    void aThirdAdultPaysTheThirdPositionAndOnlyFitsTheFamily() {
        SearchResult r = search(contract().build(), requestAt(CHECK_IN, 1, 3));
        assertEquals(FAM, r.room(0));
        assertEquals(26_000 + 6_000, r.sellingCents(0));
        assertEquals(26_000 + 6_000 + 5_500, perNight(contract().build(), 4), "4th adult: 55.00");
    }

    @Test
    void theFirstChildIsFreeTheSecondPays40() {
        HotelSnapshot h = contract().build();
        assertEquals(20_000, perNight(h, 2, 7), "2 adults + 1 child in the DBL");
        assertEquals(20_000 + 4_000, perNight(h, 2, 7, 5), "2 adults + 2 children");
    }

    @Test
    void theThirdChildPays50AndTheFamilyRoomIsUsed() {
        SearchResult r = search(contract().build(), requestAt(CHECK_IN, 1, 2, 9, 7, 4));
        assertEquals(FAM, r.room(0), "3 children do not fit the DBL");
        assertEquals(26_000 + 0 + 4_000 + 5_000, r.sellingCents(0));
    }

    @Test
    void childrenArePositionedOldestFirstWhateverTheOrderOfTheAges() {
        HotelSnapshot h = hotelWithAge2LikeBand1();
        assertEquals(perNight(h, 2, 2, 10), perNight(h, 2, 10, 2));
    }

    @Test
    void anInfantPaysTheCotAndDoesNotCountForOccupancy() {
        HotelSnapshot h = contract().build();
        SearchResult r = search(h, requestAt(CHECK_IN, 1, 2, 7, 5, 1));
        assertEquals(DBL, r.room(0), "2 adults + 2 children + 1 infant still fit the DBL");
        assertEquals(20_000 + 4_000 + 1_000, r.sellingCents(0));
    }

    @Test
    void halfBoardAddsItsSupplementPerPerson() {
        HotelSnapshot h = contract().build();
        SearchRequest req = requestAt(CHECK_IN, 1, 2, 7);
        Catalog catalog = new Catalog(new HotelSnapshot[]{h});
        ValuationGrid g = new ValuationGrid();
        assertTrue(Valuator.valuate(catalog, 0, 0, DBL, MPB, req, g));
        assertEquals(25_000 + 1_200, g.netCents(), "MP: 200.00 + 2 x 25.00 + child 12.00");
        assertEquals(20_000, perNight(h, 2, 7), "the search picks the cheaper AD");
    }

    @Test
    void aSevenNightStayIsSevenTimesTheNight() {
        assertEquals(7 * (20_000 + 4_000), price(contract().build(), requestAt(CHECK_IN, 7, 2, 7, 5)));
    }

    @Test
    void perPersonPricesHaveNoUnit() {
        HotelSnapshotBuilder b = new HotelSnapshotBuilder(1, DEST, FIRST_DAY, DAYS, 1, 1, 1)
                .infants(1).childBand(2, 11)
                .room(0, 1, 4, 2, 2, 1, 5, 2)
                .plan(0, PricingMode.POSITIONAL, CommercialModel.NET)
                .positional(0, false, false)
                .allotment(Fixtures.ALL, FIRST_DAY, LAST_DAY_EXCL, 5);
        int[] s = new int[Limits.MAX_SLOTS];
        s[posAdult(1)] = 10_000;            // 1st adult 100.00
        s[posAdult(2)] = 9_000;             // 2nd adult 90.00
        s[posAdult(3)] = 7_000;             // 3rd and later 70.00
        s[posAdult(4)] = 7_000;
        s[posChild(0, 1)] = 5_000;          // 1st child 50.00
        s[posChild(0, 2)] = 3_000;          // 2nd child 30.00
        b.price(0, 0, 0, FIRST_DAY, LAST_DAY_EXCL, s);
        HotelSnapshot h = b.build();
        assertEquals(10_000, perNight(h, 1), "a lone adult");
        assertEquals(19_000, perNight(h, 2));
        assertEquals(10_000 + 9_000 + 7_000 + 7_000, perNight(h, 4), "the 4th adult pays position 4");
        assertEquals(19_000 + 5_000 + 3_000, perNight(h, 2, 6, 3));
    }

    @Test
    void aPlanCanHaveItsOwnAgeBands() {
        // the hotel says 12+ is an adult; the contract prices 12-15 as a child at 80.00 (3rd person)
        HotelSnapshotBuilder b = new HotelSnapshotBuilder(1, DEST, FIRST_DAY, DAYS, 1, 1, 1)
                .infants(1).childBand(2, 11)
                .room(0, 1, 4, 2, 2, 1, 5, 2)
                .plan(0, PricingMode.POSITIONAL, CommercialModel.NET)
                .positional(0, true, false)
                .planBands(0, 1, 11, 15)
                .allotment(Fixtures.ALL, FIRST_DAY, LAST_DAY_EXCL, 5);
        int[] s = new int[Limits.MAX_SLOTS];
        s[POS_UNIT] = 20_000;
        s[posAdult(3)] = 9_000;             // 3rd adult 90.00
        s[posChild(0, 1)] = 4_000;          // 1st child 2-11: 40.00
        s[posChild(1, 1)] = 8_000;          // 1st child 12-15: 80.00
        b.price(0, 0, 0, FIRST_DAY, LAST_DAY_EXCL, s);
        HotelSnapshot h = b.build();
        assertEquals(20_000 + 8_000, perNight(h, 2, 13), "13 years: a child for this contract");
        assertEquals(20_000 + 9_000, perNight(h, 2, 16), "16 years: an adult");
        assertEquals(20_000 + 4_000, perNight(h, 2, 8));
        SearchResult r = search(h, requestAt(CHECK_IN, 1, 4, 13));
        assertEquals(0, r.size(), "for occupancy the 13-year-old is the hotel's 5th adult: max 4 adults");
    }

    @Test
    void anOccupancyCannotBeSoldWhenItsMainPriceIsMissing() {
        // FAM has no single-use price: a lone adult cannot be sold the FAM, only the DBL
        HotelSnapshot h = contract().roomStopSales(DBL, CHECK_IN, CHECK_IN + 1, true).build();
        assertEquals(-1, perNight(h, 1));
        assertEquals(26_000, perNight(h, 2), "2 adults are sold the FAM");
    }

    @Test
    void positionalPlansSurviveTheCodecAndTheBuilder() {
        HotelSnapshot h = contract().build();
        assertEquals(h.contentHash(), SnapshotCodec.decode(SnapshotCodec.encode(h, 1)).snapshot.contentHash());
        assertEquals(h.contentHash(), HotelSnapshotBuilder.from(h).build().contentHash());
    }
}
