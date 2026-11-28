package io.mateu.zcbe.datagen;

import io.mateu.zcbe.core.Catalog;
import org.openjdk.jol.info.GraphLayout;

import java.lang.ref.Reference;

/**
 * Memory footprint and dataset plausibility report. Run with a fixed heap and a stop-the-world
 * collector so heap deltas are meaningful:
 * <pre>mvn -q -pl engine-datagen -am -DskipTests install && mvn -q -pl engine-datagen exec:exec</pre>
 * Arguments: hotel counts to measure (default 1000 10000 50000).
 */
public final class FootprintReport {

    private FootprintReport() {
    }

    public static void main(String[] args) {
        int[] scales = args.length == 0 ? new int[]{1_000, 10_000, 50_000} : parse(args);
        System.out.println("## Machine\n");
        System.out.println(MachineInfo.describe());

        System.out.println("\n## Memory footprint (8 rooms x 4 boards x 365 days)\n");
        System.out.println("| hotels | generation | analytical | JOL (retained) | heap delta | per hotel (JOL) |");
        System.out.println("|-------:|-----------:|-----------:|---------------:|-----------:|----------------:|");
        for (int hotels : scales) {
            measure(hotels);
        }

        System.out.println("\n## Dataset plausibility (DatasetSpec.benchmark(); city, ski and beach destinations, 300 searches each)\n");
        DatasetSpec spec = DatasetSpec.benchmark();
        Catalog catalog = SyntheticCatalog.generate(spec);
        for (int nights : new int[]{3, 7, 14}) {
            for (Occupancy occupancy : Occupancy.values()) {
                DatasetStats stats = DatasetStats.of(catalog, mixedProfiles(spec, nights, occupancy));
                System.out.println("### " + nights + " nights, " + occupancy);
                System.out.println(stats);
            }
        }
    }

    /** Requests over destinations 1 (city, 50 hotels), 2 (ski, 100) and 3 (beach, 500). */
    public static io.mateu.zcbe.core.SearchRequest[] mixedProfiles(DatasetSpec spec, int nights, Occupancy occupancy) {
        int per = 300;
        io.mateu.zcbe.core.SearchRequest[] all = new io.mateu.zcbe.core.SearchRequest[3 * per];
        for (int d = 1; d <= 3; d++) {
            System.arraycopy(RequestMix.generate(spec, d, nights, occupancy, per), 0, all, (d - 1) * per, per);
        }
        return all;
    }

    private static void measure(int hotels) {
        long before = usedHeap();
        long t0 = System.nanoTime();
        Catalog catalog = SyntheticCatalog.generate(DatasetSpec.large(hotels));
        long genMs = (System.nanoTime() - t0) / 1_000_000;
        long after = usedHeap();
        long analytical = 0;
        for (int i = 0; i < catalog.size(); i++) {
            analytical += catalog.hotel(i).footprintBytes();
        }
        long jol = GraphLayout.parseInstance(catalog).totalSize();
        Reference.reachabilityFence(catalog);
        System.out.printf("| %,d | %,d ms | %s | %s | %s | %,d B |%n",
                hotels, genMs, mib(analytical), mib(jol), mib(after - before), jol / hotels);
    }

    private static long usedHeap() {
        Runtime rt = Runtime.getRuntime();
        for (int i = 0; i < 3; i++) {
            System.gc();
        }
        return rt.totalMemory() - rt.freeMemory();
    }

    private static String mib(long bytes) {
        return String.format("%,.1f MiB", bytes / (1024.0 * 1024.0));
    }

    private static int[] parse(String[] args) {
        int[] r = new int[args.length];
        for (int i = 0; i < args.length; i++) {
            r[i] = Integer.parseInt(args[i]);
        }
        return r;
    }
}
