package io.mateu.zcbe.backoffice.events;

import io.mateu.zcbe.backoffice.persistence.ContractRepository;
import io.mateu.zcbe.backoffice.persistence.InventoryUsage;
import io.mateu.zcbe.backoffice.persistence.SnapshotCache;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.SnapshotCodec;
import io.mateu.zcbe.projection.HotelContract;
import io.mateu.zcbe.projection.HotelProjector;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Events from the write model to the search nodes. Called INSIDE the transaction that changes the
 * write model: it projects the hotel as that transaction sees it, encodes the binary snapshot (or
 * inventory) and inserts it into the outbox, so the event exists if and only if the change commits.
 * {@link OutboxRelay} sends it to Kafka afterwards.
 *
 * <p>Versions on the wire: every event of a hotel gets the next value of the hotel's event
 * sequence ({@code hotel.event_seq}), bumped under the hotel's row lock, so per hotel the sequence
 * follows commit order whatever mix of snapshots and inventories is published. The {@code version}
 * argument (the caller's contract version) travels as metadata only ({@code zcbe-contract-version}).
 *
 * <p>Cost: both events project the whole hotel (an inventory event then keeps only the allotment
 * and inventory bits, a few KB on the wire).
 */
@Component
public class ContractEvents {

    public static final String SNAPSHOTS = "zcbe.snapshots";
    public static final String INVENTORY = "zcbe.inventory";

    private final JdbcTemplate jdbc;
    private final ContractRepository contracts;
    private final OutboxSignal signal;
    private final SnapshotCache cache;
    private final InventoryUsage usage;
    private final int firstDay;
    private final int days;

    public ContractEvents(JdbcTemplate jdbc, ContractRepository contracts, OutboxSignal signal, SnapshotCache cache,
                          InventoryUsage usage,
                          @Value("${zcbe.horizon.first:2027-01-01}") LocalDate first,
                          @Value("${zcbe.horizon.days:365}") int days) {
        this.jdbc = jdbc;
        this.contracts = contracts;
        this.signal = signal;
        this.cache = cache;
        this.usage = usage;
        this.firstDay = (int) first.toEpochDay();
        this.days = days;
    }

    /** A new version of the hotel's contract was published: full binary snapshot to {@value #SNAPSHOTS}. */
    @Transactional
    public void contractPublished(long hotelId, long version) {
        publishSnapshot(hotelId, version);
    }

    /**
     * The hotel's inventory (allotment, stop sales, inventory modes) changed: ZCBI to {@value #INVENTORY}.
     * If the hotel never had a snapshot published, a full snapshot is published instead.
     */
    @Transactional
    public void inventoryChanged(long hotelId, long version) {
        publishInventory(hotelId, version);
    }

    /** As {@link #contractPublished}; returns the event version assigned. */
    @Transactional
    public long publishSnapshot(long hotelId, long contractVersion) {
        long seq = nextSeq(hotelId);
        bumpWriteRev(hotelId);
        HotelContract c = contracts.load(hotelId);
        HotelSnapshot s = minusUsage(c, HotelProjector.project(c, firstDay, days));
        byte[] bytes = SnapshotCodec.encode(s, seq);
        jdbc.update("update hotel set snapshot_seq = ? where id = ?", seq, hotelId);
        String plans = c.plans().stream().map(HotelContract.RatePlan::name).collect(Collectors.joining("\n"));
        insert(SNAPSHOTS, hotelId, seq, seq, contractVersion, c.name(), c.stars(), plans, bytes);
        return seq;
    }

    /** As {@link #inventoryChanged}; returns the event version assigned. */
    @Transactional
    public long publishInventory(long hotelId, long contractVersion) {
        Long base = jdbc.queryForObject("select snapshot_seq from hotel where id = ?", Long.class, hotelId);
        if (base == null || base == 0) {
            return publishSnapshot(hotelId, contractVersion);
        }
        long seq = nextSeq(hotelId);
        bumpWriteRev(hotelId);
        HotelContract c = contracts.load(hotelId);
        HotelSnapshot s = minusUsage(c, HotelProjector.project(c, firstDay, days));
        insert(INVENTORY, hotelId, seq, base, contractVersion, null, null, null, SnapshotCodec.encodeInventory(s, seq));
        return seq;
    }

    /**
     * Bookings changed the hotel's usage (a hold, a release, a cancellation; phase 5): inventory event
     * with allotment − sold − held. Cheap: it does not reload the contract, it subtracts the usage from
     * the cached projection ({@link SnapshotCache}) of the hotel's current write revision, read after the
     * hotel row is locked, so no contract or inventory change can slip in between.
     *
     * @return the projection used (its {@code writeRev} tells the caller whether it validated against it)
     */
    @Transactional
    public SnapshotCache.Base usageChanged(long hotelId) {
        long seq = nextSeq(hotelId);   // locks the hotel row until commit
        Map<String, Object> h = jdbc.queryForMap("select snapshot_seq, contract_version from hotel where id = ?", hotelId);
        long base = ((Number) h.get("snapshot_seq")).longValue();
        SnapshotCache.Base b = cache.get(hotelId);
        HotelSnapshot s = b.snapshot().minusUsage(usage.used(hotelId, b.roomCodes(), firstDay, days));
        long contractVersion = ((Number) h.get("contract_version")).longValue();
        if (base == 0) {   // never published: the nodes need the whole hotel
            jdbc.update("update hotel set snapshot_seq = ? where id = ?", seq, hotelId);
            String plans = String.join("\n", b.planNames());
            Integer stars = jdbc.queryForObject("select stars from hotel where id = ?", Integer.class, hotelId);
            insert(SNAPSHOTS, hotelId, seq, seq, contractVersion, b.hotelName(), stars, plans, SnapshotCodec.encode(s, seq));
        } else {
            insert(INVENTORY, hotelId, seq, base, contractVersion, null, null, null, SnapshotCodec.encodeInventory(s, seq));
        }
        return b;
    }

    /** The projection of the contract minus the bookings' usage (sold + held). */
    private HotelSnapshot minusUsage(HotelContract c, HotelSnapshot projected) {
        int[] used = usage.used(c.hotelId(), c.rooms().stream().map(HotelContract.RoomType::code).toList(), firstDay, days);
        for (int u : used) {
            if (u != 0) {
                return projected.minusUsage(used);
            }
        }
        return projected;   // no bookings: the projection as is (byte-identical to the contract's)
    }

    /** The contract or the inventory periods changed: projections cached for the old revision are stale. */
    private void bumpWriteRev(long hotelId) {
        jdbc.update("update hotel set write_rev = write_rev + 1 where id = ?", hotelId);
    }

    private long nextSeq(long hotelId) {
        if (jdbc.update("update hotel set event_seq = event_seq + 1 where id = ?", hotelId) != 1) {
            throw new IllegalArgumentException("unknown hotel " + hotelId);
        }
        return jdbc.queryForObject("select event_seq from hotel where id = ?", Long.class, hotelId);
    }

    private void insert(String topic, long hotelId, long seq, long base, long contractVersion, String name,
                        Integer stars, String plans, byte[] payload) {
        jdbc.update("insert into event_outbox (topic, hotel_id, event_version, base_version, contract_version,"
                        + " label_name, label_stars, label_plans, payload, created_us) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                topic, hotelId, seq, base, contractVersion, name, stars, plans, payload, nowMicros());
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    signal.wake();
                }
            });
        } else {
            signal.wake();
        }
    }

    static long nowMicros() {
        Instant now = Instant.now();
        return now.getEpochSecond() * 1_000_000L + now.getNano() / 1_000;
    }
}
