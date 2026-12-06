package io.mateu.zcbe.node;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.mateu.zcbe.core.Catalog;
import io.mateu.zcbe.core.CatalogRef;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.HotelSnapshotBuilder;
import io.mateu.zcbe.core.Limits;
import io.mateu.zcbe.core.SearchEngine;
import io.mateu.zcbe.core.RateConditions;
import io.mateu.zcbe.core.SearchRequest;
import io.mateu.zcbe.core.SearchResult;
import io.mateu.zcbe.core.ValuationGrid;
import io.mateu.zcbe.core.Valuator;
import io.mateu.zcbe.datagen.DatasetSpec;
import io.mateu.zcbe.datagen.SyntheticCatalog;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Search node: the whole read model in this JVM, served over HTTP with the JDK's built-in server
 * (no framework; the baseline the phase 6 server is measured against).
 *
 * <p>API: draft of easytravelapi v2 (see docs/api/easytravelapi-v2.md):
 * <pre>
 *   GET /v2/destinations
 *   GET /v2/hotel/available?destination=2&checkin=2027-03-01&checkout=2027-03-08&occupancy=2-5-9
 *       [&rooms=1][&channel=0][&market=0][&bookingDate=..][&limit=50][&offset=0][&repeat=1]
 *   GET /v2/hotel/valuation?rateId=...
 * </pre>
 * Occupancy is one room: number of adults, then child ages, separated by '-'.
 * Money: integer cents plus a decimal for display; never floating point.
 *
 * <p>System properties: {@code zcbe.port} (8080), {@code zcbe.threads} (available processors),
 * {@code zcbe.hotels} (destination sizes, default 10,50,100,500,1000; {@code 25,100,400*24} repeats
 * the list), {@code zcbe.queue} (128),
 * {@code zcbe.maxLimit} (1000), {@code zcbe.rateLimit} (per-client requests/s, 0 = off),
 * {@code zcbe.maxRepeat} (1: most searches per request with {@code &repeat=N}), {@code zcbe.warmup}
 * (seconds of searches before listening, 0).
 *
 * <p>Catalog source: by default the synthetic catalog of {@code zcbe.hotels}. With
 * {@code zcbe.kafka=host:port} the node starts empty, bootstraps from the backoffice's compacted
 * topics before it listens, and then follows them on one feed thread ({@link KafkaFeed}); searches
 * stay lock-free. {@code zcbe.kafka.wait} (seconds, 60): how long to wait for the topics.
 * Admin: {@code GET /v2/admin/status}, {@code GET /v2/admin/hotel?hotelId=N} (version served).
 * {@code GET /health}: liveness without a search (200 {@code {"status":"ok"}}, 503 while a fed node
 * bootstraps); load generators use it for their RTT baseline.
 *
 * <p>Sharding by destination: {@code zcbe.destinations} (e.g. {@code 0-17} or {@code 3,7,20-29};
 * default every destination, see {@link DestinationFilter}) makes the node generate, or keep from
 * the feed, only those destinations; a search for another destination gets {@code 421}. The
 * {@code rateId} carries the hotel id (not the node-local catalog index), so a valuation can be
 * routed to any replica of the hotel's shard ({@link Router}).
 */
public final class SearchNode {

    final DatasetSpec spec;
    /** Destinations this node serves ({@code zcbe.destinations}); {@link DestinationFilter#ALL} by default. */
    final DestinationFilter destinations;
    final CatalogRef catalog;
    final SearchEngine engine;
    /** Published before every catalog swap that needs it, so it always covers the catalog read. */
    volatile StaticInfo info;
    volatile CatalogFeed feed;
    volatile boolean ready = true;
    private final ThreadLocal<Worker> workers;
    /** Largest page a client may ask for ({@code zcbe.maxLimit}, default 1000). */
    private final int maxLimit = Integer.getInteger("zcbe.maxLimit", 1000);
    /**
     * Most searches one request may run with {@code repeat} ({@code zcbe.maxRepeat}, default 1 = off).
     * The first run is {@code meta.computeNanos}, the cost a lone request pays with cold CPU caches; the
     * median of the others is {@code meta.warmComputeNanos}, the back-to-back cost a JMH loop measures.
     */
    private final int maxRepeat = Integer.getInteger("zcbe.maxRepeat", 1);
    /** Per-client requests per second, 0 = off ({@code zcbe.rateLimit}); see {@link RateLimiter}. */
    private final RateLimiter rateLimiter = new RateLimiter(Integer.getInteger("zcbe.rateLimit", 0));

    SearchNode(DatasetSpec spec) {
        this(spec, SyntheticCatalog.generate(spec));
    }

    SearchNode(DatasetSpec spec, Catalog initial) {
        this(spec, initial, DestinationFilter.ALL);
    }

    /** Synthetic shard: only the hotels of {@code destinations}. */
    SearchNode(DatasetSpec spec, DestinationFilter destinations) {
        this(spec, destinations.synthetic(spec), destinations);
    }

