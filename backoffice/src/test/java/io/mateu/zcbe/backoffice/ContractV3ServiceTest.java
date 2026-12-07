package io.mateu.zcbe.backoffice;

import io.mateu.zcbe.backoffice.contract.ContractV3Service;
import io.mateu.zcbe.backoffice.persistence.ContractRepository;
import io.mateu.zcbe.backoffice.seed.SyntheticSeed;
import io.mateu.zcbe.core.CancellationBasis;
import io.mateu.zcbe.core.Catalog;
import io.mateu.zcbe.core.CatalogRef;
import io.mateu.zcbe.core.DeadlineFrom;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.OfferEffect;
import io.mateu.zcbe.core.PenaltyType;
import io.mateu.zcbe.core.SearchEngine;
import io.mateu.zcbe.core.SearchRequest;
import io.mateu.zcbe.core.SearchResult;
import io.mateu.zcbe.datagen.DatasetSpec;
import io.mateu.zcbe.projection.ContractV3;
import io.mateu.zcbe.projection.HotelProjector;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The v3 part of a contract in the backoffice: stored as the contracting team states it, checked
 * against the engine before anything is stored, published as a new contract version with its
 * snapshot event, and seen by the engine.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)   // commits changes: later classes get a fresh seed
class ContractV3ServiceTest {

    static final DatasetSpec SPEC = SyntheticSeed.spec("10");

    @Autowired
    ContractV3Service service;

    @Autowired
    ContractRepository contracts;

    @Autowired
    JdbcTemplate jdbc;

    long version(long hotel) {
        return jdbc.queryForObject("select contract_version from hotel where id = ?", Long.class, hotel);
    }

    long outbox(long hotel) {
        return jdbc.queryForObject("select count(*) from event_outbox where hotel_id = ? and topic = 'zcbe.snapshots'",
                Long.class, hotel);
    }

    String plan(long hotel) {
        return jdbc.queryForList("select code from rate_plan where hotel_id = ? order by idx", String.class, hotel).get(0);
    }

    HotelSnapshot project(long hotel) {
        return HotelProjector.project(contracts.load(hotel), SPEC.firstDay(), SPEC.days());
    }

