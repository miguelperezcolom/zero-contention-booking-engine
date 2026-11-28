package io.mateu.zcbe.backoffice.booking;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Operator endpoint (what the backoffice's Confirm / Reject buttons do), for scripts and tests:
 * <pre>
 *   POST /api/bookings/{reference}/hotel-decision?confirmed=true|false
 * </pre>
 */
@RestController
@RequestMapping("/api/bookings")
public class BookingAdminController {

    private final BookingService bookings;

    public BookingAdminController(BookingService bookings) {
        this.bookings = bookings;
    }

    @PostMapping("/{reference}/hotel-decision")
    public Map<String, Object> decide(@PathVariable String reference, @RequestParam boolean confirmed) {
        bookings.hotelDecision(reference, confirmed);
        return bookings.viewByReference(reference);
    }

    @ExceptionHandler(BookingException.class)
    public ResponseEntity<Map<String, Object>> error(BookingException e) {
        return ResponseEntity.status(e.status()).body(Map.of("error", e.getMessage(), "test", true, "notice", TestBookings.NOTICE));
    }
}
