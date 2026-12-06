package io.mateu.zcbe.backoffice;

import io.mateu.zcbe.backoffice.simulator.PriceSimulation;
import io.mateu.zcbe.backoffice.simulator.PriceSimulation.Input;
import io.mateu.zcbe.backoffice.simulator.PriceSimulation.Option;
import io.mateu.zcbe.backoffice.simulator.PriceSimulation.Result;
import io.mateu.zcbe.core.Board;
import io.mateu.zcbe.core.CancellationBasis;
import io.mateu.zcbe.core.CommercialModel;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.HotelSnapshotBuilder;
import io.mateu.zcbe.core.OfferEffect;
import io.mateu.zcbe.core.OfferType;
import io.mateu.zcbe.core.PricingMode;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The price simulator: what it shows is what the engine sells. Hotel: DBL (max 2 adults) and FAM
 * (max 4); FLEX per room, SA: DBL 100.00, FAM 150.00, extra adult 30.00, children 2-11 50 % of it;
 * AD 20.00 more. NRF 10 % cheaper, closed in the second week. 3 nights.
 */
class PriceSimulationTest {

    static final LocalDate FIRST = LocalDate.of(2027, 1, 1);
    static final int F = (int) FIRST.toEpochDay();
    static final int SA = Board.SA.ordinal();
    static final int AD = Board.AD.ordinal();

    static HotelSnapshotBuilder hotel() {
        HotelSnapshotBuilder b = new HotelSnapshotBuilder(1, 0, F, 60, 2, 4, 2)
                .infants(1).childBand(2, 11)
                .room(0, 1, 2, 2, 1, 1, 4, 2)
                .room(1, 1, 4, 3, 1, 1, 5, 2)
                .plan(0, PricingMode.PER_ROOM, CommercialModel.NET).childPct(0, 0, 5_000)
                .plan(1, PricingMode.PER_ROOM, CommercialModel.NET).childPct(1, 0, 5_000)
                .allotment(HotelSnapshotBuilder.ALL, F, F + 60, 5)
                .closed(1, HotelSnapshotBuilder.ALL, F + 7, F + 14, true);
        for (int p = 0; p < 2; p++) {
            int pct = p == 0 ? 100 : 90;
            b.price(p, 0, SA, F, F + 60, 10_000 * pct / 100, 3_000 * pct / 100);
            b.price(p, 1, SA, F, F + 60, 15_000 * pct / 100, 3_000 * pct / 100);
            b.price(p, 0, AD, F, F + 60, 12_000 * pct / 100, 3_000 * pct / 100);
            b.price(p, 1, AD, F, F + 60, 17_000 * pct / 100, 3_000 * pct / 100);
        }
        return b;
    }

    static Result simulate(HotelSnapshot h, int arrivalDay, String rooms, int promo, String extras) {
        return PriceSimulation.simulate(h, List.of("FLEX", "NRF"), List.of("DBL", "FAM"),
                new Input(FIRST.plusDays(arrivalDay), 3, FIRST.minusDays(10), rooms, 0, 0, 0, 0, 0, 0, promo, 0, extras));
    }

    @Test
    void theAnswerIsTheCheapestOptionAndEveryOtherIsListed() {
        Result r = simulate(hotel().build(), 1, "2", 0, "");
        assertEquals("NRF", r.cheapest().plan());
        assertEquals("DBL", r.cheapest().room());
        assertEquals("SA", r.cheapest().board());
        assertEquals(3 * 9_000, r.cheapest().totalCents());
        assertTrue(r.options().get(0).cheapest(), "the answer comes first");
        assertEquals(8, r.options().stream().filter(Option::available).count(), "2 plans x 2 rooms x 2 priced boards");
        assertEquals(3, r.nights().size());
        assertEquals(9_000, r.nights().get(0).total(), 1e-9);
    }

