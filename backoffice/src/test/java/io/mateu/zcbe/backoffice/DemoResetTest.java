package io.mateu.zcbe.backoffice;

import io.mateu.zcbe.backoffice.booking.BookingRateLimit;
import io.mateu.zcbe.backoffice.events.ContractEvents;
import io.mateu.zcbe.backoffice.events.Outbox;
import io.mateu.zcbe.backoffice.seed.DemoReset;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Nightly reset of the public demo: bookings and usage gone, contracts re-seeded, event versions keep growing. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "zcbe.eventconductor.url=http://127.0.0.1:9")
class DemoResetTest extends BookingTestBase {

    @Autowired
    DemoReset reset;

    @Test
    void resetDeletesBookingsReseedsAndRepublishesWithNewerVersions() {
        bookings.prebook(rateId(checkIn, nights), null);
        assertEquals(1, used(checkIn));
        long seqBefore = jdbc.queryForObject("select event_seq from hotel where id = ?", Long.class, HOTEL);
        jdbc.update("insert into allotment_period (hotel_id, room_code, date_from, date_to, units) values (?, ?, ?, ?, 999)",
                HOTEL, room, java.sql.Date.valueOf(checkIn), java.sql.Date.valueOf(checkIn));   // a contract edit
        outbox.drain(rows -> { }, 100_000);

        Map<String, Object> rs = reset.reset();

        assertEquals(10, rs.get("hotelsSeeded"));
        assertEquals(10, rs.get("hotelsRepublished"));
        assertEquals(0, jdbc.queryForObject("select count(*) from booking", Integer.class));
        assertEquals(0, used(checkIn));
        assertEquals(0, jdbc.queryForObject("select count(*) from allotment_period where units = 999", Integer.class),
                "contract edits are gone");
        List<Outbox.Row> rows = new ArrayList<>();
        outbox.drain(rows::addAll, 100_000);
        Outbox.Row snapshot = rows.stream().filter(r -> r.hotelId() == HOTEL && r.topic().equals(ContractEvents.SNAPSHOTS))
                .reduce((a, b) -> b).orElseThrow();
        assertTrue(snapshot.eventVersion() > seqBefore, "the fresh snapshot must be newer than what the nodes hold");
    }

    @Test
    void rateLimitIsATokenBucketPerClient() {
        BookingRateLimit limit = new BookingRateLimit(1, 5, 4, 10);
        int granted = 0;
        for (int i = 0; i < 20; i++) {
            if (limit.take("w|a", 1, 5)) {
                granted++;
            }
        }
        assertEquals(5, granted, "burst of 5, then 1/s");
        assertTrue(limit.take("w|b", 1, 5), "another client has its own bucket");
    }
}
