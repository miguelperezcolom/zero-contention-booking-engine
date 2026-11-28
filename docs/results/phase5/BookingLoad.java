import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Phase 5 load and visibility measurements over HTTP (single-file program, JDK only):
 *
 * <pre>
 * java docs/results/phase5/BookingLoad.java backoffice=http://localhost:8091 node=http://localhost:8181 \
 *      mode=prebook threads=50 seconds=20
 * java docs/results/phase5/BookingLoad.java ... mode=book threads=20 count=200
 * java docs/results/phase5/BookingLoad.java ... mode=visibility rounds=50
 * </pre>
 *
 * prebook: every thread prebooks random options found on the node (destination 0, random stays in
 * 2027) as fast as it can; 200 = held, 409 = sold out / no longer available. Holds are released right
 * away when release=true (so the inventory does not drain), otherwise they expire.
 * book: prebook + book `count` options from `threads` threads; measures the POST /book answer and the
 * time until the saga reports CONFIRMED (polling GET /v2/hotel/booking every 20 ms).
 * visibility: makes a room the hotel's last unit (allotment 1 on the stay, through the backoffice),
 * waits for the node to offer it, prebooks it and polls the node's search until the hotel's best deal
 * is no longer that room. Reported from the prebook answer (the commit happened before it) and from
 * the prebook request; the latter includes a projection of the hotel, because changing the allotment
 * through the backoffice invalidates the write side's cached snapshot of it (one cache miss per round).
 */
public class BookingLoad {

    static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .executor(Executors.newVirtualThreadPerTaskExecutor()).build();
    static final Pattern RATE = Pattern.compile("\"hotelId\":(\\d+),.*?\"rateId\":\"([^\"]+)\".*?\"total\":\\{\"cents\":(\\d+)");
    static final Pattern FIELD = Pattern.compile("\"(holdId|bookingId|status)\":\"([^\"]+)\"");

    public static void main(String[] args) throws Exception {
        Map<String, String> a = new ConcurrentHashMap<>();
        for (String s : args) {
            String[] kv = s.split("=", 2);
            a.put(kv[0], kv[1]);
        }
        String bo = a.getOrDefault("backoffice", "http://localhost:8091");
        String node = a.getOrDefault("node", "http://localhost:8181");
        switch (a.getOrDefault("mode", "prebook")) {
            case "prebook" -> prebook(bo, node, Integer.parseInt(a.getOrDefault("threads", "50")),
                    Integer.parseInt(a.getOrDefault("seconds", "20")), Boolean.parseBoolean(a.getOrDefault("release", "true")));
            case "book" -> book(bo, node, Integer.parseInt(a.getOrDefault("threads", "20")),
                    Integer.parseInt(a.getOrDefault("count", "200")));
            case "visibility" -> visibility(bo, node, Integer.parseInt(a.getOrDefault("rounds", "50")),
                    Integer.parseInt(a.getOrDefault("destination", "0")));
            case "search" -> search(node, Integer.parseInt(a.getOrDefault("threads", "50")),
                    Integer.parseInt(a.getOrDefault("seconds", "20")));
            default -> throw new IllegalArgumentException("mode");
        }
    }

    // ------------------------------------------------------------------ options

    record Option(long hotelId, String rateId, long total, String query) {
    }

