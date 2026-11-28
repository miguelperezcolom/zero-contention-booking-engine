package io.mateu.zcbe.backoffice.events;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * The outbox table: pending rows are drained in id order, handed to a {@link Sender} and marked
 * sent in the same transaction. Rows are locked with {@code FOR UPDATE SKIP LOCKED}, so several
 * backoffice instances can relay concurrently without sending a row twice in normal operation. If
 * the sender succeeds but the commit fails, the rows are sent again: delivery is at-least-once and
 * the search nodes discard duplicates by version.
 */
@Component
public class Outbox {

    /**
     * One pending event. {@code destinationId}: the hotel's destination when the event was written
     * (it picks the partition); {@code payload} null = a tombstone for that destination's partition.
     */
    public record Row(long id, String topic, long hotelId, long eventVersion, long baseVersion, long contractVersion,
                      String labelName, Integer labelStars, String labelPlans, byte[] payload, long createdUs,
                      long destinationId) {
        public boolean tombstone() {
            return payload == null;
        }
    }

    /** Delivers a batch; returns normally only when every row is durably accepted. */
    public interface Sender {
        void send(List<Row> rows) throws Exception;
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public Outbox(JdbcTemplate jdbc, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.tx = tx;
    }

    /** Sends up to {@code limit} pending rows; returns how many were sent. */
    public int drain(Sender sender, int limit) {
        Integer n = tx.execute(status -> {
            List<Row> rows = jdbc.query("select id, topic, hotel_id, event_version, base_version, contract_version,"
                            + " label_name, label_stars, label_plans, payload, created_us,"
                            // rows from before V5 have no destination: the hotel's (a scalar subquery, so only
                            // the outbox rows are locked)
                            + " coalesce(destination_id, (select h.destination_id from hotel h where h.id = event_outbox.hotel_id), 0)"
                            + " from event_outbox"
                            + " where sent_at is null order by id limit ? for update skip locked",
                    (rs, i) -> new Row(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getLong(4), rs.getLong(5),
                            rs.getLong(6), rs.getString(7), (Integer) rs.getObject(8), rs.getString(9), rs.getBytes(10),
                            rs.getLong(11), rs.getLong(12)), limit);
            if (rows.isEmpty()) {
                return 0;
            }
            try {
                sender.send(rows);
            } catch (Exception e) {
                throw new IllegalStateException("outbox delivery failed", e);
            }
            Timestamp now = Timestamp.from(Instant.now());
            jdbc.batchUpdate("update event_outbox set sent_at = ? where id = ?", rows, rows.size(),
                    (ps, r) -> {
                        ps.setTimestamp(1, now);
                        ps.setLong(2, r.id());
                    });
            return rows.size();
        });
        return n == null ? 0 : n;
    }

    public int pending() {
        Integer n = jdbc.queryForObject("select count(*) from event_outbox where sent_at is null", Integer.class);
        return n == null ? 0 : n;
    }

    /** Deletes rows sent more than {@code retention} ago (snapshots are tens of KB each). */
    public int purge(Duration retention) {
        return jdbc.update("delete from event_outbox where sent_at is not null and sent_at < ?",
                Timestamp.from(Instant.now().minus(retention)));
    }
}
