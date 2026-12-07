package io.mateu.zcbe.projection;

import io.mateu.zcbe.core.Board;
import io.mateu.zcbe.core.CancellationBasis;
import io.mateu.zcbe.core.Catalog;
import io.mateu.zcbe.core.CatalogRef;
import io.mateu.zcbe.core.CommercialModel;
import io.mateu.zcbe.core.DeadlineFrom;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.OfferEffect;
import io.mateu.zcbe.core.PenaltyType;
import io.mateu.zcbe.core.PricingMode;
import io.mateu.zcbe.core.SearchEngine;
import io.mateu.zcbe.core.SearchRequest;
import io.mateu.zcbe.core.SearchResult;
import io.mateu.zcbe.projection.ContractV3.Benefit;
import io.mateu.zcbe.projection.HotelContract.RestrictionKind;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static io.mateu.zcbe.core.HotelSnapshotBuilder.POS_SINGLE;
import static io.mateu.zcbe.core.HotelSnapshotBuilder.POS_UNIT;
import static io.mateu.zcbe.core.HotelSnapshotBuilder.posAdult;
import static io.mateu.zcbe.core.HotelSnapshotBuilder.posChild;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The model v3 write model projected into the engine (docs/design/model-v3.md), checked by hand
 * and through a search.
 *
 * <pre>
 * Rooms: DBL (max 2 adults, 2 children, 4 guests), FAM (max 4 adults); 2 adults included.
 * Children 2-11, infants 0-1. Allotment 5 of each room.
 * FLEX (per room, net): DBL SA 100.00, FAM SA 150.00, extra adult 30.00, children 50 % of it.
 * Stay: 3 nights from 2027-01-11, booked on 2026-12-20.
 * </pre>
 */
class ProjectionV3Test {

    static final LocalDate FIRST = LocalDate.of(2027, 1, 1);
    static final int FIRST_DAY = (int) FIRST.toEpochDay();
    static final int DAYS = 60;
    static final int CHECK_IN = FIRST_DAY + 10;
    static final int TODAY = (int) LocalDate.of(2026, 12, 20).toEpochDay();
    static final int DBL = 0;
    static final int FAM = 1;
    static final int SA = Board.SA.ordinal();
    static final int AD = Board.AD.ordinal();

    // ---------------------------------------------------------------- fixture

    static HotelContract.RatePlan plan(String code, PricingMode mode) {
        return new HotelContract.RatePlan(code, code, mode, CommercialModel.NET, "*", "*", null, null, 0,
                new int[]{5_000}, 0, null, null, 0);
    }

    static HotelContract.PricePeriod price(String plan, String room, String board, int... slots) {
        return new HotelContract.PricePeriod(plan, room, board, FIRST, FIRST.plusDays(DAYS - 1), slots);
    }

    static HotelContract contract(List<HotelContract.RatePlan> extraPlans, List<HotelContract.PricePeriod> extraPrices,
                                  List<HotelContract.RestrictionPeriod> restrictions, ContractV3 v3) {
        List<HotelContract.RatePlan> plans = new ArrayList<>(List.of(plan("FLEX", PricingMode.PER_ROOM)));
        plans.addAll(extraPlans);
        List<HotelContract.PricePeriod> prices = new ArrayList<>(List.of(
                price("FLEX", "DBL", "SA", 10_000, 3_000),
                price("FLEX", "FAM", "SA", 15_000, 3_000)));
        prices.addAll(extraPrices);
        return new HotelContract(1, 0, "Test", 4, "EUR", 1,
                List.of(new HotelContract.AgeBand(2, 11)),
                List.of(new HotelContract.RoomType("DBL", "Double", 1, 2, 2, 1, 1, 4, 2, 0),
                        new HotelContract.RoomType("FAM", "Family", 1, 4, 3, 1, 1, 5, 2, 0)),
                plans, List.of(), List.of(), prices,
                List.of(new HotelContract.AllotmentPeriod("*", FIRST, FIRST.plusDays(DAYS - 1), 5)),
                List.of(), List.of(), List.of(), restrictions, List.of(), List.of(), null, v3);
    }

    static HotelContract contract(ContractV3 v3) {
        return contract(List.of(), List.of(), List.of(), v3);
    }

    static ContractV3 v3() {
        return ContractV3.EMPTY;
    }

    static HotelSnapshot project(HotelContract c) {
        return HotelProjector.project(c, FIRST_DAY, DAYS);
    }

    static SearchRequest request(int adults, int... childAges) {
        SearchRequest r = new SearchRequest().set(0, CHECK_IN, 3, TODAY, adults);
        for (int age : childAges) {
            r.addChild(age);
        }
        return r;
    }

    static SearchResult search(HotelSnapshot h, SearchRequest req) {
        SearchResult out = new SearchResult(8);
        new SearchEngine(new CatalogRef(new Catalog(new HotelSnapshot[]{h}))).search(req, out);
        return out;
    }

