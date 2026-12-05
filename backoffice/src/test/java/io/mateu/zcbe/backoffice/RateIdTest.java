package io.mateu.zcbe.backoffice;

import io.mateu.zcbe.backoffice.booking.BookingException;
import io.mateu.zcbe.backoffice.booking.RateId;
import io.mateu.zcbe.core.SearchRequest;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The rate id the search node writes, read back by the booking side with its v3 conditions. */
class RateIdTest {

    @Test
    void aV2RateIdHasNoConditions() {
        RateId r = RateId.parse("h7.p1.r2.b3.20000.3.19990.1.0.0.2.5");
        assertEquals("", r.conditions());
        assertArrayEquals(new int[]{5}, r.childAges());
        SearchRequest req = r.request(4, 19995);
        assertEquals(0, req.promo());
        assertEquals(1, req.childCount());
    }

    @Test
    void conditionsGoIntoTheRequest() {
        RateId r = RateId.parse("h7.p1.r2.b3.20000.3.19990.1.0.0.2~c42.p9.x3-2");
        assertEquals("~c42.p9.x3-2", r.conditions());
        assertEquals(0, r.childAges().length, "the conditions are not child ages");
        SearchRequest req = r.request(4, 19995);
        assertEquals(42, req.client());
        assertEquals(9, req.promo());
        assertEquals(1, req.extraCount());
        assertEquals(2, req.extraQuantity(0));
    }

    @Test
    void badConditionsAreA400() {
        BookingException e = assertThrows(BookingException.class, () -> RateId.parse("h7.p1.r2.b3.20000.3.19990.1.0.0.2~q1"));
        assertTrue(e.getMessage().contains("malformed"));
    }
}
