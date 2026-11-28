package io.mateu.zcbe.backoffice;

import io.mateu.zcbe.backoffice.booking.BookingException;
import io.mateu.zcbe.backoffice.booking.BookingService;
import io.mateu.zcbe.backoffice.booking.TestBookings;
import io.mateu.zcbe.backoffice.events.ContractEvents;
import io.mateu.zcbe.backoffice.events.Outbox;
import io.mateu.zcbe.backoffice.inventory.InventoryCalendar;
import io.mateu.zcbe.backoffice.persistence.SnapshotCache;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.InventoryMode;
import io.mateu.zcbe.core.SnapshotCodec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pre-booking, the saga steps and cancellation against the write model (H2): holds take units and
 * emit the inventory event, sold out is refused, expiry / compensation / cancellation give the units
 * back. The saga steps are called the way the EventConductor workers call them; the orchestrator itself
 * is exercised by the end-to-end run (docs/results/JOURNAL.md, phase 5).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "zcbe.eventconductor.url=http://127.0.0.1:9")   // "configured" but unreachable: starts just fail and retry
class BookingServiceTest extends BookingTestBase {

    @Test
    void prebookHoldsUnitsAndTellsTheSearchNodes() {
        String rate = rateId(checkIn, nights);
        Map<String, Object> rs = bookings.prebook(rate, null);
        assertEquals(true, rs.get("test"));
        assertEquals(TestBookings.NOTICE, rs.get("notice"));
        assertEquals("HELD", rs.get("status"));
        assertEquals(false, rs.get("priceChanged"));
        assertEquals(900L, rs.get("holdSeconds"));
        assertEquals(1, used(checkIn));
        assertEquals(1, used(checkIn.plusDays(2)));
        assertEquals(0, used(checkIn.plusDays(3)), "checkout day is not taken");
        assertEquals(1, published(checkIn), "allotment 2 - 1 held");
    }

    @Test
    void priceChangeIsReported() {
        String rate = rateId(checkIn, nights);
        Map<String, Object> rs = bookings.prebook(rate, 1L);
        assertEquals(true, rs.get("priceChanged"));
        assertEquals(1L, ((Map<?, ?>) rs.get("previousTotal")).get("cents"));
    }

    @Test
    void theLastUnitsCannotBeOversold() {
        String rate = rateId(checkIn, nights);
        bookings.prebook(rate, null);
        bookings.prebook(rateId(checkIn.plusDays(1), 2), null);
        BookingException e = assertThrows(BookingException.class, () -> bookings.prebook(rate, null));
        assertEquals(409, e.status());
        assertTrue(e.getMessage().startsWith("sold out"), e.getMessage());
        assertEquals(2, used(checkIn.plusDays(1)));
        // a stay that only shares the first night still fits (one unit left there)
        assertEquals("HELD", bookings.prebook(rateId(checkIn.minusDays(2), 3), null).get("status"));
    }

    @Test
    void freeSaleNightsAreNotChecked() {
        calendar.setMode(HOTEL, room, checkIn, checkIn.plusDays(nights - 1), InventoryMode.FREE_SALE);
        String rate = rateId(checkIn, nights);
        for (int i = 0; i < 4; i++) {
            assertEquals("HELD", bookings.prebook(rate, null).get("status"));
        }
        assertEquals(4, used(checkIn));
    }

    @Test
    void anExpiredHoldGivesTheUnitsBack() {
        Map<String, Object> rs = bookings.prebook(rateId(checkIn, nights), null);
        String hold = (String) rs.get("holdId");
        assertFalse(bookings.runStep("expire-hold", Map.of("holdId", hold)).ok(), "not expired yet");
        bookings.clock(Clock.fixed(Instant.parse("2026-12-01T10:15:01Z"), ZoneOffset.UTC));
        assertTrue(bookings.runStep("expire-hold", Map.of("holdId", hold)).ok());
        assertEquals(0, used(checkIn));
        assertEquals(2, published(checkIn));
        assertEquals("EXPIRED", bookings.viewByHold(hold).get("status"));
        assertTrue(bookings.runStep("expire-hold", Map.of("holdId", hold)).ok(), "idempotent");
        assertEquals(410, assertThrows(BookingException.class, () -> bookings.book(hold, "Jane Doe", null)).status());
    }