    static long price(HotelSnapshot h, SearchRequest req) {
        SearchResult r = search(h, req);
        return r.size() == 0 ? -1 : r.sellingCents(0);
    }

    /** A ContractV3 with only some lists, by name. */
    static ContractV3 with(List<ContractV3.PlanAudience> audiences, List<ContractV3.PositionalPlan> positional,
                           List<ContractV3.RoomSupplement> rooms, List<ContractV3.BoardSupplement> boards,
                           List<ContractV3.PositionRule> rules, List<ContractV3.DerivedPlan> derived) {
        return new ContractV3(audiences, null, null, null, null, null, null, positional, rooms, boards, rules, derived,
                null, null, null, null);
    }

    // ---------------------------------------------------------------- prices from rules

    @Test
    void aRoomSupplementDerivesOneRoomFromAnother() {
        // FAM = DBL + 20 % + 5.00 on the room price: 125.00, extra adult 36.00
        HotelSnapshot h = project(contract(with(null, null,
                List.of(new ContractV3.RoomSupplement("FLEX", "FAM", "DBL", 2_000, 500)), null, null, null)));
        assertEquals(12_500, h.price(0, FAM, SA, 0, 0));
        assertEquals(3_600, h.price(0, FAM, SA, 0, 1));
        assertEquals(3 * (12_500 + 3_600), price(h, request(3)), "3 adults only fit the FAM");
    }

    @Test
    void aBoardSupplementPerAdultCoversTheIncludedAdults() {
        // AD = SA + 10.00 per adult: the room price covers 2 adults (+20.00), the extra adult +10.00
        HotelSnapshot h = project(contract(with(null, null, null,
                List.of(new ContractV3.BoardSupplement("FLEX", "AD", "SA", 0, 1_000, 0)), null, null)));
        assertEquals(12_000, h.price(0, DBL, AD, 0, 0));
        assertEquals(4_000, h.price(0, DBL, AD, 0, 1));
        assertEquals(17_000, h.price(0, FAM, AD, 0, 0));
        assertEquals(0, h.price(0, DBL, Board.MP.ordinal(), 0, 0), "other boards untouched");
        assertThrows(IllegalArgumentException.class, () -> project(contract(with(null, null, null,
                        List.of(new ContractV3.BoardSupplement("FLEX", "AD", "SA", 0, 1_000, 500)), null, null))),
                "a per-room plan has no child price to add to");
    }

    @Test
    void aPercentBoardSupplementRoundsHalfUp() {
        // AD = SA + 12.5 %: 112.50 and 33.75
        HotelSnapshot h = project(contract(with(null, null, null,
                List.of(new ContractV3.BoardSupplement("FLEX", "AD", "SA", 1_250, 0, 0)), null, null)));
        assertEquals(11_250, h.price(0, DBL, AD, 0, 0));
        assertEquals(3_375, h.price(0, DBL, AD, 0, 1));
    }

    @Test
    void positionalPlansGetBoardSupplementsAndPositionRules() {
        // POS per unit: DBL unit 200.00, single use 150.00, 3rd adult 60.00, 1st child of band 0 free
        // MP = AD + 25.00 per adult and + 12.00 per child; then, in the first 10 days, the 3rd adult
        // pays 25 % of the unit price
        int[] slots = new int[io.mateu.zcbe.core.Limits.MAX_SLOTS];
        slots[POS_UNIT] = 20_000;
        slots[POS_SINGLE] = 15_000;
        slots[posAdult(3)] = 6_000;
        HotelContract c = contract(List.of(plan("POS", PricingMode.POSITIONAL)),
                List.of(price("POS", "*", "AD", slots)), List.of(),
                with(null, List.of(new ContractV3.PositionalPlan("POS", true, true, null, null)), null,
                        List.of(new ContractV3.BoardSupplement("POS", "MP", "AD", 0, 2_500, 1_200)),
                        List.of(new ContractV3.PositionRule("POS", "*", "*", FIRST, FIRST.plusDays(9), "ADULT3", null, 2_500, "UNIT")),
                        null));
        HotelSnapshot h = project(c);
        int mp = Board.MP.ordinal();
        assertEquals(25_000, h.price(1, DBL, mp, 0, POS_UNIT), "unit covers 2 adults: +50.00");
        assertEquals(17_500, h.price(1, DBL, mp, 0, POS_SINGLE));
        assertEquals(1_200, h.price(1, DBL, mp, 0, posChild(0, 1)), "a free child pays the board");
        assertEquals(6_250, h.price(1, DBL, mp, 0, posAdult(3)), "25 % of 250.00");
        assertEquals(5_000, h.price(1, DBL, AD, 0, posAdult(3)), "25 % of 200.00");
        assertEquals(6_000, h.price(1, DBL, AD, 10, posAdult(3)), "outside the rule: the contract price");
        assertThrows(IllegalArgumentException.class, () -> project(contract(with(null, null, null, null,
                        List.of(new ContractV3.PositionRule("FLEX", "*", "*", null, null, "ADULT3", 100, null, null)), null))),
                "position rules need a positional plan");
    }

