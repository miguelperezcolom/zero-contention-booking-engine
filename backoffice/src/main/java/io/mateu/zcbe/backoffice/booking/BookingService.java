package io.mateu.zcbe.backoffice.booking;

import io.mateu.zcbe.backoffice.events.ContractEvents;
import io.mateu.zcbe.backoffice.persistence.InventoryUsage;
import io.mateu.zcbe.backoffice.persistence.SnapshotCache;
import io.mateu.zcbe.core.Board;
import io.mateu.zcbe.core.CancellationBasis;
import io.mateu.zcbe.core.CancellationPenalty;
import io.mateu.zcbe.core.DeadlineFrom;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.HotelSnapshotBuilder.CancellationTier;
import io.mateu.zcbe.core.InventoryMode;
import io.mateu.zcbe.core.SearchRequest;
import io.mateu.zcbe.core.ValuationGrid;
import io.mateu.zcbe.core.Valuator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Pre-booking, booking and cancellation (phase 5): the write side's strongly consistent path. TEST
 * bookings only — see {@link TestBookings}.
 *
 * <ul>
 *   <li><b>prebook</b>: revalidates the option with the same engine the search nodes run
 *       ({@link Valuator} on the hotel's current projection, {@link SnapshotCache}), then, in one
 *       transaction, locks the stay's nights ({@link InventoryUsage}), checks
 *       {@code sold + held + rooms ≤ allotment} on every allotment night (free sale: no check; on request:
 *       no check, the booking then waits for the hotel), adds the hold and writes the inventory event to
 *       the outbox ({@link ContractEvents#usageChanged}), so the nodes stop offering the units within
 *       milliseconds of the commit. The hold lives {@code zcbe.booking.hold-ttl} (15 minutes); an
 *       EventConductor timer releases it ({@code zcbe-hold-expiry}).</li>
 *   <li><b>book</b>: turns the hold into a booking and starts the EventConductor saga
 *       ({@code zcbe-booking} / {@code zcbe-booking-on-request}); the steps are {@link #runStep}.</li>
 *   <li><b>cancel</b>: applies the plan's cancellation tiers, releases the units, emits the event.</li>
 * </ul>
 */
@Service
public class BookingService {

    private static final Logger LOG = LoggerFactory.getLogger(BookingService.class);
    public static final String[] BOARD_NAMES = {"Room only", "Bed and breakfast", "Half board", "Full board"};

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final SnapshotCache snapshots;
    private final InventoryUsage usage;
    private final ContractEvents events;
    private final Duration holdTtl;
    private final int maxLiveHolds;
    private Clock clock = Clock.systemUTC();
    private SagaStarter sagas;

    public BookingService(JdbcTemplate jdbc, TransactionTemplate tx, SnapshotCache snapshots, InventoryUsage usage,
                          ContractEvents events, @Value("${zcbe.booking.hold-ttl:PT15M}") Duration holdTtl,
                          @Value("${zcbe.booking.max-live-holds:0}") int maxLiveHolds) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.snapshots = snapshots;
        this.usage = usage;
        this.events = events;
        this.holdTtl = holdTtl;
        this.maxLiveHolds = maxLiveHolds;
    }

    /** Wired by {@link SagaStarter} itself (it depends on this service). */
    void sagas(SagaStarter sagas) {
        this.sagas = sagas;
    }

    /** For tests: the clock that decides "today" and the hold expiry. */
    public void clock(Clock clock) {
        this.clock = clock;
    }

    // ================================================================ prebook

    /** The option revalidated by the engine: the grid, plus what the hold needs to know. */
    private record Checked(SnapshotCache.Base base, ValuationGrid grid, int bookingDay, int d0) {
    }

    private Checked check(SnapshotCache.Base base, RateId r) {
        HotelSnapshot h = base.snapshot();
        int today = (int) LocalDate.now(clock).toEpochDay();
        int bookingDay = Math.max(r.bookingDay(), today);   // never price as if booked in the past
        SearchRequest req = r.request(h.destinationId(), bookingDay);
        ValuationGrid g = new ValuationGrid();
        if (!Valuator.valuate(base.catalog(), 0, r.plan(), r.room(), r.board(), req, g)) {
            throw new BookingException(409, "option no longer available (prices, restrictions, stop sales or closures changed)");
        }
        return new Checked(base, g, bookingDay, r.checkIn() - h.firstDay());
    }

    /** Units still free per allotment night after the hold, or a 409. Free sale / on request nights are not checked. */
    private static void checkCapacity(HotelSnapshot h, RateId r, int room, int d0, InventoryUsage.Nights locked) {
        for (int i = 0; i < r.nights(); i++) {
            if (h.inventoryMode(room, d0 + i) != InventoryMode.ALLOTMENT) {
                continue;
            }
            int allotment = h.allotment(room, d0 + i);
            if (locked.sold()[i] + locked.held()[i] + r.rooms() > allotment) {
                throw new BookingException(409, "sold out: no units left on " + LocalDate.ofEpochDay(r.checkIn() + i));
            }
        }
    }

    public Map<String, Object> prebook(String rateId, Long expectedTotalCents) {
        RateId r = RateId.parse(rateId);
        SnapshotCache.Base base = snapshots.get(r.hotelId());   // outside the transaction: a miss projects the hotel
        if (base == null) {
            throw new BookingException(404, "unknown hotel");
        }
        Checked first = check(base, r);
        checkLiveHolds();
        String holdId = UUID.randomUUID().toString();
        String reference = TestBookings.reference();
        Instant now = clock.instant();
        Instant expires = now.plus(holdTtl);
        Checked done = tx.execute(s -> {
            int sold = first.grid().room();             // the room the guest gets (an upgrade offer may change it)
            String room = base.roomCodes().get(sold);
            LocalDate from = LocalDate.ofEpochDay(r.checkIn());
            InventoryUsage.Nights locked = usage.lockNights(r.hotelId(), room, from, r.nights());
            checkCapacity(base.snapshot(), r, sold, first.d0(), locked);
            usage.add(r.hotelId(), room, from, r.nights(), 0, r.rooms());
            SnapshotCache.Base current = events.usageChanged(r.hotelId());   // hotel row locked from here to commit
            Checked c = first;
            if (current.writeRev() != base.writeRev()) {
                // the contract or the inventory changed since the check: check again against what commits
                c = check(current, r);
                if (c.grid().room() != sold) {
                    throw new BookingException(409, "the option changed while booking: search again");
                }
                checkCapacity(current.snapshot(), r, sold, c.d0(), locked);
            }
            insertHold(holdId, reference, rateId, r, c, now, expires);
            return c;
        });
        if (sagas != null) {
            sagas.holdCreated(holdId, expires);
        }
        ValuationGrid g = done.grid();
        boolean changed = expectedTotalCents != null && expectedTotalCents != g.totalCents();
        Map<String, Object> rs = header();
        rs.put("holdId", holdId);
        rs.put("status", "HELD");
        rs.put("expiresAt", expires.toString());
        rs.put("holdSeconds", holdTtl.toSeconds());
        rs.put("priceChanged", changed);
        if (changed) {
            rs.put("previousTotal", money(expectedTotalCents));
        }
        option(rs, done.base(), r.plan(), g.room(), g.board(), r.checkIn(), r.nights(), r.rooms(), r.adults(),
                r.childAgesCsv(), g.onRequest(), tiers(done.base().snapshot(), r.plan()));
        rs.put("refundable", g.refundable());
        rs.put("net", money(g.netCents()));
        rs.put("selling", money(g.sellingCents()));
        rs.put("tax", money(g.taxCents()));
        rs.put("total", money(g.totalCents()));
        return rs;
    }

    /**
     * Global cap on unexpired holds ({@code zcbe.booking.max-live-holds}, 0 = off): on a public demo it bounds
     * how much inventory anyone can take at once. Counted without a lock, so concurrent prebooks may pass
     * it by a few; it is a guard, not an invariant.
     */
    private void checkLiveHolds() {
        if (maxLiveHolds <= 0) {
            return;
        }
        Integer live = jdbc.queryForObject("select count(*) from booking where status = 'HELD' and expires_at > ?",
                Integer.class, Timestamp.from(clock.instant()));
        if (live != null && live >= maxLiveHolds) {
            throw new BookingException(503, "too many test holds in progress right now (" + maxLiveHolds
                    + "): try again in a few minutes");
        }
    }

    private void insertHold(String holdId, String reference, String rateId, RateId r, Checked c, Instant now, Instant expires) {
        SnapshotCache.Base b = c.base();
        ValuationGrid g = c.grid();
        StringBuilder nightUnits = new StringBuilder();
        for (int n = 0; n < g.nights(); n++) {
            nightUnits.append(n == 0 ? "" : ",").append(g.nightUnits(n));
        }
        jdbc.update("insert into booking (hold_id, reference, status, rate_id, hotel_id, hotel_name, contract_version, plan_idx,"
                        + " plan_code, plan_name, room_idx, room_code, room_name, board, check_in, nights, booking_day, rooms, channel,"
                        + " market, adults, child_ages, on_request, net_cents, selling_cents, tax_cents, total_cents, currency,"
                        + " night_units, cancellation, created_at, expires_at)"
                        + " values (?, ?, 'HELD', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                holdId, reference, rateId, r.hotelId(), b.hotelName(), b.contractVersion(), r.plan(), b.planCodes().get(r.plan()),
                b.planNames().get(r.plan()), g.room(), b.roomCodes().get(g.room()), b.roomNames().get(g.room()),
                Board.values()[g.board()].name(), Date.valueOf(LocalDate.ofEpochDay(r.checkIn())), r.nights(),
                Date.valueOf(LocalDate.ofEpochDay(c.bookingDay())), r.rooms(), r.channel(), r.market(), r.adults(),
                r.childAgesCsv(), g.onRequest(), g.netCents(), g.sellingCents(), g.taxCents(), g.totalCents(),
                b.snapshot().currency(), nightUnits.toString(), encodeTiers(tiers(b.snapshot(), r.plan())),
                Timestamp.from(now), Timestamp.from(expires));
    }

    /** Releases a hold before it expires (the guest changed their mind). */
    public Map<String, Object> releaseHold(String holdId) {
        Map<String, Object> b = tx.execute(s -> {
            Map<String, Object> row = lockByHold(holdId);
            if ("HELD".equals(row.get("status"))) {
                releaseUnits(row, "EXPIRED", "released by the client");
                step(row, "release-hold", "DONE", "released by the client before expiry");
            }
            return lockByHold(holdId);
        });
        return view(b);
    }

    // ================================================================ book

    public Map<String, Object> book(String holdId, String holderName, String holderEmail) {
        String name = TestBookings.validName(holderName);
        String email = TestBookings.validEmail(holderEmail);
        if (sagas == null || !sagas.enabled()) {
            throw new BookingException(503, "booking saga not configured (zcbe.eventconductor.url): EventConductor must run");
        }
        Map<String, Object> b = tx.execute(s -> {
            Map<String, Object> row = lockByHold(holdId);
            String status = (String) row.get("status");
            if ("HELD".equals(status) && instant(row, "expires_at").isBefore(clock.instant())) {
                releaseUnits(row, "EXPIRED", "hold expired before booking");
                step(row, "book", "REFUSED", "hold expired");
                return null;
            }
            if ("EXPIRED".equals(status)) {
                throw new BookingException(410, "hold expired or released: prebook again");
            }
            if (!"HELD".equals(status)) {
                throw new BookingException(409, "hold is " + status.toLowerCase() + ", not bookable");
            }
            String definition = Boolean.TRUE.equals(row.get("on_request")) ? SagaStarter.BOOKING_ON_REQUEST : SagaStarter.BOOKING;
            jdbc.update("update booking set status = 'BOOKING', holder_name = ?, holder_email = ?, booked_at = ?,"
                            + " saga_definition = ?, saga_start = 'PENDING', saga_state = 'starting' where id = ?",
                    name, email, Timestamp.from(clock.instant()), definition, row.get("id"));
            step(row, "book", "DONE", "saga " + definition + " requested");
            return lockByHold(holdId);
        });
        if (b == null) {
            throw new BookingException(410, "hold expired: prebook again");
        }
        sagas.bookingRequested(((Number) b.get("id")).longValue());
        return view(b);
    }

    // ================================================================ cancel

    public Map<String, Object> cancel(String reference, LocalDate cancelDay) {
        Map<String, Object> b = tx.execute(s -> {
            Map<String, Object> row = lockByReference(reference);
            String status = (String) row.get("status");
            if ("CANCELLED".equals(status)) {
                return row;   // idempotent
            }
            if (!"CONFIRMED".equals(status)) {
                throw new BookingException(409, "booking is " + status.toLowerCase() + ": only a confirmed booking can be cancelled");
            }
            long selling = ((Number) row.get("selling_cents")).longValue();
            long penalty = CancellationPenalty.cents(decodeTiers((String) row.get("cancellation")),
                    (int) date(row, "check_in").toEpochDay(), (int) date(row, "booking_day").toEpochDay(),
                    (int) cancelDay.toEpochDay(), selling, longs((String) row.get("night_units")));
            releaseUnits(row, "CANCELLED", null);
            jdbc.update("update booking set cancelled_at = ?, penalty_cents = ? where id = ?",
                    Timestamp.from(clock.instant()), penalty, row.get("id"));
            step(row, "cancel", "DONE", "penalty " + penalty + " cents (simulated, nothing is charged)");
            return lockByReference(reference);
        });
        return view(b);
    }

    public Map<String, Object> cancel(String reference) {
        return cancel(reference, LocalDate.now(clock));
    }

    // ================================================================ saga steps (EventConductor workers)

    /** What a worker reports back to the orchestrator. */
    public record StepResult(boolean ok, boolean nonRetryable, String message, Map<String, String> variables) {
        static StepResult ok(String message) {
            return new StepResult(true, false, message, Map.of());
        }

        static StepResult fail(String message, boolean nonRetryable) {
            return new StepResult(false, nonRetryable, message, Map.of());
        }
    }

    /**
     * Runs one step of a booking saga or of a hold-expiry process. Idempotent (Kafka delivery is at
     * least once): every step checks the booking's state under its row lock before acting.
     */
    public StepResult runStep(String stepId, Map<String, String> vars) {
        try {
            return switch (stepId) {
                case "expire-hold" -> expireHold(vars.get("holdId"));
                case "expire-overdue" -> StepResult.ok(expireOverdue(Duration.ZERO) + " expired hold(s) released");
                case "confirm-hold" -> confirmHold(vars.get("bookingRef"));
                case "charge" -> charge(vars.get("bookingRef"), vars.get("hotelDecision"));
                case "send-confirmation" -> sendConfirmation(vars.get("bookingRef"));
                case "release-booking" -> releaseBooking(vars.get("bookingRef"));
                case "refund" -> refund(vars.get("bookingRef"));
                default -> StepResult.fail("unknown step " + stepId, true);
            };
        } catch (BookingException e) {
            return StepResult.fail(e.getMessage(), e.status() < 500);
        }
    }

    StepResult expireHold(String holdId) {
        return tx.execute(s -> {
            if (jdbc.queryForObject("select count(*) from booking where hold_id = ?", Integer.class, holdId) == 0) {
                return StepResult.ok("hold not found (demo reset?): nothing to release");
            }
            Map<String, Object> row = lockByHold(holdId);
            if (!"HELD".equals(row.get("status"))) {
                return StepResult.ok("hold already " + row.get("status") + ": nothing to release");
            }
            Instant expires = instant(row, "expires_at");
            if (clock.instant().isBefore(expires.minusSeconds(2))) {
                return StepResult.fail("hold not expired yet (" + expires + ")", false);
            }
            releaseUnits(row, "EXPIRED", "hold expired");
            step(row, "expire-hold", "DONE", "hold expired: units released");
            return StepResult.ok("hold released");
        });
    }

    StepResult confirmHold(String reference) {
        return tx.execute(s -> {
            Map<String, Object> row = lockByReference(reference);
            String units = unitsState(row);
            if ("SOLD".equals(units)) {
                return StepResult.ok("already confirmed");
            }
            if (!"BOOKING".equals(row.get("status")) || !"HELD".equals(units)) {
                return StepResult.fail("booking is " + row.get("status") + ": cannot confirm its hold", true);
            }
            int rooms = ((Number) row.get("rooms")).intValue();
            LocalDate from = date(row, "check_in");
            int nights = ((Number) row.get("nights")).intValue();
            long hotelId = ((Number) row.get("hotel_id")).longValue();
            usage.lockNights(hotelId, (String) row.get("room_code"), from, nights);
            usage.add(hotelId, (String) row.get("room_code"), from, nights, rooms, -rooms);   // held -> sold: availability unchanged, no event
            boolean onRequest = Boolean.TRUE.equals(row.get("on_request"));
            jdbc.update("update booking set units = 'SOLD', saga_state = ?, status = ? where id = ?",
                    onRequest ? "waiting for the hotel" : "confirm-hold done", onRequest ? "PENDING_HOTEL" : "BOOKING", row.get("id"));
            step(row, "confirm-hold", "DONE", "held -> sold");
            return StepResult.ok("held -> sold");
        });
    }

    StepResult charge(String reference, String hotelDecision) {
        return tx.execute(s -> {
            Map<String, Object> row = lockByReference(reference);
            if (row.get("payment_ref") != null) {
                return StepResult.ok("already charged (simulated)");
            }
            if (Boolean.TRUE.equals(row.get("on_request"))) {
                if (!"CONFIRMED".equalsIgnoreCase(hotelDecision)) {
                    jdbc.update("update booking set failure_reason = ?, saga_state = 'rejected by the hotel' where id = ?",
                            "REJECTED_BY_HOTEL", row.get("id"));
                    step(row, "charge", "FAILED", "the hotel rejected the request");
                    return StepResult.fail("REJECTED_BY_HOTEL", true);
                }
                jdbc.update("update booking set status = 'BOOKING' where id = ?", row.get("id"));
            }
            if (TestBookings.declines((String) row.get("holder_name"))) {
                jdbc.update("update booking set failure_reason = ?, saga_state = 'payment declined' where id = ?",
                        "PAYMENT_DECLINED (simulated: the holder name asks for a decline)", row.get("id"));
                step(row, "charge", "FAILED", "simulated decline");
                return StepResult.fail("PAYMENT_DECLINED (simulated)", true);
            }
            String paymentRef = "SIM-" + reference.substring(5);
            jdbc.update("update booking set payment_ref = ?, saga_state = 'charged (simulated)' where id = ?", paymentRef, row.get("id"));
            step(row, "charge", "DONE", "simulated charge " + row.get("total_cents") + " cents, nothing is charged");
            return StepResult.ok("charged (simulated)");
        });
    }

    StepResult sendConfirmation(String reference) {
        return tx.execute(s -> {
            Map<String, Object> row = lockByReference(reference);
            if ("CONFIRMED".equals(row.get("status"))) {
                return StepResult.ok("already confirmed");
            }
            if (!"BOOKING".equals(row.get("status"))) {
                return StepResult.fail("booking is " + row.get("status"), true);
            }
            String text = confirmationText(row);
            jdbc.update("update booking set status = 'CONFIRMED', confirmation_text = ?, finished_at = ?,"
                    + " saga_state = 'confirmed' where id = ?", text, Timestamp.from(clock.instant()), row.get("id"));
            step(row, "send-confirmation", "DONE", "confirmation stored (never sent)");
            return StepResult.ok("confirmation stored");
        });
    }

    StepResult releaseBooking(String reference) {
        return tx.execute(s -> {
            Map<String, Object> row = lockByReference(reference);
            if ("NONE".equals(unitsState(row))) {
                return StepResult.ok("nothing to release");
            }
            String reason = (String) row.get("failure_reason");
            String status = reason != null && reason.startsWith("REJECTED") ? "REJECTED" : "FAILED";
            releaseUnits(row, status, reason == null ? "saga compensated" : reason);
            jdbc.update("update booking set finished_at = ?, saga_state = 'compensated' where id = ?",
                    Timestamp.from(clock.instant()), row.get("id"));
            step(row, "release-booking", "DONE", "units released (compensation)");
            return StepResult.ok("units released");
        });
    }

    StepResult refund(String reference) {
        return tx.execute(s -> {
            Map<String, Object> row = lockByReference(reference);
            step(row, "refund", "DONE", "simulated refund of " + row.get("payment_ref"));
            return StepResult.ok("refunded (simulated)");
        });
    }

    /** Releases the units a booking takes (held or sold) and emits the inventory event. Call with the row locked. */
    private void releaseUnits(Map<String, Object> row, String newStatus, String reason) {
        String units = unitsState(row);
        long hotelId = ((Number) row.get("hotel_id")).longValue();
        if (!"NONE".equals(units)) {
            int rooms = ((Number) row.get("rooms")).intValue();
            LocalDate from = date(row, "check_in");
            int nights = ((Number) row.get("nights")).intValue();
            String room = (String) row.get("room_code");
            usage.lockNights(hotelId, room, from, nights);
            if ("SOLD".equals(units)) {
                usage.add(hotelId, room, from, nights, -rooms, 0);
            } else {
                usage.add(hotelId, room, from, nights, 0, -rooms);
            }
        }
        jdbc.update("update booking set status = ?, units = 'NONE', failure_reason = coalesce(?, failure_reason) where id = ?",
                newStatus, reason, row.get("id"));
        if (!"NONE".equals(units)) {
            events.usageChanged(hotelId);
        }
    }

    // ================================================================ on request: the hotel decides

    /** Delivers the hotel's decision to the waiting saga (backoffice "Confirm" / "Reject"). */
    public void hotelDecision(String reference, boolean confirmed) {
        Map<String, Object> row = byReference(reference);
        if (!"PENDING_HOTEL".equals(row.get("status"))) {
            throw new BookingException(409, "booking " + reference + " is not waiting for the hotel (" + row.get("status") + ")");
        }
        if (sagas == null || !sagas.enabled()) {
            throw new BookingException(503, "EventConductor not configured");
        }
        sagas.hotelDecision(reference, confirmed ? "CONFIRMED" : "REJECTED");
        tx.executeWithoutResult(s -> step(row, "hotel-decision", "SENT", confirmed ? "confirmed by the hotel" : "rejected by the hotel"));
    }

    // ================================================================ sweeper (safety net for lost timers)

    /** Releases holds expired more than {@code grace} ago; returns how many. */
    public int expireOverdue(Duration grace) {
        List<String> due = jdbc.queryForList("select hold_id from booking where status = 'HELD' and expires_at < ? order by id limit 500",
                String.class, Timestamp.from(clock.instant().minus(grace)));
        int n = 0;
        for (String holdId : due) {
            if (expireHold(holdId).ok()) {
                n++;
            }
        }
        return n;
    }

    // ================================================================ read

    public Map<String, Object> viewByReference(String reference) {
        return view(byReference(reference));
    }

    public Map<String, Object> viewByHold(String holdId) {
        List<Map<String, Object>> rows = jdbc.queryForList("select * from booking where hold_id = ?", holdId);
        if (rows.isEmpty()) {
            throw new BookingException(404, "unknown hold");
        }
        return view(rows.get(0));
    }

    public List<Map<String, Object>> steps(long bookingId) {
        return jdbc.queryForList("select step, outcome, detail, happened_at from booking_step where booking_id = ? order by id", bookingId);
    }

    Map<String, Object> view(Map<String, Object> b) {
        Map<String, Object> rs = header();
        String status = (String) b.get("status");
        boolean booked = !"HELD".equals(status) && !"EXPIRED".equals(status);
        if (booked) {
            rs.put("bookingId", b.get("reference"));
        }
        rs.put("holdId", b.get("hold_id"));
        rs.put("status", status);
        rs.put("expiresAt", instant(b, "expires_at").toString());
        if (b.get("saga_state") != null) {
            rs.put("sagaState", b.get("saga_state"));
        }
        if (b.get("failure_reason") != null) {
            rs.put("failureReason", b.get("failure_reason"));
        }
        if (b.get("holder_name") != null) {
            Map<String, Object> holder = new LinkedHashMap<>();
            holder.put("name", b.get("holder_name"));
            if (b.get("holder_email") != null) {
                holder.put("email", b.get("holder_email"));
            }
            rs.put("holder", holder);
        }
        CancellationTier[] tiers = decodeTiers((String) b.get("cancellation"));
        rs.put("hotelId", ((Number) b.get("hotel_id")).longValue());
        rs.put("hotelName", b.get("hotel_name"));
        rs.put("planId", ((Number) b.get("plan_idx")).intValue());
        rs.put("planName", b.get("plan_name"));
        rs.put("roomId", b.get("room_code"));
        rs.put("roomName", b.get("room_name"));
        rs.put("boardId", b.get("board"));
        rs.put("boardName", BOARD_NAMES[Board.valueOf((String) b.get("board")).ordinal()]);
        LocalDate checkIn = date(b, "check_in");
        int nights = ((Number) b.get("nights")).intValue();
        rs.put("checkin", checkIn.toString());
        rs.put("checkout", checkIn.plusDays(nights).toString());
        rs.put("rooms", ((Number) b.get("rooms")).intValue());
        rs.put("occupancy", occupancy(((Number) b.get("adults")).intValue(), (String) b.get("child_ages")));
        rs.put("onRequest", Boolean.TRUE.equals(b.get("on_request")));
        rs.put("refundable", refundable(tiers));
        rs.put("cancellation", tiersJson(tiers));
        rs.put("net", money(((Number) b.get("net_cents")).longValue()));
        rs.put("selling", money(((Number) b.get("selling_cents")).longValue()));
        rs.put("tax", money(((Number) b.get("tax_cents")).longValue()));
        rs.put("total", money(((Number) b.get("total_cents")).longValue()));
        if (b.get("penalty_cents") != null) {
            long penalty = ((Number) b.get("penalty_cents")).longValue();
            rs.put("cancellationFee", money(penalty));
            rs.put("refund", money(((Number) b.get("total_cents")).longValue() - penalty));
        }
        if (b.get("confirmation_text") != null) {
            rs.put("confirmation", b.get("confirmation_text"));
        }
        return rs;
    }

    private void option(Map<String, Object> rs, SnapshotCache.Base b, int plan, int room, int board, int checkIn, int nights,
                        int rooms, int adults, String childAges, boolean onRequest, CancellationTier[] tiers) {
        rs.put("hotelId", b.hotelId());
        rs.put("hotelName", b.hotelName());
        rs.put("planId", plan);
        rs.put("planName", b.planNames().get(plan));
        rs.put("roomId", b.roomCodes().get(room));
        rs.put("roomName", b.roomNames().get(room));
        rs.put("boardId", Board.values()[board].name());
        rs.put("boardName", BOARD_NAMES[board]);
        rs.put("checkin", LocalDate.ofEpochDay(checkIn).toString());
        rs.put("checkout", LocalDate.ofEpochDay(checkIn + nights).toString());
        rs.put("rooms", rooms);
        rs.put("occupancy", occupancy(adults, childAges));
        rs.put("onRequest", onRequest);
        rs.put("cancellation", tiersJson(tiers));
    }

    static Map<String, Object> header() {
        Map<String, Object> rs = new LinkedHashMap<>();
        rs.put("test", true);
        rs.put("notice", TestBookings.NOTICE);
        return rs;
    }

    private String confirmationText(Map<String, Object> b) {
        LocalDate in = date(b, "check_in");
        int nights = ((Number) b.get("nights")).intValue();
        return "TEST BOOKING — " + TestBookings.NOTICE + "\n"
                + "Reference: " + b.get("reference") + " (test reference, not valid at any hotel)\n"
                + "Guest (fictional): " + b.get("holder_name") + "\n"
                + "Hotel (fictional): " + b.get("hotel_name") + "\n"
                + "Room: " + b.get("room_name") + ", " + BOARD_NAMES[Board.valueOf((String) b.get("board")).ordinal()]
                + ", rate " + b.get("plan_name") + "\n"
                + "Stay: " + in + " to " + in.plusDays(nights) + " (" + nights + " nights), " + b.get("rooms") + " room(s)\n"
                + "Total: " + money(((Number) b.get("total_cents")).longValue()).get("amount") + " " + b.get("currency")
                + " (simulated, nothing was charged)\n"
                + "This confirmation is stored by the demo backoffice only; it is never emailed.";
    }

    // ================================================================ rows

    private Map<String, Object> lockByHold(String holdId) {
        List<Map<String, Object>> rows = jdbc.queryForList("select * from booking where hold_id = ? for update", holdId);
        if (rows.isEmpty()) {
            throw new BookingException(404, "unknown hold");
        }
        return rows.get(0);
    }

    private Map<String, Object> lockByReference(String reference) {
        List<Map<String, Object>> rows = jdbc.queryForList("select * from booking where reference = ? for update", reference);
        if (rows.isEmpty()) {
            throw new BookingException(404, "unknown booking");
        }
        return rows.get(0);
    }

    Map<String, Object> byReference(String reference) {
        List<Map<String, Object>> rows = jdbc.queryForList("select * from booking where reference = ?", reference);
        if (rows.isEmpty()) {
            throw new BookingException(404, "unknown booking");
        }
        return rows.get(0);
    }

    private void step(Map<String, Object> row, String step, String outcome, String detail) {
        jdbc.update("insert into booking_step (booking_id, step, outcome, detail, happened_at) values (?, ?, ?, ?, ?)",
                row.get("id"), step, outcome, detail, Timestamp.from(clock.instant()));
    }

    private static String unitsState(Map<String, Object> row) {
        return (String) row.get("units");
    }

    // ================================================================ helpers

    static CancellationTier[] tiers(HotelSnapshot h, int plan) {
        CancellationTier[] t = new CancellationTier[h.cancellationTiers(plan)];
        for (int i = 0; i < t.length; i++) {
            t[i] = h.cancellationTier(plan, i);
        }
        return t;
    }

    static String encodeTiers(CancellationTier[] tiers) {
        StringBuilder sb = new StringBuilder();
        for (CancellationTier t : tiers) {
            sb.append(sb.isEmpty() ? "" : ";").append(t.from()).append(':').append(t.days()).append(':').append(t.date())
                    .append(':').append(t.basis()).append(':').append(t.value());
        }
        return sb.toString();
    }

    static CancellationTier[] decodeTiers(String s) {
        if (s == null || s.isBlank()) {
            return new CancellationTier[0];
        }
        String[] parts = s.split(";");
        CancellationTier[] t = new CancellationTier[parts.length];
        for (int i = 0; i < parts.length; i++) {
            String[] f = parts[i].split(":");
            t[i] = new CancellationTier(DeadlineFrom.valueOf(f[0]), Integer.parseInt(f[1]), Integer.parseInt(f[2]),
                    CancellationBasis.valueOf(f[3]), Integer.parseInt(f[4]));
        }
        return t;
    }

    private static boolean refundable(CancellationTier[] tiers) {
        for (CancellationTier t : tiers) {
            if (t.from() == DeadlineFrom.BOOKING && t.days() == 0 && t.basis() == CancellationBasis.FULL) {
                return false;
            }
        }
        return true;
    }

    private static List<Map<String, Object>> tiersJson(CancellationTier[] tiers) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (CancellationTier t : tiers) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("deadlineFrom", t.from().name());
            m.put("days", t.days());
            if (t.from() == DeadlineFrom.ABSOLUTE) {
                m.put("date", LocalDate.ofEpochDay(t.date()).toString());
            }
            m.put("basis", t.basis().name());
            m.put("value", t.value());
            list.add(m);
        }
        return list;
    }

    private static String occupancy(int adults, String childAges) {
        return childAges == null || childAges.isBlank() ? String.valueOf(adults) : adults + "-" + childAges.replace(',', '-');
    }

    static Map<String, Object> money(long cents) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("cents", cents);
        m.put("amount", BigDecimal.valueOf(cents, 2));
        m.put("currency", "EUR");
        return m;
    }

    private static long[] longs(String csv) {
        if (csv == null || csv.isBlank()) {
            return new long[0];
        }
        String[] p = csv.split(",");
        long[] v = new long[p.length];
        for (int i = 0; i < p.length; i++) {
            v[i] = Long.parseLong(p[i]);
        }
        return v;
    }

    private static LocalDate date(Map<String, Object> row, String column) {
        Object v = row.get(column);
        return v instanceof Date d ? d.toLocalDate() : LocalDate.parse(v.toString());
    }

    private static Instant instant(Map<String, Object> row, String column) {
        Object v = row.get(column);
        return v instanceof Timestamp t ? t.toInstant() : Instant.parse(v.toString());
    }
}
