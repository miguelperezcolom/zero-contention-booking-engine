package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import java.util.BitSet;

import static org.junit.jupiter.api.Assertions.*;

/** The destination -> partition function shared by the write side and the search nodes. */
class EventPartitionsTest {

    @Test
    void destinationModPartitions() {
        assertEquals(0, EventPartitions.of(0, 16));
        assertEquals(5, EventPartitions.of(5, 16));
        assertEquals(0, EventPartitions.of(16, 16));
        assertEquals(7, EventPartitions.of(71, 16));
        assertEquals(0, EventPartitions.of(71, 1), "one partition: everything in 0");
        assertEquals(2, EventPartitions.of(5_000_000_002L, 4), "long ids");
        assertThrows(IllegalArgumentException.class, () -> EventPartitions.of(1, 0));
    }

    @Test
    void partitionsOfADestinationSet() {
        BitSet ds = new BitSet();
        ds.set(0, 3);                 // 0,1,2
        assertEquals(bits(0, 1, 2), EventPartitions.of(ds, 16));
        ds.set(16);                   // shares partition 0
        ds.set(35);                   // 35 mod 16 = 3
        assertEquals(bits(0, 1, 2, 3), EventPartitions.of(ds, 16));
        BitSet all = new BitSet();
        all.set(0, 72);
        assertEquals(16, EventPartitions.of(all, 16).cardinality(), "72 destinations cover every partition");
        assertEquals(bits(0), EventPartitions.of(ds, 1));
    }

    private static BitSet bits(int... ps) {
        BitSet b = new BitSet();
        for (int p : ps) {
            b.set(p);
        }
        return b;
    }
}
