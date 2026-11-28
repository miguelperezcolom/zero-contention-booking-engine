package io.mateu.zcbe.node;

import java.time.Instant;
import java.util.Arrays;

/**
 * Visibility latency of live events: from the write side creating the event (inside the committing
 * transaction, epoch µs stamped in a header) to the swap that makes it searchable here. Wall clocks
 * of two processes: meaningful on one machine (or with synchronised clocks). Written by the feed
 * thread, read by the admin endpoint; never touched by searches.
 */
final class Visibility {

    private static final int WINDOW = 4096;
    private final long[] samples = new long[WINDOW];
    private long count;
    private long lastUs;
    private int lastHotel;
    private long lastVersion;
    private final boolean log = Boolean.parseBoolean(System.getProperty("zcbe.feed.log", "true"));

    static long nowMicros() {
        Instant now = Instant.now();
        return now.getEpochSecond() * 1_000_000L + now.getNano() / 1_000;
    }

    synchronized void record(int hotelId, long version, long micros) {
        samples[(int) (count++ % WINDOW)] = micros;
        lastUs = micros;
        lastHotel = hotelId;
        lastVersion = version;
        if (log) {
            System.out.printf(java.util.Locale.ROOT, "swap: hotel %d v%d visible %.2f ms after the write side created it%n",
                    hotelId, version, micros / 1000.0);
        }
    }

    /** count, last, p50, p99, max (µs) over the last {@value #WINDOW} events. */
    synchronized long[] stats() {
        int n = (int) Math.min(count, WINDOW);
        long[] s = Arrays.copyOf(samples, n);
        Arrays.sort(s);
        return new long[]{count, lastUs, n == 0 ? 0 : s[n / 2], n == 0 ? 0 : s[Math.min(n - 1, (int) (n * 0.99))],
                n == 0 ? 0 : s[n - 1], lastHotel, lastVersion};
    }
}
