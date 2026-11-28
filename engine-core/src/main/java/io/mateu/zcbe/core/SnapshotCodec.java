package io.mateu.zcbe.core;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Binary wire format of a {@link HotelSnapshot} and of a hotel's inventory: what the write side
 * publishes and the search nodes (in any language) load. Little-endian, length-prefixed arrays, in
 * the declaration order of the snapshot's fields.
 *
 * <pre>
 *   snapshot  := "ZCBS" i32 version i64 hotelVersion fields...
 *   inventory := "ZCBI" i32 version i32 hotelId i64 hotelVersion short[] allotment long[] bits
 *   array     := i32 length (never negative), elements
 * </pre>
 *
 * Decoding is strict: truncated input, trailing bytes and any offset, index or value the search
 * would read out of range are rejected with {@link IllegalArgumentException} ({@code HotelSnapshot.validate}).
 * <pre>
 * </pre>
 */
public final class SnapshotCodec {

    public static final int FORMAT_VERSION = 1;
    private static final int SNAPSHOT_MAGIC = 0x5342435A;   // "ZCBS" little-endian
    private static final int INVENTORY_MAGIC = 0x4942435A;  // "ZCBI"

    private SnapshotCodec() {
    }

    // ------------------------------------------------------------------ snapshot

    public static byte[] encode(HotelSnapshot s, long hotelVersion) {
        Out out = new Out(64 * 1024);
        out.writeInt(SNAPSHOT_MAGIC);
        out.writeInt(FORMAT_VERSION);
        out.writeLong(hotelVersion);
        s.writeTo(out);
        return out.toByteArray();
    }

    public static Decoded decode(byte[] bytes) {
        In in = new In(bytes);
        if (in.readInt() != SNAPSHOT_MAGIC) {
            throw new IllegalArgumentException("not a ZCBE snapshot");
        }
        int version = in.readInt();
        if (version != FORMAT_VERSION) {
            throw new IllegalArgumentException("unsupported snapshot format " + version);
        }
        try {
            long hotelVersion = in.readLong();
            HotelSnapshot snapshot = new HotelSnapshot(in);
            in.requireEnd();
            snapshot.validate();
            return new Decoded(snapshot, hotelVersion);
        } catch (java.nio.BufferUnderflowException e) {
            throw new IllegalArgumentException("truncated snapshot");
        }
    }

    /** A decoded snapshot and the version of the hotel it represents. */
    public static final class Decoded {
        public final HotelSnapshot snapshot;
        public final long hotelVersion;

        Decoded(HotelSnapshot snapshot, long hotelVersion) {
            this.snapshot = snapshot;
            this.hotelVersion = hotelVersion;
        }
    }

    // ------------------------------------------------------------------ inventory

    public static byte[] encodeInventory(HotelSnapshot s, long hotelVersion) {
        Out out = new Out(16 * 1024);
        out.writeInt(INVENTORY_MAGIC);
        out.writeInt(FORMAT_VERSION);
        out.writeInt(s.hotelId);
        out.writeLong(hotelVersion);
        out.writeShorts(s.allotment);
        out.writeLongs(s.bits);
        return out.toByteArray();
    }

    /** Inventory of a hotel, to be applied to its current snapshot with {@link HotelSnapshot#withInventory}. */
    public static final class Inventory {
        public final int hotelId;
        public final long hotelVersion;
        final short[] allotment;
        final long[] bits;

        Inventory(int hotelId, long hotelVersion, short[] allotment, long[] bits) {
            this.hotelId = hotelId;
            this.hotelVersion = hotelVersion;
            this.allotment = allotment;
            this.bits = bits;
        }
    }

