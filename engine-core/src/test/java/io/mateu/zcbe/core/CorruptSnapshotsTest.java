package io.mateu.zcbe.core;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.SplittableRandom;

import static io.mateu.zcbe.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Snapshots come from the network: a corrupt one must be rejected when it is decoded, never fail
 * (or price wrongly) inside a search. Found by the C port, whose decoder validates everything.
 */
class CorruptSnapshotsTest {

    @Test
    void truncatedAndTrailingBytesAreRejected() {
        byte[] ok = SnapshotCodec.encode(UpdatesTest.rich(), 1);
        assertThrows(IllegalArgumentException.class, () -> SnapshotCodec.decode(Arrays.copyOf(ok, ok.length - 1)));
        assertThrows(IllegalArgumentException.class, () -> SnapshotCodec.decode(Arrays.copyOf(ok, ok.length + 1)));
        byte[] inv = SnapshotCodec.encodeInventory(UpdatesTest.rich(), 1);
        assertThrows(IllegalArgumentException.class, () -> SnapshotCodec.decodeInventory(Arrays.copyOf(inv, inv.length - 3)));
        assertThrows(IllegalArgumentException.class, () -> SnapshotCodec.decodeInventory(Arrays.copyOf(inv, inv.length + 2)));
    }

    @Test
    void aHugeWordCountIsRejectedNotOverflowed() {
        byte[] bad = SnapshotCodec.encode(UpdatesTest.rich(), 1);
        bad[47] = 0x6a;     // words (bytes 44..47) ~1.8e9: used to overflow an int in the bit fast paths
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> SnapshotCodec.decode(bad));
        assertTrue(e.getMessage().endsWith(": words"), e.getMessage());
    }

    @Test
    void builtSnapshotsPassTheValidation() {
        HotelSnapshot s = UpdatesTest.rich();
        s.validate();
        SnapshotCodec.decode(SnapshotCodec.encode(s, 7)).snapshot.validate();
    }

    @Test
    void randomlyCorruptedSnapshotsAreRejectedOrSearchSafely() {
        byte[] ok = SnapshotCodec.encode(UpdatesTest.rich(), 1);
        SplittableRandom rnd = new SplittableRandom(42);
        int rejected = 0;
        int accepted = 0;
        for (int trial = 0; trial < 3000; trial++) {
            byte[] bad = ok.clone();
            for (int k = 1 + rnd.nextInt(4); k > 0; k--) {
                bad[16 + rnd.nextInt(bad.length - 16)] ^= (byte) (1 << rnd.nextInt(8));
            }
            HotelSnapshot s;
            try {
                s = SnapshotCodec.decode(bad).snapshot;
            } catch (IllegalArgumentException e) {
                rejected++;
                continue;
            } catch (RuntimeException e) {
                fail("trial " + trial + ": decode must reject with IllegalArgumentException, got " + e);
                return;
            }
            accepted++;
            SearchEngine engine = new SearchEngine(new CatalogRef(new Catalog(s)));
            SearchResult result = new SearchResult(1);
            for (int nights = 1; nights <= 7; nights += 3) {
                SearchRequest req = request(nights, 2);
                int found = engine.search(req, result);
                for (int i = 0; i < found; i++) {
                    assertTrue(result.sellingCents(i) >= 0, "trial " + trial + ": negative price");
                }
            }
        }
        assertTrue(rejected > 0, "the fuzz must exercise the validation");
        System.out.println("corrupt snapshots: " + rejected + " rejected, " + accepted + " accepted and searched safely");
    }
}
