package io.mateu.zcbe.node;

import com.sun.net.httpserver.HttpServer;
import io.mateu.zcbe.core.SearchRequest;
import io.mateu.zcbe.core.SearchResult;
import io.mateu.zcbe.datagen.DatasetSpec;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class SearchNodeTest {

    private static SearchNode node;
    private static HttpServer server;
    private static String base;
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @BeforeAll
    static void start() throws Exception {
        System.setProperty("zcbe.maxRepeat", "5");
        node = new SearchNode(DatasetSpec.benchmark(10, 50));
        server = node.start(0, 2);
        base = "http://localhost:" + server.getAddress().getPort();
    }

    @AfterAll
    static void stop() {
        server.stop(0);
    }

    private static HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create(base + path)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void availabilityMatchesTheEngine() throws Exception {
        HttpResponse<String> rs = get("/v2/hotel/available?destination=1&checkin=2027-07-10&checkout=2027-07-17&occupancy=2-5&bookingDate=2027-03-01");
        assertEquals(200, rs.statusCode(), rs.body());
        assertEquals("*", rs.headers().firstValue("Access-Control-Allow-Origin").orElse(""));

        SearchRequest req = new SearchRequest().set(1, (int) LocalDate.of(2027, 7, 10).toEpochDay(), 7,
                (int) LocalDate.of(2027, 3, 1).toEpochDay(), 2).addChild(5);
        SearchResult expected = new SearchResult(64);
        int found = node.engine.search(req, expected);
        assertTrue(found > 0);
        assertTrue(rs.body().contains("\"hotelsAvailable\":" + found), rs.body());
        assertTrue(rs.body().contains("\"hotelsEvaluated\":50"));
        for (int i = 0; i < found; i++) {
            assertTrue(rs.body().contains("\"hotelId\":" + expected.hotelId(i) + ","), "hotel " + expected.hotelId(i));
            assertTrue(rs.body().contains("\"total\":{\"cents\":" + expected.totalCents(i) + ","), "total of hotel " + expected.hotelId(i));
        }
    }

    @Test
    void repeatReportsTheWarmComputeTimeAndIsCapped() throws Exception {
        String q = "/v2/hotel/available?destination=1&checkin=2027-07-10&checkout=2027-07-17&occupancy=2&bookingDate=2027-03-01";
        HttpResponse<String> once = get(q);
        assertFalse(once.body().contains("warmComputeNanos"), once.body());
        HttpResponse<String> rs = get(q + "&repeat=50");
        assertEquals(200, rs.statusCode(), rs.body());
        assertTrue(rs.body().contains("\"repeat\":5,\"warmComputeNanos\":"), rs.body());
        // same hotels and prices as a single search
        assertEquals(once.body().replaceAll(",\"meta\".*", ""), rs.body().replaceAll(",\"meta\".*", ""));
    }

    @Test
    void healthAnswersWithoutSearching() throws Exception {
        HttpResponse<String> rs = get("/health");
        assertEquals(200, rs.statusCode(), rs.body());
        assertEquals("{\"status\":\"ok\",\"engine\":\"java\"}", rs.body());
        assertEquals("*", rs.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
        assertEquals(404, get("/healthz").statusCode());

        SearchNode fed = SearchNode.fed(DatasetSpec.benchmark(10));
        HttpServer s = fed.start(0, 1);
        try {
            HttpResponse<String> starting = CLIENT.send(HttpRequest.newBuilder(
                    URI.create("http://localhost:" + s.getAddress().getPort() + "/health")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(503, starting.statusCode(), starting.body());
        } finally {
            s.stop(0);
        }
    }

    @Test
    void warmUpSearchesEveryDestination() {
        assertTrue(node.warmUp(50_000_000L) > 0);
    }

    @Test
    void valuationTotalEqualsTheBestDealTotal() throws Exception {
        HttpResponse<String> rs = get("/v2/hotel/available?destination=0&checkin=2027-05-03&checkout=2027-05-06&occupancy=2&bookingDate=2027-01-15");
        Matcher m = Pattern.compile("\"rateId\":\"([^\"]+)\".*?\"total\":\\{\"cents\":(\\d+)").matcher(rs.body());
        assertTrue(m.find(), rs.body());
        String rateId = m.group(1);
        long total = Long.parseLong(m.group(2));

        HttpResponse<String> grid = get("/v2/hotel/valuation?rateId=" + rateId);
        assertEquals(200, grid.statusCode(), grid.body());
        assertTrue(grid.body().contains("\"nights\":[{\"date\":\"2027-05-03\""), grid.body());
        assertTrue(grid.body().contains("\"total\":{\"cents\":" + total + ",\"amount\":" + (total / 100) + "."
                + String.format("%02d", total % 100) + ",\"currency\":\"EUR\"}"), grid.body());
        assertTrue(grid.body().contains("\"cancellation\":["), grid.body());
    }

    @Test
    void roomsWithDifferentOccupanciesAreListedAndHaveNoRateId() throws Exception {
        String q = "/v2/hotel/available?destination=1&checkin=2027-07-10&checkout=2027-07-17&occupancy=2&bookingDate=2027-03-01";
        HttpResponse<String> rs = get(q + "&extraRooms=" + java.net.URLEncoder.encode("2-5;1", java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(200, rs.statusCode(), rs.body());
        SearchRequest req = new SearchRequest().set(1, (int) LocalDate.of(2027, 7, 10).toEpochDay(), 7,
                (int) LocalDate.of(2027, 3, 1).toEpochDay(), 2).room(2, 5).room(1);
        SearchResult expected = new SearchResult(64);
        int found = node.engine.search(req, expected);
        assertTrue(found > 0);
        assertTrue(rs.body().contains("\"hotelsAvailable\":" + found), rs.body());
        assertTrue(rs.body().contains("\"total\":{\"cents\":" + expected.totalCents(0) + ","), rs.body());
        assertTrue(rs.body().contains("\"rooms\":[{\"roomId\":"), rs.body());
        assertFalse(rs.body().contains("rateId"), "a mixed booking is not re-valuated by rate id");
        assertEquals(400, get(q + "&extraRooms=2-5&rooms=3").statusCode(), "rooms must count every room");
        assertEquals(400, get(q + "&extraRooms=x").statusCode());
    }

    @Test
    void buyerPromoAndLoyaltyTravelInTheRateId() throws Exception {
        HttpResponse<String> rs = get("/v2/hotel/available?destination=0&checkin=2027-05-03&checkout=2027-05-06&occupancy=2"
                + "&bookingDate=2027-01-15&client=5&agentType=2&promo=3&loyalty=1");
        assertEquals(200, rs.statusCode(), rs.body());
        Matcher m = Pattern.compile("\"rateId\":\"([^\"]+)\".*?\"total\":\\{\"cents\":(\\d+)").matcher(rs.body());
        assertTrue(m.find(), rs.body());
        String rateId = m.group(1);
        assertTrue(rateId.endsWith("~c5.t2.p3.l1"), rateId);
        HttpResponse<String> grid = get("/v2/hotel/valuation?rateId=" + rateId);
        assertEquals(200, grid.statusCode(), grid.body());
        assertTrue(grid.body().contains("\"total\":{\"cents\":" + m.group(2) + ","), grid.body());
        assertEquals(400, get("/v2/hotel/valuation?rateId=" + rateId + ".q9").statusCode(), "unknown condition");
        assertEquals(400, get("/v2/hotel/available?destination=0&checkin=2027-05-03&checkout=2027-05-06&occupancy=2"
                + "&agentType=64").statusCode(), "agent types are 0..63");
    }

    @Test
    void hostileParametersAreClientErrorsNotCrashes() throws Exception {
        String base = "/v2/hotel/available?destination=1&checkin=2027-07-10&checkout=2027-07-17&bookingDate=2027-03-01";
        assertEquals(400, get(base + "&occupancy=2-4294967298").statusCode(), "a long number must not wrap into an age");
        assertEquals(400, get(base + "&occupancy=2&limit=abc").statusCode());
        assertEquals(400, get(base.replace("2027-07-10", "20x7-07-10") + "&occupancy=2").statusCode());
        HttpResponse<String> far = get(base + "&occupancy=2&offset=2147483647&limit=50");
        assertEquals(200, far.statusCode(), far.body());
        assertTrue(far.body().contains("\"returned\":0"), far.body());
    }

    @Test
    void pagesAreTheCheapestHotelsInOrder() throws Exception {
        String q = "/v2/hotel/available?destination=1&checkin=2027-07-10&checkout=2027-07-17&occupancy=2&bookingDate=2027-03-01";
        HttpResponse<String> all = get(q + "&limit=1000");
        HttpResponse<String> page = get(q + "&limit=5&offset=2");
        Matcher totals = Pattern.compile("\"total\":\\{\"cents\":(\\d+)").matcher(all.body());
        java.util.List<Long> sorted = new java.util.ArrayList<>();
        while (totals.find()) {
            sorted.add(Long.parseLong(totals.group(1)));
        }
        assertTrue(sorted.size() > 7, all.body());
        java.util.List<Long> copy = new java.util.ArrayList<>(sorted);
        java.util.Collections.sort(copy);
        assertEquals(copy, sorted, "hotels come cheapest first");
        Matcher pageTotals = Pattern.compile("\"total\":\\{\"cents\":(\\d+)").matcher(page.body());
        for (int k = 2; k < 7; k++) {
            assertTrue(pageTotals.find());
            assertEquals(sorted.get(k), Long.parseLong(pageTotals.group(1)), "page item " + k);
        }
        assertFalse(pageTotals.find(), "exactly 5 hotels");
        assertTrue(page.body().contains("\"returned\":5"), page.body());
    }

    @Test
    void destinationsListNamesAndHorizon() throws Exception {
        HttpResponse<String> rs = get("/v2/destinations");
        assertEquals(200, rs.statusCode());
        assertTrue(rs.body().startsWith("{\"destinations\":[{\"id\":0,\"name\":\"Bahía Lumen\",\"hotels\":10}"), rs.body());
        assertTrue(rs.body().contains("\"firstDate\":\"2027-01-01\",\"lastDate\":\"2027-12-31\""), rs.body());
    }

    @Test
    void badRequestsAreRejected() throws Exception {
        assertEquals(400, get("/v2/hotel/available?destination=0&checkin=2027-05-03&checkout=2027-05-03&occupancy=2").statusCode());
        assertEquals(400, get("/v2/hotel/available?destination=0&checkin=03/05/2027&checkout=2027-05-06&occupancy=2").statusCode());
        assertEquals(400, get("/v2/hotel/available?destination=0&checkin=2027-05-03&checkout=2027-05-06&occupancy=two").statusCode());
        assertEquals(400, get("/v2/hotel/valuation?rateId=nope").statusCode());
    }

    @Test
    void epochDayMatchesJavaTime() {
        for (LocalDate d = LocalDate.of(1999, 12, 25); d.isBefore(LocalDate.of(2031, 3, 1)); d = d.plusDays(17)) {
            assertEquals(d.toEpochDay(), Query.epochDay(d.getYear(), d.getMonthValue(), d.getDayOfMonth()), d.toString());
            JsonWriter j = new JsonWriter().reset();
            j.dateValue((int) d.toEpochDay());
            assertEquals("\"" + d + "\"", new String(j.buffer(), 0, j.length()));
        }
    }
}
