package io.mateu.zcbe.backoffice.seed;

import io.mateu.zcbe.backoffice.events.CatalogRepublisher;
import io.mateu.zcbe.backoffice.persistence.ContractRepository;
import io.mateu.zcbe.datagen.DatasetSpec;
import io.mateu.zcbe.datagen.DestinationProfile;
import io.mateu.zcbe.datagen.SyntheticNames;
import io.mateu.zcbe.projection.SyntheticContracts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Seeds an empty write model with the synthetic contracts of {@code DatasetSpec.benchmark(sizes)},
 * so the backoffice, the search nodes and the generator all describe the same hotels.
 */
@Component
@Order(0)   // before CatalogRepublisher
public class SyntheticSeed implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(SyntheticSeed.class);

    private final ContractRepository contracts;
    private final JdbcTemplate jdbc;
    private final String sizes;
    private final CatalogRepublisher republisher;

    public SyntheticSeed(ContractRepository contracts, JdbcTemplate jdbc, @Value("${zcbe.seed.hotels:}") String sizes,
                         CatalogRepublisher republisher) {
        this.contracts = contracts;
        this.jdbc = jdbc;
        this.sizes = sizes;
        this.republisher = republisher;
    }

    /** The spec the seed uses (also what tests compare against). */
    public static DatasetSpec spec(String sizes) {
        String[] parts = sizes.split(",");
        int[] n = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            n[i] = Integer.parseInt(parts[i].trim());
        }
        return DatasetSpec.benchmark(n);
    }

    /**
     * Seeds on startup if the write model is empty. It runs after "Started" is logged (runners do), so
     * the reset endpoint is already up: it holds the hotels ({@link CatalogRepublisher#exclusively})
     * and a reset waits for it instead of deleting under it.
     */
    @Override
    public void run(ApplicationArguments args) {
        if (sizes.isBlank()) {
            return;
        }
        republisher.exclusively(() -> {
            if (jdbc.queryForObject("select count(*) from hotel", Integer.class) == 0) {
                seed();
            }
            return null;
        });
    }

    /** The configured sizes ({@code zcbe.seed.hotels}); blank = no seed. */
    public String sizes() {
        return sizes;
    }

    /** Inserts the synthetic destinations and hotels (into an empty write model); returns the hotel count. */
    public int seed() {
        long t0 = System.nanoTime();
        DatasetSpec spec = spec(sizes);
        for (int d = 0; d < spec.destinations(); d++) {
            contracts.insertDestination(d, SyntheticNames.destinationName(d), DestinationProfile.of(d).name());
        }
        int id = 0;
        for (int d = 0; d < spec.destinations(); d++) {
            for (int k = 0; k < spec.hotelsIn(d); k++, id++) {
                contracts.insert(SyntheticContracts.hotel(spec, id, d));
            }
        }
        LOG.info("seeded {} synthetic hotels in {} destinations in {} ms", id, spec.destinations(),
                (System.nanoTime() - t0) / 1_000_000);
        return id;
    }
}
