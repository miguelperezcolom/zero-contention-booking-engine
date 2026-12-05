package io.mateu.zcbe.bench;

import io.mateu.zcbe.core.Catalog;
import io.mateu.zcbe.core.CatalogRef;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.RandomHotels;
import io.mateu.zcbe.core.SearchEngine;
import io.mateu.zcbe.core.SearchRequest;
import io.mateu.zcbe.core.SearchResult;
import io.mateu.zcbe.core.SnapshotCodec;
import io.mateu.zcbe.datagen.DatasetSpec;
import io.mateu.zcbe.datagen.Occupancy;
import io.mateu.zcbe.datagen.RequestMix;
import io.mateu.zcbe.datagen.SyntheticCatalog;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Golden data for the ports of the engine to other languages (ports/README.md): the benchmark
 * catalog as binary snapshots, a reproducible set of requests and the results the Java engine gives.
 * A port is correct when it loads the snapshots, answers every request and matches expected.csv
 * byte for byte.
 *
 * <pre>
 * java -cp engine-bench/target/benchmarks.jar io.mateu.zcbe.bench.GoldenExport ports/golden [sizes, default 10,100,1000]
 * </pre>
 *
 * Files:
 * <ul>
 *   <li>{@code catalog/index.csv}: hotelIndex,hotelId,destinationId,file — catalog order (results follow it);</li>
 *   <li>{@code catalog/hotel-<id>.zcbs}: {@link SnapshotCodec#encode} with hotelVersion 1;</li>
 *   <li>{@code requests.csv}: id,destination,checkIn,nights,bookingDay,adults,childAges(;),rooms,channel,market,
 *       bookingMinute,client,clientGroup,agentType,saleScope,promo,loyalty,extras,extraRooms (extras:
 *       code:quantity separated by ';'; extraRooms: the rooms after the first of a mixed-occupancy
 *       request, adults/childAges separated by ';', the ages by '.'; days are epoch days, bookingMinute epoch minutes;
 *       bookingDay is the day of bookingMinute);</li>
 *   <li>{@code expected.csv}: requestId,hotelId,plan,room,board,offers,netCents,sellingCents,taxCents,onRequest,refundable,line,
 *       pricedRoom,pricedBoard,mixed (mixed: per room of a mixed-occupancy option,
 *       room/pricedRoom/board/line separated by ';'; empty otherwise)
 *       — one line per available hotel, in result order ({@code line}: the inventory line sold from).</li>
 * </ul>
 * After the synthetic catalog and its requests come the hand-built {@link GoldenEdgeCases} (hotels
 * in destinations 100+, requests with the next ids): rules the synthetic data does not exercise.
 * Last, a random section ({@link RandomHotels}, destinations 900 and 901): the scenarios on which
 * the oracle test certifies the Java engine, so every port is checked on them too.
 */
public final class GoldenExport {

    static final int[] NIGHTS = {1, 3, 7, 14};
    /**
     * The random section ({@link RandomHotels}: every feature, horizon edges, ties, mixed occupancies),
     * the same scenarios the oracle test of engine-core certifies the Java engine on.
     */
    static final long RANDOM_SEED = 20261205L;
    static final int RANDOM_HOTELS = 110;
    static final int RANDOM_REQUESTS = 2_000;
    static final int RANDOM_DESTINATION = 900;
    static final int RANDOM_FIRST_ID = 900_001;
    static final int PER_COMBINATION = 25;

    private GoldenExport() {
    }

    public static void main(String[] args) throws IOException {
        Path out = Paths.get(args.length > 0 ? args[0] : "ports/golden");
        int[] sizes = args.length > 1 ? parse(args[1]) : new int[]{10, 100, 1000};
        DatasetSpec spec = DatasetSpec.benchmark(sizes);
        Catalog synthetic = SyntheticCatalog.generate(spec);
        GoldenEdgeCases edge = new GoldenEdgeCases();
        List<HotelSnapshot> all = new ArrayList<>();
        for (int i = 0; i < synthetic.size(); i++) {
            all.add(synthetic.hotel(i));
        }
        all.addAll(edge.hotels);                        // after the synthetic ones: their indexes do not move
        java.util.SplittableRandom rnd = new java.util.SplittableRandom(RANDOM_SEED);
        List<HotelSnapshot> random = new ArrayList<>();
        for (int i = 0; i < RANDOM_HOTELS; i++) {     // last: the indexes before them do not move either
            random.add(RandomHotels.randomHotel(rnd, RANDOM_FIRST_ID + i, i % 10 == 9 ? RANDOM_DESTINATION + 1 : RANDOM_DESTINATION));
        }
        all.addAll(random);
        Catalog catalog = new Catalog(all);

        Path dir = out.resolve("catalog");
        Files.createDirectories(dir);
        try (PrintWriter index = writer(dir.resolve("index.csv"))) {
            index.println("hotelIndex,hotelId,destinationId,file");
            for (int i = 0; i < catalog.size(); i++) {
                HotelSnapshot h = catalog.hotel(i);
                String file = "hotel-" + h.hotelId() + ".zcbs";
                Files.write(dir.resolve(file), SnapshotCodec.encode(h, 1));
                index.println(i + "," + h.hotelId() + "," + h.destinationId() + "," + file);
            }
        }

        SearchEngine engine = new SearchEngine(new CatalogRef(catalog));
        SearchResult result = new SearchResult(catalog.maxHotelsPerDestination());
        int id = 0;
        long lines = 0;
        try (PrintWriter requests = writer(out.resolve("requests.csv")); PrintWriter expected = writer(out.resolve("expected.csv"))) {
            requests.println("id,destination,checkIn,nights,bookingDay,adults,childAges,rooms,channel,market,"
                    + "bookingMinute,client,clientGroup,agentType,saleScope,promo,loyalty,extras,extraRooms");
            expected.println("requestId,hotelId,plan,room,board,offers,netCents,sellingCents,taxCents,onRequest,refundable,line,"
                    + "pricedRoom,pricedBoard,mixed");
            for (int d = 0; d < spec.destinations(); d++) {
                for (int nights : NIGHTS) {
                    for (Occupancy occupancy : Occupancy.values()) {
                        for (SearchRequest req : RequestMix.generate(spec, d, nights, occupancy, PER_COMBINATION)) {
                            lines += export(engine, req, id++, result, requests, expected);
                        }
                    }
                }
            }
            for (SearchRequest req : edge.requests) {   // edge cases last: the synthetic part stays byte-identical
                lines += export(engine, req, id++, result, requests, expected);
            }
            for (int k = 0; k < RANDOM_REQUESTS; k++) { // then the random section: the parts before stay byte-identical
                int dest = k % 20 == 19 ? RANDOM_DESTINATION + 1 : RANDOM_DESTINATION;
                SearchRequest req = k % 4 == 3 ? RandomHotels.randomMixedRequest(rnd, dest) : RandomHotels.randomRequest(rnd, dest);
                lines += export(engine, req, id++, result, requests, expected);
            }
        }
        System.out.println("golden data in " + out + ": " + catalog.size() + " hotels (" + edge.hotels.size()
                + " edge cases), " + id + " requests (" + edge.requests.size() + " edge cases), " + lines + " expected results");
    }

    private static int export(SearchEngine engine, SearchRequest req, int id, SearchResult result, PrintWriter requests,
                              PrintWriter expected) {
        StringBuilder ages = new StringBuilder();
        for (int c = 0; c < req.childCount(); c++) {
            ages.append(c == 0 ? "" : ";").append(req.childAge(c));
        }
        requests.println(id + "," + req.destinationId() + "," + req.checkIn() + "," + req.nights() + ","
                + req.bookingDay() + "," + req.adults() + "," + ages + "," + req.rooms() + ","
                + req.channel() + "," + req.market() + "," + req.bookingMinute() + "," + req.client() + ","
                + req.clientGroup() + "," + req.agentType() + "," + req.saleScope() + "," + req.promo() + ","
                + req.loyaltyTier() + "," + extras(req) + "," + extraRooms(req));
        int found = engine.search(req, result);
        for (int i = 0; i < found; i++) {
            expected.println(id + "," + result.hotelId(i) + "," + result.plan(i) + "," + result.room(i) + ","
                    + result.board(i) + "," + result.offers(i) + "," + result.netCents(i) + ","
                    + result.sellingCents(i) + "," + result.taxCents(i) + "," + (result.onRequest(i) ? 1 : 0)
                    + "," + (result.refundable(i) ? 1 : 0) + "," + result.line(i)
                    + "," + result.pricedRoom(i) + "," + result.pricedBoard(i) + "," + mixed(result, i));
        }
        return found;
    }

    private static String extras(SearchRequest req) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < req.extraCount(); i++) {
            sb.append(i == 0 ? "" : ";").append(req.extraCode(i)).append(':').append(req.extraQuantity(i));
        }
        return sb.toString();
    }

    private static String extraRooms(SearchRequest req) {
        StringBuilder sb = new StringBuilder();
        for (int k = 1; k <= req.extraRooms(); k++) {
            sb.append(k == 1 ? "" : ";").append(req.roomAdults(k)).append('/');
            for (int c = 0; c < req.roomChildCount(k); c++) {
                sb.append(c == 0 ? "" : ".").append(req.roomChildAge(k, c));
            }
        }
        return sb.toString();
    }

    private static String mixed(SearchResult r, int i) {
        StringBuilder sb = new StringBuilder();
        for (int k = 0; k < r.mixedRooms(i); k++) {
            sb.append(k == 0 ? "" : ";").append(r.room(i, k)).append('/').append(r.pricedRoom(i, k)).append('/')
                    .append(r.board(i, k)).append('/').append(r.line(i, k));
        }
        return sb.toString();
    }

    private static PrintWriter writer(Path p) throws IOException {
        return new PrintWriter(Files.newBufferedWriter(p, StandardCharsets.UTF_8));
    }

    private static int[] parse(String csv) {
        String[] p = csv.split(",");
        int[] v = new int[p.length];
        for (int i = 0; i < p.length; i++) {
            v[i] = Integer.parseInt(p[i].trim());
        }
        return v;
    }
}
