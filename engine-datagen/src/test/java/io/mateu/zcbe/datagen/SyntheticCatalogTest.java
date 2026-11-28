package io.mateu.zcbe.datagen;

import io.mateu.zcbe.core.Catalog;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.SearchRequest;
import org.junit.jupiter.api.Test;
import org.openjdk.jol.info.GraphLayout;

import static org.junit.jupiter.api.Assertions.*;

class SyntheticCatalogTest {

    private static final DatasetSpec SPEC = DatasetSpec.benchmark();
    private static final Catalog CATALOG = SyntheticCatalog.generate(SPEC);

    @Test
    void sameSeedSameCatalog() {
        Catalog again = SyntheticCatalog.generate(SPEC);
        assertEquals(CATALOG.size(), again.size());
        for (int i = 0; i < CATALOG.size(); i++) {
            assertEquals(CATALOG.hotel(i).contentHash(), again.hotel(i).contentHash(), "hotel " + i);
        }
    }

    @Test
    void aHotelGeneratedAloneEqualsTheSameHotelInTheCatalog() {
        // what a shard node will rely on: no dependency on generation order or on other hotels
        for (int i : new int[]{0, 9, 10, 159, 660, 1659}) {
            HotelSnapshot inCatalog = CATALOG.hotel(i);
            HotelSnapshot alone = SyntheticCatalog.hotel(SPEC, inCatalog.hotelId(), inCatalog.destinationId());
            assertEquals(inCatalog.contentHash(), alone.contentHash(), "hotel " + i);
        }
    }

    @Test
    void anotherSeedGivesAnotherCatalog() {
        DatasetSpec other = new DatasetSpec(SPEC.seed() + 1, SPEC.firstDay(), SPEC.days(), new int[]{10}, 8, 4);
        assertNotEquals(CATALOG.hotel(3).contentHash(), SyntheticCatalog.hotel(other, 3, 0).contentHash());
    }

    @Test
    void benchmarkSpecHasTheAgreedDestinationSizes() {
        assertEquals(1_660, CATALOG.size());
        int[] expected = {10, 50, 100, 500, 1_000};
        for (int d = 0; d < expected.length; d++) {
            assertEquals(expected[d], CATALOG.hotelsIn(d));
        }
        assertEquals(1_000, CATALOG.maxHotelsPerDestination());
    }

    @Test
    void availabilityAndPricesArePlausible() {
        for (int nights : new int[]{3, 7, 14}) {
            for (Occupancy occupancy : Occupancy.values()) {
                DatasetStats stats = DatasetStats.of(CATALOG, FootprintReport.mixedProfiles(SPEC, nights, occupancy));
                String scenario = nights + " nights " + occupancy + ": " + stats;
                assertTrue(stats.availability() >= 0.60 && stats.availability() <= 0.80, scenario);
                assertTrue(stats.averageNightEuros() >= 40 && stats.averageNightEuros() <= 250, scenario);
            }
        }
    }

    @Test
    void analyticalFootprintMatchesJol() {
        HotelSnapshot h = CATALOG.hotel(42);
        long jol = GraphLayout.parseInstance(h).totalSize();
        long analytical = h.footprintBytes();
        assertTrue(Math.abs(jol - analytical) <= 256, "analytical=" + analytical + " jol=" + jol);
        // model v2 is dictionary-encoded: far below the 106,060 B of the per-day v1 arrays
        assertTrue(jol > 10_000 && jol < 60_000, "v2 hotel footprint, was " + jol);
    }

    @Test
    void requestMixIsReproducibleAndInsideTheHorizon() {
        SearchRequest[] a = RequestMix.generate(SPEC, 2, 7, Occupancy.A2C2, 1_000);
        SearchRequest[] b = RequestMix.generate(SPEC, 2, 7, Occupancy.A2C2, 1_000);
        for (int i = 0; i < a.length; i++) {
            assertEquals(a[i].checkIn(), b[i].checkIn());
            assertEquals(a[i].bookingDay(), b[i].bookingDay());
            assertEquals(a[i].childAge(1), b[i].childAge(1));
            assertTrue(a[i].checkIn() >= SPEC.firstDay() && a[i].checkIn() + 7 <= SPEC.firstDay() + SPEC.days());
            assertTrue(a[i].checkIn() - a[i].bookingDay() >= 0 && a[i].checkIn() - a[i].bookingDay() <= 180);
            assertEquals(2, a[i].childCount());
        }
    }
}
