package io.mateu.zcbe.backoffice.booking;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Starts the EventConductor processes of the bookings, after the commit that needs them:
 * <ul>
 *   <li>{@value #HOLD_EXPIRY} per hold (business key = hold id): a TIMER until {@code expiresAt}, then the
 *       {@code expire-hold} worker releases the units if the hold was not booked;</li>
 *   <li>{@value #BOOKING} / {@value #BOOKING_ON_REQUEST} per booking (business key = reference): the saga.</li>
 * </ul>
 * A start is attempted right after the commit (on a small pool, so the API call that committed does not
 * wait for the orchestrator) and retried every {@code zcbe.booking.retry-ms} while the row still says
 * PENDING: the start is idempotent on the business key, so a retry never starts a second process.
 *
 * <p>Safety net: a sweeper releases holds whose expiry passed more than {@code zcbe.booking.sweeper-grace}
 * ago (default 2 minutes) — only a lost timer leaves one behind. Without EventConductor
 * ({@code zcbe.eventconductor.url} empty) the sweeper is the only expiry mechanism (grace 0) and booking
 * answers 503: the saga is never replaced silently.
 */
@Component
public class SagaStarter implements SmartLifecycle {

    public static final String HOLD_EXPIRY = "zcbe-hold-expiry";
    public static final String BOOKING = "zcbe-booking";
    public static final String BOOKING_ON_REQUEST = "zcbe-booking-on-request";
    public static final String HOTEL_DECISION = "zcbe-hotel-decision";

    private static final Logger LOG = LoggerFactory.getLogger(SagaStarter.class);

    private final BookingService bookings;
    private final JdbcTemplate jdbc;
    private final EventConductorClient client;
    private final long retryMs;
    private final Duration grace;
    private final ExecutorService starts = Executors.newFixedThreadPool(8, Thread.ofVirtual().name("saga-start-", 0).factory());
    private ScheduledExecutorService timer;
    private volatile boolean running;

    public SagaStarter(BookingService bookings, JdbcTemplate jdbc,
                       @Value("${zcbe.eventconductor.url:}") String url,
                       @Value("${zcbe.eventconductor.user:admin}") String user,
                       @Value("${zcbe.eventconductor.password:zcbe-local}") String password,
                       @Value("${zcbe.eventconductor.api-key:zcbe-local}") String apiKey,
                       @Value("${zcbe.booking.retry-ms:5000}") long retryMs,
                       @Value("${zcbe.booking.sweeper-grace:PT2M}") Duration grace) {
        this.bookings = bookings;
        this.jdbc = jdbc;
        this.client = url == null || url.isBlank() ? null : new EventConductorClient(url, user, password, apiKey);
        this.retryMs = retryMs;
        this.grace = client == null ? Duration.ZERO : grace;
        bookings.sagas(this);
    }

    public boolean enabled() {
        return client != null;
    }

    public EventConductorClient client() {
        return client;
    }

    void holdCreated(String holdId, Instant expiresAt) {
        if (client != null) {
            starts.execute(() -> startHoldTimer(holdId, expiresAt));
        }
    }

    void bookingRequested(long bookingId) {
        if (client != null) {
            starts.execute(() -> startBooking(bookingId));
        }
    }

    void hotelDecision(String reference, String decision) {
        try {
            client.message(HOTEL_DECISION, reference, Map.of("hotelDecision", decision));
        } catch (Exception e) {
            throw new BookingException(502, "EventConductor did not take the decision: " + e.getMessage());
        }
    }

    private void startHoldTimer(String holdId, Instant expiresAt) {
        try {
            client.start(HOLD_EXPIRY, holdId, Map.of("holdId", holdId, "expiresAt", expiresAt.toString()));
            jdbc.update("update booking set hold_timer = 'STARTED' where hold_id = ?", holdId);
        } catch (Exception e) {
            LOG.warn("hold timer {} not started yet: {}", holdId, e.toString());
        }
    }

    private void startBooking(long bookingId) {
        Map<String, Object> b = jdbc.queryForMap("select reference, saga_definition from booking where id = ?", bookingId);
        String reference = (String) b.get("reference");
        try {
            String processId = client.start((String) b.get("saga_definition"), reference, Map.of("bookingRef", reference));
            jdbc.update("update booking set saga_start = 'STARTED', saga_process_id = ?,"
                    + " saga_state = case when saga_state = 'starting' then 'started' else saga_state end where id = ?", processId, bookingId);
        } catch (Exception e) {
            LOG.warn("saga {} not started yet: {}", reference, e.toString());
        }
    }

    private void tick() {
        try {
            Timestamp before = Timestamp.from(Instant.now().minusMillis(retryMs));
            if (client != null) {
                List<Map<String, Object>> holds = jdbc.queryForList("select hold_id, expires_at from booking where hold_timer = 'PENDING'"
                        + " and status = 'HELD' and created_at < ? order by id limit 200", before);
                for (Map<String, Object> h : holds) {
                    startHoldTimer((String) h.get("hold_id"), ((Timestamp) h.get("expires_at")).toInstant());
                }
                List<Long> sagas = jdbc.queryForList("select id from booking where saga_start = 'PENDING' and booked_at < ?"
                        + " order by id limit 200", Long.class, before);
                sagas.forEach(this::startBooking);
            }
            int released = bookings.expireOverdue(grace);
            if (released > 0) {
                LOG.info("sweeper released {} expired hold(s) (grace {})", released, grace);
            }
        } catch (RuntimeException e) {
            LOG.warn("saga starter: {}", e.toString());
        }
    }

    @Override
    public void start() {
        timer = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("saga-starter").factory());
        timer.scheduleWithFixedDelay(this::tick, retryMs, retryMs, TimeUnit.MILLISECONDS);
        running = true;
        if (client == null) {
            LOG.warn("EventConductor not configured (zcbe.eventconductor.url): holds expire through the sweeper only,"
                    + " and booking answers 503");
        } else {
            LOG.info("booking sagas on EventConductor at {}", client.baseUrl());
        }
    }

    @Override
    public void stop() {
        running = false;
        if (timer != null) {
            timer.shutdownNow();
        }
        starts.shutdownNow();
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