    static ContractV3 audience(String plan, int client) {
        return new ContractV3(List.of(new ContractV3.PlanAudience(plan, client, 0, "*", "*", "*", null, null)),
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    @Test
    void theDocumentKeepsEveryKindOfTerm() {
        ContractV3 v = new ContractV3(
                List.of(new ContractV3.PlanAudience("FLEX", 42, 0, "1,2", "*", "34,200",
                        LocalDateTime.of(2027, 1, 1, 9, 30), null)),
                List.of(new ContractV3.Pool("TO1", true)), List.of(new ContractV3.Use("SGL", "1+0")),
                List.of(new ContractV3.Distribution("TO1", "DBL", "SGL", "DBL", "*")),
                List.of(new ContractV3.PoolAllotment("TO1", "DBL", "SGL", LocalDate.of(2027, 5, 1), null, 3, 5)),
                null, List.of(new ContractV3.PlanPool("FLEX", "TO1", 5_000)),
                List.of(new ContractV3.PositionalPlan("POS", true, false, 1, new int[]{6, 11})),
                null, null,
                List.of(new ContractV3.PositionRule("POS", "*", "AD", null, null, "CHILD0.2", null, 5_000, "ADULT3")),
                List.of(new ContractV3.DerivedPlan("NRF", "FLEX", '*', 9_000, 5_000, 0, true, false)),
                List.of(new ContractV3.Offer("EARLY", false, 1, "*", "*", "*", "*", null, null, 0, 0, 30, -1, 0, 0, "*",
                        "*", "*", 7, "1,2", 0, 0, 0, 0, 1, "*",
                        List.of(new ContractV3.Benefit(OfferEffect.PERCENT, 1_000, 0, 0, null, null, 0x1F, "*", "*", null),
                                new ContractV3.Benefit(OfferEffect.BOARD_UPGRADE, 0, 0, 0, null, null, 0, "*", "SA", "AD")))),
                List.of(new ContractV3.Extra(3, "Cot", "*", "*", "*", null, null, null, 0, 1_000, 0, 0, new int[]{0, 500},
                        0, 0, 0, "*")),
                List.of(new ContractV3.PlanMoney("FLEX", 500, 9_000, "USD", 920_000, 1_000)),
                List.of(new ContractV3.Penalty("FLEX", PenaltyType.NO_SHOW, "1,2", DeadlineFrom.ARRIVAL, 0, null,
                        CancellationBasis.FULL, 0)));
        String json = ContractRepository.toJson(v);
        assertEquals(json, ContractRepository.toJson(ContractRepository.fromJson(json)), "nothing lost or changed");
        assertEquals('*', ContractRepository.fromJson(json).derivedPlans().get(0).op());
        assertEquals(LocalDateTime.of(2027, 1, 1, 9, 30), ContractRepository.fromJson(json).audiences().get(0).sellFrom());
        assertEquals(ContractV3.EMPTY.audiences(), ContractRepository.fromJson("{}").audiences(), "missing lists are empty");
    }

    @Test
    void publishingStoresItAndTheEngineSeesIt() {
        long hotel = 1;
        long before = version(hotel);
        long events = outbox(hotel);
        int destination = contracts.load(hotel).destinationId();
        SearchRequest anyone = new SearchRequest().set(destination, SPEC.firstDay() + 40, 3, SPEC.firstDay() + 10, 2);
        int winner = sells(project(hotel), anyone);
        assertTrue(winner >= 0, "the hotel sells this stay");
        String code = jdbc.queryForList("select code from rate_plan where hotel_id = ? order by idx", String.class, hotel)
                .get(winner);

        // the winning tariff becomes client 42's only
        ContractV3Service.Report r = service.publish(hotel, ContractRepository.toJson(audience(code, 42)));
        assertTrue(r.ok(), r.errors().toString());
        assertEquals("1 audience", r.summary());
        assertEquals(before + 1, version(hotel), "a new contract version");
        assertEquals(events + 1, outbox(hotel), "a snapshot event for the search nodes");
        assertEquals(1, contracts.loadV3(hotel).audiences().size());
        assertEquals(42, contracts.load(hotel).v3().audiences().get(0).client(), "the contract loads with it");
        assertNotEquals(winner, sells(project(hotel), anyone), "anyone else gets another tariff or none");
        SearchRequest client42 = new SearchRequest().set(destination, SPEC.firstDay() + 40, 3, SPEC.firstDay() + 10, 2)
                .buyer(42, 0, 0, 0);
        assertEquals(winner, sells(project(hotel), client42), "client 42 still gets it");

        ContractV3Service.Report undo = service.publish(hotel, ContractRepository.toJson(ContractV3.EMPTY));
        assertTrue(undo.ok());
        assertEquals("no v3 terms", undo.summary());
        assertEquals(winner, sells(project(hotel), anyone));
    }

    /** The tariff of the hotel's cheapest option, -1 if none. */
    private static int sells(HotelSnapshot h, SearchRequest req) {
        SearchResult out = new SearchResult(4);
        new SearchEngine(new CatalogRef(new Catalog(h))).search(req, out);
        return out.size() == 0 ? -1 : out.plan(0);
    }

    @Test
    void anInvalidPartIsRejectedAndNothingIsStored() {
        long hotel = 2;
        long before = version(hotel);
        ContractV3Service.Report unknown = service.publish(hotel, ContractRepository.toJson(audience("NOPE", 1)));
        assertFalse(unknown.ok());
        assertTrue(unknown.errors().get(0).contains("unknown rate plan NOPE"), unknown.errors().toString());
        ContractV3Service.Report broken = service.publish(hotel, "{\"audiences\": 3}");
        assertFalse(broken.ok());
        assertTrue(broken.errors().get(0).startsWith("not a valid v3 contract"), broken.errors().toString());
        assertEquals(before, version(hotel));
        assertSame(ContractV3.EMPTY, contracts.loadV3(hotel));
    }

    @Test
    void validatingStoresNothing() {
        long hotel = 3;
        long before = version(hotel);
        ContractV3Service.Report r = service.validate(hotel, ContractRepository.toJson(audience(plan(hotel), 7)));
        assertTrue(r.ok(), r.errors().toString());
        assertTrue(r.snapshotBytes() > 0);
        assertEquals(before, version(hotel));
        assertSame(ContractV3.EMPTY, contracts.loadV3(hotel));
    }
}
