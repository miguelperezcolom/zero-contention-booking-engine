package io.mateu.zcbe.backoffice.persistence;

import io.mateu.zcbe.core.Catalog;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.projection.HotelContract;
import io.mateu.zcbe.projection.HotelProjector;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Projected snapshots of hotels as the write model has them NOW, without bookings (the contract's
 * allotment), for the write side's own use of the engine: the pre-booking revalidates prices and
 * restrictions with the same {@code Valuator} the search nodes run, and the inventory events subtract
 * the booking usage from it.
 *
 * <p>Keyed by hotel and {@code hotel.write_rev}, which every change of the contract or of the inventory
 * periods bumps in its own transaction ({@code ContractEvents}); bookings do not bump it. A reader
 * checks the current revision (one indexed read) and reuses the projection while it matches, so a
 * publish invalidates it for every backoffice instance, without messages between them. Projecting a
 * hotel costs a contract load (tens of thousands of period rows) plus the projector: tens of ms.
 */
@Component
public class SnapshotCache {

    /** A projected hotel plus what the booking pages show of it. */
    public record Base(long hotelId, long writeRev, long contractVersion, HotelSnapshot snapshot, Catalog catalog,
                       String hotelName, List<String> roomCodes, List<String> roomNames, List<String> planCodes,
                       List<String> planNames) {
    }

    private static final int MAX_HOTELS = 512;

    private final JdbcTemplate jdbc;
    private final ContractRepository contracts;
    private final TransactionTemplate snapshotRead;
    private final int firstDay;
    private final int days;
    private final Map<Long, Base> cache = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Base> eldest) {
            return size() > MAX_HOTELS;
        }
    };
    private volatile long loads;

    public SnapshotCache(JdbcTemplate jdbc, ContractRepository contracts, PlatformTransactionManager txManager,
                         @Value("${zcbe.horizon.first:2027-01-01}") LocalDate first,
                         @Value("${zcbe.horizon.days:365}") int days) {
        this.jdbc = jdbc;
        this.contracts = contracts;
        this.snapshotRead = new TransactionTemplate(txManager);
        this.snapshotRead.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.snapshotRead.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.snapshotRead.setReadOnly(true);
        this.firstDay = (int) first.toEpochDay();
        this.days = days;
    }

    /** The hotel as projected at its current write revision; null if the hotel does not exist. */
    public Base get(long hotelId) {
        List<Long> rev = jdbc.queryForList("select write_rev from hotel where id = ?", Long.class, hotelId);
        if (rev.isEmpty()) {
            return null;
        }
        synchronized (cache) {
            Base b = cache.get(hotelId);
            if (b != null && b.writeRev() == rev.get(0)) {
                return b;
            }
        }
        Base loaded = load(hotelId);
        synchronized (cache) {
            Base current = cache.get(hotelId);
            if (current == null || current.writeRev() < loaded.writeRev()) {
                cache.put(hotelId, loaded);
            }
        }
        return loaded;
    }

    /**
     * Projects a hotel from one consistent read of the write model (revision and contract together): in
     * a repeatable-read transaction of its own, or in the caller's transaction when there is one (the
     * caller then holds the hotel row lock, see {@code ContractEvents.usageChanged}, so no writer can
     * commit in between; and no second pooled connection is needed while the first one is held).
     */
    public Base load(long hotelId) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            return project(hotelId);
        }
        return snapshotRead.execute(s -> project(hotelId));
    }

    private Base project(long hotelId) {
        {
            Map<String, Object> h = jdbc.queryForMap("select write_rev, contract_version from hotel where id = ?", hotelId);
            HotelContract c = contracts.load(hotelId);
            HotelSnapshot snapshot = HotelProjector.project(c, firstDay, days);
            loads++;
            return new Base(hotelId, ((Number) h.get("write_rev")).longValue(), ((Number) h.get("contract_version")).longValue(),
                    snapshot, new Catalog(snapshot), c.name(),
                    c.rooms().stream().map(HotelContract.RoomType::code).toList(),
                    c.rooms().stream().map(HotelContract.RoomType::name).toList(),
                    c.plans().stream().map(HotelContract.RatePlan::code).toList(),
                    c.plans().stream().map(HotelContract.RatePlan::name).toList());
        }
    }

    /** Projections made so far (cache misses). */
    public long loads() {
        return loads;
    }

    public int firstDay() {
        return firstDay;
    }

    public int days() {
        return days;
    }
}
