package io.mateu.zcbe.node;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Minimal JSON writer into a reusable byte buffer: no reflection, no intermediate Strings for
 * numbers, money written from cents. One per worker thread.
 */
final class JsonWriter {

    private byte[] buf = new byte[64 * 1024];
    private int len;
    private boolean needComma;

    JsonWriter reset() {
        len = 0;
        needComma = false;
        return this;
    }

    byte[] buffer() {
        return buf;
    }

    int length() {
        return len;
    }

    JsonWriter beginObject() {
        comma();
        put('{');
        needComma = false;
        return this;
    }

    JsonWriter endObject() {
        put('}');
        needComma = true;
        return this;
    }

    JsonWriter beginArray() {
        comma();
        put('[');
        needComma = false;
        return this;
    }

    JsonWriter endArray() {
        put(']');
        needComma = true;
        return this;
    }

    /** Field name; the next value follows without a comma. */
    JsonWriter name(byte[] quotedNameColon) {
        comma();
        raw(quotedNameColon);
        needComma = false;
        return this;
    }

    JsonWriter value(long v) {
        comma();
        if (v < 0) {
            put('-');
            v = -v;
        }
        digits(v);
        needComma = true;
        return this;
    }

    JsonWriter value(boolean v) {
        comma();
        raw(v ? TRUE : FALSE);
        needComma = true;
        return this;
    }

    JsonWriter nullValue() {
        comma();
        raw(NULL);
        needComma = true;
        return this;
    }

    /** A value already encoded as JSON (e.g. a pre-escaped string with its quotes). */
    JsonWriter rawValue(byte[] json) {
        comma();
        raw(json);
        needComma = true;
        return this;
    }

    /** ASCII string value without characters that need escaping (ids, dates, enum names). */
    JsonWriter asciiValue(CharSequence s) {
        comma();
        put('"');
        for (int i = 0, n = s.length(); i < n; i++) {
            put((byte) s.charAt(i));
        }
        put('"');
        needComma = true;
        return this;
    }

    /** ISO date (yyyy-mm-dd) from an epoch day, without java.time objects. */
    JsonWriter dateValue(int epochDay) {
        comma();
        put('"');
        writeDate(epochDay);
        put('"');
        needComma = true;
        return this;
    }

    /** Decimal with two digits from a value in cents, e.g. 12345 -> 123.45. */
    JsonWriter centsAsDecimal(long cents) {
        comma();
        if (cents < 0) {
            put('-');
            cents = -cents;
        }
        digits(cents / 100);
        put('.');
        long c = cents % 100;
        put((byte) ('0' + c / 10));
        put((byte) ('0' + c % 10));
        needComma = true;
        return this;
    }

    void writeDate(int epochDay) {
        // civil-from-days (H. Hinnant), allocation-free
        long z = epochDay + 719468L;
        long era = (z >= 0 ? z : z - 146096) / 146097;
        long doe = z - era * 146097;
        long yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
        long y = yoe + era * 400;
        long doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
        long mp = (5 * doy + 2) / 153;
        long d = doy - (153 * mp + 2) / 5 + 1;
        long m = mp < 10 ? mp + 3 : mp - 9;
        if (m <= 2) {
            y++;
        }
        digits4(y);
        put('-');
        two(m);
        put('-');
        two(d);
    }

    static byte[] field(String name) {
        return ("\"" + name + "\":").getBytes(StandardCharsets.US_ASCII);
    }

    static byte[] string(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') {
                sb.append('\\').append(c);
            } else if (c < 0x20) {
                sb.append(String.format("\\u%04x", (int) c));
            } else {
                sb.append(c);
            }
        }
        return sb.append('"').toString().getBytes(StandardCharsets.UTF_8);
    }

    private static final byte[] TRUE = "true".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] FALSE = "false".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] NULL = "null".getBytes(StandardCharsets.US_ASCII);

    private void comma() {
        if (needComma) {
            put(',');
        }
    }

    private void digits(long v) {
        if (v >= 10) {
            digits(v / 10);
        }
        put((byte) ('0' + v % 10));
    }

    private void digits4(long v) {
        put((byte) ('0' + v / 1000 % 10));
        put((byte) ('0' + v / 100 % 10));
        two(v % 100);
    }

    private void two(long v) {
        put((byte) ('0' + v / 10));
        put((byte) ('0' + v % 10));
    }

    private void raw(byte[] b) {
        ensure(b.length);
        System.arraycopy(b, 0, buf, len, b.length);
        len += b.length;
    }

    private void put(char c) {
        put((byte) c);
    }

    private void put(byte b) {
        if (len == buf.length) {
            ensure(1);
        }
        buf[len++] = b;
    }

    private void ensure(int extra) {
        if (len + extra > buf.length) {
            buf = Arrays.copyOf(buf, Math.max(buf.length * 2, len + extra));
        }
    }
}
