package io.mateu.zcbe.bench;

import io.mateu.zcbe.core.SearchRequest;
import io.mateu.zcbe.core.SearchResult;
import io.mateu.zcbe.datagen.Occupancy;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.ThreadParams;

import java.util.concurrent.TimeUnit;

/**
 * Throughput with N threads (set with {@code -t}). Flat ops/s per thread as N grows = no contention.
 * The {@code discipline} parameter puts the same engine behind locks for contrast.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 2)
@Fork(value = 2, jvmArgsAppend = {"-Xms4g", "-Xmx4g", "-XX:+AlwaysPreTouch"})
public class ScalingBenchmark {

    @State(Scope.Benchmark)
    public static class Engine {

        @Param({"lockFree", "readWriteLock", "synchronized"})
        public String discipline;

        Searchers.Searcher searcher;

        @Setup
        public void setup(Dataset dataset) {
            searcher = Searchers.of(discipline, dataset.engine);
        }
    }

    @State(Scope.Thread)
    public static class Caller {

        @Param({"10", "1000"})
        public int hotels;

        @Param({"7"})
        public int nights;

        @Param({"A2"})
        public Occupancy occupancy;

        SearchRequest[] requests;
        SearchResult out;
        int next;

        @Setup
        public void setup(Dataset dataset, ThreadParams thread) {
            requests = dataset.requests(hotels, nights, occupancy);
            out = new SearchResult(dataset.catalog.maxHotelsPerDestination());
            next = thread.getThreadIndex() * 997;
        }
    }

    @Benchmark
    public long search(Engine engine, Caller caller) {
        SearchResult out = caller.out;
        int found = engine.searcher.search(caller.requests[caller.next++ & Dataset.MASK], out);
        long checksum = found;
        for (int i = 0; i < found; i++) {
            checksum += out.totalCents(i);
        }
        return checksum;
    }
}
