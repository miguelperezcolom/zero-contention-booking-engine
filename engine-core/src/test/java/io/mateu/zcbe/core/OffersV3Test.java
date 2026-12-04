package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Offers v3 (model-v3 §9): conditions on the buyer and the request, several benefits per offer,
 * weekdays, room and board upgrades, points. Default hotel: DBL SA 100.00, AD 120.00, FAM SA 150.00,
 * 3 nights from Monday 2027-03-01, so 2 adults in the DBL pay 300.00 without offers.
 */
class OffersV3Test {

    private static HotelSnapshotBuilder.OfferDef tenPercent() {
        return new HotelSnapshotBuilder.OfferDef(OfferType.OTHER, OfferEffect.PERCENT, 1_000);
    }

    @Test
    void aPromoCodeOfferAppliesOnlyWithItsCode() {
        HotelSnapshot h = hotel(1).add(tenPercent().promo(5)).build();
        assertEquals(30_000, price(h, request(3, 2)), "no code");
        assertEquals(27_000, price(h, request(3, 2).promo(5)));
        assertEquals(30_000, price(h, request(3, 2).promo(6)), "another code");
    }

    @Test
    void aLoyaltyOfferAppliesToItsTiers() {
        HotelSnapshot h = hotel(1).add(tenPercent().loyalty((1L << 2) | (1L << 3))).build();
        assertEquals(30_000, price(h, request(3, 2)), "not a member");
        assertEquals(30_000, price(h, request(3, 2).loyalty(1)));
        assertEquals(27_000, price(h, request(3, 2).loyalty(2)));
        assertEquals(27_000, price(h, request(3, 2).loyalty(3)));
    }

    @Test
    void anOfferCanBeReservedToAClientAGroupAndMarkets() {
        HotelSnapshot client = hotel(1).add(tenPercent().audience(42, 0, -1L, -1L)).build();
        assertEquals(30_000, price(client, request(3, 2).buyer(41, 0, 0, 0)));
        assertEquals(27_000, price(client, request(3, 2).buyer(42, 0, 0, 0)));
        HotelSnapshot group = hotel(1).add(tenPercent().audience(0, 9, 1L << 1, -1L)).build();
        assertEquals(30_000, price(group, request(3, 2).buyer(5, 9, 0, 0)), "group right, agent type wrong");
        assertEquals(27_000, price(group, request(3, 2).buyer(5, 9, 1, 0)));
        HotelSnapshot markets = hotel(1).add(tenPercent().markets(200)).build();
        assertEquals(30_000, price(markets, request(3, 2).channel(0, 199)));
        assertEquals(27_000, price(markets, request(3, 2).channel(0, 200)));
    }

    @Test
    void aMinimumOfRoomsInTheRequest() {
        HotelSnapshot h = hotel(1).add(tenPercent().requestRooms(2, 0)).build();
        assertEquals(30_000, price(h, request(3, 2)));
        assertEquals(2 * 27_000, price(h, request(3, 2).rooms(2)), "10 % off both rooms");
    }

    @Test
    void guestsPerRoomGuestTypeAndRoomUse() {
        HotelSnapshot three = hotel(1).add(tenPercent().guestsPerRoom(3, 0)).build();
        assertEquals(30_000, price(three, request(3, 2)));
        assertEquals(3 * 18_000 * 9 / 10, price(three, request(3, 3)), "FAM 150.00 + extra adult 30.00");

        // 2 adults + a child of 5 in the DBL: 100.00 + 50 % of the extra adult (15.00) = 115.00 a night
        HotelSnapshot families = hotel(1).add(tenPercent().guestType(HotelSnapshotBuilder.OfferDef.WITH_CHILDREN)).build();
        assertEquals(30_000, price(families, request(3, 2)));
        assertEquals(31_050, price(families, request(3, 2, 5)));
        HotelSnapshot adults = hotel(1).add(tenPercent().guestType(HotelSnapshotBuilder.OfferDef.ADULTS_ONLY)).build();
        assertEquals(27_000, price(adults, request(3, 2)));
        assertEquals(34_500, price(adults, request(3, 2, 5)));

        HotelSnapshot single = hotel(1).add(tenPercent().occupancy(HotelSnapshotBuilder.occupancyBit(1, 0))).build();
        assertEquals(27_000, price(single, request(3, 1)), "single use");
        assertEquals(30_000, price(single, request(3, 2)));
    }

