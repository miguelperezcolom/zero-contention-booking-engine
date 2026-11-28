-- The event topics are partitioned by destination (io.mateu.zcbe.core.EventPartitions: partition =
-- destination id mod the topic's partition count), so a sharded search node reads only its partitions.
--
-- event_outbox.destination_id: the hotel's destination when the event was written (the relay picks the
--   partition from it). Null on rows written before this migration: the relay reads the hotel's.
-- event_outbox.payload null: a tombstone (the hotel moved to another destination; written for the old
--   one, so compaction deletes the hotel's records from the old partition).
-- hotel.event_destination_id: destination of the hotel's last published event, to detect a move.
alter table event_outbox add column destination_id bigint;
alter table event_outbox alter column payload drop not null;
alter table hotel add column event_destination_id bigint;
