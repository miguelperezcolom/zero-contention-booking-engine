package io.mateu.zcbe.bench;

import io.mateu.zcbe.core.SearchRequest;
import io.mateu.zcbe.core.SearchResult;
import io.mateu.zcbe.core.ValuationGrid;
import io.mateu.zcbe.core.Valuator;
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
 * One operation = one search over a whole destination (every hotel evaluated), cycling over
 * 4096 realistic requests. {@code searchAndShowPage} also builds the valuation grid of the first
 * 10 results, as a results page would.
 */
@BenchmarkMode(Mode.SampleTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 2)
@Fork(value = 2, jvmArgsAppend = {"-Xms4g", "-Xmx4g", "-XX:+AlwaysPreTouch"})
public class SearchBenchmark {

    public static final int PAGE = 10;

    @State(Scope.Thread)
    public static class Caller {

        @Param({"10", "50", "100", "500", "1000"})
        public int hotels;

        @Param({"3", "7", "14"})
        public int nights;

        @Param({"A2", "A2C2", "A3"})
        public Occupancy occupancy;

        SearchRequest[] requests;
        SearchResult out;
        ValuationGrid grid;
        int next;

        @Setup
        public void setup(Dataset dataset, ThreadParams thread) {
            requests = dataset.requests(hotels, nights, occupancy);
            out = new SearchResult(dataset.catalog.maxHotelsPerDestination());
            grid = new ValuationGrid();
            next = thread.getThreadIndex() * 997;   // threads do not walk in lockstep
        }

        SearchRequest nextRequest() {
            return requests[next++ & Dataset.MASK];
        }
    }

    @Benchmark
    public long search(Dataset dataset, Caller caller) {
        SearchResult out = caller.out;
        int found = dataset.engine.search(caller.nextRequest(), out);
        long checksum = found;
        for (int i = 0; i < found; i++) {
            checksum += out.totalCents(i);
        }
        return checksum;
    }

    @Benchmark
    public long searchAndShowPage(Dataset dataset, Caller caller) {
        SearchRequest req = caller.nextRequest();
        SearchResult out = caller.out;
        ValuationGrid grid = caller.grid;
        int found = dataset.engine.search(req, out);
        long checksum = found;
        for (int i = 0, shown = Math.min(PAGE, found); i < shown; i++) {
            if (Valuator.valuate(req, out, i, grid)) {
                checksum += grid.totalCents();
            }
        }
        return checksum;
    }
}
