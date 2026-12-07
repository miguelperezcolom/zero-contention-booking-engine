package io.mateu.zcbe.node;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Minimal router in front of destination shards ({@link ShardMap}). It holds no catalog: it reads
 * the destination of a search (or the hotel of a {@code rateId}), picks the group that serves it,
 * forwards the request to one of the group's replicas (round-robin, the next replica on a
 * connection error) and copies status and body back.
 * <ul>
 *   <li>{@code /v2/hotel/available?destination=D...} → group of D;</li>
 *   <li>{@code /v2/hotel/valuation?rateId=h<hotelId>...} → group of the hotel's destination (shard
 *       map), or every group in turn until one does not answer 404 when the map has no hotel ids;</li>
 *   <li>{@code /v2/destinations} → one replica of every group, lists concatenated in map order
 *       (cached for {@code zcbe.router.destinationsTtlMs}, 1000 ms);</li>
 *   <li>{@code /v2/admin/status} → the router's own shard map;</li>
 *   <li>{@code /health} → the router's own liveness (200, tiny JSON, nothing forwarded).</li>
 * </ul>
 * <b>Engines.</b> With {@code -Dzcbe.shards.rust=<file>} the router holds a second shard map, the
 * nodes of the Rust port (same HTTP contract, see ports/rust): a request with {@code engine=rust} in
 * its query goes to that map, {@code engine=java} or no {@code engine} to the default one, so a reader
 * can compare both engines live on the same catalog. The parameter is forwarded as is (nodes ignore
 * it). {@code engine=rust} without a Rust map, or any other engine, gets {@code 404}.
 * One virtual thread per exchange, blocking calls on one shared {@link HttpClient} (HTTP/1.1,
 * keep-alive connection pool). Bodies are passed through as byte arrays, never parsed (only the
 * destinations lists are spliced).
 *
 * <pre>
 *   java -Dzcbe.port=8080 -Dzcbe.shards=shards.txt -cp search-node.jar io.mateu.zcbe.node.Router
 * </pre>
 * {@code zcbe.router.timeoutMs} (2000): per forwarded request. {@code zcbe.router.maxInFlight} (256):
 * admission control; past that many requests in progress the router answers 503 at once instead of
 * queueing (without it an overloaded router collapsed into timeouts, see the journal, phase 7).
 *
 * <p>{@code -Dzcbe.router.nginx=<file>}: instead of serving, write an nginx configuration that
 * routes searches and valuations with the same map ({@link ShardMap#toNginx}) and exit.
 */
public final class Router {

    final ShardMap map;
    /** Shard map of the Rust nodes ({@code engine=rust}), or null. */
    final ShardMap rustMap;
    private final HttpClient client;
    private final Duration timeout;
    private final long destinationsTtlNanos;
    private volatile byte[] destinationsCache;
    private volatile long destinationsAt;
    private volatile byte[] rustDestinationsCache;
    private volatile long rustDestinationsAt;
    private final java.util.concurrent.Semaphore inFlight =
            new java.util.concurrent.Semaphore(Integer.getInteger("zcbe.router.maxInFlight", 256));
    private static final byte[] OVERLOADED = "{\"error\":\"overloaded, retry later\"}".getBytes(StandardCharsets.US_ASCII);

    Router(ShardMap map) {
        this(map, null);
    }

    Router(ShardMap map, ShardMap rustMap) {
        this.map = map;
        this.rustMap = rustMap;
        this.timeout = Duration.ofMillis(Long.getLong("zcbe.router.timeoutMs", 2000));
        this.destinationsTtlNanos = Long.getLong("zcbe.router.destinationsTtlMs", 1000) * 1_000_000;
        this.client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(2))
                .build();
    }

    public static void main(String[] args) throws IOException {
        // TCP_NODELAY on accepted connections (the JDK server leaves Nagle on): on Linux a response written
        // in two segments otherwise waits for the client's delayed ACK, ~40 ms per request (JOURNAL 2026-12-05)
        System.setProperty("sun.net.httpserver.nodelay", System.getProperty("sun.net.httpserver.nodelay", "true"));
        String file = System.getProperty("zcbe.shards");
        if (file == null) {
            throw new IllegalArgumentException("-Dzcbe.shards=<shard map file> required");
        }
        ShardMap map = ShardMap.load(Path.of(file));
        String nginx = System.getProperty("zcbe.router.nginx");
        if (nginx != null) {
            java.nio.file.Files.writeString(Path.of(nginx), map.toNginx(Integer.getInteger("zcbe.port", 8080),
                    System.getProperty("zcbe.router.destinationsUpstream", "127.0.0.1:8081")));
            System.out.println("nginx configuration written to " + nginx);
            return;
        }
        String rustFile = System.getProperty("zcbe.shards.rust");
        Router router = new Router(map, rustFile == null ? null : ShardMap.load(Path.of(rustFile)));
        HttpServer server = router.start(Integer.getInteger("zcbe.port", 8080));
        System.out.printf("router listening on http://localhost:%d, %d groups%n",
                server.getAddress().getPort(), router.map.groups.length);
        for (ShardMap.Group g : router.map.groups) {
            System.out.printf("  group %s: destinations %s, %d replicas%n", g.name, g.destinations, g.replicas.length);
        }
        if (router.rustMap != null) {
            for (ShardMap.Group g : router.rustMap.groups) {
                System.out.printf("  engine=rust group %s: destinations %s, %d replicas%n", g.name, g.destinations, g.replicas.length);
            }
        }
    }

    /**
     * One virtual thread per task (Java 21). Looked up by reflection so the module also compiles for
     * Java 11 (the Raspberry Pi build); there, a cached pool of platform threads.
     */
    static ExecutorService virtualThreads() {
        try {
            return (ExecutorService) Executors.class.getMethod("newVirtualThreadPerTaskExecutor").invoke(null);
        } catch (ReflectiveOperationException e) {
            return Executors.newCachedThreadPool();
        }
    }

    HttpServer start(int port) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 4096);
        ExecutorService pool = virtualThreads();
        server.setExecutor(pool);
        server.createContext("/v2/hotel/available", ex -> admitted(ex, this::available));
        server.createContext("/v2/hotel/valuation", ex -> admitted(ex, this::valuation));
        server.createContext("/v2/destinations", this::destinations);
        server.createContext("/v2/admin/status", this::status);
        server.createContext("/health", this::health);
        server.start();
        return server;
    }

    // ------------------------------------------------------------------ routes

    private void admitted(HttpExchange ex, com.sun.net.httpserver.HttpHandler route) throws IOException {
        if (!inFlight.tryAcquire()) {
            ex.getResponseHeaders().set("Retry-After", "1");
            reply(ex, 503, OVERLOADED);
            return;
        }
        try {
            route.handle(ex);
        } finally {
            inFlight.release();
        }
    }

    private void available(HttpExchange ex) throws IOException {
        String q = ex.getRequestURI().getRawQuery();
        ShardMap map = mapOf(q);
        if (map == null) {
            reply(ex, 404, error("unknown engine"));
            return;
        }
        int destination = intParam(q, "destination=");
        ShardMap.Group g = destination < 0 ? null : map.groupOf(destination);
        if (g == null) {
            reply(ex, destination < 0 ? 400 : 404, error(destination < 0 ? "destination required" : "unknown destination"));
            return;
        }
        forward(ex, g, ex.getRequestURI().getRawPath(), q);
    }

    private void valuation(HttpExchange ex) throws IOException {
        String q = ex.getRequestURI().getRawQuery();
        ShardMap map = mapOf(q);
        if (map == null) {
            reply(ex, 404, error("unknown engine"));
            return;
        }
        int hotel = intParam(q, "rateId=h");
        if (hotel < 0) {
            reply(ex, 400, error("malformed rateId"));
            return;
        }
        int destination = map.destinationOfHotel(hotel);
        ShardMap.Group g = destination < 0 ? null : map.groupOf(destination);
        if (g != null) {
            forward(ex, g, ex.getRequestURI().getRawPath(), q);
            return;
        }
        // hotel ids unknown to the map: the first group that knows the hotel answers
        HttpResponse<byte[]> last = null;
        for (ShardMap.Group each : map.groups) {
            last = send(each, ex.getRequestURI().getRawPath(), q);
            if (last != null && last.statusCode() != 404) {
                break;
            }
        }
        if (last == null) {
            reply(ex, 502, error("no shard reachable"));
        } else {
            reply(ex, last.statusCode(), last.body());
        }
    }

    private void destinations(HttpExchange ex) throws IOException {
        ShardMap map = mapOf(ex.getRequestURI().getRawQuery());
        if (map == null) {
            reply(ex, 404, error("unknown engine"));
            return;
        }
        boolean rust = map != this.map;
        byte[] cached = rust ? rustDestinationsCache : destinationsCache;
        if (cached != null && System.nanoTime() - (rust ? rustDestinationsAt : destinationsAt) < destinationsTtlNanos) {
            reply(ex, 200, cached);
            return;
        }
        StringBuilder items = new StringBuilder(4096);
        String tail = null;
        for (ShardMap.Group g : map.groups) {
            HttpResponse<byte[]> r = send(g, "/v2/destinations", null);
            if (r == null || r.statusCode() != 200) {
                reply(ex, 502, error("shard " + g.name + " unavailable"));
                return;
            }
            String body = new String(r.body(), StandardCharsets.UTF_8);
            int open = body.indexOf('[');
            int close = body.lastIndexOf(']');
            if (open < 0 || close < open) {
                reply(ex, 502, error("shard " + g.name + ": unexpected destinations"));
                return;
            }
            String list = body.substring(open + 1, close).trim();
            if (!list.isEmpty()) {
                if (items.length() > 0) {
                    items.append(',');
                }
                items.append(list);
            }
            if (tail == null) {
                tail = body.substring(close + 1);
            }
        }
        byte[] merged = ("{\"destinations\":[" + items + "]" + tail).getBytes(StandardCharsets.UTF_8);
        if (rust) {
            rustDestinationsCache = merged;
            rustDestinationsAt = System.nanoTime();
        } else {
            destinationsCache = merged;
            destinationsAt = System.nanoTime();
        }
        reply(ex, 200, merged);
    }

    private static final byte[] HEALTH_OK = "{\"status\":\"ok\",\"router\":true}".getBytes(StandardCharsets.US_ASCII);

    /** The router's own liveness: constant answer, no upstream call, outside admission control. */
    private void health(HttpExchange ex) throws IOException {
        if (!"/health".equals(ex.getRequestURI().getRawPath())) {
            reply(ex, 404, error("not found"));
            return;
        }
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        reply(ex, 200, HEALTH_OK);
    }

    private void status(HttpExchange ex) throws IOException {
        StringBuilder sb = new StringBuilder("{\"router\":true,\"groups\":");
        groups(sb, map);
        if (rustMap != null) {
            groups(sb.append(",\"rustGroups\":"), rustMap);
        }
        reply(ex, 200, sb.append('}').toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void groups(StringBuilder sb, ShardMap m) {
        sb.append('[');
        for (int i = 0; i < m.groups.length; i++) {
            ShardMap.Group g = m.groups[i];
            sb.append(i == 0 ? "" : ",").append("{\"name\":\"").append(g.name).append("\",\"destinations\":\"")
                    .append(g.destinations).append("\",\"replicas\":").append(g.replicas.length).append('}');
        }
        sb.append(']');
    }

    /**
     * The shard map a request asks for with {@code engine=}: the default map without it or with
     * {@code engine=java}, the Rust map with {@code engine=rust}; null for an engine this router lacks.
     */
    ShardMap mapOf(String query) {
        String engine = param(query, "engine=");
        if (engine == null || engine.equals("java")) {
            return map;
        }
        return engine.equals("rust") ? rustMap : null;
    }

    /** Raw value of {@code key} ({@code key} must start the query or follow '&'), or null. */
    static String param(String query, String key) {
        if (query == null) {
            return null;
        }
        for (int at = query.indexOf(key); at >= 0; at = query.indexOf(key, at + 1)) {
            if (at == 0 || query.charAt(at - 1) == '&') {
                int end = query.indexOf('&', at);
                return query.substring(at + key.length(), end < 0 ? query.length() : end);
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ forwarding

    private void forward(HttpExchange ex, ShardMap.Group g, String path, String query) throws IOException {
        HttpResponse<byte[]> r = send(g, path, query);
        if (r == null) {
            reply(ex, 502, error("shard " + g.name + " unavailable"));
        } else {
            reply(ex, r.statusCode(), r.body());
        }
    }

    /** GET on one replica of the group; on a connection error, the next replicas. Null if none answered. */
    private HttpResponse<byte[]> send(ShardMap.Group g, String path, String query) {
        for (int attempt = 0; attempt < g.replicas.length; attempt++) {
            URI base = g.replica(attempt);
            URI uri = URI.create(base + path + (query == null ? "" : "?" + query));
            HttpRequest rq = HttpRequest.newBuilder(uri).timeout(timeout).GET().build();
            try {
                return client.send(rq, HttpResponse.BodyHandlers.ofByteArray());
            } catch (IOException e) {
                // try the next replica
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
        return null;
    }

    private static void reply(HttpExchange ex, int status, byte[] body) throws IOException {
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        ex.sendResponseHeaders(status, body.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(body);
        }
    }

    private static byte[] error(String message) {
        return ("{\"error\":\"" + message + "\"}").getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Non-negative integer right after {@code key} in a raw query ({@code key} must start the query
     * or follow '&'), or -1. No allocation.
     */
    static int intParam(String query, String key) {
        if (query == null) {
            return -1;
        }
        int at = -1;
        for (int from = 0; ; from = at + 1) {
            at = query.indexOf(key, from);
            if (at < 0) {
                return -1;
            }
            if (at == 0 || query.charAt(at - 1) == '&') {
                break;
            }
        }
        int i = at + key.length();
        long v = 0;
        int start = i;
        while (i < query.length() && query.charAt(i) >= '0' && query.charAt(i) <= '9' && v <= Integer.MAX_VALUE) {
            v = v * 10 + (query.charAt(i++) - '0');
        }
        return i == start || v > Integer.MAX_VALUE ? -1 : (int) v;
    }
}
