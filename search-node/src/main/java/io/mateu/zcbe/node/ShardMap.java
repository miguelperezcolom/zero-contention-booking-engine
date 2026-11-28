package io.mateu.zcbe.node;

import io.mateu.zcbe.datagen.DatasetSpec;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Which shard group serves each destination, and which destination each hotel belongs to. Plain
 * text, one directive per line, {@code #} starts a comment:
 * <pre>
 *   # group &lt;name&gt; &lt;destinations&gt; &lt;replica base URL&gt; [&lt;replica base URL&gt; ...]
 *   group a 0-17   http://shard-a-0:8080 http://shard-a-1:8080
 *   group b 18-35  http://shard-b-0:8080
 *
 *   # hotel ids of a destination (for valuations: the rateId carries only the hotel id)
 *   hotels 0 0-24
 *   hotels 1 25-124
 *
 *   # or: the hotel ids of the synthetic catalog with these destination sizes (zcbe.hotels)
 *   synthetic 25,100,400,25,100,400
 * </pre>
 * {@code <destinations>} uses the {@link DestinationFilter} syntax; a destination must belong to
 * exactly one group. Replicas of a group hold the same destinations and are used round-robin.
 * Hotels without a {@code hotels}/{@code synthetic} entry are still valuated: the router asks
 * every group until one does not answer 404.
 *
 * <p>Immutable after parsing; lookups are array reads and a binary search (no allocation).
 */
final class ShardMap {

    static final class Group {
        final String name;
        final DestinationFilter destinations;
        final URI[] replicas;
        private final AtomicInteger next = new AtomicInteger();

        Group(String name, DestinationFilter destinations, URI[] replicas) {
            this.name = name;
            this.destinations = destinations;
            this.replicas = replicas;
        }

        /** Replica for the next request (round-robin); {@code attempt} &gt; 0 picks the following ones. */
        URI replica(int attempt) {
            return replicas[Math.floorMod(next.getAndIncrement() + attempt, replicas.length)];
        }
    }

    final Group[] groups;
    private final Group[] byDestination;      // destination id -> group (null = unknown)
    private final int[] hotelFrom;            // sorted, disjoint ranges of hotel ids
    private final int[] hotelTo;              // inclusive
    private final int[] hotelDestination;

    private ShardMap(Group[] groups, Group[] byDestination, int[] from, int[] to, int[] dest) {
        this.groups = groups;
        this.byDestination = byDestination;
        this.hotelFrom = from;
        this.hotelTo = to;
        this.hotelDestination = dest;
    }

    static ShardMap load(Path file) throws IOException {
        return parse(Files.readString(file));
    }

    static ShardMap parse(String text) {
        List<Group> groups = new ArrayList<>();
        List<int[]> ranges = new ArrayList<>();       // {from, to, destination}
        int lineNo = 0;
        for (String raw : text.split("\n")) {
            lineNo++;
            int hash = raw.indexOf('#');
            String line = (hash < 0 ? raw : raw.substring(0, hash)).trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] t = line.split("\\s+");
            try {
                switch (t[0]) {
                    case "group" -> {
                        if (t.length < 4) {
                            throw new IllegalArgumentException("group <name> <destinations> <url>...");
                        }
                        URI[] replicas = new URI[t.length - 3];
                        for (int i = 3; i < t.length; i++) {
                            String u = t[i].endsWith("/") ? t[i].substring(0, t[i].length() - 1) : t[i];
                            replicas[i - 3] = URI.create(u);
                        }
                        groups.add(new Group(t[1], DestinationFilter.parse(t[2]), replicas));
                    }
                    case "hotels" -> {
                        if (t.length != 3) {
                            throw new IllegalArgumentException("hotels <destination> <from>-<to>");
                        }
                        int dash = t[2].indexOf('-');
                        int from = Integer.parseInt(dash < 0 ? t[2] : t[2].substring(0, dash));
                        int to = dash < 0 ? from : Integer.parseInt(t[2].substring(dash + 1));
                        ranges.add(new int[]{from, to, Integer.parseInt(t[1])});
                    }
                    case "synthetic" -> {
                        DatasetSpec spec = DatasetSpec.benchmark(SearchNode.parseSizes(t[1]));
                        for (int d = 0; d < spec.destinations(); d++) {
                            if (spec.hotelsIn(d) > 0) {
                                int first = spec.firstHotelId(d);
                                ranges.add(new int[]{first, first + spec.hotelsIn(d) - 1, d});
                            }
                        }
                    }
                    default -> throw new IllegalArgumentException("unknown directive " + t[0]);
                }
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("shard map line " + lineNo + ": " + e.getMessage(), e);
            }
        }
        if (groups.isEmpty()) {
            throw new IllegalArgumentException("shard map without groups");
        }
        int maxDestination = 0;
        for (Group g : groups) {
            if (g.destinations.all()) {
                throw new IllegalArgumentException("group " + g.name + ": list its destinations explicitly");
            }
            maxDestination = Math.max(maxDestination, g.destinations.maxId());
        }
        Group[] byDestination = new Group[maxDestination + 1];
        for (Group g : groups) {
            for (int d = 0; d <= maxDestination; d++) {
                if (g.destinations.contains(d)) {
                    if (byDestination[d] != null) {
                        throw new IllegalArgumentException("destination " + d + " in groups " + byDestination[d].name + " and " + g.name);
                    }
                    byDestination[d] = g;
                }
            }
        }
        ranges.sort((a, b) -> Integer.compare(a[0], b[0]));
        int[] from = new int[ranges.size()];
        int[] to = new int[ranges.size()];
        int[] dest = new int[ranges.size()];
        for (int i = 0; i < from.length; i++) {
            int[] r = ranges.get(i);
            if (r[1] < r[0] || (i > 0 && r[0] <= to[i - 1])) {
                throw new IllegalArgumentException("hotel ranges overlap or are empty near " + r[0]);
            }
            from[i] = r[0];
            to[i] = r[1];
            dest[i] = r[2];
        }
        return new ShardMap(groups.toArray(new Group[0]), byDestination, from, to, dest);
    }

    /** Group serving a destination, or null. */
    Group groupOf(int destination) {
        return destination >= 0 && destination < byDestination.length ? byDestination[destination] : null;
    }

    /** Destination of a hotel id, or -1 if the map does not know it. */
    int destinationOfHotel(int hotelId) {
        int i = Arrays.binarySearch(hotelFrom, hotelId);
        if (i < 0) {
            i = -i - 2;                       // range starting before the id
        }
        return i >= 0 && hotelId <= hotelTo[i] ? hotelDestination[i] : -1;
    }

    /**
     * The same routing as an nginx configuration (a complete {@code nginx.conf}): one upstream per
     * group (its replicas, round-robin, keep-alive), {@code map $arg_destination} for searches and,
     * when the map has hotel ids, {@code map} hotel id to group for valuations (one line per hotel).
     * {@code /v2/destinations} cannot be merged by nginx: it is proxied to {@code destinationsUpstream}
     * (a {@link Router}).
     */
    String toNginx(int port, String destinationsUpstream) {
        StringBuilder sb = new StringBuilder(64 * 1024);
        sb.append("# written by io.mateu.zcbe.node.Router -Dzcbe.router.nginx from a shard map\n")
                .append("worker_processes auto;\nworker_rlimit_nofile 65536;\nerror_log stderr warn;\npid /tmp/nginx.pid;\n")
                .append("events { worker_connections 8192; }\n")
                .append("http {\n  access_log off;\n  map_hash_max_size 262144;\n  map_hash_bucket_size 64;\n")
                .append("  client_body_temp_path /tmp/nginx-body;\n  proxy_temp_path /tmp/nginx-proxy;\n")
                .append("  proxy_http_version 1.1;\n  proxy_set_header Connection \"\";\n");
        for (Group g : groups) {
            sb.append("  upstream zcbe_").append(g.name).append(" {\n");
            for (URI r : g.replicas) {
                sb.append("    server ").append(r.getHost()).append(':').append(r.getPort() < 0 ? 80 : r.getPort()).append(";\n");
            }
            sb.append("    keepalive 64;\n  }\n");
        }
        sb.append("  upstream zcbe_destinations { server ").append(destinationsUpstream).append("; keepalive 8; }\n");
        sb.append("  map $arg_destination $zcbe_search {\n    default \"\";\n");
        for (int d = 0; d < byDestination.length; d++) {
            if (byDestination[d] != null) {
                sb.append("    ").append(d).append(" zcbe_").append(byDestination[d].name).append(";\n");
            }
        }
        sb.append("  }\n  map $arg_rateId $zcbe_hotel {\n    default \"\";\n    \"~^h(?<id>[0-9]+)\\.\" $id;\n  }\n");
        sb.append("  map $zcbe_hotel $zcbe_valuation {\n    default \"\";\n");
        for (int i = 0; i < hotelFrom.length; i++) {
            Group g = groupOf(hotelDestination[i]);
            if (g != null) {
                for (int h = hotelFrom[i]; h <= hotelTo[i]; h++) {
                    sb.append("    ").append(h).append(" zcbe_").append(g.name).append(";\n");
                }
            }
        }
        sb.append("  }\n  server {\n    listen ").append(port).append(" reuseport backlog=4096;\n")
                .append("    default_type application/json;\n")
                .append("    location = /v2/hotel/available {\n")
                .append("      if ($zcbe_search = \"\") { return 404 '{\"error\":\"unknown destination\"}'; }\n")
                .append("      proxy_pass http://$zcbe_search;\n    }\n")
                .append("    location = /v2/hotel/valuation {\n")
                .append("      if ($zcbe_valuation = \"\") { return 404 '{\"error\":\"unknown hotel\"}'; }\n")
                .append("      proxy_pass http://$zcbe_valuation;\n    }\n")
                .append("    location = /v2/destinations { proxy_pass http://zcbe_destinations; }\n")
                .append("  }\n}\n");
        return sb.toString();
    }
}
