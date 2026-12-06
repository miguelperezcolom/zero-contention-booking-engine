package io.mateu.zcbe.backoffice.seed;

import io.mateu.zcbe.backoffice.events.CatalogRepublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Puts a public demo back to the seed (nightly CronJob, {@code deploy/demo/README.md}): every TEST
 * booking, hold and inventory usage is deleted, the contracts are re-seeded from
 * {@code zcbe.seed.hotels}, and every hotel's snapshot is published again so the search nodes follow
 * without a restart.
 *
 * <p>The per-hotel event sequence ({@code hotel.event_seq}) survives the reset: the search nodes drop
 * any event older than what they already applied, so the fresh snapshots must carry newer versions
 * than the pre-reset ones. {@code write_rev} is bumped so no projection cached before the reset is
 * reused. One transaction for the delete and the seed: a failure leaves the demo as it was.
 */
@Component
public class DemoReset {

    private static final Logger LOG = LoggerFactory.getLogger(DemoReset.class);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final SyntheticSeed seed;
    private final CatalogRepublisher republisher;

    public DemoReset(JdbcTemplate jdbc, TransactionTemplate tx, SyntheticSeed seed, CatalogRepublisher republisher) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.seed = seed;
        this.republisher = republisher;
    }

    /**
     * Resets to the seed and republishes; returns what was done. A republish already running (the
     * startup one) is stopped first, so it never sees the hotels deleted under it.
     */
    public synchronized Map<String, Object> reset() {
        if (seed.sizes().isBlank()) {
            throw new IllegalStateException("zcbe.seed.hotels is empty: nothing to reset to");
        }
        return republisher.exclusively(this::resetNow);
    }

    private Map<String, Object> resetNow() {
        long t0 = System.nanoTime();
        Map<String, Object> rs = new LinkedHashMap<>();
        tx.executeWithoutResult(s -> {
            List<Object[]> versions = new ArrayList<>();
            jdbc.query("select id, event_seq, snapshot_seq, write_rev, contract_version from hotel", r -> {
                versions.add(new Object[]{r.getLong(2), r.getLong(3), r.getLong(4) + 1, r.getLong(5) + 1, r.getLong(1)});
            });
            jdbc.update("delete from booking_step");
            rs.put("bookingsDeleted", jdbc.update("delete from booking"));
            rs.put("usageRowsDeleted", jdbc.update("delete from inventory_usage"));
            jdbc.update("delete from hotel");          // contract tables cascade
            jdbc.update("delete from destination");
            rs.put("hotelsSeeded", seed.seed());
            jdbc.batchUpdate("update hotel set event_seq = ?, snapshot_seq = ?, write_rev = ?, contract_version = ?"
                    + " where id = ?", versions);
            rs.put("eventSequencesKept", versions.size());
        });
        long seeded = System.nanoTime();
        rs.put("hotelsRepublished", republisher.republishAll());
        rs.put("seedMs", (seeded - t0) / 1_000_000);
        rs.put("republishMs", (System.nanoTime() - seeded) / 1_000_000);
        LOG.info("demo reset: {}", rs);
        return rs;
    }
}
