package io.mateu.zcbe.bench;

import io.mateu.zcbe.core.Catalog;
import io.mateu.zcbe.core.CatalogRef;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.SearchEngine;
import io.mateu.zcbe.core.SearchRequest;
import io.mateu.zcbe.core.SearchResult;
import io.mateu.zcbe.datagen.DatasetSpec;
import io.mateu.zcbe.datagen.Occupancy;
import io.mateu.zcbe.datagen.RequestMix;
import io.mateu.zcbe.datagen.SyntheticCatalog;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.ThreadParams;

import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/**
 * Searches while the model changes (phase 4). A writer thread applies allotment changes (what
 * bookings and the backoffice produce) at a fixed rate to random hotels of the searched
 * destination: copy-on-write of the hotel's inventory, catalog swap. The measured threads only
 * search; their latency is what the updates cost the readers.
 */
@BenchmarkMode(Mode.SampleTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 2)
@Fork(value = 2, jvmArgsAppend = {"-Xms4g", "-Xmx4g", "-XX:+AlwaysPreTouch"})
public class UpdatesBenchmark {

    @State(Scope.Benchmark)
    public static class Model {

        @Param({"100", "1000"})
        public int hotels;

        /** Allotment changes per second applied by the writer (0 = no writer). */
        @Param({"0", "1000", "10000", "100000"})
        public int updatesPerSecond;

        DatasetSpec spec;
        CatalogRef ref;
        SearchEngine engine;
        int destination;
        private volatile boolean running;
        private Thread writer;
        long applied;

        @Setup(Level.Trial)
        public void setup() {
            spec = DatasetSpec.benchmark(hotels);
            ref = new CatalogRef(SyntheticCatalog.generate(spec));
            engine = new SearchEngine(ref);
            destination = 0;
            if (updatesPerSecond > 0) {
                running = true;
                writer = new Thread(this::write, "zcbe-writer");
                writer.setDaemon(true);
                writer.start();
            }
        }

        private void write() {
            SplittableRandom rnd = new SplittableRandom(7);
            long interval = 1_000_000_000L / updatesPerSecond;
            long next = System.nanoTime();
            long version = 0;
            while (running) {
                Catalog c = ref.get();
                int hi = rnd.nextInt(c.size());
                HotelSnapshot h = c.hotel(hi);
                int from = h.firstDay() + rnd.nextInt(h.days() - 7);
                HotelSnapshot updated = h.withAllotmentDelta(rnd.nextInt(h.rooms()), from, from + 1 + rnd.nextInt(7),
                        rnd.nextBoolean() ? -1 : 1);
                ref.swap(c.withHotel(updated, ++version));   // single writer: plain get + set
                applied++;
                next += interval;
                long wait = next - System.nanoTime();
                if (wait > 20_000) {
                    LockSupport.parkNanos(wait);
                } else if (wait < -interval * 1_000) {
                    next = System.nanoTime();                // fell far behind: do not burst to catch up
                }
            }
        }

        @TearDown(Level.Trial)
        public void stop() throws InterruptedException {
            running = false;
            if (writer != null) {
                writer.join();
            }
        }
    }

    @State(Scope.Thread)
    public static class Caller {
        SearchRequest[] requests;
        SearchResult out;
        int next;

        @Setup
        public void setup(Model model, ThreadParams thread) {
            requests = RequestMix.generate(model.spec, model.destination, 7, Occupancy.A2, Dataset.REQUESTS);
            out = new SearchResult(model.hotels);
            next = thread.getThreadIndex() * 997;
        }
    }

    @Benchmark
    public long searchWhileUpdating(Model model, Caller caller) {
        SearchResult out = caller.out;
        int found = model.engine.search(caller.requests[caller.next++ & Dataset.MASK], out);
        long checksum = found;
        for (int i = 0; i < found; i++) {
            checksum += out.totalCents(i);
        }
        return checksum;
    }
}
