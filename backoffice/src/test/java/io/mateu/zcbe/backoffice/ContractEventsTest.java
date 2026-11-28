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

    @Test
    void rowsCarryTheDestinationAndAMoveWritesTombstonesForTheOldOne() {
        long id = 7;
        tx.executeWithoutResult(s -> events.contractPublished(id, 1));
        outbox.drain(sent::addAll, 100);
        assertEquals(0, sent.get(0).destinationId());
        long before = sent.get(0).eventVersion();
        sent.clear();

        jdbc.update("insert into destination (id, name, profile) values (17, 'Elsewhere', 'CITY')");
        jdbc.update("update hotel set destination_id = 17 where id = ?", id);
        // an inventory change of a moved hotel becomes the move: tombstones (old destination) + snapshot (new)
        tx.executeWithoutResult(s -> events.inventoryChanged(id, 1));
        outbox.drain(sent::addAll, 100);
        assertEquals(3, sent.size(), sent.toString());
        Outbox.Row t1 = sent.get(0);
        Outbox.Row t2 = sent.get(1);
        Outbox.Row snap = sent.get(2);
        assertTrue(t1.tombstone() && t2.tombstone());
        assertEquals(List.of(ContractEvents.SNAPSHOTS, ContractEvents.INVENTORY), List.of(t1.topic(), t2.topic()));
        assertEquals(0, t1.destinationId(), "tombstones go to the old destination's partition");
        assertEquals(0, t2.destinationId());
        assertEquals(t1.eventVersion(), t2.eventVersion());
        assertTrue(t1.eventVersion() > before, "newer than the hotel's last event in the old destination");
        assertEquals(ContractEvents.SNAPSHOTS, snap.topic());
        assertFalse(snap.tombstone());
        assertEquals(17, snap.destinationId());
        assertTrue(snap.eventVersion() > t1.eventVersion(), "older than its first event in the new one");
        assertEquals(17, SnapshotCodec.decode(snap.payload()).snapshot.destinationId());
        sent.clear();

        // settled: the next events are ordinary, in the new destination
        tx.executeWithoutResult(s -> events.inventoryChanged(id, 1));
        outbox.drain(sent::addAll, 100);
        assertEquals(1, sent.size());
        assertEquals(ContractEvents.INVENTORY, sent.get(0).topic());
        assertEquals(17, sent.get(0).destinationId());
    }
}
