package io.mateu.zcbe.node;

import io.mateu.zcbe.core.Limits;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/**
 * Query string parser reused per worker thread. Parameter values are kept as raw substrings of
 * the query (a handful per request); numbers and dates are parsed without java.time.
 */
final class Query {

    private static final int MAX = 16;
    private final String[] names = new String[MAX];
    private final String[] values = new String[MAX];
    private int count;

    private final int[] occupancy = new int[1 + Limits.MAX_CHILDREN];
    private int occupancyLength;

    void parse(String raw) {
        count = 0;
        occupancyLength = -1;
        if (raw == null || raw.isEmpty()) {
            return;
        }
        int start = 0;
        while (start <= raw.length() && count < MAX) {
            int amp = raw.indexOf('&', start);
            int end = amp < 0 ? raw.length() : amp;
            int eq = raw.indexOf('=', start);
            if (eq > start && eq < end) {
                names[count] = raw.substring(start, eq);
                values[count] = URLDecoder.decode(raw.substring(eq + 1, end), StandardCharsets.UTF_8);
                count++;
            }
            if (amp < 0) {
                break;
            }
            start = amp + 1;
        }
    }

    boolean has(String name) {
        return get(name) != null;
    }

    String get(String name) {
        for (int i = 0; i < count; i++) {
            if (names[i].equals(name)) {
                return values[i];
            }
        }
        return null;
    }

    int intParam(String name) {
        String v = require(name);
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            throw new SearchNode.ApiException(400, name + " must be an integer");
        }
    }

    /** ISO date yyyy-mm-dd as epoch day. */
    int dateParam(String name) {
        String v = require(name);
        if (v.length() != 10 || v.charAt(4) != '-' || v.charAt(7) != '-') {
            throw new SearchNode.ApiException(400, name + " must be yyyy-mm-dd");
        }
        int y;
        int m;
        int d;
        try {
            y = Integer.parseInt(v, 0, 4, 10);
            m = Integer.parseInt(v, 5, 7, 10);
            d = Integer.parseInt(v, 8, 10, 10);
        } catch (NumberFormatException e) {
            throw new SearchNode.ApiException(400, name + " must be yyyy-mm-dd");
        }
        if (m < 1 || m > 12 || d < 1 || d > 31) {
            throw new SearchNode.ApiException(400, name + " is not a valid date");
        }
        return epochDay(y, m, d);
    }

    /** occupancy = adults[-childAge]* (one room). */
    int occupancyAdults() {
        parseOccupancy();
        return occupancy[0];
    }

    int occupancyChildren() {
        parseOccupancy();
        return occupancyLength - 1;
    }

    int occupancyChildAge(int child) {
        return occupancy[1 + child];
    }

    private void parseOccupancy() {
        if (occupancyLength >= 0) {
            return;
        }
        String v = require("occupancy");
        int n = 0;
        int acc = -1;
        for (int i = 0; i <= v.length(); i++) {
            char c = i < v.length() ? v.charAt(i) : '-';
            if (c >= '0' && c <= '9') {
                acc = (acc < 0 ? 0 : acc * 10) + (c - '0');
                if (acc > 999) {                 // adults and ages are small: a long number is an error, not a wrap
                    throw new SearchNode.ApiException(400, "occupancy must be adults[-childAge]*");
                }
            } else if (c == '-') {
                if (acc < 0 || n == occupancy.length) {
                    throw new SearchNode.ApiException(400, "occupancy must be adults[-childAge]*");
                }
                occupancy[n++] = acc;
                acc = -1;
            } else {
                throw new SearchNode.ApiException(400, "occupancy must be adults[-childAge]*");
            }
        }
        occupancyLength = n;
    }

    private String require(String name) {
        String v = get(name);
        if (v == null || v.isEmpty()) {
            throw new SearchNode.ApiException(400, name + " required");
        }
        return v;
    }

    /** Days since 1970-01-01 for a proleptic Gregorian date (H. Hinnant's days_from_civil). */
    static int epochDay(int y, int m, int d) {
        y -= m <= 2 ? 1 : 0;
        int era = (y >= 0 ? y : y - 399) / 400;
        int yoe = y - era * 400;
        int doy = (153 * (m + (m > 2 ? -3 : 9)) + 2) / 5 + d - 1;
        int doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
        return era * 146097 + doe - 719468;
    }
}