    @Test
    void aWeekendOfferDiscountsOnlyFridayAndSaturdayNights() {
        // Monday to Monday: 7 nights of 100.00, 20 % off the nights of Friday and Saturday
        int fridayAndSaturday = (1 << 4) | (1 << 5);
        HotelSnapshot h = hotel(1).add(new HotelSnapshotBuilder.OfferDef(OfferType.OTHER, OfferEffect.PERCENT, 2_000)
                .weekdays(fridayAndSaturday)).build();
        assertEquals(70_000 - 2 * 2_000, price(h, request(7, 2)));
        assertEquals(30_000, price(h, request(3, 2)), "Monday to Thursday: no weekend night");
    }

    @Test
    void theBenefitsOfAnOfferApplyTogether() {
        // one offer: 10 % every night and 20.00 off the stay; a separate offer of 15 %
        HotelSnapshot h = hotel(1)
                .add(tenPercent().group(1))
                .add(new HotelSnapshotBuilder.OfferDef(OfferType.OTHER, OfferEffect.FIXED_PER_STAY, 2_000).group(1))
                .add(new HotelSnapshotBuilder.OfferDef(OfferType.OTHER, OfferEffect.PERCENT, 1_500))
                .build();
        SearchResult r = search(h, request(3, 2));
        assertEquals(30_000 - 3_000 - 2_000, r.sellingCents(0), "the two benefits (250.00) beat 15 % (255.00)");
        assertEquals(0b011, r.offers(0));
    }

    @Test
    void eachBenefitHasItsOwnTravelWindow() {
        // first night half price, the rest 10 % off
        HotelSnapshot h = hotel(1)
                .add(new HotelSnapshotBuilder.OfferDef(OfferType.OTHER, OfferEffect.PERCENT, 5_000).group(7)
                        .travelWindow(CHECK_IN, CHECK_IN + 1))
                .add(tenPercent().group(7).travelWindow(CHECK_IN + 1, LAST_DAY_EXCL))
                .build();
        assertEquals(5_000 + 9_000 + 9_000, price(h, request(3, 2)));
        assertEquals(9_000 * 3, price(h, requestAt(CHECK_IN + 1, 3, 2)), "arriving later: only the 10 %");
    }

    @Test
    void aRoomUpgradeSellsTheBetterRoomAtThePriceOfTheBookedOne() {
        HotelSnapshot h = hotel(1).add(HotelSnapshotBuilder.OfferDef.roomUpgrade(FAM).rooms(1L << DBL)).build();
        SearchResult r = search(h, request(3, 2));
        assertEquals(FAM, r.room(0), "sleeps in the FAM");
        assertEquals(DBL, r.pricedRoom(0), "pays the DBL");
        assertEquals(30_000, r.sellingCents(0));
        assertEquals(1L, r.offers(0));
        assertEquals(FAM, r.line(0), "takes a FAM from the inventory");
    }

    @Test
    void withoutTheBetterRoomTheUpgradeIsSkipped() {
        HotelSnapshot h = hotel(1).add(HotelSnapshotBuilder.OfferDef.roomUpgrade(FAM).rooms(1L << DBL))
                .allotment(FAM, CHECK_IN + 1, CHECK_IN + 2, 0).build();
        SearchResult r = search(h, request(3, 2));
        assertEquals(DBL, r.room(0));
        assertEquals(0L, r.offers(0));
        assertEquals(30_000, r.sellingCents(0));
    }

