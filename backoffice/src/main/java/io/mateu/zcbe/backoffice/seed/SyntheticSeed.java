package io.mateu.zcbe.backoffice.seed;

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

    public SyntheticSeed(ContractRepository contracts, JdbcTemplate jdbc, @Value("${zcbe.seed.hotels:}") String sizes) {
        this.contracts = contracts;
        this.jdbc = jdbc;
        this.sizes = sizes;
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

    @Override
    public void run(ApplicationArguments args) {
        if (sizes.isBlank() || jdbc.queryForObject("select count(*) from hotel", Integer.class) > 0) {
            return;
        }
        seed();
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
