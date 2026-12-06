package io.mateu.zcbe.node;

import com.sun.net.httpserver.HttpServer;
import io.mateu.zcbe.datagen.DatasetSpec;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Two shards (destinations 0-1 with two replicas, and 2-3) behind a router, compared with one
 * node holding the whole catalog: the router gives the same answers.
 */
class RouterTest {

    private static final DatasetSpec SPEC = DatasetSpec.benchmark(10, 20, 15, 5);
    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static HttpServer full;
    private static HttpServer a0;
    private static HttpServer a1;
    private static HttpServer b0;
    private static HttpServer router;
    private static HttpServer routerNoHotels;
    private static HttpServer routerTwoEngines;

    @BeforeAll
    static void start() throws Exception {
        full = new SearchNode(SPEC).start(0, 2);
        a0 = new SearchNode(SPEC, DestinationFilter.parse("0-1")).start(0, 2);
        a1 = new SearchNode(SPEC, DestinationFilter.parse("0-1")).start(0, 2);
        b0 = new SearchNode(SPEC, DestinationFilter.parse("2-3")).start(0, 2);
        String groups = "group a 0-1 " + url(a0) + " " + url(a1) + "/\n"
                + "group b 2,3 " + url(b0) + "   # second group\n";
        router = new Router(ShardMap.parse("# test map\n" + groups + "synthetic 10,20,15,5\n")).start(0);
        routerNoHotels = new Router(ShardMap.parse(groups)).start(0);
        // a second engine map: here one Java node with the whole catalog stands in for the Rust nodes
        routerTwoEngines = new Router(ShardMap.parse(groups), ShardMap.parse("group rust 0-3 " + url(full) + "\n")).start(0);
    }

    @AfterAll
    static void stop() {
        for (HttpServer s : new HttpServer[]{full, a0, a1, b0, router, routerNoHotels, routerTwoEngines}) {
            s.stop(0);
        }
    }

    private static String url(HttpServer s) {
        return "http://localhost:" + s.getAddress().getPort();
    }

