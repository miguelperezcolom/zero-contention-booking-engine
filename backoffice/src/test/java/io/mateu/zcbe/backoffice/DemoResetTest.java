package io.mateu.zcbe.backoffice;

import io.mateu.zcbe.backoffice.booking.BookingRateLimit;
import io.mateu.zcbe.backoffice.events.CatalogRepublisher;
import io.mateu.zcbe.backoffice.events.ContractEvents;
import io.mateu.zcbe.backoffice.events.Outbox;
import io.mateu.zcbe.backoffice.seed.DemoReset;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Nightly reset of the public demo: bookings and usage gone, contracts re-seeded, event versions keep growing. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "zcbe.eventconductor.url=http://127.0.0.1:9")
class DemoResetTest extends BookingTestBase {

    @Autowired
    DemoReset reset;
    @Autowired
    CatalogRepublisher republisher;

    @Test
    void aHotelDeletedWhileRepublishingIsSkipped() {
        // 2026-12-05: the startup republish died with "unknown hotel 105" when a reset deleted it under it
        assertEquals(1, republisher.republishHotels(List.of(999_999L, HOTEL)));
        outbox.drain(rows -> { }, 100_000);
    }

    @Test
    void aResetWaitsForTheStartupSeed() throws Exception {
        // the startup seed runs after "Started" (runners do), with the reset endpoint already up
        java.util.concurrent.CountDownLatch seeding = new java.util.concurrent.CountDownLatch(1);
        long[] seedEnd = new long[1];
        CompletableFuture<Object> seed = CompletableFuture.supplyAsync(() -> republisher.exclusively(() -> {
            seeding.countDown();
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            seedEnd[0] = System.nanoTime();
            return null;
        }));
        assertTrue(seeding.await(10, TimeUnit.SECONDS));

        reset.reset();
        long resetEnd = System.nanoTime();

        seed.get(10, TimeUnit.SECONDS);
        assertTrue(seedEnd[0] > 0 && seedEnd[0] < resetEnd, "the reset ran after the seed, not under it");
        outbox.drain(rows -> { }, 1_000_000);
    }

    @Test
    void aResetStopsTheRunningRepublishAndRepublishesItself() throws Exception {
        // a long startup republish (the same hotel many times) still running when the reset comes
        List<Long> many = Collections.nCopies(100_000, HOTEL);
        CompletableFuture<Integer> startup = CompletableFuture.supplyAsync(() -> republisher.republishHotels(many));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!republisher.busy() && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        assertTrue(republisher.busy(), "the startup republish is running");

        Map<String, Object> rs = reset.reset();

        int published = startup.get(10, TimeUnit.SECONDS);   // no exception: it stopped, it did not die
        assertTrue(published < many.size(), "the running republish stopped when the reset began");
        assertEquals(10, rs.get("hotelsRepublished"));
        assertFalse(republisher.busy());
        outbox.drain(rows -> { }, 1_000_000);
    }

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