    public static Inventory decodeInventory(byte[] bytes) {
        In in = new In(bytes);
        if (in.readInt() != INVENTORY_MAGIC) {
            throw new IllegalArgumentException("not a ZCBE inventory");
        }
        int version = in.readInt();
        if (version != FORMAT_VERSION) {
            throw new IllegalArgumentException("unsupported inventory format " + version);
        }
        try {
            int hotelId = in.readInt();
            long hotelVersion = in.readLong();
            Inventory inventory = new Inventory(hotelId, hotelVersion, in.readShorts(), in.readLongs());
            in.requireEnd();
            for (short units : inventory.allotment) {
                if (units < 0) {
                    throw new IllegalArgumentException("corrupt inventory of hotel " + hotelId + ": negative allotment");
                }
            }
            return inventory;
        } catch (java.nio.BufferUnderflowException e) {
            throw new IllegalArgumentException("truncated inventory");
        }
    }

    // ------------------------------------------------------------------ primitives

    /** Growable little-endian writer. */
    static final class Out {
        private ByteBuffer buf;

        Out(int capacity) {
            buf = ByteBuffer.allocate(capacity).order(ByteOrder.LITTLE_ENDIAN);
        }

        private void ensure(int n) {
            if (buf.remaining() < n) {
                ByteBuffer bigger = ByteBuffer.allocate(Math.max(buf.capacity() * 2, buf.position() + n)).order(ByteOrder.LITTLE_ENDIAN);
                buf.flip();
                bigger.put(buf);
                buf = bigger;
            }
        }

        void writeInt(int v) {
            ensure(4);
            buf.putInt(v);
        }

        void writeLong(long v) {
            ensure(8);
            buf.putLong(v);
        }

        void writeString(String v) {
            writeBytes(v.getBytes(StandardCharsets.UTF_8));
        }

        void writeBytes(byte[] v) {
            ensure(4 + v.length);
            buf.putInt(v.length);
            buf.put(v);
        }

        void writeBooleans(boolean[] v) {
            ensure(4 + v.length);
            buf.putInt(v.length);
            for (boolean b : v) {
                buf.put((byte) (b ? 1 : 0));
            }
        }

        void writeShorts(short[] v) {
            ensure(4 + 2 * v.length);
            buf.putInt(v.length);
            buf.asShortBuffer().put(v);
            buf.position(buf.position() + 2 * v.length);
        }

        void writeInts(int[] v) {
            ensure(4 + 4 * v.length);
            buf.putInt(v.length);
            buf.asIntBuffer().put(v);
            buf.position(buf.position() + 4 * v.length);
        }

        void writeLongs(long[] v) {
            ensure(4 + 8 * v.length);
            buf.putInt(v.length);
            buf.asLongBuffer().put(v);
            buf.position(buf.position() + 8 * v.length);
        }

        byte[] toByteArray() {
            byte[] out = new byte[buf.position()];
            buf.flip();
            buf.get(out);
            return out;
        }
    }

    /** Little-endian reader. */
    static final class In {
        private final ByteBuffer buf;

        In(byte[] bytes) {
            buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        }

        int readInt() {
            return buf.getInt();
        }

        void requireEnd() {
            if (buf.hasRemaining()) {
                throw new IllegalArgumentException(buf.remaining() + " trailing bytes");
            }
        }

        long readLong() {
            return buf.getLong();
        }

        String readString() {
            return new String(readBytes(), StandardCharsets.UTF_8);
        }

        byte[] readBytes() {
            byte[] v = new byte[length()];
            buf.get(v);
            return v;
        }

        boolean[] readBooleans() {
            boolean[] v = new boolean[length()];
            for (int i = 0; i < v.length; i++) {
                v[i] = buf.get() != 0;
            }
            return v;
        }

        short[] readShorts() {
            short[] v = new short[length()];
            buf.asShortBuffer().get(v);
            buf.position(buf.position() + 2 * v.length);
            return v;
        }

        int[] readInts() {
            int[] v = new int[length()];
            buf.asIntBuffer().get(v);
            buf.position(buf.position() + 4 * v.length);
            return v;
        }

        long[] readLongs() {
            long[] v = new long[length()];
            buf.asLongBuffer().get(v);
            buf.position(buf.position() + 8 * v.length);
            return v;
        }

        private int length() {
            int n = buf.getInt();
            if (n < 0 || n > buf.remaining()) {
                throw new IllegalArgumentException("corrupt array length " + n);
            }
            return n;
        }
    }
}
