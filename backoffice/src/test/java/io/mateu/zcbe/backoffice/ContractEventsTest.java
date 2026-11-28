package io.mateu.zcbe.backoffice;

import io.mateu.zcbe.backoffice.events.ContractEvents;
import io.mateu.zcbe.backoffice.events.Outbox;
import io.mateu.zcbe.backoffice.seed.SyntheticSeed;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.SnapshotCodec;
import io.mateu.zcbe.datagen.DatasetSpec;
import io.mateu.zcbe.datagen.SyntheticCatalog;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Outbox without Kafka: events are written with the change, carry the projected bytes, and drain once. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)   // commits changes: later classes get a fresh seed
class ContractEventsTest {

    private static final DatasetSpec SPEC = SyntheticSeed.spec("10");

    @Autowired
    ContractEvents events;
    @Autowired
    Outbox outbox;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    TransactionTemplate tx;

    private final List<Outbox.Row> sent = new ArrayList<>();

    @BeforeEach
    void emptyOutbox() {
        outbox.drain(rows -> { }, 100_000);
        sent.clear();
    }

    @Test
    void snapshotsAndInventoriesAreProjectedVersionedAndRelayedOnce() {
        long id = 3;
        HotelSnapshot expected = SyntheticCatalog.hotel(SPEC, (int) id, 0);
        tx.executeWithoutResult(s -> events.contractPublished(id, 7));
        tx.executeWithoutResult(s -> events.inventoryChanged(id, 7));
        assertEquals(2, outbox.pending());

        assertEquals(2, outbox.drain(sent::addAll, 100));
        assertEquals(0, outbox.pending());
        assertEquals(0, outbox.drain(sent::addAll, 100), "sent rows are not sent again");

        Outbox.Row snap = sent.get(0);
        assertEquals(ContractEvents.SNAPSHOTS, snap.topic());
        assertEquals(7, snap.contractVersion());
        assertEquals(snap.eventVersion(), snap.baseVersion());
        SnapshotCodec.Decoded d = SnapshotCodec.decode(snap.payload());
        assertEquals(snap.eventVersion(), d.hotelVersion);
        assertEquals(expected.contentHash(), d.snapshot.contentHash(), "the bytes are the projected contract");
        assertNotNull(snap.labelName());
        assertTrue(snap.labelPlans().split("\n").length == expected.plans(), snap.labelPlans());

        Outbox.Row inv = sent.get(1);
        assertEquals(ContractEvents.INVENTORY, inv.topic());
        assertEquals(snap.eventVersion(), inv.baseVersion(), "based on the snapshot just published");
        assertEquals(snap.eventVersion() + 1, inv.eventVersion(), "one sequence for both kinds");
        SnapshotCodec.Inventory i = SnapshotCodec.decodeInventory(inv.payload());
        assertEquals(id, i.hotelId);
        assertEquals(expected.contentHash(), d.snapshot.withInventory(i).contentHash());
        assertTrue(inv.payload().length < snap.payload().length / 2, inv.payload().length + " vs " + snap.payload().length);
    }

    @Test
    void noCommitNoEvent() {
        assertThrows(IllegalStateException.class, () -> tx.executeWithoutResult(s -> {
            events.contractPublished(4, 1);
            throw new IllegalStateException("the change fails");
        }));
        assertEquals(0, outbox.pending());
    }

    @Test
    void anInventoryWithoutAPublishedSnapshotPublishesTheSnapshot() {
        jdbc.update("update hotel set snapshot_seq = 0 where id = 5");
        tx.executeWithoutResult(s -> events.inventoryChanged(5, 0));
        outbox.drain(sent::addAll, 100);
        assertEquals(1, sent.size());
        assertEquals(ContractEvents.SNAPSHOTS, sent.get(0).topic());
    }

    @Test
    void aFailedDeliveryLeavesTheRowsPending() {
        tx.executeWithoutResult(s -> events.contractPublished(6, 1));
        assertThrows(IllegalStateException.class, () -> outbox.drain(rows -> {
            throw new java.io.IOException("broker down");
        }, 100));
        assertEquals(1, outbox.pending());
        assertEquals(1, outbox.drain(sent::addAll, 100));
    }
}
