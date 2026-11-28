package io.mateu.zcbe.node;

import com.sun.net.httpserver.HttpExchange;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Per-client fixed-window limiter (one-second windows) for a node exposed to the public.
 *
 * <p>The client is the address the CDN proxy reports ({@code X-Nf-Client-Connection-Ip}, Netlify),
 * else the first address of {@code X-Forwarded-For}, else the socket peer. A client reaching the node directly can
 * forge that header, so this only stops casual abuse; the bounded queue + 503 in
 * {@link SearchNode} is what actually protects the node. The map is cleared every window, so it
 * holds at most one second of distinct clients.
 */
final class RateLimiter {

    private static final String CDN_CLIENT_IP = "X-Nf-Client-Connection-Ip";

    private final int perSecond;
    private final ConcurrentHashMap<String, AtomicInteger> counts = new ConcurrentHashMap<>();
    private volatile long window;

    RateLimiter(int perSecond) {
        this.perSecond = perSecond;
    }

    boolean allow(HttpExchange ex) {
        if (perSecond <= 0) {
            return true;
        }
        long now = System.nanoTime() / 1_000_000_000L;
        if (now != window) {
            window = now;
            counts.clear();
        }
        return counts.computeIfAbsent(client(ex), k -> new AtomicInteger()).incrementAndGet() <= perSecond;
    }

    private static String client(HttpExchange ex) {
        String cdn = ex.getRequestHeaders().getFirst(CDN_CLIENT_IP);
        if (cdn != null && !cdn.isBlank()) {
            return cdn.trim();
        }
        String xff = ex.getRequestHeaders().getFirst("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            int comma = xff.indexOf(',');
            return (comma < 0 ? xff : xff.substring(0, comma)).trim();
        }
        return ex.getRemoteAddress().getAddress().getHostAddress();
    }
}
