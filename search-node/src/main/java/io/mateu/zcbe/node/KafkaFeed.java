package io.mateu.zcbe.node;

import io.mateu.zcbe.core.EventPartitions;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * Kafka transport of the {@link CatalogFeed}. No consumer group: the node assigns itself the
 * partitions it needs of both topics and reads them from the beginning (both are compacted, key =
 * hotel id, so the beginning is the latest state of each hotel).
 *
 * <p>Partitions: the write side puts a hotel's events in partition {@code destinationId mod P}
 * ({@link EventPartitions}; {@code P} read from each topic's metadata). A node serving every
 * destination assigns every partition; a shard ({@code -Dzcbe.destinations}) only the partitions of
 * its destinations, so its bootstrap reads its share of the topics, not all of them. Several
 * destinations share a partition, so {@link CatalogFeed} still filters by destination. Tombstones
 * (null value: the hotel left that partition) go to {@link CatalogFeed#tombstone}.
 *
 * <ol>
 *   <li>{@link #bootstrap}: reads up to the end offsets taken at start, then the node is ready;</li>
 *   <li>{@link #start}: one daemon thread polls and applies each poll as one batch / one swap.
 *       It is the only writer of the catalog.</li>
 * </ol>
 * Offsets are never committed: a restarted node bootstraps again from the compacted topics.
 */
final class KafkaFeed implements Runnable {

    static final String SNAPSHOTS = "zcbe.snapshots";
    static final String INVENTORY = "zcbe.inventory";
    static final String H_VERSION = "zcbe-version";
    static final String H_BASE = "zcbe-base-version";
    static final String H_CREATED = "zcbe-created-us";
    static final String H_NAME = "zcbe-hotel-name";
    static final String H_STARS = "zcbe-stars";
    static final String H_PLANS = "zcbe-plan-names";

    private static final boolean TRACE = Boolean.getBoolean("zcbe.feed.trace");
    /** Read every partition even when sharded (topics written by a producer that does not partition by destination). */
    private static final boolean ALL_PARTITIONS = Boolean.getBoolean("zcbe.kafka.all-partitions");
    private final CatalogFeed feed;
    private final DestinationFilter destinations;
    private final KafkaConsumer<byte[], byte[]> consumer;
    /** Bootstrap figures (records, key + value bytes as delivered, i.e. uncompressed). */
    long bootstrapRecords;
    long bootstrapBytes;
    private volatile boolean running = true;
    private Thread thread;

    KafkaFeed(String bootstrapServers, CatalogFeed feed) {
        this(bootstrapServers, feed, DestinationFilter.ALL);
    }

    KafkaFeed(String bootstrapServers, CatalogFeed feed, DestinationFilter destinations) {
        this.feed = feed;
        this.destinations = destinations;
        Properties p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        p.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        p.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        p.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        p.put(ConsumerConfig.CLIENT_ID_CONFIG, "zcbe-search-node");
        p.put(ConsumerConfig.FETCH_MAX_WAIT_MS_CONFIG, "50");
        p.put(ConsumerConfig.MAX_PARTITION_FETCH_BYTES_CONFIG, String.valueOf(16 * 1024 * 1024));
        p.put(ConsumerConfig.FETCH_MAX_BYTES_CONFIG, String.valueOf(64 * 1024 * 1024));
        p.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, "2000");
        p.put(ConsumerConfig.RECEIVE_BUFFER_CONFIG, System.getProperty("zcbe.kafka.receive-buffer", "65536"));
        this.consumer = new KafkaConsumer<>(p);
    }

    /** Blocks until both topics have been read up to the end offsets seen at start. */
    void bootstrap(Duration topicWait) {
        long t0 = System.nanoTime();
        List<TopicPartition> parts = new ArrayList<>();
        int total = 0;
        for (String topic : List.of(SNAPSHOTS, INVENTORY)) {
            int p = partitionCount(topic, topicWait);
            total += p;
            parts.addAll(assignment(topic, p, ALL_PARTITIONS ? DestinationFilter.ALL : destinations));
        }
        consumer.assign(parts);
        consumer.seekToBeginning(parts);
        Map<TopicPartition, Long> end = consumer.endOffsets(parts);
        long[] counted = new long[2];
        while (!caughtUp(end)) {
            ConsumerRecords<byte[], byte[]> batch = consumer.poll(Duration.ofMillis(200));
            for (ConsumerRecord<byte[], byte[]> r : batch) {
                counted[1] += Math.max(0, r.serializedKeySize()) + Math.max(0, r.serializedValueSize());
            }
            counted[0] += apply(batch);
            feed.flush(false);
        }
        bootstrapRecords = counted[0];
        bootstrapBytes = counted[1];
        System.out.printf("feed: bootstrapped %d hotels from %d records (%.1f MB, %.1f MB fetched) of %d/%d partitions"
                        + " in %d ms (%d filtered, %d tombstones, %d inventories parked, %d stale, %d rejected)%n",
                feed.ref.get().size(), bootstrapRecords, bootstrapBytes / 1e6, fetchedBytes() / 1e6, parts.size(), total,
                (System.nanoTime() - t0) / 1_000_000, feed.filtered, feed.tombstones, feed.parkedCount(), feed.stale, feed.rejected);
    }

    /**
     * The partitions of {@code topic} (of {@code partitions}) a node serving {@code destinations}
     * reads: all of them for {@link DestinationFilter#ALL}, else {@code {d mod partitions}}.
     */
    static List<TopicPartition> assignment(String topic, int partitions, DestinationFilter destinations) {
        List<TopicPartition> out = new ArrayList<>();
        java.util.BitSet ps = destinations.partitions(partitions);
        for (int p = ps.nextSetBit(0); p >= 0; p = ps.nextSetBit(p + 1)) {
            out.add(new TopicPartition(topic, p));
        }
        return out;
    }

    /** Bytes the consumer fetched from the brokers so far (compressed, as on the wire), or -1. */
    private double fetchedBytes() {
        for (Map.Entry<org.apache.kafka.common.MetricName, ? extends org.apache.kafka.common.Metric> e : consumer.metrics().entrySet()) {
            org.apache.kafka.common.MetricName n = e.getKey();
            if (n.name().equals("bytes-consumed-total") && n.group().equals("consumer-fetch-manager-metrics")
                    && !n.tags().containsKey("topic")) {
                Object v = e.getValue().metricValue();
                return v instanceof Number ? ((Number) v).doubleValue() : -1;   // Java 11 (Pi build)
            }
        }
        return -1;
    }

    void start() {
        thread = new Thread(this, "catalog-feed");
        thread.setDaemon(true);
        thread.start();
    }

    @Override
    public void run() {
        try {
            while (running) {
                ConsumerRecords<byte[], byte[]> batch = consumer.poll(Duration.ofMillis(500));
                if (!batch.isEmpty()) {
                    apply(batch);
                    feed.flush(true);
                }
            }
        } catch (org.apache.kafka.common.errors.WakeupException e) {
            // closing
        } finally {
            consumer.close();
        }
    }

    void stop() {
        running = false;
        consumer.wakeup();
    }

    private int apply(ConsumerRecords<byte[], byte[]> batch) {
        int n = 0;
        for (ConsumerRecord<byte[], byte[]> r : batch) {
            n++;
            if (r.value() == null) {                    // tombstone: the hotel left this partition
                try {
                    feed.tombstone(Integer.parseInt(new String(r.key(), StandardCharsets.US_ASCII)),
                            longHeader(r, H_VERSION, Long.MAX_VALUE));
                } catch (RuntimeException e) {
                    feed.rejected++;
                }
                continue;
            }
            long created = longHeader(r, H_CREATED, 0);
            if (TRACE && created > 0) {
                long now = Visibility.nowMicros();
                System.out.printf("trace: %s hotel %s %d B: created->sent %d µs, sent->producer timestamp %d µs, ->received %d µs%n",
                        r.topic(), new String(r.key(), StandardCharsets.US_ASCII), r.value().length,
                        longHeader(r, "zcbe-sent-us", 0) - created, r.timestamp() * 1000 - longHeader(r, "zcbe-sent-us", 0),
                        now - r.timestamp() * 1000);
            }
            if (SNAPSHOTS.equals(r.topic())) {
                feed.snapshot(r.value(), labels(r), created);
            } else {
                feed.inventory(r.value(), longHeader(r, H_BASE, 0), created);
            }
        }
        return n;
    }

    private boolean caughtUp(Map<TopicPartition, Long> end) {
        for (Map.Entry<TopicPartition, Long> e : end.entrySet()) {
            if (consumer.position(e.getKey()) < e.getValue()) {
                return false;
            }
        }
        return true;
    }

    private int partitionCount(String topic, Duration wait) {
        long deadline = System.nanoTime() + wait.toNanos();
        while (true) {
            List<PartitionInfo> info = consumer.partitionsFor(topic, Duration.ofSeconds(5));
            if (info != null && !info.isEmpty()) {
                return info.size();
            }
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("topic " + topic + " not found (is the backoffice relay running?)");
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }

    private static StaticInfo.Labels labels(ConsumerRecord<byte[], byte[]> r) {
        String name = header(r, H_NAME);
        if (name == null) {
            return null;
        }
        String plans = header(r, H_PLANS);
        return new StaticInfo.Labels(name, (int) longHeader(r, H_STARS, 0),
                plans == null || plans.isEmpty() ? new String[0] : plans.split("\n", -1));
    }

    private static String header(ConsumerRecord<byte[], byte[]> r, String key) {
        Header h = r.headers().lastHeader(key);
        return h == null || h.value() == null ? null : new String(h.value(), StandardCharsets.UTF_8);
    }

    private static long longHeader(ConsumerRecord<byte[], byte[]> r, String key, long dflt) {
        String v = header(r, key);
        try {
            return v == null ? dflt : Long.parseLong(v);
        } catch (NumberFormatException e) {
            return dflt;
        }
    }
}
