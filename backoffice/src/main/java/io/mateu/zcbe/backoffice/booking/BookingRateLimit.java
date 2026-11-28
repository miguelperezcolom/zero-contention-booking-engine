package io.mateu.zcbe.backoffice.booking;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-client token buckets on the public booking API ({@code /v2/hotel/*}), for a write side exposed
 * to the internet (the public demo). Writes ({@code POST}: prebook, release, book, cancel) and reads
 * ({@code GET /v2/hotel/booking}, which the booking page polls while the saga runs) have separate
 * buckets: {@code zcbe.booking.rate.writes} per second with a burst of {@code zcbe.booking.rate.write-burst},
 * and {@code zcbe.booking.rate.reads} / {@code read-burst}. 0 = off (the default). Past the limit: 429.
 *
 * <p>The client is the address the CDN proxy reports ({@code X-Nf-Client-Connection-Ip}, Netlify), else
 * the first address of {@code X-Forwarded-For}, else the socket peer — as the search node does. A
 * direct caller can forge the header, so this only stops casual abuse; the cap on live holds
 * ({@code zcbe.booking.max-live-holds}) bounds what anyone can take.
 */
@Component
public class BookingRateLimit extends OncePerRequestFilter {

    private static final String CDN_CLIENT_IP = "X-Nf-Client-Connection-Ip";
    private static final int MAX_CLIENTS = 100_000;

    private final double writes;
    private final double writeBurst;
    private final double reads;
    private final double readBurst;
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    public BookingRateLimit(@Value("${zcbe.booking.rate.writes:0}") double writes,
                            @Value("${zcbe.booking.rate.write-burst:5}") double writeBurst,
                            @Value("${zcbe.booking.rate.reads:0}") double reads,
                            @Value("${zcbe.booking.rate.read-burst:10}") double readBurst) {
        this.writes = writes;
        this.writeBurst = Math.max(1, writeBurst);
        this.reads = reads;
        this.readBurst = Math.max(1, readBurst);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest rq) {
        return !rq.getRequestURI().startsWith("/v2/hotel/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest rq, HttpServletResponse rs, FilterChain chain)
            throws ServletException, IOException {
        boolean write = !"GET".equals(rq.getMethod());
        double rate = write ? writes : reads;
        if (rate > 0 && !take((write ? "w|" : "r|") + client(rq), rate, write ? writeBurst : readBurst)) {
            rs.setStatus(429);
            rs.setHeader("Retry-After", "1");
            rs.setContentType("application/json;charset=UTF-8");
            rs.getWriter().write("{\"error\":\"too many booking requests from this client, slow down\",\"test\":true,"
                    + "\"notice\":\"" + TestBookings.NOTICE + "\"}");
            return;
        }
        chain.doFilter(rq, rs);
    }

    /** One token from the client's bucket (refilled at {@code rate}/s up to {@code burst}). */
    public boolean take(String key, double rate, double burst) {
        long now = System.nanoTime();
        if (buckets.size() > MAX_CLIENTS) {
            buckets.clear();   // crude bound on memory: worst case a client gets a fresh burst
        }
        Bucket b = buckets.computeIfAbsent(key, k -> new Bucket(burst, now));
        synchronized (b) {
            b.tokens = Math.min(burst, b.tokens + (now - b.at) / 1e9 * rate);
            b.at = now;
            if (b.tokens >= 1) {
                b.tokens -= 1;
                return true;
            }
            return false;
        }
    }

    static String client(HttpServletRequest rq) {
        String cdn = rq.getHeader(CDN_CLIENT_IP);
        if (cdn != null && !cdn.isBlank()) {
            return cdn.trim();
        }
        String xff = rq.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            int comma = xff.indexOf(',');
            return (comma < 0 ? xff : xff.substring(0, comma)).trim();
        }
        return rq.getRemoteAddr();
    }

    private static final class Bucket {
        double tokens;
        long at;

        Bucket(double tokens, long at) {
            this.tokens = tokens;
            this.at = at;
        }
    }
}
