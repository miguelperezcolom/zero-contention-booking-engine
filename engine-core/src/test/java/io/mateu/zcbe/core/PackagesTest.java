package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

/** Mandatory packages: rhythm, calculation rule, scope, and they are not discounted (model-v2 §7). */
class PackagesTest {

    private static HotelSnapshotBuilder.PackageDef pkg() {
        return new HotelSnapshotBuilder.PackageDef();
    }

    @Test
    void galaDinnerOnADatePerAdultAndChild() {
        HotelSnapshot h = hotel(1).add(pkg().nights(CHECK_IN + 1, CHECK_IN + 2).perAdult(8_000).perChild(4_000)).build();
        assertEquals(30_000 + 16_000, price(h, request(3, 2)));
        assertEquals(30_000 + 3 * 1_500 + 16_000 + 4_000, price(h, request(3, 2, 5)));
        assertEquals(20_000, price(h, requestAt(CHECK_IN + 2, 2, 2)), "stay without the gala night");
    }

    @Test
    void rhythms() {
        assertEquals(30_000 + 1_000, price(hotel(1).add(pkg().perRoom(1_000).rhythm(PostingRhythm.ARRIVAL_NIGHT)).build(), request(3, 2)));
        assertEquals(30_000 + 1_000, price(hotel(1).add(pkg().perRoom(1_000).rhythm(PostingRhythm.LAST_NIGHT)).build(), request(3, 2)));
        assertEquals(30_000 + 3_000, price(hotel(1).add(pkg().perRoom(1_000)).build(), request(3, 2)));
        // 2027-03-01 is a Monday: nights Mon, Tue, Wed; weekdays Tue+Wed
        assertEquals(30_000 + 2_000, price(hotel(1).add(pkg().perRoom(1_000).weekdays(0b110)).build(), request(3, 2)));
    }

    @Test
    void flatAmountOncePerStay() {
        assertEquals(30_000 + 2_500, price(hotel(1).add(pkg().flat(2_500)).build(), request(3, 2)));
    }

    @Test
    void packagesAreScopedByBoardAndAreNotDiscounted() {
        HotelSnapshot h = hotel(1)
                .add(pkg().boards(1 << SA).perAdult(5_000))                                  // SA becomes 200 a night
                .add(new HotelSnapshotBuilder.OfferDef(OfferType.OTHER, OfferEffect.PERCENT, 5_000))
                .build();
        SearchResult r = search(h, request(3, 2));
        assertEquals(AD, r.board(0), "AD: 180 after offer vs SA: 150 + 300 package");
        assertEquals(18_000, r.sellingCents(0));
    }
}
