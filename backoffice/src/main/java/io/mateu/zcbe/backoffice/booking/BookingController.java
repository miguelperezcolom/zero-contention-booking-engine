package io.mateu.zcbe.backoffice.booking;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Booking API of the write side (easytravelapi v2 draft, docs/api/easytravelapi-v2.md). TEST bookings:
 * every response carries {@code "test": true} and the {@code notice}.
 * <pre>
 *   POST /v2/hotel/prebook  {"rateId": "...", "expectedTotalCents": 81900}   hold for 15 minutes
 *   POST /v2/hotel/release  {"holdId": "..."}                                give the hold back
 *   POST /v2/hotel/book     {"holdId": "...", "holder": {"name": "Jane Doe", "email": "jane@example.com"}}
 *   POST /v2/hotel/cancel   {"bookingId": "TEST-7F3K9Q"}
 *   GET  /v2/hotel/booking?bookingId=TEST-7F3K9Q   (or ?holdId=...)
 * </pre>
 */
@RestController
@RequestMapping("/v2/hotel")
@CrossOrigin(originPatterns = {"http://localhost:[*]", "http://127.0.0.1:[*]"})
public class BookingController {

    public record PrebookRQ(String rateId, Long expectedTotalCents) {
    }

    public record Holder(String name, String email) {
    }

    public record BookRQ(String holdId, Holder holder) {
    }

    public record HoldRQ(String holdId) {
    }

    public record CancelRQ(String bookingId) {
    }

    private final BookingService bookings;

    public BookingController(BookingService bookings) {
        this.bookings = bookings;
    }

    @PostMapping("/prebook")
    public Map<String, Object> prebook(@RequestBody PrebookRQ rq) {
        return bookings.prebook(rq.rateId(), rq.expectedTotalCents());
    }

    @PostMapping("/release")
    public Map<String, Object> release(@RequestBody HoldRQ rq) {
        return bookings.releaseHold(required(rq.holdId(), "holdId"));
    }

    @PostMapping("/book")
    public ResponseEntity<Map<String, Object>> book(@RequestBody BookRQ rq) {
        Holder h = rq.holder() == null ? new Holder(null, null) : rq.holder();
        return ResponseEntity.accepted().body(bookings.book(required(rq.holdId(), "holdId"), h.name(), h.email()));
    }

    @PostMapping("/cancel")
    public Map<String, Object> cancel(@RequestBody CancelRQ rq) {
        return bookings.cancel(required(rq.bookingId(), "bookingId"));
    }

    @GetMapping("/booking")
    public Map<String, Object> booking(@RequestParam(required = false) String bookingId,
                                       @RequestParam(required = false) String holdId) {
        if (bookingId != null) {
            return bookings.viewByReference(bookingId);
        }
        return bookings.viewByHold(required(holdId, "bookingId or holdId"));
    }

    @ExceptionHandler(BookingException.class)
    public ResponseEntity<Map<String, Object>> error(BookingException e) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", e.getMessage());
        body.put("test", true);
        body.put("notice", TestBookings.NOTICE);
        return ResponseEntity.status(e.status()).body(body);
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new BookingException(400, name + " required");
        }
        return value.trim();
    }
}
