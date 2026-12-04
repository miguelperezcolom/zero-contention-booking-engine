package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Model v3 phase 5: optional extras and richer supplements (§8), markup limits, plan currency and
 * VAT (§10, §11), penalties by type and payment method (§12). Default hotel: DBL SA 100.00 a night,
 * extra adult 30.00, children 2-11 pay 50 % of it; 3 nights, so 2 adults pay 300.00.
 */
class ExtrasMoneyAndPenaltiesTest {

    static final int COT = 3;

    private static HotelSnapshotBuilder.PackageDef cot() {
        return new HotelSnapshotBuilder.PackageDef().perRoom(1_000).extra(COT);
    }

    /** FLEX and a second identical plan. */
    private static HotelSnapshotBuilder twoPlans() {
        HotelSnapshotBuilder b = hotel(1, DEST, 2).plan(1, PricingMode.PER_ROOM, CommercialModel.NET).childPct(1, 1, 5_000);
        priceFlex(b, 1);
        return b;
    }

    // ---------------------------------------------------------------- extras

    @Test
    void anOptionalExtraIsChargedOnlyWhenAskedFor() {
        HotelSnapshot h = hotel(1).add(cot()).build();
        assertEquals(30_000, price(h, request(3, 2)), "not asked: not charged");
        assertEquals(33_000, price(h, request(3, 2).extra(COT, 1)), "a cot: 10.00 a night");
        assertEquals(36_000, price(h, request(3, 2).extra(COT, 2)), "two cots");
    }

    @Test
    void anOptionThatCannotProvideTheExtraIsNotAnAnswer() {
        HotelSnapshot h = hotel(1).add(cot().rooms(1L << DBL)).build();
        assertEquals(-1, price(h, request(3, 3).extra(COT, 1)), "3 adults only fit the FAM, which has no cot");
        assertEquals(54_000, price(h, request(3, 3)), "without the cot the FAM is sold");
        Catalog catalog = new Catalog(new HotelSnapshot[]{h});
        assertEquals(DiscardReason.NO_EXTRA, Diagnostics.option(catalog, 0, FLEX, FAM, request(3, 3).extra(COT, 1)));
        assertEquals(-1, price(hotel(1).build(), request(3, 2).extra(COT, 1)), "a hotel without extras");
    }

    @Test
    void aPlanThatRefusesExtrasLosesToOneThatHasThem() {
        // the cot is only offered with plan 1, priced 1.00 more a night
        HotelSnapshotBuilder b = twoPlans().add(cot().plans(1L << 1));
        b.price(1, DBL, SA, FIRST_DAY, LAST_DAY_EXCL, 10_100, 3_000);
        HotelSnapshot h = b.build();
        assertEquals(FLEX, search(h, request(3, 2)).plan(0));
        SearchResult r = search(h, request(3, 2).extra(COT, 1));
        assertEquals(1, r.plan(0));
        assertEquals(3 * (10_100 + 1_000), r.sellingCents(0));
    }

    @Test
    void supplementsPerAgeBandInfantAndGuest() {
        // gala dinner on every night: adults 50.00, children 10.00 plus 15.00 more for band 1 (2-11);
        // a transfer of 20.00 per adult and child, once
        HotelSnapshot h = hotel(1)
                .add(new HotelSnapshotBuilder.PackageDef().perAdult(5_000).perChild(1_000).perBand(0, 1_500))
                .add(new HotelSnapshotBuilder.PackageDef().perGuestAndStay(2_000))
                .build();
        // DBL: 100.00 + child 15.00 = 115.00; dinner 2 x 50.00 + 25.00 = 125.00; 3 nights; transfer 3 x 20.00
        assertEquals(3 * (11_500 + 12_500) + 3 * 2_000, price(h, request(3, 2, 5)));
        assertEquals(3 * (10_000 + 10_000 + 1_000) + 3 * 2_000, price(h, request(3, 2, 1)), "a baby of band 0: 10.00");
    }

    @Test
    void aSupplementCanBeRestrictedToARoomUse() {
        HotelSnapshot h = hotel(1)
                .add(new HotelSnapshotBuilder.PackageDef().perRoom(2_000).occupancy(HotelSnapshotBuilder.occupancyBit(1, 0)))
                .build();
        assertEquals(36_000, price(h, request(3, 1)), "single use supplement 20.00 a night");
        assertEquals(30_000, price(h, request(3, 2)));
    }

    // ---------------------------------------------------------------- money

    @Test
    void markupHasAMinimumAndAMaximumPerStay() {
        HotelSnapshot plain = hotel(1).markup(FLEX, 0, 1_000, 0).build();
        assertEquals(33_000, price(plain, request(3, 2)), "10 % of 300.00");
        assertEquals(35_000, price(hotel(1).markup(FLEX, 0, 1_000, 0).markupLimits(FLEX, 5_000, 0).build(), request(3, 2)),
                "at least 50.00");
        assertEquals(32_000, price(hotel(1).markup(FLEX, 0, 1_000, 0).markupLimits(FLEX, 0, 2_000).build(), request(3, 2)),
                "at most 20.00");
    }