    SearchNode(DatasetSpec spec, Catalog initial, DestinationFilter destinations) {
        this.spec = spec;
        this.destinations = destinations;
        this.catalog = new CatalogRef(initial);
        this.engine = new SearchEngine(catalog);
        this.info = new StaticInfo(spec, initial);
        int capacity = initial.maxHotelsPerDestination();
        this.workers = ThreadLocal.withInitial(() -> new Worker(capacity));
    }

    /** Node whose catalog is fed by events (starts empty and not ready). */
    static SearchNode fed(DatasetSpec spec) {
        return fed(spec, DestinationFilter.ALL);
    }

    /** Fed node that keeps only the hotels of {@code destinations} (the feed drops the rest). */
    static SearchNode fed(DatasetSpec spec, DestinationFilter destinations) {
        SearchNode node = new SearchNode(spec, new Catalog(), destinations);
        node.ready = false;
        node.feed = new CatalogFeed(node.catalog, (next, labels) -> node.info = node.info.of(next, labels), destinations);
        return node;
    }

    public static void main(String[] args) throws IOException {
        // TCP_NODELAY on accepted connections (the JDK server leaves Nagle on): on Linux a response written
        // in two segments otherwise waits for the client's delayed ACK, ~40 ms per request (JOURNAL 2026-12-05)
        System.setProperty("sun.net.httpserver.nodelay", System.getProperty("sun.net.httpserver.nodelay", "true"));
        int port = Integer.getInteger("zcbe.port", 8080);
        int threads = Integer.getInteger("zcbe.threads", Runtime.getRuntime().availableProcessors());
        String sizes = System.getProperty("zcbe.hotels");
        DatasetSpec spec = sizes == null ? DatasetSpec.benchmark() : DatasetSpec.benchmark(parseSizes(sizes));
        DestinationFilter destinations = DestinationFilter.parse(System.getProperty("zcbe.destinations"));
        long t0 = System.nanoTime();
        String kafka = System.getProperty("zcbe.kafka");
        SearchNode node;
        if (kafka == null || kafka.isBlank()) {
            node = new SearchNode(spec, destinations);
            System.out.printf("catalog: %d hotels, destinations %s of %d, built in %d ms%n",
                    node.catalog.get().size(), destinations, spec.destinations(), (System.nanoTime() - t0) / 1_000_000);
        } else {
            node = fed(spec, destinations);
            KafkaFeed kf = new KafkaFeed(kafka, node.feed, destinations);
            kf.bootstrap(java.time.Duration.ofSeconds(Integer.getInteger("zcbe.kafka.wait", 60)));
            kf.start();
            node.ready = true;
            System.out.printf("catalog: %d hotels (destinations %s) from %s, ready in %d ms%n",
                    node.catalog.get().size(), destinations, kafka, (System.nanoTime() - t0) / 1_000_000);
        }
        int warmUp = Integer.getInteger("zcbe.warmup", 0);
        if (warmUp > 0) {
            long t1 = System.nanoTime();
            long searches = node.warmUp(warmUp * 1_000_000_000L);
            System.out.printf("warm-up: %d searches in %d ms%n", searches, (System.nanoTime() - t1) / 1_000_000);
        }
        HttpServer server = node.start(port, threads);
        System.out.printf("search node listening on http://localhost:%d (%d worker threads)%n",
                server.getAddress().getPort(), threads);
    }

    /**
     * Runs realistic searches over every destination for about {@code nanos} before the node listens
     * ({@code zcbe.warmup}, seconds), so the JIT has compiled the search before the first user arrives.
     *
     * @return searches run
     */
    long warmUp(long nanos) {
        Catalog cat = catalog.get();
        SearchResult out = new SearchResult(Math.max(1, cat.maxHotelsPerDestination()));
        int[] nights = {3, 7, 14};
        io.mateu.zcbe.datagen.Occupancy[] occupancies = io.mateu.zcbe.datagen.Occupancy.values();
        java.util.List<SearchRequest[]> batches = new java.util.ArrayList<>();
        for (int d = 0; d < spec.destinations(); d++) {
            if (cat.hotelsIn(d) == 0) {
                continue;
            }
            for (int n : nights) {
                for (io.mateu.zcbe.datagen.Occupancy o : occupancies) {
                    batches.add(io.mateu.zcbe.datagen.RequestMix.generate(spec, d, n, o, 64));
                }
            }
        }
        long searches = 0;
        long end = System.nanoTime() + nanos;
        while (!batches.isEmpty() && System.nanoTime() < end) {
            for (SearchRequest[] batch : batches) {
                for (SearchRequest r : batch) {
                    engine.search(r, out);
                    searches++;
                }
                if (System.nanoTime() >= end) {
                    break;
                }
            }
        }
        return searches;
    }

