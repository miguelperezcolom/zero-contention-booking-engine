package io.mateu.zcbe.core;

/** Bitset helpers over {@code long[]} words. A bitset may live at a word offset inside a larger array. */
final class Bits {

    private Bits() {
    }

    static int words(int bits) {
        return (bits + 63) >>> 6;
    }

    static boolean get(long[] w, int base, int i) {
        return (w[base + (i >>> 6)] & (1L << i)) != 0;
    }

    static void set(long[] w, int base, int i, boolean value) {
        if (value) {
            w[base + (i >>> 6)] |= 1L << i;
        } else {
            w[base + (i >>> 6)] &= ~(1L << i);
        }
    }

    /** True if any bit in {@code [from, to)} is set. Requires {@code from < to}. */
    static boolean anySet(long[] w, int base, int from, int to) {
        int fw = from >>> 6;
        int lw = (to - 1) >>> 6;
        long firstMask = -1L << from;              // shift uses (from & 63)
        long lastMask = -1L >>> (63 - ((to - 1) & 63));
        if (fw == lw) {
            return (w[base + fw] & firstMask & lastMask) != 0;
        }
        if ((w[base + fw] & firstMask) != 0) {
            return true;
        }
        for (int i = fw + 1; i < lw; i++) {
            if (w[base + i] != 0) {
                return true;
            }
        }
        return (w[base + lw] & lastMask) != 0;
    }
}
