package io.mateu.zcbe.backoffice.contract;

import io.mateu.zcbe.backoffice.events.ContractEvents;
import io.mateu.zcbe.backoffice.persistence.ContractRepository;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.SnapshotCodec;
import io.mateu.zcbe.projection.ContractV3;
import io.mateu.zcbe.projection.HotelContract;
import io.mateu.zcbe.projection.HotelProjector;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * The model v3 part of a hotel's contract: validated against the engine (the whole contract is
 * projected with it) before anything is stored, then published like a tariff — a new contract
 * version and a snapshot event for the search nodes, in one transaction.
 */
@Service
public class ContractV3Service {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ContractRepository contracts;
    private final ContractEvents events;
    private final int firstDay;
    private final int days;

    /** Outcome: errors (nothing stored), or the version published and what the part holds. */
    public record Report(boolean ok, List<String> errors, long version, long snapshotBytes, String summary) {
    }

    public ContractV3Service(JdbcTemplate jdbc, TransactionTemplate tx, ContractRepository contracts, ContractEvents events,
                             @Value("${zcbe.horizon.from:2027-01-01}") String horizonFrom,
                             @Value("${zcbe.horizon.days:365}") int horizonDays) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.contracts = contracts;
        this.events = events;
        this.firstDay = (int) LocalDate.parse(horizonFrom).toEpochDay();
        this.days = horizonDays;
    }

    public ContractV3 load(long hotelId) {
        return contracts.loadV3(hotelId);
    }

    /** Checks a v3 part (as JSON) against the hotel's contract and the engine; stores nothing. */
    public Report validate(long hotelId, String json) {
        ContractV3 v3;
        try {
            v3 = ContractRepository.fromJson(json);
        } catch (IllegalArgumentException e) {
            return error(e.getMessage());
        }
        try {
            HotelSnapshot s = HotelProjector.project(contracts.load(hotelId).withV3(v3), firstDay, days);
            return new Report(true, List.of(), 0, SnapshotCodec.encode(s, 0).length, summary(v3));
        } catch (RuntimeException e) {
            return error("The engine rejects it: " + e.getMessage());
        }
    }

    /** Validates, stores and publishes a v3 part: a new contract version. Nothing changes on error. */
    public Report publish(long hotelId, String json) {
        Report check = validate(hotelId, json);
        if (!check.ok()) {
            return check;
        }
        ContractV3 v3 = ContractRepository.fromJson(json);
        return tx.execute(status -> {
            contracts.saveV3(hotelId, v3);
            long version = jdbc.queryForObject("select contract_version from hotel where id = ?", Long.class, hotelId) + 1;
            HotelContract contract = contracts.load(hotelId);
            long bytes;
            try {
                bytes = SnapshotCodec.encode(HotelProjector.project(contract, firstDay, days), version).length;
            } catch (RuntimeException e) {               // the contract changed since the check
                status.setRollbackOnly();
                return error("The engine rejects it: " + e.getMessage());
            }
            jdbc.update("update hotel set contract_version = ? where id = ?", version, hotelId);
            events.contractPublished(hotelId, version);   // outbox: the search nodes get the new snapshot
            return new Report(true, List.of(), version, bytes, summary(v3));
        });
    }

    private static Report error(String message) {
        return new Report(false, List.of(message), 0, 0, "");
    }

    /** What the part holds, in a line. */
    public static String summary(ContractV3 v) {
        List<String> parts = new ArrayList<>();
        count(parts, v.audiences().size(), "audience", "audiences");
        count(parts, v.pools().size(), "allotment pool", "allotment pools");
        count(parts, v.uses().size(), "room use", "room uses");
        count(parts, v.positionalPlans().size(), "positional tariff", "positional tariffs");
        count(parts, v.roomSupplements().size() + v.boardSupplements().size(), "room/board supplement",
                "room/board supplements");
        count(parts, v.positionRules().size(), "position rule", "position rules");
        count(parts, v.derivedPlans().size(), "derived tariff", "derived tariffs");
        count(parts, v.offers().size(), "offer", "offers");
        count(parts, v.extras().size(), "supplement/extra", "supplements/extras");
        count(parts, v.planMoney().size(), "currency/VAT setting", "currency/VAT settings");
        count(parts, v.penalties().size(), "penalty", "penalties");
        return parts.isEmpty() ? "no v3 terms" : String.join(", ", parts);
    }

    private static void count(List<String> parts, int n, String one, String many) {
        if (n > 0) {
            parts.add(n + " " + (n == 1 ? one : many));
        }
    }
}
