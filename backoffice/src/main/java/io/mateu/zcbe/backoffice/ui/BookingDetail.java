package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.StyleConstants;
import io.mateu.uidl.annotations.Hidden;
import io.mateu.uidl.annotations.Label;
import io.mateu.uidl.annotations.Multiline;
import io.mateu.uidl.annotations.ReadOnly;
import io.mateu.uidl.annotations.Section;
import io.mateu.uidl.annotations.Style;
import io.mateu.uidl.annotations.Toolbar;
import io.mateu.uidl.data.MatrixCell;
import io.mateu.uidl.data.MatrixColumn;
import io.mateu.uidl.data.MatrixGrid;
import io.mateu.uidl.data.MatrixRow;
import io.mateu.uidl.data.MatrixSection;
import io.mateu.uidl.data.Message;
import io.mateu.uidl.data.UICommand;
import io.mateu.uidl.di.MateuBeanProvider;
import io.mateu.uidl.fluent.Component;
import io.mateu.uidl.interfaces.HttpRequest;
import io.mateu.uidl.interfaces.PostHydrationHandler;
import io.mateu.uidl.interfaces.TitleSupplier;
import io.mateu.zcbe.backoffice.booking.BookingException;
import io.mateu.zcbe.backoffice.booking.BookingService;
import io.mateu.zcbe.backoffice.booking.EventConductorClient;
import io.mateu.zcbe.backoffice.booking.SagaStarter;
import io.mateu.zcbe.backoffice.booking.TestBookings;
import org.springframework.context.annotation.Scope;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

/**
 * One TEST booking (route {@code /bookings/:id}): status, guest (fictional), stay, price (simulated),
 * cancellation conditions, the saga as the workers recorded it and as EventConductor reports it, and
 * the hotel's decision for on-request bookings (Confirm / Reject deliver the message the saga waits for).
 */
@Service
@Scope("prototype")
@Style(StyleConstants.CONTAINER)
public class BookingDetail implements PostHydrationHandler, TitleSupplier {

    @Hidden
    String id;

    @Hidden
    String reference;

    @Section("TEST booking")
    @ReadOnly
    @Label("Notice")
    String notice = TestBookings.NOTICE;

    @ReadOnly
    @Label("Reference (test)")
    String referenceShown;

    @ReadOnly
    @Label("Status")
    String status;

    @ReadOnly
    @Label("Saga state")
    String sagaState;

    @ReadOnly
    @Label("Failure")
    String failure;

    @Section("Stay")
    @ReadOnly
    @Label("Hotel (fictional)")
    String hotel;

    @ReadOnly
    @Label("Room, board and rate")
    String room;

    @ReadOnly
    @Label("Dates")
    String dates;

    @ReadOnly
    @Label("Guests")
    String guests;

    @ReadOnly
    @Label("Guest name (fictional)")
    String holder;

    @ReadOnly
    @Label("Total (simulated, nothing is charged)")
    String total;

    @ReadOnly
    @Label("Cancellation conditions")
    String cancellation;

    @ReadOnly
    @Label("Cancellation fee (simulated)")
    String fee;

    @Section("Confirmation (stored, never sent)")
    @ReadOnly
    @Multiline
    @Label("")
    String confirmation;

    @Hidden
    List<Map<String, String>> stepRows = new ArrayList<>();

    @Hidden
    List<Map<String, String>> engineSteps = new ArrayList<>();

    @Hidden
    String engineStatus;

    @Section("Saga")
    @Label("")
    Callable<Component> sagaGrid = this::sagaGrid;

    // services are looked up, not held in fields: the page's fields are its (serialised) state
    private static BookingService bookings() {
        return MateuBeanProvider.getBean(BookingService.class);
    }

    @Override
    public void onHydrated(HttpRequest httpRequest) {
        if (reference == null && id != null) {
            load();
        }
    }

    @Override
    public String title() {
        return "TEST booking · " + (reference == null ? id : reference);
    }

    void load() {
        BookingService bookings = bookings();
        JdbcTemplate jdbc = MateuBeanProvider.getBean(JdbcTemplate.class);
        SagaStarter sagas = MateuBeanProvider.getBean(SagaStarter.class);
        reference = jdbc.queryForObject("select reference from booking where id = ?", String.class, Long.valueOf(id));
        Map<String, Object> v = bookings.viewByReference(reference);
        referenceShown = reference;
        status = (String) v.get("status");
        sagaState = (String) v.getOrDefault("sagaState", "—");
        failure = (String) v.getOrDefault("failureReason", "—");
        hotel = (String) v.get("hotelName");
        room = v.get("roomName") + " · " + v.get("boardName") + " · " + v.get("planName");
        dates = v.get("checkin") + " → " + v.get("checkout");
        guests = v.get("occupancy") + " (adults-child ages) × " + v.get("rooms") + " room(s)" + (Boolean.TRUE.equals(v.get("onRequest")) ? " · ON REQUEST" : "");
        Object h = v.get("holder");
        holder = h instanceof Map<?, ?> m ? String.valueOf(m.get("name")) : "— (not booked yet)";
        total = amount(v.get("total")) + " EUR";
        cancellation = tiersText(v.get("cancellation"));
        fee = v.containsKey("cancellationFee") ? amount(v.get("cancellationFee")) + " EUR" : "—";
        confirmation = (String) v.getOrDefault("confirmation", "—");
        stepRows = new ArrayList<>();
        for (Map<String, Object> s : bookings.steps(Long.parseLong(id))) {
            String at = String.valueOf(s.get("happened_at"));
            stepRows.add(Map.of("step", String.valueOf(s.get("step")), "outcome", String.valueOf(s.get("outcome")),
                    "detail", String.valueOf(s.get("detail")), "at", at.length() > 19 ? at.substring(0, 19) : at));
        }
        engineSteps = new ArrayList<>();
        engineStatus = "not started";
        EventConductorClient ec = sagas.client();
        if (ec != null) {
            try {
                EventConductorClient.Process p = ec.byKey(reference);
                if (p != null) {
                    engineStatus = p.status() + " (process " + p.id() + ")";
                    p.steps().forEach(s -> engineSteps.add(Map.of("step", s.stepId(), "status", s.status())));
                }
            } catch (Exception e) {
                engineStatus = "EventConductor unreachable: " + e.getMessage();
            }
        } else {
            engineStatus = "EventConductor not configured";
        }
    }

