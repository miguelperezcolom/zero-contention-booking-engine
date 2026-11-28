package io.mateu.zcbe.backoffice.events;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.sql.Date;
import java.time.LocalDate;
import java.util.Map;

/**
 * Operational endpoints of the event pipeline (bootstrap, and the writes the visibility benchmark
 * uses). Each POST commits before it answers, so the response time bounds the commit.
 *
 * <pre>
 *   POST /api/events/republish-all                       every hotel's snapshot (bootstrap)
 *   POST /api/events/hotels/{id}/snapshot                one hotel's snapshot
 *   POST /api/events/hotels/{id}/allotment?room=DBL&amp;from=2027-03-01&amp;to=2027-03-07&amp;units=3
 *                                                        an allotment period (write model) + its inventory event
 *   GET  /api/events/outbox                              pending rows
 * </pre>
 */
@RestController
@RequestMapping("/api/events")
public class EventsController {

    private final ContractEvents events;
    private final CatalogRepublisher republisher;
    private final Outbox outbox;
    private final TransactionTemplate tx;
    private final JdbcTemplate jdbc;

    public EventsController(ContractEvents events, CatalogRepublisher republisher, Outbox outbox, TransactionTemplate tx,
                            JdbcTemplate jdbc) {
        this.events = events;
        this.republisher = republisher;
        this.outbox = outbox;
        this.tx = tx;
        this.jdbc = jdbc;
    }

    @PostMapping("/republish-all")
    public Map<String, Object> republishAll() {
        return Map.of("hotels", republisher.republishAll());
    }

    @PostMapping("/hotels/{id}/snapshot")
    public Map<String, Object> snapshot(@PathVariable long id) {
        return Map.of("hotelId", id, "version", republisher.republish(id));
    }

    @PostMapping("/hotels/{id}/allotment")
    public Map<String, Object> allotment(@PathVariable long id, @RequestParam String room,
                                         @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                         @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                         @RequestParam int units) {
        long contractVersion = republisher.contractVersion(id);
        Long v = tx.execute(status -> {
            jdbc.update("insert into allotment_period (hotel_id, room_code, date_from, date_to, units) values (?, ?, ?, ?, ?)",
                    id, room, Date.valueOf(from), Date.valueOf(to), units);
            return events.publishInventory(id, contractVersion);
        });
        return Map.of("hotelId", id, "version", v == null ? 0 : v);
    }

    @GetMapping("/outbox")
    public Map<String, Object> outbox() {
        return Map.of("pending", outbox.pending());
    }
}