    @Test
    void theBookedRoomMustBeAvailableForAnUpgrade() {
        HotelSnapshot h = hotel(1).add(HotelSnapshotBuilder.OfferDef.roomUpgrade(FAM).rooms(1L << DBL))
                .allotment(DBL, CHECK_IN, CHECK_IN + 1, 0).build();
        SearchResult r = search(h, request(3, 2));
        assertEquals(FAM, r.room(0));
        assertEquals(FAM, r.pricedRoom(0), "the DBL cannot be booked: the FAM at its own price");
        assertEquals(45_000, r.sellingCents(0));
    }

    @Test
    void anUpgradeCombinesWithADiscount() {
        HotelSnapshot h = hotel(1)
                .add(HotelSnapshotBuilder.OfferDef.roomUpgrade(FAM).rooms(1L << DBL).combinable(true))
                .add(tenPercent().combinable(true))
                .build();
        SearchResult r = search(h, request(3, 2));
        assertEquals(FAM, r.room(0));
        assertEquals(27_000, r.sellingCents(0));
        assertEquals(0b11, r.offers(0));
    }

    @Test
    void aBoardUpgradeServesBreakfastAtTheRoomOnlyPrice() {
        HotelSnapshot h = hotel(1).add(HotelSnapshotBuilder.OfferDef.boardUpgrade(AD).boards(1 << SA)).build();
        SearchResult r = search(h, request(3, 2));
        assertEquals(AD, r.board(0));
        assertEquals(SA, r.pricedBoard(0));
        assertEquals(30_000, r.sellingCents(0));
    }

    @Test
    void pointsAreInformativeAndDoNotChangeThePrice() {
        HotelSnapshot h = hotel(1).add(HotelSnapshotBuilder.OfferDef.points(1_000)).build();
        SearchRequest req = request(3, 2);
        SearchResult r = search(h, req);
        assertEquals(30_000, r.sellingCents(0));
        assertEquals(0L, r.offers(0));
        ValuationGrid g = new ValuationGrid();
        assertTrue(Valuator.valuate(req, r, 0, g));
        assertEquals(3_000, g.points());
    }

    @Test
    void theValuationOfAnUpgradeAgreesWithTheSearch() {
        HotelSnapshot h = hotel(1)
                .add(HotelSnapshotBuilder.OfferDef.roomUpgrade(FAM).rooms(1L << DBL).combinable(true))
                .add(HotelSnapshotBuilder.OfferDef.boardUpgrade(MP).boards(1 << SA).combinable(true))
                .add(tenPercent().combinable(true))
                .build();
        SearchRequest req = request(3, 2);
        SearchResult r = search(h, req);
        ValuationGrid g = new ValuationGrid();
        assertTrue(Valuator.valuate(req, r, 0, g));
        assertEquals(FAM, g.room());
        assertEquals(MP, g.board());
        assertEquals(DBL, g.pricedRoom());
        assertEquals(SA, g.pricedBoard());
        assertEquals(r.sellingCents(0), g.sellingCents());
        assertEquals(r.line(0), g.line());
        assertEquals(27_000, g.sellingCents());
    }

    @Test
    void offersV3SurviveTheCodecAndTheBuilder() {
        HotelSnapshot h = hotel(1)
                .add(tenPercent().group(3).promo(5).loyalty(6L).audience(42, 9, 1L << 2, 1L << 3).markets(70, 200)
                        .requestRooms(2, 4).guestsPerRoom(2, 3).guestType(1).occupancy(1L << 17).weekdays(0b1010101))
                .add(HotelSnapshotBuilder.OfferDef.roomUpgrade(FAM).group(3))
                .add(HotelSnapshotBuilder.OfferDef.points(500))
                .build();
        HotelSnapshot decoded = SnapshotCodec.decode(SnapshotCodec.encode(h, 1)).snapshot;
        HotelSnapshot rebuilt = HotelSnapshotBuilder.from(h).build();
        assertEquals(h.contentHash(), decoded.contentHash());
        assertEquals(h.contentHash(), rebuilt.contentHash());
        assertEquals(h.offerGroup(0), h.offerGroup(1), "benefits of one offer");
        assertNotEquals(h.offerGroup(0), h.offerGroup(2));
    }
}
