package io.mateu.zcbe.backoffice;

import io.mateu.zcbe.backoffice.persistence.ContractRepository;
import io.mateu.zcbe.backoffice.seed.SyntheticSeed;
import io.mateu.zcbe.backoffice.tariff.Tariff;
import io.mateu.zcbe.backoffice.tariff.TariffService;
import io.mateu.zcbe.backoffice.tariff.TariffService.Report;
import io.mateu.zcbe.datagen.DatasetSpec;
import io.mateu.zcbe.projection.HotelProjector;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The tariff editor's service: a tariff read as seasons and a price matrix and published unchanged
 * gives exactly the same engine snapshot (no information lost), edits reach the engine, drafts do
 * not, and an invalid tariff never touches the write model.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)   // commits changes: later classes get a fresh seed
class TariffServiceTest {

    static final DatasetSpec SPEC = SyntheticSeed.spec("10");

    @Autowired
    TariffService tariffs;

    @Autowired
    ContractRepository contracts;

    @Autowired
    JdbcTemplate jdbc;

    long hash(long hotel) {
        return HotelProjector.project(contracts.load(hotel), SPEC.firstDay(), SPEC.days()).contentHash();
    }

    long version(long hotel) {
        return jdbc.queryForObject("select contract_version from hotel where id = ?", Long.class, hotel);
    }

    long outbox(long hotel) {
        return jdbc.queryForObject("select count(*) from event_outbox where hotel_id = ? and topic = 'zcbe.snapshots'",
                Long.class, hotel);
    }

    List<Long> plansOf(long hotel) {
        return jdbc.queryForList("select id from rate_plan where hotel_id = ? order by idx", Long.class, hotel);
    }

    @Test
    void publishingAnUnchangedTariffKeepsTheSnapshot() {
        for (long hotel = 0; hotel < 4; hotel++) {
            long before = hash(hotel);
            for (long plan : plansOf(hotel)) {
                Tariff t = tariffs.load(plan);
                assertFalse(t.getSeasons().isEmpty(), "plan " + plan);
                Report r = tariffs.publish(t);
                assertTrue(r.ok(), r.errors().toString());
                assertTrue(r.snapshotBytes() > 0);
            }
            assertEquals(before, hash(hotel), "hotel " + hotel);
        }
    }

    @Test
    void anEditedPriceIsPublishedAndADraftIsNot() {
        long hotel = 5;
        long plan = plansOf(hotel).get(0);
        Tariff t = tariffs.load(plan);
        Map.Entry<String, Integer> some = t.getPrices().entrySet().iterator().next();
        int newPrice = some.getValue() + 1234;

        // a draft is kept, but the engine still sees the published tariff
        long before = hash(hotel);
        t.getPrices().put(some.getKey(), newPrice);
        tariffs.saveDraft(t);
        assertEquals(newPrice, tariffs.load(plan).getPrices().get(some.getKey()));
        assertEquals(before, hash(hotel));

        // validating does not write either
        long queued = outbox(hotel);
        assertTrue(tariffs.validate(t).ok());
        assertEquals(before, hash(hotel));
        assertEquals(queued, outbox(hotel), "drafts and validation send nothing");

        long v = version(hotel);
        long events = outbox(hotel);
        Report r = tariffs.publish(t);
        assertTrue(r.ok(), r.errors().toString());
        assertEquals(events + 1, outbox(hotel), "publishing sends the new snapshot to the search nodes");
        assertEquals(v + 1, version(hotel));
        assertEquals(v + 1, r.version());
        assertNotEquals(before, hash(hotel));
        assertNull(tariffs.draftSavedAt(plan), "publishing consumes the draft");
        assertEquals(newPrice, tariffs.load(plan).getPrices().get(some.getKey()));
    }

    @Test
    void anInvalidTariffIsRejectedAndNothingIsWritten() {
        long hotel = 6;
        long plan = plansOf(hotel).get(0);
        Tariff t = tariffs.load(plan);
        long before = hash(hotel);
        long v = version(hotel);
        t.getSeasons().get(1).setDateFrom(t.getSeasons().get(0).getDateFrom());   // overlaps the first season
        Report r = tariffs.publish(t);
        assertFalse(r.ok());
        assertTrue(r.errors().stream().anyMatch(e -> e.contains("overlap")), r.errors().toString());
        assertEquals(before, hash(hotel));
        assertEquals(v, version(hotel));
    }

    @Test
    void discardingADraftReturnsToThePublishedTariff() {
        long plan = plansOf(7).get(1);
        Tariff t = tariffs.load(plan);
        String name = t.getName();
        t.setName("Borrador");
        tariffs.saveDraft(t);
        assertEquals("Borrador", tariffs.load(plan).getName());
        tariffs.discardDraft(plan);
        assertEquals(name, tariffs.load(plan).getName());
    }
}
