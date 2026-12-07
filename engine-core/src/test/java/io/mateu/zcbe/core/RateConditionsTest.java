package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The v3 conditions of a rate id: what is written is what is read back; v2 ids do not change. */
class RateConditionsTest {

    private static SearchRequest request() {
        return new SearchRequest().set(1, 20_000, 3, 19_990, 2);
    }

    private static String suffix(SearchRequest req) {
        StringBuilder sb = new StringBuilder("h1.p0.r0.b0");
        RateConditions.append(sb, req);
        return sb.toString();
    }

    @Test
    void aV2RequestAddsNothing() {
        assertEquals("h1.p0.r0.b0", suffix(request()));
        assertEquals("h1.p0.r0.b0", RateConditions.base("h1.p0.r0.b0"));
    }

    @Test
    void everyConditionRoundTrips() {
        SearchRequest req = request().buyer(42, 7, 3, 2).promo(9).loyalty(4).extra(3, 1).extra(5, 2);
        String id = suffix(req);
        assertEquals("h1.p0.r0.b0~c42.g7.t3.s2.p9.l4.x3-1.x5-2", id);
        assertEquals("h1.p0.r0.b0", RateConditions.base(id));
        SearchRequest back = RateConditions.apply(id, request());
        assertEquals(42, back.client());
        assertEquals(7, back.clientGroup());
        assertEquals(3, back.agentType());
        assertEquals(2, back.saleScope());
        assertEquals(9, back.promo());
        assertEquals(4, back.loyaltyTier());
        assertEquals(2, back.extraCount());
        assertEquals(5, back.extraCode(1));
        assertEquals(2, back.extraQuantity(1));
        assertEquals(id, suffix(back));
    }

    @Test
    void onlyTheConditionsSetAreWritten() {
        assertEquals("h1.p0.r0.b0~p9", suffix(request().promo(9)));
        assertEquals("h1.p0.r0.b0~x3-1", suffix(request().extra(3, 1)));
    }

    @Test
    void malformedConditionsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> RateConditions.apply("h1~z3", request()));
        assertThrows(IllegalArgumentException.class, () -> RateConditions.apply("h1~p", request()));
        assertThrows(IllegalArgumentException.class, () -> RateConditions.apply("h1~x3", request()));
        assertThrows(IllegalArgumentException.class, () -> RateConditions.apply("h1~cabc", request()));
        assertThrows(IllegalArgumentException.class, () -> RateConditions.apply("h1~t64", request()), "agent types 0..63");
    }
}