    /** Best deals of destination 0 on random 1..7-night stays in 2027 (2 adults). */
    static List<Option> options(String node, int stays, int destination) throws Exception {
        Random rnd = new Random(42);
        List<Option> out = new ArrayList<>();
        for (int i = 0; i < stays; i++) {
            LocalDate in = LocalDate.of(2027, 1, 1).plusDays(rnd.nextInt(330));
            int n = 1 + rnd.nextInt(7);
            String q = "destination=" + destination + "&checkin=" + in + "&checkout=" + in.plusDays(n) + "&occupancy=2";
            String body = get(node + "/v2/hotel/available?" + q).body();
            for (String hotel : body.split("\\{\"hotelId\":")) {
                Matcher m = RATE.matcher("{\"hotelId\":" + hotel);
                if (m.find()) {
                    out.add(new Option(Long.parseLong(m.group(1)), m.group(2), Long.parseLong(m.group(3)), q));
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ prebook load

    static void prebook(String bo, String node, int threads, int seconds, boolean release) throws Exception {
        List<Option> options = options(node, 200, 0);
        System.out.printf("prebook load: %d options, %d threads, %d s, release=%s%n", options.size(), threads, seconds, release);
        ConcurrentLinkedQueue<Long> ok = new ConcurrentLinkedQueue<>();
        ConcurrentLinkedQueue<Long> refused = new ConcurrentLinkedQueue<>();
        AtomicInteger errors = new AtomicInteger();
        long end = System.nanoTime() + seconds * 1_000_000_000L;
        long warm = System.nanoTime() + 3_000_000_000L;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch done = new CountDownLatch(threads);
        for (int t = 0; t < threads; t++) {
            Random rnd = new Random(t);
            pool.execute(() -> {
                try {
                    while (System.nanoTime() < end) {
                        Option o = options.get(rnd.nextInt(options.size()));
                        long t0 = System.nanoTime();
                        HttpResponse<String> rs = post(bo + "/v2/hotel/prebook", "{\"rateId\":\"" + o.rateId + "\",\"expectedTotalCents\":" + o.total + "}");
                        long dt = System.nanoTime() - t0;
                        boolean measured = t0 > warm;
                        if (rs.statusCode() == 200) {
                            if (measured) ok.add(dt);
                            if (release) {
                                post(bo + "/v2/hotel/release", "{\"holdId\":\"" + field(rs.body(), "holdId") + "\"}");
                            }
                        } else if (rs.statusCode() == 409) {
                            if (measured) refused.add(dt);
                        } else {
                            errors.incrementAndGet();
                        }
                    }
                } catch (Exception e) {
                    errors.incrementAndGet();
                    e.printStackTrace();
                } finally {
                    done.countDown();
                }
            });
        }
        done.await();
        pool.shutdown();
        double window = seconds - 3;
        System.out.printf("held (200): %s%n", stats(ok));
        System.out.printf("refused (409): %s%n", stats(refused));
        System.out.printf("throughput: %.0f prebooks/s held, %.0f/s answered (%s), errors %d%n",
                ok.size() / window, (ok.size() + refused.size()) / window,
                release ? "each held prebook also releases its hold: 2 write transactions" : "no release", errors.get());
    }

    // ------------------------------------------------------------------ search load (the contrast)

    /** Same client, same threads, same stays as the prebook load, against the search node. */
    static void search(String node, int threads, int seconds) throws Exception {
        Random r0 = new Random(42);
        List<String> queries = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            LocalDate in = LocalDate.of(2027, 1, 1).plusDays(r0.nextInt(330));
            queries.add("destination=0&checkin=" + in + "&checkout=" + in.plusDays(1 + r0.nextInt(7)) + "&occupancy=2");
        }
        ConcurrentLinkedQueue<Long> lat = new ConcurrentLinkedQueue<>();
        long end = System.nanoTime() + seconds * 1_000_000_000L;
        long warm = System.nanoTime() + 3_000_000_000L;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch done = new CountDownLatch(threads);
        for (int t = 0; t < threads; t++) {
            Random rnd = new Random(t);
            pool.execute(() -> {
                try {
                    while (System.nanoTime() < end) {
                        long t0 = System.nanoTime();
                        get(node + "/v2/hotel/available?" + queries.get(rnd.nextInt(queries.size())));
                        if (t0 > warm) lat.add(System.nanoTime() - t0);
                    }
                } catch (Exception e) {
                    e.printStackTrace();
                } finally {
                    done.countDown();
                }
            });
        }
        done.await();
        pool.shutdown();
        System.out.printf("search (destination 0, 10 hotels): %s; %.0f searches/s%n", stats(lat), lat.size() / (seconds - 3.0));
    }

    // ------------------------------------------------------------------ book load

    static void book(String bo, String node, int threads, int count) throws Exception {
        List<Option> options = options(node, 300, 0);
        Collections.shuffle(options, new Random(7));
        System.out.printf("book load: %d bookings from %d threads (%d options)%n", count, threads, options.size());
        ConcurrentLinkedQueue<Long> prebookLat = new ConcurrentLinkedQueue<>();
        ConcurrentLinkedQueue<Long> bookLat = new ConcurrentLinkedQueue<>();
        ConcurrentLinkedQueue<Long> sagaLat = new ConcurrentLinkedQueue<>();
        AtomicInteger next = new AtomicInteger();
        AtomicInteger confirmed = new AtomicInteger();
        AtomicInteger other = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch done = new CountDownLatch(threads);
        long start = System.nanoTime();
        for (int t = 0; t < threads; t++) {
            pool.execute(() -> {
                try {
                    int i;
                    while ((i = next.getAndIncrement()) < count) {
                        Option o = options.get(i % options.size());
                        long t0 = System.nanoTime();
                        HttpResponse<String> p = post(bo + "/v2/hotel/prebook", "{\"rateId\":\"" + o.rateId + "\"}");
                        long t1 = System.nanoTime();
                        if (p.statusCode() != 200) {
                            other.incrementAndGet();
                            continue;
                        }
                        prebookLat.add(t1 - t0);
                        HttpResponse<String> b = post(bo + "/v2/hotel/book", "{\"holdId\":\"" + field(p.body(), "holdId")
                                + "\",\"holder\":{\"name\":\"Jane Doe\",\"email\":\"jane@example.com\"}}");
                        long t2 = System.nanoTime();
                        if (b.statusCode() != 202) {
                            other.incrementAndGet();
                            System.out.println("book " + b.statusCode() + " " + b.body());
                            continue;
                        }
                        bookLat.add(t2 - t1);
                        String ref = field(b.body(), "bookingId");
                        String status = "BOOKING";
                        while (!status.equals("CONFIRMED") && !status.equals("FAILED") && System.nanoTime() - t2 < 120_000_000_000L) {
                            Thread.sleep(20);
                            status = field(get(bo + "/v2/hotel/booking?bookingId=" + ref).body(), "status");
                        }
                        if (status.equals("CONFIRMED")) {
                            sagaLat.add(System.nanoTime() - t2);
                            confirmed.incrementAndGet();
                        } else {
                            other.incrementAndGet();
                        }
                    }
                } catch (Exception e) {
                    e.printStackTrace();
                } finally {
                    done.countDown();
                }
            });
        }
        done.await();
        pool.shutdown();
        double wall = (System.nanoTime() - start) / 1e9;
        System.out.printf("prebook: %s%n", stats(prebookLat));
        System.out.printf("book (POST answer, saga started async): %s%n", stats(bookLat));
        System.out.printf("book -> CONFIRMED (EventConductor saga, 3 worker steps): %s%n", stats(sagaLat));
        System.out.printf("confirmed %d, other %d, wall %.1f s, %.1f confirmed bookings/s%n", confirmed.get(), other.get(), wall,
                confirmed.get() / wall);
    }

    // ------------------------------------------------------------------ visibility

    static void visibility(String bo, String node, int rounds, int destination) throws Exception {
        List<Long> fromAnswer = new ArrayList<>();
        List<Long> fromRequest = new ArrayList<>();
        Random rnd = new Random(11);
        for (int r = 0; r < rounds; r++) {
            LocalDate in = LocalDate.of(2027, 2, 1).plusDays(rnd.nextInt(280));
            String q = "destination=" + destination + "&checkin=" + in + "&checkout=" + in.plusDays(2) + "&occupancy=2";
            Option o = first(get(node + "/v2/hotel/available?" + q).body(), q);
            if (o == null) {
                continue;
            }
            String[] p = o.rateId.split("\\.");
            String roomIdx = p[2].substring(1);
            String roomCode = roomCode(get(node + "/v2/hotel/valuation?rateId=" + o.rateId).body());
            // make it the last unit: allotment 1 on the two nights
            String set = post(bo + "/api/events/hotels/" + o.hotelId + "/allotment?room=" + roomCode + "&from=" + in + "&to=" + in.plusDays(1)
                    + "&units=1", "").body();
            Matcher v = Pattern.compile("\"version\":(\\d+)").matcher(set);
            long version = v.find() ? Long.parseLong(v.group(1)) : 0;
            // the node must have applied that inventory event before we look (otherwise we read the old state)
            long until = System.nanoTime() + 10_000_000_000L;
            while (System.nanoTime() < until && nodeVersion(node, o.hotelId) < version) {
                Thread.sleep(1);
            }
            String current = waitFor(node, q, o.hotelId, roomIdx, true);
            if (current == null) {
                continue;
            }
            long t0 = System.nanoTime();
            HttpResponse<String> rs = post(bo + "/v2/hotel/prebook", "{\"rateId\":\"" + current + "\"}");
            long t1 = System.nanoTime();
            if (rs.statusCode() != 200) {
                System.out.println("round " + r + ": prebook " + rs.statusCode() + " " + rs.body());
                continue;
            }
            if (waitFor(node, q, o.hotelId, roomIdx, false) == null) {
                System.out.println("round " + r + ": not gone in 10 s");
                continue;
            }
            long t2 = System.nanoTime();
            if (r >= 3) {   // warm-up
                fromAnswer.add(t2 - t1);
                fromRequest.add(t2 - t0);
            }
            post(bo + "/v2/hotel/release", "{\"holdId\":\"" + field(rs.body(), "holdId") + "\"}");
        }
        System.out.printf("hold commit -> room gone from the node's search (from the prebook answer): %s%n", stats(fromAnswer));
        System.out.printf("                                  (from the prebook request): %s%n", stats(fromRequest));
    }

    static long nodeVersion(String node, long hotelId) throws Exception {
        Matcher m = Pattern.compile("\"version\":(-?\\d+)").matcher(get(node + "/v2/admin/hotel?hotelId=" + hotelId).body());
        return m.find() ? Long.parseLong(m.group(1)) : -1;
    }

    static Option first(String body, String q) {
        Matcher m = RATE.matcher(body);
        return m.find() ? new Option(Long.parseLong(m.group(1)), m.group(2), Long.parseLong(m.group(3)), q) : null;
    }

    static String roomCode(String valuation) {
        Matcher m = Pattern.compile("\"roomId\":\"([^\"]+)\"").matcher(valuation);
        return m.find() ? m.group(1) : null;
    }

    /** Polls the search until the hotel's best deal is (present=true) / is not (false) on room roomIdx; returns its rateId. */
    static String waitFor(String node, String q, long hotelId, String roomIdx, boolean present) throws Exception {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (System.nanoTime() < deadline) {
            String body = get(node + "/v2/hotel/available?" + q).body();
            String rate = null;
            Matcher m = RATE.matcher(body);
            while (m.find()) {
                if (Long.parseLong(m.group(1)) == hotelId) {
                    rate = m.group(2);
                }
            }
            boolean onRoom = rate != null && rate.split("\\.")[2].equals("r" + roomIdx);
            if (onRoom == present) {
                return present ? rate : "gone";
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ helpers

    static String stats(java.util.Collection<Long> nanos) {
        if (nanos.isEmpty()) {
            return "n=0";
        }
        long[] v = nanos.stream().mapToLong(Long::longValue).sorted().toArray();
        return String.format("n=%d p50 %.2f ms, p90 %.2f ms, p99 %.2f ms, max %.2f ms", v.length, v[v.length / 2] / 1e6,
                v[(int) (v.length * 0.9)] / 1e6, v[Math.min(v.length - 1, (int) (v.length * 0.99))] / 1e6, v[v.length - 1] / 1e6);
    }

    static String field(String body, String name) {
        Matcher m = FIELD.matcher(body);
        while (m.find()) {
            if (m.group(1).equals(name)) {
                return m.group(2);
            }
        }
        return "";
    }

    static HttpResponse<String> get(String url) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    static HttpResponse<String> post(String url, String json) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json)).build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