    private static HttpResponse<String> get(HttpServer s, String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create(url(s) + path)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String withoutTimings(String body) {
        return body.replaceAll("\"computeNanos\":\\d+", "");
    }

    @Test
    void healthIsTheRoutersOwn() throws Exception {
        HttpResponse<String> rs = get(router, "/health");
        assertEquals(200, rs.statusCode(), rs.body());
        assertEquals("{\"status\":\"ok\",\"router\":true}", rs.body());
        assertEquals(404, get(router, "/health/x").statusCode());
    }

    @Test
    void shardMapParsing() {
        ShardMap m = ShardMap.parse("group x 0-2 http://h:1\ngroup y 3 http://h:2 http://h:3\nhotels 3 100-149\nhotels 0 0-9\n");
        assertEquals("x", m.groupOf(2).name);
        assertEquals("y", m.groupOf(3).name);
        assertNull(m.groupOf(4));
        assertNull(m.groupOf(-1));
        assertEquals(3, m.destinationOfHotel(100));
        assertEquals(3, m.destinationOfHotel(149));
        assertEquals(-1, m.destinationOfHotel(150));
        assertEquals(-1, m.destinationOfHotel(50));
        assertEquals(0, m.destinationOfHotel(0));
        ShardMap.Group y = m.groupOf(3);
        assertNotEquals(y.replica(0), y.replica(0), "round-robin over two replicas");
        ShardMap.Group x = m.groupOf(0);
        assertEquals(x.replica(0), x.replica(1), "one replica: always the same");
        assertThrows(IllegalArgumentException.class, () -> ShardMap.parse("group x 0-2 http://h:1\ngroup y 2 http://h:2\n"));
        assertThrows(IllegalArgumentException.class, () -> ShardMap.parse("hotels 0 0-9\n"));
        assertThrows(IllegalArgumentException.class, () -> ShardMap.parse("group x 0 http://h\nhotels 0 0-9\nhotels 1 5-20\n"));
        assertThrows(IllegalArgumentException.class, () -> ShardMap.parse("group x * http://h\n"));
        assertThrows(IllegalArgumentException.class, () -> ShardMap.parse("gruop x 0 http://h\n"));
    }

    @Test
    void nginxConfigurationFromTheSameMap() {
        String conf = ShardMap.parse("group x 0-1 http://a:8080 http://b:8080\ngroup y 2 http://c:9000\nhotels 0 0-2\nhotels 2 10-11\n")
                .toNginx(8090, "127.0.0.1:8081");
        assertTrue(conf.contains("upstream zcbe_x {\n    server a:8080;\n    server b:8080;\n    keepalive 64;\n  }"), conf);
        assertTrue(conf.contains("upstream zcbe_y {\n    server c:9000;"), conf);
        assertTrue(conf.contains("    0 zcbe_x;\n    1 zcbe_x;\n    2 zcbe_y;\n  }"), conf);         // destinations
        assertTrue(conf.contains("    0 zcbe_x;\n    1 zcbe_x;\n    2 zcbe_x;\n    10 zcbe_y;\n    11 zcbe_y;\n  }"), conf); // hotels
        assertTrue(conf.contains("listen 8090 "), conf);
        assertTrue(conf.contains("proxy_pass http://$zcbe_search;"), conf);
        assertTrue(conf.contains("upstream zcbe_destinations { server 127.0.0.1:8081;"), conf);
    }

    @Test
    void queryParameterScan() {
        assertEquals(12, Router.intParam("destination=12&checkin=x", "destination="));
        assertEquals(7, Router.intParam("xdestination=3&destination=7", "destination="));
        assertEquals(-1, Router.intParam("destination=&a=1", "destination="));
        assertEquals(-1, Router.intParam("destination=99999999999", "destination="));
        assertEquals(-1, Router.intParam(null, "destination="));
        assertEquals(42, Router.intParam("rateId=h42.p0.r1", "rateId=h"));
    }

    @Test
    void searchesAreRoutedAndEqualToTheFullCatalog() throws Exception {
        for (int d = 0; d < 4; d++) {
            String q = "/v2/hotel/available?destination=" + d + "&checkin=2027-07-10&checkout=2027-07-17&occupancy=2-5&bookingDate=2027-03-01&limit=100";
            HttpResponse<String> direct = get(full, q);
            for (int k = 0; k < 3; k++) {                 // every replica of group a
                HttpResponse<String> routed = get(router, q);
                assertEquals(200, routed.statusCode(), routed.body());
                assertEquals(withoutTimings(direct.body()), withoutTimings(routed.body()), "destination " + d);
            }
        }
        assertEquals(404, get(router, "/v2/hotel/available?destination=9&checkin=2027-07-10&checkout=2027-07-17&occupancy=2").statusCode());
        assertEquals(400, get(router, "/v2/hotel/available?checkin=2027-07-10&checkout=2027-07-17&occupancy=2").statusCode());
    }

    @Test
    void aShardRejectsOtherDestinations() throws Exception {
        HttpResponse<String> rs = get(b0, "/v2/hotel/available?destination=0&checkin=2027-07-10&checkout=2027-07-17&occupancy=2");
        assertEquals(421, rs.statusCode(), rs.body());
        HttpResponse<String> ds = get(b0, "/v2/destinations");
        assertTrue(ds.body().startsWith("{\"destinations\":[{\"id\":2,"), ds.body());
        assertFalse(ds.body().contains("\"id\":1,"), ds.body());
    }

    @Test
    void valuationsFollowTheHotel() throws Exception {
        for (HttpServer r : new HttpServer[]{router, routerNoHotels}) {
            for (int d = 0; d < 4; d++) {
                String q = "/v2/hotel/available?destination=" + d + "&checkin=2027-05-03&checkout=2027-05-06&occupancy=2&bookingDate=2027-01-15";
                Matcher m = Pattern.compile("\"rateId\":\"([^\"]+)\"").matcher(get(full, q).body());
                assertTrue(m.find());
                String path = "/v2/hotel/valuation?rateId=" + m.group(1);
                HttpResponse<String> direct = get(full, path);
                HttpResponse<String> routed = get(r, path);
                assertEquals(200, routed.statusCode(), routed.body());
                assertEquals(direct.body(), routed.body(), "destination " + d);
            }
            assertEquals(404, get(r, "/v2/hotel/valuation?rateId=h999.p0.r0.b0.20600.3.20500.1.0.0.2").statusCode());
            assertEquals(400, get(r, "/v2/hotel/valuation?rateId=x1").statusCode());
        }
    }

    @Test
    void engineParameterPicksTheShardMap() throws Exception {
        String q = "/v2/hotel/available?destination=2&checkin=2027-07-10&checkout=2027-07-17&occupancy=2&bookingDate=2027-03-01";
        String direct = withoutTimings(get(full, q).body());
        for (String engine : new String[]{"", "&engine=java", "&engine=rust"}) {
            HttpResponse<String> routed = get(routerTwoEngines, q + engine);
            assertEquals(200, routed.statusCode(), routed.body());
            assertEquals(direct, withoutTimings(routed.body()), engine);
        }
        assertEquals(404, get(router, q + "&engine=rust").statusCode(), "no Rust map");
        assertEquals(404, get(routerTwoEngines, q + "&engine=go").statusCode());
        assertEquals(get(full, "/v2/destinations").body(), get(routerTwoEngines, "/v2/destinations?engine=rust").body());
        assertTrue(get(routerTwoEngines, "/v2/admin/status").body().contains("\"rustGroups\":[{\"name\":\"rust\""));
        Router r = new Router(ShardMap.parse("group x 0 http://h:1\n"), ShardMap.parse("group y 0 http://h:2\n"));
        assertSame(r.map, r.mapOf(null));
        assertSame(r.map, r.mapOf("engine=java&destination=1"));
        assertSame(r.rustMap, r.mapOf("destination=1&engine=rust"));
        assertSame(r.map, r.mapOf("xengine=rust"));
        assertNull(r.mapOf("engine=c"));
    }

    @Test
    void destinationsAreMerged() throws Exception {
        String direct = get(full, "/v2/destinations").body();
        assertEquals(direct, get(router, "/v2/destinations").body());
        assertEquals(direct, get(router, "/v2/destinations").body(), "cached copy");
    }
}