    @Test
    void anOptionThatIsNotSoldSaysWhy() {
        Result r = simulate(hotel().build(), 8, "2", 0, "");
        assertEquals("FLEX", r.cheapest().plan(), "NRF is closed in the second week");
        Option nrf = r.options().stream().filter(o -> o.plan().equals("NRF") && o.room().equals("DBL")).findFirst().orElseThrow();
        assertFalse(nrf.available());
        assertEquals("closed", nrf.reason());
        Option fam3 = simulate(hotel().build(), 1, "3", 0, "").options().stream()
                .filter(o -> o.room().equals("DBL")).findFirst().orElseThrow();
        assertEquals("the guests do not fit", fam3.reason());
    }

    @Test
    void childrenAndMixedRooms() {
        // a couple and a family with a child of 5: DBL 90.00 + DBL 90.00 + child 13.50, 3 nights (NRF)
        Result r = simulate(hotel().build(), 1, "2; 2+5", 0, "");
        assertEquals(3 * (9_000 + 9_000 + 1_350), r.cheapest().totalCents());
        assertEquals(2, r.rooms().size());
        assertEquals("2 adults + ages 5", r.rooms().get(1).guests());
        assertEquals(3 * 10_350, r.rooms().get(1).netCents());
        assertTrue(r.options().isEmpty(), "a mixed booking is shown as the engine's answer only");
        assertEquals(3 * 9_000, r.rooms().get(0).netCents(), "the rooms add up to the booking");
        assertTrue(r.nights().isEmpty(), "nights are per room: not shown for the booking");
        assertTrue(r.mixed());
        assertEquals(1, r.availableOptions(), "a mixed booking has one answer, not 0 options");
        // each room's night by night, valued alone (valuateRoom): it adds up to the room's net
        assertEquals(3, r.rooms().get(1).nights().size());
        assertEquals(10_350, r.rooms().get(1).nights().get(0).total(), 1e-9);
        assertEquals(1_350, r.rooms().get(1).nights().get(0).children(), 1e-9);
        for (PriceSimulation.RoomPart p : r.rooms()) {
            double sum = p.nights().stream().mapToDouble(PriceSimulation.Night::total).sum() + p.stayPackages() + p.stayOffers();
            assertEquals(p.netCents(), sum, 0.5, p.guests());
        }
    }

    @Test
    void aSingleOccupancyCountsItsAvailableOptions() {
        Result r = simulate(hotel().build(), 1, "2", 0, "");
        assertFalse(r.mixed());
        assertEquals(8, r.availableOptions());
        assertEquals(0, simulate(hotel().stopSales(F, F + 60, true).build(), 1, "2", 0, "").availableOptions());
    }

    @Test
    void offersExtrasAndPenaltiesShowUp() {
        HotelSnapshot h = hotel()
                .add(new HotelSnapshotBuilder.OfferDef(OfferType.OTHER, OfferEffect.PERCENT, 1_000).promo(7))
                .add(new HotelSnapshotBuilder.PackageDef().perRoom(1_000).extra(3))
                .cancellation(1, HotelSnapshotBuilder.CancellationTier.beforeArrival(7, CancellationBasis.PERCENT, 5_000))
                .build();
        Result r = simulate(h, 1, "2", 7, "3:1");
        // NRF DBL SA 90.00 - 10 % = 81.00, + cot 10.00
        assertEquals(3 * (8_100 + 1_000), r.cheapest().totalCents());
        assertEquals(1, r.cheapest().offers());
        assertEquals(-900, r.nights().get(0).offers(), 1e-9);
        assertEquals(1_000, r.nights().get(0).packages(), 1e-9);
        assertEquals(List.of("cancellation from 7 days before arrival: 50.0 %"), r.penalties());
        assertEquals("cannot provide the extras asked for",
                simulate(hotel().build(), 1, "2", 0, "3:1").options().get(0).reason());
    }

    @Test
    void noOptionGivesTheHotelReason() {
        Result r = simulate(hotel().stopSales(F, F + 60, true).build(), 1, "2", 0, "");
        assertNull(r.cheapest());
        assertEquals("stop sales", r.hotelReason());
        assertThrows(IllegalArgumentException.class, () -> simulate(hotel().build(), 1, "", 0, "x"));
    }
}
