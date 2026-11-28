package io.mateu.zcbe.node;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Visibility latency end to end: a write committed in the backoffice until a search node serves
 * the new version of the hotel.
 *
 * <p>Each round: POST a change to the backoffice (it commits before answering and returns the
 * hotel's new event version), then poll the node's {@code /v2/admin/hotel} until it serves that
 * version. Reports, per round, request start -> visible (includes loading and projecting the hotel
 * and the commit) and response -> visible (commit -> visible, plus at most one poll). At the end it
 * prints the node's own figure: event created in the committing transaction -> catalog swap.
 *
 * <pre>
 *   java -cp search-node.jar io.mateu.zcbe.node.VisibilityBench \
 *       [backoffice=http://localhost:8090] [node=http://localhost:8080] [kind=inventory|snapshot]
 *       [rounds=200] [warmup=20] [pauseMs=100] [hotels=60-159]
 * </pre>
 */
public final class VisibilityBench {

    private static final Pattern VERSION = Pattern.compile("\"version\":(-?\\d+)");

    public static void main(String[] args) throws Exception {
        String backoffice = arg(args, "backoffice", "http://localhost:8090");
        String node = arg(args, "node", "http://localhost:8080");
        String kind = arg(args, "kind", "inventory");
        int rounds = Integer.parseInt(arg(args, "rounds", "200"));
        int warmup = Integer.parseInt(arg(args, "warmup", "20"));
        long pauseMs = Long.parseLong(arg(args, "pauseMs", "100"));
        String[] range = arg(args, "hotels", "60-159").split("-");
        int firstHotel = Integer.parseInt(range[0]);
        int hotels = Integer.parseInt(range[1]) - firstHotel + 1;

        HttpClient client = HttpClient.newHttpClient();
        long[] total = new long[rounds];
        long[] afterCommit = new long[rounds];
        for (int r = -warmup; r < rounds; r++) {
            int hotel = firstHotel + Math.floorMod(r, hotels);
            String path = "inventory".equals(kind)
                    ? "/api/events/hotels/" + hotel + "/allotment?room=DBL&from=2027-03-01&to=2027-03-07&units=" + (1 + Math.floorMod(r, 5))
                    : "/api/events/hotels/" + hotel + "/snapshot";
            long t0 = System.nanoTime();
            String rs = client.send(HttpRequest.newBuilder(URI.create(backoffice + path))
                    .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString()).body();
            long t1 = System.nanoTime();
            long version = version(rs);
            HttpRequest poll = HttpRequest.newBuilder(URI.create(node + "/v2/admin/hotel?hotelId=" + hotel)).build();
            long deadline = t1 + 30_000_000_000L;
            while (version(client.send(poll, HttpResponse.BodyHandlers.ofString()).body()) < version) {
                if (System.nanoTime() > deadline) {
                    throw new IllegalStateException("hotel " + hotel + " v" + version + " not visible after 30 s");
                }
            }
            long t2 = System.nanoTime();
            if (r >= 0) {
                total[r] = t2 - t0;
                afterCommit[r] = t2 - t1;
            }
            Thread.sleep(pauseMs);
        }
        System.out.printf(Locale.ROOT, "%s events, %d rounds (%d warm-up), %d ms apart%n", kind, rounds, warmup, pauseMs);
        print("request start -> visible", total);
        print("commit (response) -> visible", afterCommit);
        System.out.println("node (created in tx -> swap, µs): " + client.send(HttpRequest.newBuilder(
                URI.create(node + "/v2/admin/status")).build(), HttpResponse.BodyHandlers.ofString()).body());
    }

    private static void print(String label, long[] nanos) {
        long[] s = nanos.clone();
        Arrays.sort(s);
        double mean = Arrays.stream(s).average().orElse(0);
        System.out.printf(Locale.ROOT, "  %-30s mean %7.2f  p50 %7.2f  p90 %7.2f  p99 %7.2f  max %7.2f ms%n", label,
                mean / 1e6, s[s.length / 2] / 1e6, s[(int) (s.length * 0.9)] / 1e6,
                s[Math.min(s.length - 1, (int) (s.length * 0.99))] / 1e6, s[s.length - 1] / 1e6);
    }

    private static long version(String json) {
        Matcher m = VERSION.matcher(json);
        if (!m.find()) {
            throw new IllegalStateException("no version in " + json);
        }
        return Long.parseLong(m.group(1));
    }

    private static String arg(String[] args, String name, String dflt) {
        for (String a : args) {
            if (a.startsWith(name + "=")) {
                return a.substring(name.length() + 1);
            }
        }
        return dflt;
    }
}
