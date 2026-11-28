package io.mateu.zcbe.bench;

import io.mateu.zcbe.core.Catalog;
import io.mateu.zcbe.core.CatalogRef;
import io.mateu.zcbe.core.SearchEngine;
import io.mateu.zcbe.core.SearchRequest;
import io.mateu.zcbe.core.SearchResult;
import io.mateu.zcbe.datagen.DatasetSpec;
import io.mateu.zcbe.datagen.Occupancy;
import io.mateu.zcbe.datagen.RequestMix;
import io.mateu.zcbe.datagen.SyntheticCatalog;

import java.util.Arrays;
import java.util.SplittableRandom;
import java.util.concurrent.locks.LockSupport;

/**
 * In-process probe for the sharding experiment (phase 7): the same search as the JMH
 * {@code SearchBenchmark} (RequestMix, 7 nights, 2 adults) but spread over several destinations
 * of a large catalog, optionally with an idle gap between searches as a node at moderate load has.
 * Separates "the working set does not fit in the cache" from "the CPU idles between requests"
 * without the HTTP path. One thread; prints p50 / p99 per destination size and µs per hotel.
 * <pre>
 *   java -Xms1400m -Xmx1400m -cp benchmarks.jar io.mateu.zcbe.bench.CacheProbe \
 *        sizes=25,100,400 repeat=24 seconds=20 scenario=0:0 scenario=0-71:0 scenario=0-71:4000
 * </pre>
 * {@code scenario=<a>[-<b>]:<gap µs>}: destination ids searched uniformly at random, and the idle
 * time after each search ({@code parkNanos}). Each scenario first warms up 5 s back to back.
 */
public final class CacheProbe {

    private CacheProbe() {
    }

    public static void main(String[] args) {
        String sizes = "25,100,400";
        int repeat = 24;
        java.util.List<String> scenarios = new java.util.ArrayList<>();
        int seconds = 20;
        for (String a : args) {
            String[] kv = a.split("=", 2);
            switch (kv[0]) {
                case "sizes": sizes = kv[1]; break;
                case "repeat": repeat = Integer.parseInt(kv[1]); break;
                case "scenario": scenarios.add(kv[1]); break;
                case "seconds": seconds = Integer.parseInt(kv[1]); break;
                default: throw new IllegalArgumentException(a);
            }
        }
        if (scenarios.isEmpty()) {
            scenarios.add("0-71:0");
        }
        String[] p = sizes.split(",");
        int[] all = new int[p.length * repeat];
        for (int i = 0; i < all.length; i++) {
            all[i] = Integer.parseInt(p[i % p.length].trim());
        }
        DatasetSpec spec = DatasetSpec.benchmark(all);
        long t0 = System.nanoTime();
        Catalog catalog = SyntheticCatalog.generate(spec);
        SearchEngine engine = new SearchEngine(new CatalogRef(catalog));
        System.out.printf("catalog %d hotels in %d ms%n", catalog.size(), (System.nanoTime() - t0) / 1_000_000);
        SearchResult out = new SearchResult(catalog.maxHotelsPerDestination());
        for (String sc : scenarios) {
            String dests = sc.split(":")[0];
            long gapMicros = Long.parseLong(sc.split(":")[1]);
            int from = Integer.parseInt(dests.split("-")[0]);
            int to = dests.contains("-") ? Integer.parseInt(dests.split("-")[1]) : from;
            int n = to - from + 1;
            SearchRequest[][] reqs = new SearchRequest[n][];
            int[] sizeOf = new int[n];
            for (int d = from; d <= to; d++) {
                reqs[d - from] = RequestMix.generate(spec, d, 7, Occupancy.A2, 1024);
                sizeOf[d - from] = spec.hotelsIn(d);
            }
            SplittableRandom rnd = new SplittableRandom(7);
            run(engine, out, reqs, rnd, 0, 5, null, null, spec, from);       // warm-up, back to back (JIT)
            int[] distinct = Arrays.stream(sizeOf).distinct().sorted().toArray();
            long[][] samples = new long[distinct.length][];
            int[] counts = new int[distinct.length];
            run(engine, out, reqs, rnd, gapMicros, seconds, samples, counts, spec, from);
            System.out.printf("destinations %d-%d, gap %d µs, %d s%n", from, to, gapMicros, seconds);
            long totalNanos = 0;
            long totalHotels = 0;
            for (int s = 0; s < distinct.length; s++) {
                long[] xs = Arrays.copyOf(samples[s], counts[s]);
                Arrays.sort(xs);
                long sum = 0;
                for (long x : xs) {
                    sum += x;
                }
                totalNanos += sum;
                totalHotels += (long) xs.length * distinct[s];
                System.out.printf("  %4d hotels: n=%d mean %.1f µs, p50 %.1f µs, p99 %.1f µs, %.3f µs/hotel%n", distinct[s], xs.length,
                        sum / 1e3 / xs.length, xs[xs.length / 2] / 1e3, xs[(int) (xs.length * 0.99)] / 1e3, sum / 1e3 / xs.length / distinct[s]);
            }
            System.out.printf("  all: %.3f µs/hotel%n", totalNanos / 1e3 / totalHotels);
        }
    }

    private static void run(SearchEngine engine, SearchResult out, SearchRequest[][] reqs, SplittableRandom rnd, long gapMicros,
                            int seconds, long[][] samples, int[] counts, DatasetSpec spec, int from) {
        int[] slot = null;
        int[] sizes = null;
        if (samples != null) {
            sizes = new int[reqs.length];
            for (int k = 0; k < reqs.length; k++) {
                sizes[k] = spec.hotelsIn(from + k);
            }
            int[] distinct = Arrays.stream(sizes).distinct().sorted().toArray();
            slot = new int[reqs.length];
            for (int k = 0; k < reqs.length; k++) {
                slot[k] = Arrays.binarySearch(distinct, sizes[k]);
            }
            for (int s = 0; s < samples.length; s++) {
                samples[s] = new long[1 << 16];
            }
        }
        long end = System.nanoTime() + seconds * 1_000_000_000L;
        long sink = 0;
        while (System.nanoTime() < end) {
            int k = rnd.nextInt(reqs.length);
            SearchRequest r = reqs[k][rnd.nextInt(reqs[k].length)];
            long t = System.nanoTime();
            sink += engine.search(r, out);
            long dt = System.nanoTime() - t;
            if (samples != null) {
                int s = slot[k];
                if (counts[s] == samples[s].length) {
                    samples[s] = Arrays.copyOf(samples[s], counts[s] * 2);
                }
                samples[s][counts[s]++] = dt;
            }
            if (gapMicros > 0) {
                LockSupport.parkNanos(gapMicros * 1000);
            }
        }
        if (sink == 42) {
            System.out.println();
        }
    }
}
