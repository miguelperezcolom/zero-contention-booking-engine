package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class StopSalesTest {

    @Test
    void stopSalesOnAnyNightDiscardsTheHotel() {
        HotelSnapshot h = hotel(1).stopSales(CHECK_IN + 2, CHECK_IN + 3, true).build();
        assertEquals(0, search(h, request(3, 2)).size());
    }

    @Test
    void stopSalesOnCheckOutDayIsIrrelevant() {
        HotelSnapshot h = hotel(1).stopSales(CHECK_IN + 3, CHECK_IN + 10, true).build();
        assertEquals(1, search(h, request(3, 2)).size());
    }

    @Test
    void stopSalesOnlyAffectsItsHotel() {
        SearchEngine engine = engine(hotel(1).stopSales(CHECK_IN, CHECK_IN + 1, true).build(), hotel(2).build());
        SearchResult r = search(engine, request(3, 2));
        assertEquals(1, r.size());
        assertEquals(2, r.hotelId(0));
    }

    @Test
    void staysAcrossBitsetWordBoundaries() {
        // day indexes 63 and 64 live in different words; 127/128 too
        for (int stopped : new int[]{62, 63, 64, 65, 127, 128}) {
            HotelSnapshot h = hotel(1).stopSales(FIRST_DAY + stopped, FIRST_DAY + stopped + 1, true).build();
            for (int arrival = 50; arrival < 140; arrival++) {
                for (int nights = 1; nights <= 20; nights++) {
                    boolean hit = stopped >= arrival && stopped < arrival + nights;
                    int found = search(h, requestAt(FIRST_DAY + arrival, nights, 2)).size();
                    assertEquals(hit ? 0 : 1, found, "stopped=" + stopped + " arrival=" + arrival + " nights=" + nights);
                }
            }
        }
    }
}
