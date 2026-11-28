package io.mateu.zcbe.backoffice;

import io.mateu.zcbe.backoffice.booking.BookingException;
import io.mateu.zcbe.core.InventoryMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * No overselling on real PostgreSQL row locks: N concurrent prebooks fight for the last k units over
 * overlapping night ranges; exactly k win, and expiry / compensation / cancellation give the units
 * back. Testcontainers is not used (the laptop's Docker is shared and nearly out of disk): it runs
 * against a PostgreSQL given on the command line, e.g. the one of deploy/local/docker-compose.yml on a
 * second project:
 * <pre>
 * mvn -pl backoffice test -Dtest=BookingConcurrencyPgIT -Dzcbe.pg.url=jdbc:postgresql://localhost:5434/zcbe
 * </pre>
 * The database is seeded on first use like the backoffice (10 hotels); the test only touches hotel 7.
 */
@EnabledIfSystemProperty(named = "zcbe.pg.url", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class BookingConcurrencyPgIT extends BookingTestBase {

    static final int THREADS = Integer.getInteger("zcbe.it.threads", 50);

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> System.getProperty("zcbe.pg.url"));
        r.add("spring.datasource.username", () -> System.getProperty("zcbe.pg.user", "zcbe"));
        r.add("spring.datasource.password", () -> System.getProperty("zcbe.pg.password", "zcbe"));
        r.add("spring.datasource.hikari.maximum-pool-size", () -> "60");
        r.add("zcbe.eventconductor.url", () -> "http://127.0.0.1:9");
    }

    @Test
    void exactlyTheLastKUnitsAreSold() throws Exception {
        int k = 5;
        calendar.setAllotment(HOTEL, room, checkIn.minusDays(5), checkIn.plusDays(10), k);
        // three overlapping stays, all through night d+1: [d-1, d+2), [d, d+3), [d+1, d+3)
        List<String> rates = List.of(rateId(checkIn.minusDays(1), 3), rateId(checkIn, 3), rateId(checkIn.plusDays(1), 2));
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger won = new AtomicInteger();
        AtomicInteger soldOut = new AtomicInteger();
        ConcurrentLinkedQueue<Long> latencies = new ConcurrentLinkedQueue<>();
        List<Future<?>> all = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            String rate = rates.get(i % rates.size());
            all.add(pool.submit(() -> {
                go.await();
                long t0 = System.nanoTime();
                try {
                    bookings.prebook(rate, null);
                    won.incrementAndGet();
                } catch (BookingException e) {
                    assertEquals(409, e.status(), e.getMessage());
                    soldOut.incrementAndGet();
                } finally {
                    latencies.add(System.nanoTime() - t0);
                }
                return null;
            }));
        }
        long t0 = System.nanoTime();
        go.countDown();
        for (Future<?> f : all) {
            f.get();
        }
        long wall = System.nanoTime() - t0;
        pool.shutdown();
        assertEquals(k, won.get(), "every stay shares night d+1: exactly k holds fit");
        assertEquals(THREADS - k, soldOut.get());
        assertEquals(k, used(checkIn.plusDays(1)));
        assertTrue(used(checkIn) <= k && used(checkIn.minusDays(1)) <= k && used(checkIn.plusDays(2)) <= k);
        assertEquals(k - used(checkIn.plusDays(1)), published(checkIn.plusDays(1)), "the nodes see 0 left");
        long[] l = latencies.stream().mapToLong(Long::longValue).sorted().toArray();
        System.out.printf("PG prebook race: %d threads, k=%d: won %d, sold out %d; latency p50 %.1f ms, p99 %.1f ms,"
                        + " max %.1f ms; wall %.1f ms%n", THREADS, k, won.get(), soldOut.get(), l[l.length / 2] / 1e6,
                l[(int) (l.length * 0.99)] / 1e6, l[l.length - 1] / 1e6, wall / 1e6);
    }

    @Test
    void churnOfHoldsAndReleasesNeverOversells() throws Exception {
        // a longer race: 50 threads x 20 prebooks of random overlapping stays; at the end no night exceeds k
        int k = 3;
        calendar.setAllotment(HOTEL, room, checkIn.minusDays(5), checkIn.plusDays(10), k);
        List<String> rates = List.of(rateId(checkIn.minusDays(2), 3), rateId(checkIn, 3), rateId(checkIn.plusDays(1), 2));
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        List<Future<?>> all = new ArrayList<>();
        AtomicInteger won = new AtomicInteger();
        for (int i = 0; i < THREADS; i++) {
            int seed = i;
            all.add(pool.submit(() -> {
                for (int j = 0; j < 20; j++) {
                    try {
                        Map<String, Object> rs = bookings.prebook(rates.get((seed + j) % rates.size()), null);
                        won.incrementAndGet();
                        if ((seed + j) % 2 == 0) {
                            bookings.releaseHold((String) rs.get("holdId"));   // churn: give some back
                        }
                    } catch (BookingException e) {
                        assertEquals(409, e.status(), e.getMessage());
                    }
                }
                return null;
            }));
        }
        for (Future<?> f : all) {
            f.get();
        }
        pool.shutdown();
        int[] usedPerNight = new int[7];
        for (int d = 0; d < usedPerNight.length; d++) {
            usedPerNight[d] = used(checkIn.minusDays(2).plusDays(d));
            assertTrue(usedPerNight[d] <= k, "night " + d + " oversold: " + Arrays.toString(usedPerNight));
        }
        Integer held = jdbc.queryForObject("select count(*) from booking where hotel_id = ? and status = 'HELD'", Integer.class, HOTEL);
        assertTrue(won.get() > k, "the churn let more than k holds in over time: " + won.get());
        System.out.printf("PG churn: %d holds granted over time, %d still held, usage per night %s (k=%d)%n",
                won.get(), held, Arrays.toString(usedPerNight), k);
    }

    @Test
    void expiryCompensationAndCancellationRelease() {
        calendar.setMode(HOTEL, room, checkIn, checkIn.plusDays(nights - 1), InventoryMode.ALLOTMENT);
        String rate = rateId(checkIn, nights);
        // expiry
        String h1 = (String) bookings.prebook(rate, null).get("holdId");
        bookings.clock(Clock.fixed(Instant.parse("2026-12-01T10:16:00Z"), ZoneOffset.UTC));
        assertTrue(bookings.runStep("expire-hold", Map.of("holdId", h1)).ok());
        assertEquals(0, used(checkIn));
        // compensation
        bookings.clock(Clock.fixed(Instant.parse("2026-12-01T10:00:00Z"), ZoneOffset.UTC));
        String h2 = (String) bookings.prebook(rate, null).get("holdId");
        String r2 = (String) bookings.book(h2, "Decline Doe", null).get("bookingId");
        assertTrue(bookings.runStep("confirm-hold", Map.of("bookingRef", r2)).ok());
        assertFalse(bookings.runStep("charge", Map.of("bookingRef", r2)).ok());
        assertTrue(bookings.runStep("release-booking", Map.of("bookingRef", r2)).ok());
        assertEquals(0, used(checkIn));
        // cancellation
        String h3 = (String) bookings.prebook(rate, null).get("holdId");
        String r3 = (String) bookings.book(h3, "Jane Doe", "jane@example.com").get("bookingId");
        for (String step : List.of("confirm-hold", "charge", "send-confirmation")) {
            assertTrue(bookings.runStep(step, Map.of("bookingRef", r3)).ok(), step);
        }
        assertEquals(1, used(checkIn));
        assertEquals("CANCELLED", bookings.cancel(r3, LocalDate.of(2027, 1, 1)).get("status"));
        assertEquals(0, used(checkIn));
        assertEquals(2, published(checkIn));
    }
}