    /**
     * Admission control: a fixed pool behind a BOUNDED queue. When the queue is full the server's
     * dispatcher thread runs the exchange itself ({@code CallerRunsPolicy}) and the handler answers
     * 503 at once, without searching: past saturation the node sheds load instead of queueing
     * without limit until the heap runs out.
     */
    HttpServer start(int port, int threads) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 1024);
        int queue = Integer.getInteger("zcbe.queue", 128);
        ThreadPoolExecutor pool = new ThreadPoolExecutor(threads, threads, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queue), new ThreadPoolExecutor.CallerRunsPolicy());
        server.setExecutor(pool);
        server.createContext("/v2/hotel/available", ex -> handle(ex, Route.AVAILABLE));
        server.createContext("/v2/hotel/valuation", ex -> handle(ex, Route.VALUATION));
        server.createContext("/v2/destinations", ex -> handle(ex, Route.DESTINATIONS));
        server.createContext("/v2/admin/status", ex -> handle(ex, Route.STATUS));
        server.createContext("/v2/admin/cpu", ex -> handle(ex, Route.CPU));
        server.createContext("/v2/admin/hotel", ex -> handle(ex, Route.HOTEL));
        server.createContext("/health", this::health);
        server.start();
        return server;
    }

    enum Route { AVAILABLE, VALUATION, DESTINATIONS, STATUS, HOTEL, CPU }

    private static final byte[] RATE_LIMITED = "{\"error\":\"too many requests, retry later\"}".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    private static final byte[] OVERLOADED = "{\"error\":\"overloaded, retry later\"}".getBytes(java.nio.charset.StandardCharsets.US_ASCII);

    private void handle(HttpExchange ex, Route route) throws IOException {
        if (Thread.currentThread().getName().startsWith("HTTP-Dispatcher")) {
            // rejected by the bounded queue: shed load, cheaply, on the dispatcher thread
            cors(ex);
            ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            ex.getResponseHeaders().set("Retry-After", "1");
            ex.sendResponseHeaders(503, OVERLOADED.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(OVERLOADED);
            }
            return;
        }
        if (!rateLimiter.allow(ex)) {
            cors(ex);
            ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            ex.getResponseHeaders().set("Retry-After", "1");
            ex.sendResponseHeaders(429, RATE_LIMITED.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(RATE_LIMITED);
            }
            return;
        }
        Worker w = workers.get();
        int status = 200;
        try {
            if ("OPTIONS".equals(ex.getRequestMethod())) {
                cors(ex);
                ex.sendResponseHeaders(204, -1);
                ex.close();
                return;
            }
            if (!"GET".equals(ex.getRequestMethod())) {
                throw new ApiException(405, "only GET");
            }
            w.query.parse(ex.getRequestURI().getRawQuery());
            switch (route) {
                case AVAILABLE:
                    available(w);
                    break;
                case VALUATION:
                    valuation(w);
                    break;
                case DESTINATIONS:
                    destinations(w);
                    break;
                case STATUS:
                    status(w);
                    break;
                case HOTEL:
                    hotel(w);
                    break;
                case CPU:
                    cpu(w);
                    break;
            }
        } catch (ApiException e) {
            status = e.status;
            w.json.reset().beginObject().name(F_ERROR).asciiValue(e.getMessage()).endObject();
        } catch (RuntimeException e) {
            status = 400;
            w.json.reset().beginObject().name(F_ERROR).asciiValue("bad request").endObject();
        }
        cors(ex);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, w.json.length());
        try (OutputStream out = ex.getResponseBody()) {
            out.write(w.json.buffer(), 0, w.json.length());
        }
    }

    private static final byte[] HEALTH_OK = "{\"status\":\"ok\",\"engine\":\"java\"}".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    private static final byte[] HEALTH_STARTING = "{\"status\":\"starting\",\"engine\":\"java\"}".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    private static final byte[] NOT_FOUND = "{\"error\":\"not found\"}".getBytes(java.nio.charset.StandardCharsets.US_ASCII);

    /**
     * {@code GET /health}: a constant answer, no search and no rate limit, so an RTT measured on it is
     * the network plus the HTTP stack. Under overload it may run on the dispatcher thread
     * ({@code CallerRunsPolicy}); it is cheaper than the 503 it would otherwise get.
     */
    private void health(HttpExchange ex) throws IOException {
        int status;
        byte[] body;
        if (!"/health".equals(ex.getRequestURI().getRawPath())) {
            status = 404;
            body = NOT_FOUND;
        } else {
            status = ready ? 200 : 503;
            body = ready ? HEALTH_OK : HEALTH_STARTING;
        }
        cors(ex);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(status, body.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(body);
        }
    }

    private static void cors(HttpExchange ex) {
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        ex.getResponseHeaders().set("Access-Control-Allow-Headers", "Authorization, Content-Type");
    }

    // ------------------------------------------------------------------ endpoints

    private void available(Worker w) {
        SearchRequest req = w.request;
        Query q = w.query;
        int destination = q.intParam("destination");
        if (!destinations.contains(destination)) {
            throw new ApiException(421, "destination not served by this node");
        }
        int checkIn = q.dateParam("checkin");
        int checkOut = q.dateParam("checkout");
        int bookingDay = q.has("bookingDate") ? q.dateParam("bookingDate") : (int) LocalDate.now().toEpochDay();
        int nights = checkOut - checkIn;
        if (nights < 1 || nights > Limits.MAX_NIGHTS) {
            throw new ApiException(400, "checkout must be 1.." + Limits.MAX_NIGHTS + " nights after checkin");
        }
        occupancy(q, req.set(destination, checkIn, nights, bookingDay, q.occupancyAdults()));
        roomsAndConditions(q, req);

        w.ensureCapacity(catalog.get().hotelsIn(destination));
        long t0 = System.nanoTime();
        int found = engine.search(req, w.result);
        long computeNanos = System.nanoTime() - t0;
        int repeat = q.has("repeat") ? Math.max(1, Math.min(maxRepeat, q.intParam("repeat"))) : 1;
        long warmNanos = 0;
        if (repeat > 1) {
            // same request again, back to back: the data and code it touches are now in the CPU caches
            long[] t = w.repeatNanos(repeat - 1);
            for (int k = 0; k < repeat - 1; k++) {
                long s = System.nanoTime();
                engine.search(req, w.result);
                t[k] = System.nanoTime() - s;
            }
            Arrays.sort(t, 0, repeat - 1);
            warmNanos = t[(repeat - 2) / 2];
        }

        SearchResult r = w.result;
        Catalog cat = catalog.get();
        StaticInfo info = this.info;
        // a page of the cheapest hotels: every hotel is evaluated, only `limit` are written
        int limit = q.has("limit") ? Math.max(1, Math.min(maxLimit, q.intParam("limit"))) : Math.min(50, maxLimit);
        int offset = q.has("offset") ? Math.max(0, q.intParam("offset")) : 0;
        long[] order = w.order;
        long min = Long.MAX_VALUE;
        long max = Long.MIN_VALUE;
        for (int i = 0; i < found; i++) {
            long total = r.totalCents(i);
            min = Math.min(min, total);
            max = Math.max(max, total);
            order[i] = (Math.max(0, total) << 20) | i;  // sort by total, then by position (totals are never negative)
        }
        Arrays.sort(order, 0, found);
        int to = (int) Math.min(found, (long) offset + limit);   // no int overflow with a huge offset
        JsonWriter j = w.json.reset().beginObject().name(F_HOTELS).beginArray();
        for (int k = offset; k < to; k++) {
            int i = (int) (order[k] & 0xFFFFF);
            int hi = r.hotelIndex(i);
            HotelSnapshot h = cat.hotel(hi);
            long total = r.totalCents(i);
            j.beginObject()
                    .name(F_HOTEL_ID).value(r.hotelId(i))
                    .name(F_HOTEL_NAME).rawValue(info.hotelName(hi))
                    .name(F_STARS).value(info.stars(hi))
                    .name(F_BEST_DEAL).beginObject();
            boolean mixed = r.mixedRooms(i) > 0;
            if (!mixed) {                               // a mixed booking is not re-valuated by rate id (yet)
                j.name(F_RATE_ID);
                rateId(j, w, r.hotelId(i), r.plan(i), r.pricedRoom(i), r.pricedBoard(i), req);
            }
            j.name(F_PLAN_ID).value(r.plan(i))
                    .name(F_PLAN_NAME).rawValue(info.planName(hi, r.plan(i)))
                    .name(F_ROOM_ID).rawValue(info.roomCode[r.room(i) % info.roomCode.length])
                    .name(F_ROOM_NAME).rawValue(info.roomName[r.room(i) % info.roomName.length])
                    .name(F_BOARD_ID).rawValue(info.boardCode[r.board(i)])
                    .name(F_BOARD_NAME).rawValue(info.boardName[r.board(i)]);
            if (r.pricedRoom(i) != r.room(i) || r.pricedBoard(i) != r.board(i)) {   // an upgrade offer
                j.name(F_PRICED_ROOM_ID).rawValue(info.roomCode[r.pricedRoom(i) % info.roomCode.length])
                        .name(F_PRICED_BOARD_ID).rawValue(info.boardCode[r.pricedBoard(i)]);
            }
            if (mixed) {
                j.name(F_ROOMS).beginArray();
                for (int m = 0; m < r.mixedRooms(i); m++) {
                    j.beginObject()
                            .name(F_ROOM_ID).rawValue(info.roomCode[r.room(i, m) % info.roomCode.length])
                            .name(F_ROOM_NAME).rawValue(info.roomName[r.room(i, m) % info.roomName.length])
                            .name(F_BOARD_ID).rawValue(info.boardCode[r.board(i, m)])
                            .name(F_PRICED_ROOM_ID).rawValue(info.roomCode[r.pricedRoom(i, m) % info.roomCode.length])
                            .endObject();
                }
                j.endArray();
            }
            money(j, F_NET, r.netCents(i));
            money(j, F_SELLING, r.sellingCents(i));
            money(j, F_TAX, r.taxCents(i));
            money(j, F_TOTAL, total);
            j.name(F_REFUNDABLE).value(r.refundable(i))
                    .name(F_ON_REQUEST).value(r.onRequest(i));
            offers(j, h, r.offers(i));
            j.endObject().endObject();
        }
        j.endArray();
        if (found > 0) {
            money(j, F_MIN_PRICE, min);
            money(j, F_MAX_PRICE, max);
        }
        j.name(F_META).beginObject()
                .name(F_HOTELS_EVALUATED).value(cat.hotelsIn(destination))
                .name(F_HOTELS_AVAILABLE).value(found)
                .name(F_OFFSET).value(offset)
                .name(F_RETURNED).value(Math.max(0, to - offset))
                .name(F_COMPUTE_NANOS).value(computeNanos);
        if (repeat > 1) {
            j.name(F_REPEAT).value(repeat).name(F_WARM_COMPUTE_NANOS).value(warmNanos);
        }
        j.endObject().endObject();
    }

    private void valuation(Worker w) {
        // rateId = h<hotelId>.p<plan>.r<room>.b<board>.<checkin>.<nights>.<booking>.<rooms>.<channel>.<market>.<adults>[.<age>]*
        // h carries the hotel id, not this node's catalog index: the write side prebooks with the same rateId
        String id = w.query.get("rateId");
        if (id == null) {
            throw new ApiException(400, "rateId required");
        }
        String[] p = RateConditions.base(id).split("\\.");
        if (p.length < 11 || p[0].charAt(0) != 'h' || p[1].charAt(0) != 'p' || p[2].charAt(0) != 'r' || p[3].charAt(0) != 'b') {
            throw new ApiException(400, "malformed rateId");
        }
        int plan = Integer.parseInt(p[1].substring(1));
        int room = Integer.parseInt(p[2].substring(1));
        int board = Integer.parseInt(p[3].substring(1));
        StaticInfo info = this.info;
        Catalog cat = catalog.get();
        int hotelIndex = cat.indexOf(Integer.parseInt(p[0].substring(1)));
        if (hotelIndex < 0 || hotelIndex >= cat.size()) {
            throw new ApiException(404, "unknown hotel");
        }
        SearchRequest req = w.request.set(cat.hotel(hotelIndex).destinationId(), Integer.parseInt(p[4]),
                Integer.parseInt(p[5]), Integer.parseInt(p[6]), Integer.parseInt(p[10]));
        req.rooms(Integer.parseInt(p[7])).channel(Integer.parseInt(p[8]), Integer.parseInt(p[9]));
        for (int k = 11; k < p.length; k++) {
            req.addChild(Integer.parseInt(p[k]));
        }
        RateConditions.apply(id, req);
        ValuationGrid g = w.grid;
        if (!Valuator.valuate(cat, hotelIndex, plan, room, board, req, g)) {
            throw new ApiException(409, "option no longer available");
        }
        HotelSnapshot h = cat.hotel(hotelIndex);
        JsonWriter j = w.json.reset().beginObject()
                .name(F_RATE_ID).asciiValue(id)
                .name(F_HOTEL_ID).value(h.hotelId())
                .name(F_HOTEL_NAME).rawValue(info.hotelName(hotelIndex))
                .name(F_PLAN_ID).value(plan)
                .name(F_PLAN_NAME).rawValue(info.planName(hotelIndex, plan))
                .name(F_ROOM_ID).rawValue(info.roomCode[g.room() % info.roomCode.length])
                .name(F_ROOM_NAME).rawValue(info.roomName[g.room() % info.roomName.length])
                .name(F_BOARD_ID).rawValue(info.boardCode[g.board()])
                .name(F_BOARD_NAME).rawValue(info.boardName[g.board()])
                .name(F_ROOMS).value(g.rooms())
                .name(F_EXTRA_ADULTS).value(g.extraAdultCount())
                .name(F_REFUNDABLE).value(g.refundable())
                .name(F_ON_REQUEST).value(g.onRequest());
        offers(j, h, g.offers());
        j.name(F_NIGHTS).beginArray();
        for (int n = 0; n < g.nights(); n++) {
            j.beginObject().name(F_DATE).dateValue(g.day(n));
            money(j, F_BASE, ValuationGrid.cents(g.baseUnits(n)));
            money(j, F_EXTRA_ADULTS_AMOUNT, ValuationGrid.cents(g.extraAdultsUnits(n)));
            money(j, F_CHILDREN, ValuationGrid.cents(g.childrenUnits(n)));
            money(j, F_OFFER, ValuationGrid.cents(g.offerUnits(n)));
            money(j, F_PACKAGES, ValuationGrid.cents(g.packagesUnits(n)));
            money(j, F_NIGHT_TOTAL, ValuationGrid.cents(g.nightUnits(n)));
            j.endObject();
        }
        j.endArray();
        money(j, F_STAY_OFFER, ValuationGrid.cents(g.stayOfferUnits()));
        money(j, F_STAY_PACKAGES, ValuationGrid.cents(g.stayPackagesUnits()));
        money(j, F_NET, g.netCents());
        money(j, F_MARKUP, g.markupCents());
        money(j, F_SELLING, g.sellingCents());
        money(j, F_TAX, g.taxCents());
        money(j, F_TOTAL, g.totalCents());
        j.name(F_CANCELLATION).beginArray();
        for (int t = 0; t < h.cancellationTiers(plan); t++) {
            HotelSnapshotBuilder.CancellationTier tier = h.cancellationTier(plan, t);
            j.beginObject()
                    .name(F_DEADLINE_FROM).asciiValue(tier.from().name())
                    .name(F_DAYS).value(tier.days())
                    .name(F_BASIS).asciiValue(tier.basis().name())
                    .name(F_VALUE).value(tier.value())
                    .endObject();
        }
        j.endArray().endObject();
    }

    private void destinations(Worker w) {
        Catalog cat = catalog.get();
        StaticInfo info = this.info;
        JsonWriter j = w.json.reset().beginObject().name(F_DESTINATIONS).beginArray();
        for (int d = 0; d < info.destinationName.length; d++) {
            if (!destinations.contains(d)) {
                continue;
            }
            j.beginObject()
                    .name(F_ID).value(d)
                    .name(F_NAME).rawValue(info.destinationName[d])
                    .name(F_HOTELS_COUNT).value(cat.hotelsIn(d))
                    .endObject();
        }
        j.endArray()
                .name(F_FIRST_DATE).dateValue(spec.firstDay())
                .name(F_LAST_DATE).dateValue(spec.firstDay() + spec.days() - 1)
                .endObject();
    }

    /** Readiness, catalog size and, when fed by events, feed counters and visibility latency (µs). */
    /**
     * CPU time used by this process so far (every thread: search, HTTP, GC, JIT), for the load
     * generator's requests per CPU-second (load/README.md). Cheap: no search, no catalog.
     */
    private void cpu(Worker w) {
        w.json.reset().beginObject()
                .name(F_CPU_NANOS).value(CpuInfo.processCpuNanos())
                .name(F_CPUS).value(Runtime.getRuntime().availableProcessors())
                .name(F_CPU_MODEL).asciiValue(CpuInfo.MODEL)
                .name(F_ENGINE).asciiValue("java " + Runtime.version().feature())
                .endObject();
    }

    private void status(Worker w) {
        Catalog cat = catalog.get();
        JsonWriter j = w.json.reset().beginObject()
                .name(F_READY).value(ready)
                .name(F_HOTELS_COUNT).value(cat.size())
                .name(F_DESTINATIONS).asciiValue(destinations.toString());
        CatalogFeed f = feed;
        if (f != null) {
            long[] v = f.visibility.stats();
            j.name(F_FEED).beginObject()
                    .name(F_SNAPSHOTS).value(f.snapshotsApplied)
                    .name(F_INVENTORIES).value(f.inventoriesApplied)
                    .name(F_STALE).value(f.stale)
                    .name(F_REJECTED).value(f.rejected)
                    .name(F_FILTERED).value(f.filtered)
                    .name(F_TOMBSTONES).value(f.tombstones)
                    .name(F_REMOVED).value(f.removedCount)
                    .endObject()
                    .name(F_VISIBILITY).beginObject()
                    .name(F_COUNT).value(v[0])
                    .name(F_LAST_US).value(v[1])
                    .name(F_P50_US).value(v[2])
                    .name(F_P99_US).value(v[3])
                    .name(F_MAX_US).value(v[4])
                    .endObject();
        }
        j.endObject();
    }

    /** Version of a hotel this node is serving (-1 if unknown). */
    private void hotel(Worker w) {
        int id = w.query.intParam("hotelId");
        Catalog cat = catalog.get();
        int i = cat.indexOf(id);
        w.json.reset().beginObject()
                .name(F_HOTEL_ID).value(id)
                .name(F_VERSION).value(i < 0 ? -1 : cat.version(i))
                .endObject();
    }

    // ------------------------------------------------------------------ helpers

    private static void occupancy(Query q, SearchRequest req) {
        int children = q.occupancyChildren();
        for (int c = 0; c < children; c++) {
            req.addChild(q.occupancyChildAge(c));
        }
    }

    /**
     * Rooms (identical: {@code rooms=n}; different: {@code extraRooms=2-5;1}, the rooms after the first,
     * each {@code adults[-childAge]*}), channel and market, and the model v3 conditions: buyer
     * ({@code client}, {@code clientGroup}, {@code agentType}, {@code saleScope}), {@code promo},
     * {@code loyalty}, {@code extras=code:qty,...}.
     */
    private static void roomsAndConditions(Query q, SearchRequest req) {
        String extraRooms = q.get("extraRooms");
        if (extraRooms == null || extraRooms.isEmpty()) {
            req.rooms(q.has("rooms") ? q.intParam("rooms") : 1);
        } else {
            for (String room : extraRooms.split(";")) {
                String[] a = room.trim().split("-");
                int[] ages = new int[a.length - 1];
                for (int c = 1; c < a.length; c++) {
                    ages[c - 1] = Integer.parseInt(a[c].trim());
                }
                req.room(Integer.parseInt(a[0].trim()), ages);
            }
            if (q.has("rooms") && q.intParam("rooms") != req.roomCount()) {
                throw new ApiException(400, "rooms must count every room: the first one and extraRooms");
            }
        }
        req.channel(q.has("channel") ? q.intParam("channel") : 0, q.has("market") ? q.intParam("market") : 0);
        req.buyer(q.has("client") ? q.intParam("client") : 0, q.has("clientGroup") ? q.intParam("clientGroup") : 0,
                q.has("agentType") ? q.intParam("agentType") : 0, q.has("saleScope") ? q.intParam("saleScope") : 0);
        if (q.has("promo")) {
            req.promo(q.intParam("promo"));
        }
        if (q.has("loyalty")) {
            req.loyalty(q.intParam("loyalty"));
        }
        String extras = q.get("extras");
        if (extras != null && !extras.isEmpty()) {
            for (String e : extras.split(",")) {
                int colon = e.indexOf(':');
                req.extra(Integer.parseInt((colon < 0 ? e : e.substring(0, colon)).trim()),
                        colon < 0 ? 1 : Integer.parseInt(e.substring(colon + 1).trim()));
            }
        }
    }

    private static void rateId(JsonWriter j, Worker w, int hotelId, int plan, int room, int board, SearchRequest req) {
        StringBuilder sb = w.text;
        sb.setLength(0);
        sb.append('h').append(hotelId).append(".p").append(plan).append(".r").append(room).append(".b").append(board)
                .append('.').append(req.checkIn()).append('.').append(req.nights())
                .append('.').append(req.bookingDay()).append('.').append(req.rooms())
                .append('.').append(req.channel()).append('.').append(req.market())
                .append('.').append(req.adults());
        for (int c = 0; c < req.childCount(); c++) {
            sb.append('.').append(req.childAge(c));
        }
        RateConditions.append(sb, req);
        j.asciiValue(sb);
    }

    private static void money(JsonWriter j, byte[] field, long cents) {
        j.name(field).beginObject()
                .name(F_CENTS).value(cents)
                .name(F_AMOUNT).centsAsDecimal(cents)
                .name(F_CURRENCY).rawValue(EUR)
                .endObject();
    }

    private static void offers(JsonWriter j, HotelSnapshot h, long mask) {
        j.name(F_OFFERS).beginArray();
        for (long m = mask; m != 0; m &= m - 1) {
            int o = Long.numberOfTrailingZeros(m);
            j.beginObject()
                    .name(F_TYPE).asciiValue(h.offerType(o).name())
                    .name(F_EFFECT).asciiValue(h.offerEffect(o).name())
                    .name(F_VALUE).value(h.offerValue(o))
                    .endObject();
        }
        j.endArray();
    }

    /** Destination sizes: {@code 10,100,1000}; a {@code *k} suffix repeats the list k times ({@code 25,100,400*24}). */
    static int[] parseSizes(String csv) {
        int star = csv.indexOf('*');
        if (star >= 0) {
            int[] one = parseSizes(csv.substring(0, star));
            int times = Integer.parseInt(csv.substring(star + 1).trim());
            int[] r = new int[one.length * times];
            for (int k = 0; k < times; k++) {
                System.arraycopy(one, 0, r, k * one.length, one.length);
            }
            return r;
        }
        String[] p = csv.split(",");
        int[] r = new int[p.length];
        for (int i = 0; i < p.length; i++) {
            r[i] = Integer.parseInt(p[i].trim());
        }
        return r;
    }

    /** Per-thread reusable state: request, result, grid, JSON buffer, query parser. */
    static final class Worker {
        final SearchRequest request = new SearchRequest();
        final ValuationGrid grid = new ValuationGrid();
        final JsonWriter json = new JsonWriter();
        final Query query = new Query();
        final StringBuilder text = new StringBuilder(64);
        SearchResult result;
        long[] order;
        private long[] repeatNanos = new long[0];

        long[] repeatNanos(int n) {
            if (repeatNanos.length < n) {
                repeatNanos = new long[n];
            }
            return repeatNanos;
        }

        Worker(int capacity) {
            result = new SearchResult(capacity);
            order = new long[capacity];
        }

        /** A fed catalog can grow: make room (with slack) for a destination of {@code hotels}. */
        void ensureCapacity(int hotels) {
            if (order.length < hotels) {
                int capacity = Math.max(hotels + 64, order.length * 2);
                result = new SearchResult(capacity);
                order = new long[capacity];
            }
        }
    }

    static final class ApiException extends RuntimeException {
        final int status;

        ApiException(int status, String message) {
            super(message, null, false, false);
            this.status = status;
        }
    }

    private static final byte[] EUR = JsonWriter.string("EUR");
    private static final byte[] F_ERROR = JsonWriter.field("error");
    private static final byte[] F_HOTELS = JsonWriter.field("hotels");
    private static final byte[] F_HOTEL_ID = JsonWriter.field("hotelId");
    private static final byte[] F_HOTEL_NAME = JsonWriter.field("hotelName");
    private static final byte[] F_STARS = JsonWriter.field("stars");
    private static final byte[] F_BEST_DEAL = JsonWriter.field("bestDeal");
    private static final byte[] F_RATE_ID = JsonWriter.field("rateId");
    private static final byte[] F_ROOM_ID = JsonWriter.field("roomId");
    private static final byte[] F_ROOM_NAME = JsonWriter.field("roomName");
    private static final byte[] F_BOARD_ID = JsonWriter.field("boardId");
    private static final byte[] F_BOARD_NAME = JsonWriter.field("boardName");
    private static final byte[] F_TOTAL = JsonWriter.field("total");
    private static final byte[] F_MIN_PRICE = JsonWriter.field("minPrice");
    private static final byte[] F_MAX_PRICE = JsonWriter.field("maxPrice");
    private static final byte[] F_META = JsonWriter.field("meta");
    private static final byte[] F_HOTELS_EVALUATED = JsonWriter.field("hotelsEvaluated");
    private static final byte[] F_HOTELS_AVAILABLE = JsonWriter.field("hotelsAvailable");
    private static final byte[] F_COMPUTE_NANOS = JsonWriter.field("computeNanos");
    private static final byte[] F_REPEAT = JsonWriter.field("repeat");
    private static final byte[] F_WARM_COMPUTE_NANOS = JsonWriter.field("warmComputeNanos");
    private static final byte[] F_CENTS = JsonWriter.field("cents");
    private static final byte[] F_AMOUNT = JsonWriter.field("amount");
    private static final byte[] F_CURRENCY = JsonWriter.field("currency");
    private static final byte[] F_OFFER = JsonWriter.field("offer");
    private static final byte[] F_TYPE = JsonWriter.field("type");
    private static final byte[] F_EXTRA_ADULTS = JsonWriter.field("extraAdults");
    private static final byte[] F_NIGHTS = JsonWriter.field("nights");
    private static final byte[] F_DATE = JsonWriter.field("date");
    private static final byte[] F_BASE = JsonWriter.field("base");
    private static final byte[] F_EXTRA_ADULTS_AMOUNT = JsonWriter.field("extraAdultsAmount");
    private static final byte[] F_CHILDREN = JsonWriter.field("children");
    private static final byte[] F_NIGHT_TOTAL = JsonWriter.field("nightTotal");
    private static final byte[] F_DESTINATIONS = JsonWriter.field("destinations");
    private static final byte[] F_ID = JsonWriter.field("id");
    private static final byte[] F_NAME = JsonWriter.field("name");
    private static final byte[] F_HOTELS_COUNT = JsonWriter.field("hotels");
    private static final byte[] F_FIRST_DATE = JsonWriter.field("firstDate");
    private static final byte[] F_LAST_DATE = JsonWriter.field("lastDate");
    private static final byte[] F_OFFSET = JsonWriter.field("offset");
    private static final byte[] F_RETURNED = JsonWriter.field("returned");
    private static final byte[] F_PLAN_ID = JsonWriter.field("planId");
    private static final byte[] F_PLAN_NAME = JsonWriter.field("planName");
    private static final byte[] F_NET = JsonWriter.field("net");
    private static final byte[] F_SELLING = JsonWriter.field("selling");
    private static final byte[] F_TAX = JsonWriter.field("tax");
    private static final byte[] F_MARKUP = JsonWriter.field("markup");
    private static final byte[] F_REFUNDABLE = JsonWriter.field("refundable");
    private static final byte[] F_ON_REQUEST = JsonWriter.field("onRequest");
    private static final byte[] F_PRICED_ROOM_ID = JsonWriter.field("pricedRoomId");
    private static final byte[] F_PRICED_BOARD_ID = JsonWriter.field("pricedBoardId");
    private static final byte[] F_OFFERS = JsonWriter.field("offers");
    private static final byte[] F_EFFECT = JsonWriter.field("effect");
    private static final byte[] F_VALUE = JsonWriter.field("value");
    private static final byte[] F_ROOMS = JsonWriter.field("rooms");
    private static final byte[] F_PACKAGES = JsonWriter.field("packages");
    private static final byte[] F_STAY_OFFER = JsonWriter.field("stayOffer");
    private static final byte[] F_STAY_PACKAGES = JsonWriter.field("stayPackages");
    private static final byte[] F_CANCELLATION = JsonWriter.field("cancellation");
    private static final byte[] F_DEADLINE_FROM = JsonWriter.field("deadlineFrom");
    private static final byte[] F_DAYS = JsonWriter.field("days");
    private static final byte[] F_BASIS = JsonWriter.field("basis");
    private static final byte[] F_READY = JsonWriter.field("ready");
    private static final byte[] F_CPU_NANOS = JsonWriter.field("cpuNanos");
    private static final byte[] F_CPUS = JsonWriter.field("cpus");
    private static final byte[] F_CPU_MODEL = JsonWriter.field("cpuModel");
    private static final byte[] F_ENGINE = JsonWriter.field("engine");
    private static final byte[] F_FEED = JsonWriter.field("feed");
    private static final byte[] F_SNAPSHOTS = JsonWriter.field("snapshots");
    private static final byte[] F_INVENTORIES = JsonWriter.field("inventories");
    private static final byte[] F_STALE = JsonWriter.field("stale");
    private static final byte[] F_REJECTED = JsonWriter.field("rejected");
    private static final byte[] F_FILTERED = JsonWriter.field("filtered");
    private static final byte[] F_TOMBSTONES = JsonWriter.field("tombstones");
    private static final byte[] F_REMOVED = JsonWriter.field("removed");
    private static final byte[] F_VISIBILITY = JsonWriter.field("visibilityMicros");
    private static final byte[] F_COUNT = JsonWriter.field("count");
    private static final byte[] F_LAST_US = JsonWriter.field("last");
    private static final byte[] F_P50_US = JsonWriter.field("p50");
    private static final byte[] F_P99_US = JsonWriter.field("p99");
    private static final byte[] F_MAX_US = JsonWriter.field("max");
    private static final byte[] F_VERSION = JsonWriter.field("version");
}
