package io.mateu.zcbe.backoffice.events;

import io.mateu.zcbe.backoffice.persistence.ContractRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Bootstrap of the snapshot topic: publishes a fresh snapshot of every hotel (one transaction per
 * hotel). Run it once on a new environment, after restoring the database, or after a change of
 * the binary format. On startup with {@code zcbe.events.republish-on-startup=true} (in the
 * background, after the seed), or on demand: {@code POST /api/events/republish-all}.
 *
 * <p>One full republish at a time. A hotel deleted while the loop runs is skipped, not fatal. Work
 * that rewrites the hotels (the startup seed, the demo reset) runs {@link #exclusively}: it stops a running republish
 * after its current hotel and keeps any other from starting until it is done.
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
public class CatalogRepublisher implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(CatalogRepublisher.class);

    private final ContractRepository contracts;
    private final ContractEvents events;
    private final TransactionTemplate tx;
    private final JdbcTemplate jdbc;
    private final boolean onStartup;
    private volatile Boolean hasContractVersion;
    private final ReentrantLock running = new ReentrantLock();
    private volatile boolean cancelled;

    public CatalogRepublisher(ContractRepository contracts, ContractEvents events, TransactionTemplate tx, JdbcTemplate jdbc,
                              @Value("${zcbe.events.republish-on-startup:false}") boolean onStartup) {
        this.contracts = contracts;
        this.events = events;
        this.tx = tx;
        this.jdbc = jdbc;
        this.onStartup = onStartup;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (onStartup) {
            Thread.ofVirtual().name("republish-on-startup").start(this::republishAll);
        }
    }

    /** Publishes every hotel; returns how many. */
    public int republishAll() {
        running.lock();
        try {
            return republishHotels(contracts.hotelIds());
        } finally {
            running.unlock();
        }
    }

    /**
     * Publishes the given hotels, one transaction each; returns how many were published. Skips the
     * ones deleted meanwhile; stops early if {@link #exclusively} asks it to.
     */
    public int republishHotels(List<Long> hotelIds) {
        running.lock();
        try {
            long t0 = System.nanoTime();
            int n = 0;
            int skipped = 0;
            for (long id : hotelIds) {
                if (cancelled) {
                    LOG.info("republish stopped after {} of {} hotels: the hotels are being rewritten", n, hotelIds.size());
                    return n;
                }
                try {
                    republish(id);
                    n++;
                } catch (RuntimeException e) {
                    if (exists(id)) {
                        throw e;
                    }
                    skipped++;
                    LOG.info("hotel {} was deleted while republishing: skipped", id);
                }
            }
            LOG.info("republished {} hotels in {} ms{}", n, (System.nanoTime() - t0) / 1_000_000,
                    skipped == 0 ? "" : " (" + skipped + " deleted meanwhile)");
            return n;
        } finally {
            running.unlock();
        }
    }

    /**
     * Runs work that rewrites the hotels with no republish in between: a running one stops after its
     * current hotel, and none starts until the work is done (a republish inside it runs normally).
     */
    public <T> T exclusively(Supplier<T> work) {
        cancelled = true;
        running.lock();
        try {
            cancelled = false;
            return work.get();
        } finally {
            running.unlock();
        }
    }

    /** True while a republish (or {@link #exclusively} work) holds the hotels. */
    public boolean busy() {
        return running.isLocked();
    }

    private boolean exists(long hotelId) {
        Integer n = jdbc.queryForObject("select count(*) from hotel where id = ?", Integer.class, hotelId);
        return n != null && n > 0;
    }

    /** Publishes one hotel's current contract in its own transaction; returns the event version. */
    public long republish(long hotelId) {
        Long v = tx.execute(status -> events.publishSnapshot(hotelId, contractVersion(hotelId)));
        return v == null ? 0 : v;
    }

    /**
     * The hotel's contract version if the write model tracks one ({@code hotel.contract_version},
     * added by the tariff editor's migration), else 0. Probed once, outside any transaction.
     */
    public long contractVersion(long hotelId) {
        if (hasContractVersion == null) {
            Integer cols = jdbc.queryForObject("select count(*) from information_schema.columns"
                    + " where lower(table_name) = 'hotel' and lower(column_name) = 'contract_version'", Integer.class);
            hasContractVersion = cols != null && cols > 0;
        }
        if (!hasContractVersion) {
            return 0;
        }
        Long v = jdbc.queryForObject("select contract_version from hotel where id = ?", Long.class, hotelId);
        return v == null ? 0 : v;
    }
}
