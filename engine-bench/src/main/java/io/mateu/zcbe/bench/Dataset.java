package io.mateu.zcbe.bench;

import io.mateu.zcbe.core.Catalog;
import io.mateu.zcbe.core.CatalogRef;
import io.mateu.zcbe.core.SearchEngine;
import io.mateu.zcbe.core.SearchRequest;
import io.mateu.zcbe.datagen.DatasetSpec;
import io.mateu.zcbe.datagen.Occupancy;
import io.mateu.zcbe.datagen.RequestMix;
import io.mateu.zcbe.datagen.SyntheticCatalog;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

/** The read model shared by every benchmark thread, exactly as in production: one catalog, read-only. */
@State(Scope.Benchmark)
public class Dataset {

    public static final int REQUESTS = 4096;   // power of two: cycle with a mask
    public static final int MASK = REQUESTS - 1;

    public DatasetSpec spec;
    public Catalog catalog;
    public SearchEngine engine;

    @Setup
    public void setup() {
        String only = System.getProperty("zcbe.hotels");
        if (only == null) {
            spec = DatasetSpec.benchmark();
        } else {
            String[] parts = only.split(",");
            int[] sizes = new int[parts.length];
            for (int i = 0; i < parts.length; i++) {
                sizes[i] = Integer.parseInt(parts[i].trim());
            }
            spec = DatasetSpec.benchmark(sizes);   // -Dzcbe.hotels=10,100: only those destinations
        }
        catalog = SyntheticCatalog.generate(spec);
        engine = new SearchEngine(new CatalogRef(catalog));
    }

    /** Destination of the benchmark spec with exactly {@code hotels} hotels. */
    public int destinationWith(int hotels) {
        for (int d = 0; d < spec.destinations(); d++) {
            if (spec.hotelsIn(d) == hotels) {
                return d;
            }
        }
        throw new IllegalArgumentException("no destination with " + hotels + " hotels");
    }

    public SearchRequest[] requests(int hotels, int nights, Occupancy occupancy) {
        return RequestMix.generate(spec, destinationWith(hotels), nights, occupancy, REQUESTS);
    }
}
