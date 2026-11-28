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

/** Shared set-up of the booking tests: a hotel room with allotment 2 on a stay sellable in the seeded contract. */
abstract class BookingTestBase {

    static final long HOTEL = 7;

    @Autowired
    ContractEvents events;

    @Autowired
    BookingService bookings;
    @Autowired
    SnapshotCache snapshots;
    @Autowired
    InventoryCalendar calendar;
    @Autowired
    Outbox outbox;
    @Autowired
    JdbcTemplate jdbc;

    String room;
    LocalDate checkIn;
    int nights = 3;

    @BeforeEach
    void setUp() {
        cleanUp();
        bookings.clock(Clock.fixed(Instant.parse("2026-12-01T10:00:00Z"), ZoneOffset.UTC));
        // a room and dates where every stay the tests use is sellable in the seeded contract
        search:
        for (String code : calendar.roomCodes(HOTEL)) {
            room = code;
            for (LocalDate d = LocalDate.of(2027, 4, 1); d.isBefore(LocalDate.of(2027, 10, 1)); d = d.plusDays(1)) {
                checkIn = d;
                if (sellable(d, 3) && sellable(d.plusDays(1), 2) && sellable(d.minusDays(2), 3) && sellable(d.minusDays(1), 3)) {
                    break search;
                }
            }
        }
        assertNotNull(rateId(checkIn, nights));
        calendar.setMode(HOTEL, room, checkIn.minusDays(5), checkIn.plusDays(10), InventoryMode.ALLOTMENT);
        calendar.setAllotment(HOTEL, room, checkIn.minusDays(5), checkIn.plusDays(10), 2);
        calendar.setRoomStop(HOTEL, room, checkIn.minusDays(5), checkIn.plusDays(10), false);
        calendar.setHotelStop(HOTEL, checkIn.minusDays(5), checkIn.plusDays(10), false);
        outbox.drain(rows -> { }, 100_000);
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("delete from booking_step where booking_id in (select id from booking where hotel_id = ?)", HOTEL);
        jdbc.update("delete from booking where hotel_id = ?", HOTEL);
        jdbc.update("delete from inventory_usage where hotel_id = ?", HOTEL);
        bookings.clock(Clock.systemUTC());
    }

    boolean sellable(LocalDate from, int n) {
        try {
            rateId(from, n);
            return true;
        } catch (IllegalStateException e) {
            return false;
        }
    }

    /** A sellable option of the room on the stay, as the search node would have written its rateId. */
    String rateId(LocalDate from, int n) {
        SnapshotCache.Base b = snapshots.get(HOTEL);
        HotelSnapshot h = b.snapshot();
        int r = b.roomCodes().indexOf(room);
        int booking = (int) LocalDate.of(2026, 12, 1).toEpochDay();
        for (int p = 0; p < h.plans(); p++) {
            for (int board = 0; board < h.boards(); board++) {
                String id = "h" + HOTEL + ".p" + p + ".r" + r + ".b" + board + "." + from.toEpochDay() + "." + n + "."
                        + booking + ".1.0.0.2";
                var req = io.mateu.zcbe.backoffice.booking.RateId.parse(id).request(h.destinationId(), booking);
                if (io.mateu.zcbe.core.Valuator.valuate(b.catalog(), 0, p, r, board, req, new io.mateu.zcbe.core.ValuationGrid())) {
                    return id;
                }
            }
        }
        throw new IllegalStateException("no sellable option for " + room + " on " + from);
    }

    int used(LocalDate day) {
        Integer n = jdbc.queryForObject("select coalesce(sum(sold + held), 0) from inventory_usage where hotel_id = ? and room_code = ?"
                + " and night = ?", Integer.class, HOTEL, room, java.sql.Date.valueOf(day));
        return n == null ? 0 : n;
    }

    /** The allotment the search nodes get for the room on {@code day} from the last inventory event. */
    int published(LocalDate day) {
        List<Outbox.Row> rows = new ArrayList<>();
        outbox.drain(rows::addAll, 100_000);
        Outbox.Row last = rows.stream().filter(r -> r.hotelId() == HOTEL && r.topic().equals(ContractEvents.INVENTORY))
                .reduce((a, b) -> b).orElseThrow();
        HotelSnapshot h = snapshots.get(HOTEL).snapshot().withInventory(SnapshotCodec.decodeInventory(last.payload()));
        return h.allotment(snapshots.get(HOTEL).roomCodes().indexOf(room), (int) (day.toEpochDay() - h.firstDay()));
    }

}