    @Test
    void sagaConfirmsThenCancellationReleases() {
        String hold = (String) bookings.prebook(rateId(checkIn, nights), null).get("holdId");
        Map<String, Object> booked = bookings.book(hold, "Jane Doe", "jane@example.com");
        String ref = (String) booked.get("bookingId");
        assertTrue(ref.matches("TEST-[A-Z2-9]{6}"), ref);
        assertEquals("BOOKING", booked.get("status"));
        for (String step : List.of("confirm-hold", "charge", "send-confirmation")) {
            assertTrue(bookings.runStep(step, Map.of("bookingRef", ref)).ok(), step);
            assertTrue(bookings.runStep(step, Map.of("bookingRef", ref)).ok(), step + " again (at least once delivery)");
        }
        Map<String, Object> view = bookings.viewByReference(ref);
        assertEquals("CONFIRMED", view.get("status"));
        assertTrue(((String) view.get("confirmation")).contains(TestBookings.NOTICE));
        assertEquals(1, used(checkIn), "sold");

        Map<String, Object> cancelled = bookings.cancel(ref);
        assertEquals("CANCELLED", cancelled.get("status"));
        assertEquals(true, cancelled.get("test"));
        assertNotNull(cancelled.get("cancellationFee"));
        assertEquals(0, used(checkIn));
        assertEquals(2, published(checkIn));
        assertEquals("CANCELLED", bookings.cancel(ref).get("status"), "idempotent");
    }

    @Test
    void aDeclinedChargeIsCompensated() {
        String hold = (String) bookings.prebook(rateId(checkIn, nights), null).get("holdId");
        String ref = (String) bookings.book(hold, "Decline Doe", null).get("bookingId");
        assertTrue(bookings.runStep("confirm-hold", Map.of("bookingRef", ref)).ok());
        BookingService.StepResult charge = bookings.runStep("charge", Map.of("bookingRef", ref));
        assertFalse(charge.ok());
        assertTrue(charge.nonRetryable(), "a decline is final: no retries");
        // EventConductor then runs the compensation of confirm-hold
        assertTrue(bookings.runStep("release-booking", Map.of("bookingRef", ref)).ok());
        assertEquals("FAILED", bookings.viewByReference(ref).get("status"));
        assertEquals(0, used(checkIn));
        assertEquals(2, published(checkIn));
        assertEquals(409, assertThrows(BookingException.class, () -> bookings.cancel(ref)).status());
    }

    @Test
    void onRequestWaitsForTheHotelAndARejectionCompensates() {
        calendar.setMode(HOTEL, room, checkIn, checkIn.plusDays(nights - 1), InventoryMode.ON_REQUEST);
        Map<String, Object> held = bookings.prebook(rateId(checkIn, nights), null);
        assertEquals(true, held.get("onRequest"));
        String ref = (String) bookings.book((String) held.get("holdId"), "Jane Doe", null).get("bookingId");
        assertTrue(bookings.runStep("confirm-hold", Map.of("bookingRef", ref)).ok());
        assertEquals("PENDING_HOTEL", bookings.viewByReference(ref).get("status"));
        assertFalse(bookings.runStep("charge", Map.of("bookingRef", ref, "hotelDecision", "REJECTED")).ok());
        assertTrue(bookings.runStep("release-booking", Map.of("bookingRef", ref)).ok());
        assertEquals("REJECTED", bookings.viewByReference(ref).get("status"));
        assertEquals(0, used(checkIn));
    }

    @Test
    void guestDataMustBeFictional() {
        String hold = (String) bookings.prebook(rateId(checkIn, nights), null).get("holdId");
        assertEquals(400, assertThrows(BookingException.class, () -> bookings.book(hold, "Jane Doe", "jane@gmail.com")).status());
        assertEquals(400, assertThrows(BookingException.class, () -> bookings.book(hold, "", null)).status());
        assertEquals("BOOKING", bookings.book(hold, "Jane Doe", "jane@bookings.test").get("status"));
    }

    @Test
    void theSnapshotEventSubtractsTheUsageToo() {
        bookings.prebook(rateId(checkIn, nights), null);
        outbox.drain(rows -> { }, 100_000);
        events.publishSnapshot(HOTEL, 0);
        List<Outbox.Row> rows = new ArrayList<>();
        outbox.drain(rows::addAll, 100_000);
        HotelSnapshot s = SnapshotCodec.decode(rows.get(rows.size() - 1).payload()).snapshot;
        int r = snapshots.get(HOTEL).roomCodes().indexOf(room);
        assertEquals(1, s.allotment(r, (int) (checkIn.toEpochDay() - s.firstDay())), "allotment 2 - 1 held");
    }
}