    @Test
    void aPlanInAnotherCurrencyIsConvertedBeforeRanking() {
        // plan 1 is priced 100.00 a night in a currency worth 0.90 of the hotel's: 270.00
        HotelSnapshot h = twoPlans().exchangeRate(1, 900_000).build();
        SearchResult r = search(h, request(3, 2));
        assertEquals(1, r.plan(0));
        assertEquals(27_000, r.sellingCents(0));
        assertEquals(27_000, r.netCents(0));
    }

    @Test
    void vatIsChargedOnTopAndTheRankingComparesWhatTheClientPays() {
        // FLEX includes taxes at 320.00; plan 1 is 300.00 + 10 % VAT = 330.00
        HotelSnapshotBuilder b = twoPlans().vat(1, 1_000);
        b.price(FLEX, DBL, SA, FIRST_DAY, LAST_DAY_EXCL, 10_667, 3_000);
        HotelSnapshot h = b.build();
        SearchResult r = search(h, request(3, 2));
        assertEquals(FLEX, r.plan(0), "320.01 beats 300.00 + 30.00");
        HotelSnapshot cheaper = twoPlans().vat(1, 500).build();
        SearchResult c = search(cheaper, request(3, 2).channel(0, 0));
        assertEquals(FLEX, c.plan(0), "300.00 + 5 % = 315.00 loses to 300.00 with taxes included");
        HotelSnapshotBuilder dear = twoPlans().vat(1, 500);
        dear.price(FLEX, DBL, SA, FIRST_DAY, LAST_DAY_EXCL, 11_000, 3_000);
        SearchRequest req = request(3, 2);
        SearchResult d = search(dear.build(), req);
        assertEquals(1, d.plan(0), "315.00 beats 330.00");
        assertEquals(30_000, d.sellingCents(0));
        assertEquals(1_500, d.taxCents(0), "the VAT goes with the taxes");
        ValuationGrid g = new ValuationGrid();
        assertTrue(Valuator.valuate(req, d, 0, g));
        assertEquals(1_500, g.vatCents());
        assertEquals(1_500, g.taxCents());
    }

    // ---------------------------------------------------------------- penalties

    @Test
    void penaltiesHaveATypeAndAPaymentMethod() {
        HotelSnapshotBuilder.CancellationTier[] tiers = {
                HotelSnapshotBuilder.CancellationTier.beforeArrival(7, CancellationBasis.PERCENT, 5_000),
                HotelSnapshotBuilder.CancellationTier.beforeArrival(0, CancellationBasis.FULL, 0).type(PenaltyType.NO_SHOW),
                HotelSnapshotBuilder.CancellationTier.beforeArrival(3, CancellationBasis.FLAT, 2_500)
                        .type(PenaltyType.MODIFICATION).paymentMethods(1L << 1),
        };
        long[] nights = {1, 1, 1};
        int checkIn = CHECK_IN;
        assertEquals(15_000, CancellationPenalty.cents(tiers, checkIn, TODAY, checkIn - 2, 30_000, nights),
                "cancelling 2 days before: 50 %");
        assertEquals(30_000, CancellationPenalty.cents(PenaltyType.NO_SHOW, -1, tiers, checkIn, TODAY, checkIn, 30_000, nights));
        assertEquals(2_500, CancellationPenalty.cents(PenaltyType.MODIFICATION, 1, tiers, checkIn, TODAY, checkIn - 1, 30_000, nights),
                "changing it, paid by card (method 1)");
        assertEquals(0, CancellationPenalty.cents(PenaltyType.MODIFICATION, 2, tiers, checkIn, TODAY, checkIn - 1, 30_000, nights),
                "paid by transfer (method 2): free to change");
        HotelSnapshot h = hotel(1).cancellation(FLEX, tiers).build();
        assertTrue(h.refundable(FLEX), "a no-show tier does not make a plan non-refundable");
        HotelSnapshot decoded = SnapshotCodec.decode(SnapshotCodec.encode(h, 1)).snapshot;
        assertEquals(PenaltyType.MODIFICATION, decoded.cancellationTier(FLEX, 2).type());
        assertEquals(1L << 1, decoded.cancellationTier(FLEX, 2).paymentMethods());
    }

    @Test
    void phaseFiveSurvivesTheCodecAndTheBuilder() {
        HotelSnapshot h = twoPlans()
                .add(cot().rooms(1L << DBL))
                .add(new HotelSnapshotBuilder.PackageDef().perAdult(5_000).perBand(0, 1_500).perInfant(300).perGuestAndStay(700)
                        .occupancy(1L << 16))
                .markupLimits(FLEX, 500, 9_000).exchangeRate(1, 1_100_000).vat(1, 2_100)
                .cancellation(FLEX, HotelSnapshotBuilder.CancellationTier.beforeArrival(0, CancellationBasis.FULL, 0)
                        .type(PenaltyType.NO_SHOW))
                .build();
        assertEquals(h.contentHash(), SnapshotCodec.decode(SnapshotCodec.encode(h, 1)).snapshot.contentHash());
        assertEquals(h.contentHash(), HotelSnapshotBuilder.from(h).build().contentHash());
    }
}