    @Test
    void aDerivedPlanFollowsItsParentWithAFloor() {
        // NRF = FLEX - 10.00, at least 95.00 for the room: DBL 95.00 (floor), FAM 140.00, extra adult 20.00
        HotelContract c = contract(List.of(plan("NRF", PricingMode.PER_ROOM)), List.of(),
                List.of(new HotelContract.RestrictionPeriod("FLEX", "*", FIRST, FIRST.plusDays(DAYS - 1),
                        RestrictionKind.MIN_LOS_ARRIVAL, 4)),
                with(null, null, null, null, null,
                        List.of(new ContractV3.DerivedPlan("NRF", "FLEX", '-', 1_000, 9_500, 0, false, false))));
        HotelSnapshot h = project(c);
        assertEquals(9_500, h.price(1, DBL, SA, 0, 0));
        assertEquals(14_000, h.price(1, FAM, SA, 0, 0));
        assertEquals(2_000, h.price(1, DBL, SA, 0, 1), "the floor is for the room price only");
        SearchResult r = search(h, request(2));
        assertEquals(1, r.plan(0), "FLEX needs 4 nights; NRF does not inherit it");
        assertEquals(3 * 9_500, r.sellingCents(0));
    }

    @Test
    void aDerivedPlanCanInheritRestrictionsAndInventory() {
        HotelContract c = contract(List.of(plan("NRF", PricingMode.PER_ROOM)), List.of(),
                List.of(new HotelContract.RestrictionPeriod("FLEX", "*", FIRST, FIRST.plusDays(DAYS - 1),
                        RestrictionKind.MIN_LOS_ARRIVAL, 4)),
                with(null, null, null, null, null,
                        List.of(new ContractV3.DerivedPlan("NRF", "FLEX", '*', 9_000, 0, 0, true, true))));
        HotelSnapshot h = project(c);
        assertEquals(9_000, h.price(1, DBL, SA, 0, 0), "90 %");
        assertEquals(2_700, h.price(1, DBL, SA, 0, 1));
        assertEquals(0, search(h, request(2)).size(), "both need 4 nights");
        assertThrows(IllegalArgumentException.class, () -> project(contract(List.of(plan("POS", PricingMode.POSITIONAL)),
                List.of(), List.of(), with(null, null, null, null, null,
                        List.of(new ContractV3.DerivedPlan("POS", "FLEX", '*', 9_000, 0, 0, false, false))))));
    }

    // ---------------------------------------------------------------- audience

    @Test
    void aPlanForOneClientIsOnlySoldToIt() {
        HotelSnapshot h = project(contract(with(List.of(new ContractV3.PlanAudience("FLEX", 42, 0, "*", "*", "*", null, null)),
                null, null, null, null, null)));
        assertEquals(30_000, price(h, request(2).buyer(42, 0, 0, 0)));
        assertEquals(-1, price(h, request(2).buyer(7, 0, 0, 0)));
    }

    @Test
    void aSellWindowWithTimeEndsAtItsMinute() {
        LocalDateTime end = LocalDate.ofEpochDay(TODAY).atTime(12, 0);
        HotelSnapshot h = project(contract(with(List.of(new ContractV3.PlanAudience("FLEX", 0, 0, "*", "*", "*", null, end)),
                null, null, null, null, null)));
        int noon = TODAY * 1440 + 12 * 60;
        assertEquals(30_000, price(h, request(2).bookingTime(noon - 1)));
        assertEquals(-1, price(h, request(2).bookingTime(noon)), "the end is exclusive");
    }

    // ---------------------------------------------------------------- pools

    @Test
    void aPlanSellsFromItsContractAllotment() {
        ContractV3 v = new ContractV3(null, List.of(new ContractV3.Pool("TO1", false)), null,
                List.of(new ContractV3.Distribution("TO1", "DBL", "*", null, null)),
                List.of(new ContractV3.PoolAllotment("TO1", "DBL", "*", FIRST, FIRST.plusDays(DAYS - 1), 1, 2)),
                null, List.of(new ContractV3.PlanPool("FLEX", "TO1", 10_000)), null, null, null, null, null, null, null,
                null, null);
        HotelSnapshot h = project(contract(v));
        SearchResult one = search(h, request(2));
        assertEquals(DBL, one.room(0));
        assertTrue(one.line(0) >= 2, "a line of the pool, not of the house");
        assertEquals(0, search(h, request(2).rooms(2)).size(), "the pool has one DBL and no FAM");
        ContractV3 over = new ContractV3(null, v.pools(), null, v.distributions(),
                List.of(new ContractV3.PoolAllotment("TO1", "DBL", "*", FIRST, FIRST.plusDays(DAYS - 1), 3, 2)),
                null, v.planPools(), null, null, null, null, null, null, null, null, null);
        assertThrows(IllegalArgumentException.class, () -> project(contract(over)), "3 units above the max of 2");
    }

