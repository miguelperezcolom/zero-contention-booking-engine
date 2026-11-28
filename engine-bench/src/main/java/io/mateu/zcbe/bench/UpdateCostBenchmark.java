package io.mateu.zcbe.bench;

import io.mateu.zcbe.core.Catalog;
import io.mateu.zcbe.core.CatalogRef;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.SnapshotCodec;
import io.mateu.zcbe.datagen.DatasetSpec;
import io.mateu.zcbe.datagen.SyntheticCatalog;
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

import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;

/**
 * Cost of one update on the search node, as the writer pays it:
 * <ul>
 *   <li>{@code allotmentChange}: a booking or an allotment edit (copy-on-write of the inventory + swap);</li>
 *   <li>{@code inventoryEvent}: an inventory decoded from the wire and applied (+ swap);</li>
 *   <li>{@code contractPublished}: a whole hotel snapshot decoded from the wire (+ swap).</li>
 * </ul>
 * The catalog holds {@code hotels} hotels in destinations of up to 500 ({@link DatasetSpec#large}),
 * so the cost can be read as a function of the catalog size, not of the destination size.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 2)
@Fork(value = 2, jvmArgsAppend = {"-Xms4g", "-Xmx4g", "-XX:+AlwaysPreTouch"})
public class UpdateCostBenchmark {

    @State(Scope.Benchmark)
    public static class Node {

        @Param({"1000", "5000", "20000"})
        public int hotels;

        CatalogRef ref;
        byte[][] snapshots;
        byte[][] inventories;
        long version;
        final SplittableRandom rnd = new SplittableRandom(11);

        @Setup
        public void setup() {
            Catalog c = SyntheticCatalog.generate(DatasetSpec.large(hotels));
            ref = new CatalogRef(c);
            snapshots = new byte[64][];
            inventories = new byte[64][];
            for (int i = 0; i < 64; i++) {
                HotelSnapshot h = c.hotel(i * (hotels / 64));
                snapshots[i] = SnapshotCodec.encode(h, 0);
                inventories[i] = SnapshotCodec.encodeInventory(h.withAllotmentDelta(0, h.firstDay(), h.firstDay() + 30, -1), 0);
            }
        }
    }

    @Benchmark
    public Catalog allotmentChange(Node n) {
        Catalog c = n.ref.get();
        HotelSnapshot h = c.hotel(n.rnd.nextInt(c.size()));
        int from = h.firstDay() + n.rnd.nextInt(h.days() - 7);
        Catalog next = c.withHotel(h.withAllotmentDelta(n.rnd.nextInt(h.rooms()), from, from + 3, -1), ++n.version);
        n.ref.swap(next);
        return next;
    }

    @Benchmark
    public Catalog inventoryEvent(Node n) {
        SnapshotCodec.Inventory inv = SnapshotCodec.decodeInventory(n.inventories[n.rnd.nextInt(64)]);
        Catalog c = n.ref.get();
        Catalog next = c.withHotel(c.hotel(c.indexOf(inv.hotelId)).withInventory(inv), ++n.version);
        n.ref.swap(next);
        return next;
    }

    @Benchmark
    public Catalog contractPublished(Node n) {
        SnapshotCodec.Decoded d = SnapshotCodec.decode(n.snapshots[n.rnd.nextInt(64)]);
        Catalog next = n.ref.get().withHotel(d.snapshot, ++n.version);
        n.ref.swap(next);
        return next;
    }
}