    Component sagaGrid() {
        List<MatrixRow> mine = new ArrayList<>();
        int i = 0;
        for (Map<String, String> s : stepRows) {
            String outcome = s.get("outcome");
            mine.add(new MatrixRow("w" + (i++), s.get("step"), List.of(
                    new MatrixCell(outcome, "DONE".equals(outcome) || "SENT".equals(outcome) ? "success" : "danger", false),
                    MatrixCell.of(s.get("detail")), MatrixCell.of(s.get("at"))), false, false));
        }
        List<MatrixRow> engine = new ArrayList<>();
        for (Map<String, String> s : engineSteps) {
            String tone = switch (s.get("status")) {
                case "COMPLETED" -> "success";
                case "ERROR", "TIMEOUT" -> "danger";
                case "PENDING", "RUNNING" -> "info";
                default -> null;
            };
            engine.add(new MatrixRow("e" + (i++), s.get("step"), List.of(new MatrixCell(s.get("status"), tone, false), MatrixCell.of(""),
                    MatrixCell.of("")), false, false));
        }
        return MatrixGrid.builder().id("saga").rowHeaderLabel("Step")
                .columns(List.of(new MatrixColumn("outcome", "Outcome"), new MatrixColumn("detail", "Detail"),
                        new MatrixColumn("at", "At")))
                .sections(List.of(new MatrixSection("workers", "Recorded by the backoffice workers", false, mine),
                        new MatrixSection("engine", "EventConductor: " + engineStatus, false, engine)))
                .build();
    }

    // ------------------------------------------------------------------ actions

    @Toolbar(order = 1)
    @Label("Refresh")
    public Object refresh() {
        load();
        return this;
    }

    @Toolbar(order = 2)
    @Label("Confirm (hotel)")
    public Object confirmByHotel() {
        return decide(true);
    }

    @Toolbar(order = 3)
    @Label("Reject (hotel)")
    public Object rejectByHotel() {
        return decide(false);
    }

    @Toolbar(order = 4)
    @Label("Cancel booking")
    public Object cancel() {
        try {
            bookings().cancel(reference);
        } catch (BookingException e) {
            return List.of(this, Message.error(e.getMessage()));
        }
        load();
        return List.of(this, Message.success("Test booking " + reference + " cancelled; units released"));
    }

    @Toolbar(order = 5)
    @Label("All bookings")
    public Object list(HttpRequest httpRequest) {
        return UICommand.navigateTo("/bookings");
    }

    private Object decide(boolean confirmed) {
        try {
            bookings().hotelDecision(reference, confirmed);
        } catch (BookingException e) {
            return List.of(this, Message.error(e.getMessage()));
        }
        load();
        return List.of(this, Message.success((confirmed ? "Confirmation" : "Rejection") + " sent to the saga; refresh in a moment"));
    }

    private static String tiersText(Object tiers) {
        if (!(tiers instanceof List<?> list) || list.isEmpty()) {
            return "Free cancellation";
        }
        List<String> parts = new ArrayList<>();
        for (Object o : list) {
            Map<?, ?> t = (Map<?, ?>) o;
            String when = switch (String.valueOf(t.get("deadlineFrom"))) {
                case "ARRIVAL" -> "from " + t.get("days") + " days before arrival";
                case "BOOKING" -> "from " + t.get("days") + " days after booking";
                default -> "from " + t.get("date");
            };
            int value = ((Number) t.get("value")).intValue();
            String cost = switch (String.valueOf(t.get("basis"))) {
                case "NIGHTS" -> value + " night(s)";
                case "PERCENT" -> BigDecimal.valueOf(value, 2).stripTrailingZeros().toPlainString() + "%";
                case "FLAT" -> BigDecimal.valueOf(value, 2).toPlainString() + " EUR";
                default -> "the full amount";
            };
            parts.add(when + ": " + cost);
        }
        return String.join("; ", parts);
    }

    private static String amount(Object money) {
        return money instanceof Map<?, ?> m ? ((BigDecimal) m.get("amount")).toPlainString() : "—";
    }
}