    // ---------------------------------------------------------------- offers, extras, money, penalties

    static ContractV3.Offer offer(int promo, List<Benefit> benefits) {
        return new ContractV3.Offer("WINTER", false, 0, "*", "*", "*", "*", null, null, 0, 0, 0, -1, 0, 0, "*", "*", "*",
                promo, "*", 0, 0, 0, 0, 0, "*", benefits);
    }

    @Test
    void anOfferWithAPromoCodeGivesADiscountAndABoardUpgrade() {
        ContractV3 v = new ContractV3(null, null, null, null, null, null, null, null, null,
                List.of(new ContractV3.BoardSupplement("FLEX", "AD", "SA", 0, 1_000, 0)), null, null,
                List.of(offer(7, List.of(
                        new Benefit(OfferEffect.PERCENT, 1_000, 0, 0, null, null, 0, "*", "*", null),
                        new Benefit(OfferEffect.BOARD_UPGRADE, 0, 0, 0, null, null, 0, "*", "SA", "AD")))),
                null, null, null);
        HotelSnapshot h = project(contract(v));
        assertEquals(30_000, price(h, request(2)), "no promo code");
        SearchResult r = search(h, request(2).promo(7));
        assertEquals(27_000, r.sellingCents(0), "10 % off");
        assertEquals(AD, r.board(0), "with breakfast");
        assertEquals(SA, r.pricedBoard(0), "at the room-only price");
    }

    @Test
    void anOptionalExtraIsChargedWhenAskedFor() {
        ContractV3 v = new ContractV3(null, null, null, null, null, null, null, null, null, null, null, null, null,
                List.of(new ContractV3.Extra(3, "Cot", "*", "DBL", "*", null, null, null, 0, 1_000, 0, 0, null, 0, 0, 0, "*")),
                null, null);
        HotelSnapshot h = project(contract(v));
        assertEquals(30_000, price(h, request(2)));
        assertEquals(33_000, price(h, request(2).extra(3, 1)));
        assertEquals(-1, price(h, request(3).extra(3, 1)), "the FAM has no cot");
    }

    @Test
    void aPlanInAnotherCurrencyWithVat() {
        // priced in a currency worth 0.90 EUR, VAT 10 % on top
        ContractV3 v = new ContractV3(null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                List.of(new ContractV3.PlanMoney("FLEX", 0, 0, "USD", 900_000, 1_000)), null);
        SearchResult r = search(project(contract(v)), request(2));
        assertEquals(27_000, r.sellingCents(0));
        assertEquals(2_700, r.taxCents(0));
        ContractV3 noRate = new ContractV3(null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, List.of(new ContractV3.PlanMoney("FLEX", 0, 0, "USD", 0, 0)), null);
        assertThrows(IllegalArgumentException.class, () -> project(contract(noRate)), "USD without a rate to EUR");
    }

    @Test
    void penaltiesKeepTheirTypeAndPaymentMethods() {
        ContractV3 v = new ContractV3(null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, List.of(new ContractV3.Penalty("FLEX", PenaltyType.NO_SHOW, "*", DeadlineFrom.ARRIVAL, 0, null,
                                CancellationBasis.FULL, 0),
                        new ContractV3.Penalty("FLEX", PenaltyType.MODIFICATION, "1,2", DeadlineFrom.ARRIVAL, 3, null,
                                CancellationBasis.FLAT, 2_500)));
        HotelSnapshot h = project(contract(v));
        assertEquals(2, h.cancellationTiers(0));
        assertEquals(PenaltyType.NO_SHOW, h.cancellationTier(0, 0).type());
        assertEquals(0b110, h.cancellationTier(0, 1).paymentMethods());
        assertTrue(h.refundable(0), "no cancellation tier");
    }

    @Test
    void aV2ContractProjectsAsBefore() {
        HotelContract c = contract(v3());
        HotelContract v2 = new HotelContract(c.hotelId(), c.destinationId(), c.name(), c.stars(), c.currency(), c.infantMaxAge(),
                c.childBands(), c.rooms(), c.plans(), c.markups(), c.cancellation(), c.prices(), c.allotments(),
                c.inventoryModes(), c.stopSales(), c.roomStopSales(), c.restrictions(), c.packages(), c.offers(), c.touristTax());
        assertEquals(project(c).contentHash(), project(v2).contentHash());
        assertEquals(ContractV3.EMPTY, v2.v3());
    }
}
