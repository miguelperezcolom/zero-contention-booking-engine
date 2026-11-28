package io.mateu.zcbe.projection;

import io.mateu.zcbe.core.CommercialModel;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.InventoryMode;
import io.mateu.zcbe.core.PostingRhythm;
import io.mateu.zcbe.core.PricingMode;
import io.mateu.zcbe.datagen.DatasetSpec;
import io.mateu.zcbe.datagen.SyntheticCatalog;
import io.mateu.zcbe.projection.HotelContract.RestrictionKind;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ProjectionTest {

    private static final DatasetSpec SPEC = DatasetSpec.benchmark(10, 50, 100);

    @Test
    void projectingTheExtractedContractGivesBackTheSameSnapshot() {
        // the golden test: write model and read model say exactly the same thing
        int id = 0;
        for (int d = 0; d < SPEC.destinations(); d++) {
            for (int k = 0; k < SPEC.hotelsIn(d); k++, id++) {
                HotelSnapshot original = SyntheticCatalog.hotel(SPEC, id, d);
                HotelContract contract = SyntheticContracts.hotel(SPEC, id, d);
                HotelSnapshot projected = HotelProjector.project(contract, SPEC.firstDay(), SPEC.days());
                assertEquals(original.contentHash(), projected.contentHash(), "hotel " + id);
            }
        }
    }

    @Test
    void periodsAreFarFewerThanDays() {
        HotelContract c = SyntheticContracts.hotel(SPEC, 3, 0);
        int planRoomBoardDays = c.plans().size() * 8 * 4 * 365;
        assertTrue(c.prices().size() < planRoomBoardDays / 2, "price periods: " + c.prices().size());
        assertTrue(c.restrictions().size() < c.plans().size() * 8 * 365 / 4, "restriction periods: " + c.restrictions().size());
        assertTrue(c.restrictions().stream().anyMatch(r -> HotelContract.ALL.equals(r.room())), "grouped by room");
        assertEquals(8, c.rooms().size());
        assertFalse(c.name().isBlank());
    }

    @Test
    void laterPeriodsOverrideEarlierOnesAndRangesAreInclusive() {
        LocalDate first = LocalDate.of(2027, 1, 1);
        HotelContract c = new HotelContract(1, 0, "Test", 3, "EUR", 1,
                List.of(new HotelContract.AgeBand(2, 11)),
                List.of(new HotelContract.RoomType("DBL", "Double", 1, 2, 2, 1, 1, 4, 2, 0)),
                List.of(new HotelContract.RatePlan("FLEX", "Flexible", PricingMode.PER_ROOM, CommercialModel.NET, "*", "*",
                        null, null, 0, new int[]{5_000}, 0, null, null, 0)),
                List.of(new HotelContract.PlanMarkup("FLEX", "3", 1_500, 0)),
                List.of(),
                List.of(new HotelContract.PricePeriod("FLEX", "DBL", "*", first, first.plusDays(9), new int[]{10_000, 3_000}),
                        new HotelContract.PricePeriod("FLEX", "DBL", "AD", first.plusDays(5), first.plusDays(5), new int[]{20_000, 3_000})),
                List.of(new HotelContract.AllotmentPeriod("DBL", first.minusDays(30), first.plusDays(2), 4)),
                List.of(new HotelContract.InventoryModePeriod("*", first.plusDays(20), first.plusDays(21), InventoryMode.FREE_SALE)),
                List.of(new HotelContract.Dates(first.plusDays(7), first.plusDays(7))),
                List.of(),
                List.of(new HotelContract.RestrictionPeriod("*", "*", first, first.plusDays(3), RestrictionKind.MIN_STAY_THROUGH, 2),
                        new HotelContract.RestrictionPeriod("FLEX", "DBL", first.plusDays(1), first.plusDays(1), RestrictionKind.MIN_STAY_THROUGH, 5)),
                List.of(new HotelContract.Package("*", "*", "MP,PC", first.plusDays(4), first.plusDays(4), PostingRhythm.EVERY_NIGHT,
                        0x7F, 0, 6_000, 3_000, 0)),
                List.of(),
                null);
        HotelSnapshot s = HotelProjector.project(c, (int) first.toEpochDay(), 30);
        assertEquals(10_000, s.price(0, 0, 1, 4, 0));
        assertEquals(20_000, s.price(0, 0, 1, 5, 0), "AD overridden on day 5");
        assertEquals(10_000, s.price(0, 0, 0, 5, 0), "SA untouched");
        assertEquals(10_000, s.price(0, 0, 1, 9, 0), "to is inclusive");
        assertEquals(0, s.price(0, 0, 1, 10, 0));
        assertEquals(4, s.allotment(0, 0), "clipped to the horizon start");
        assertEquals(0, s.allotment(0, 3));
        assertEquals(InventoryMode.FREE_SALE, s.inventoryMode(0, 21));
        assertTrue(s.stopSales(7));
        assertEquals(2, s.minStayThrough(0, 0, 0));
        assertEquals(5, s.minStayThrough(0, 0, 1));
        assertEquals(1_500, s.markupBp(0, 3));
        assertEquals(0, s.markupBp(0, 2));
        assertEquals(1, s.packages());
        assertEquals(0b1100, s.packageDef(0).boards() & 0xFF);
    }
}
