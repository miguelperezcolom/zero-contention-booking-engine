package io.mateu.zcbe.backoffice;

import io.mateu.zcbe.backoffice.persistence.ContractRepository;
import io.mateu.zcbe.backoffice.seed.SyntheticSeed;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.datagen.DatasetSpec;
import io.mateu.zcbe.datagen.SyntheticCatalog;
import io.mateu.zcbe.projection.HotelContract;
import io.mateu.zcbe.projection.HotelProjector;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The golden test end to end: synthetic contracts seeded into the database, loaded back and
 * projected, give exactly the snapshots the generator builds. Database, write model and read model
 * say the same thing.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
// its own in-memory database, seeded for this class only: the other test classes publish, book and edit
// contracts, and Spring keeps their (paused) contexts, and so the shared database, alive
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:roundtrip;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH")
class WriteModelRoundTripTest {

    @Autowired
    ContractRepository contracts;

    @Test
    void seededContractsProjectToTheGeneratorSnapshots() {
        DatasetSpec spec = SyntheticSeed.spec("10");
        List<Long> ids = contracts.hotelIds();
        assertEquals(10, ids.size());
        for (long id : ids) {
            HotelContract contract = contracts.load(id);
            HotelSnapshot projected = HotelProjector.project(contract, spec.firstDay(), spec.days());
            HotelSnapshot expected = SyntheticCatalog.hotel(spec, (int) id, contract.destinationId());
            assertEquals(expected.contentHash(), projected.contentHash(), "hotel " + id);
        }
    }
}
