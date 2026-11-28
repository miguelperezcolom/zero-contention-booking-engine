package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class BitsTest {

    @Test
    void anySetMatchesANaiveScan() {
        Random random = new Random(7);
        int bits = 365;
        for (int iteration = 0; iteration < 2_000; iteration++) {
            long[] w = new long[1 + Bits.words(bits)];   // offset 1 to test base
            boolean[] naive = new boolean[bits];
            for (int k = random.nextInt(4); k > 0; k--) {
                int i = random.nextInt(bits);
                Bits.set(w, 1, i, true);
                naive[i] = true;
            }
            int from = random.nextInt(bits);
            int to = from + 1 + random.nextInt(bits - from);
            boolean expected = false;
            for (int i = from; i < to; i++) {
                expected |= naive[i];
            }
            assertEquals(expected, Bits.anySet(w, 1, from, to), "from=" + from + " to=" + to);
        }
    }

    @Test
    void setAndClear() {
        long[] w = new long[2];
        Bits.set(w, 0, 64, true);
        assertTrue(Bits.get(w, 0, 64));
        assertFalse(Bits.get(w, 0, 0));
        Bits.set(w, 0, 64, false);
        assertFalse(Bits.anySet(w, 0, 0, 128));
    }
}
