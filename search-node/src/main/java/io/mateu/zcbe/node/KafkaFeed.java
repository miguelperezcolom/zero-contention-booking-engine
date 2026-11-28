package io.mateu.zcbe.node;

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
 * Kafka transport of the {@link CatalogFeed}. Every node needs every hotel, so there is no consumer
 * group: the node assigns itself all partitions of both topics and reads them from the beginning
 * (both are compacted, key = hotel id, so the beginning is the latest state of each hotel).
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
    static final String H_BASE = "zcbe-base-version";
    static final String H_CREATED = "zcbe-created-us";
    static final String H_NAME = "zcbe-hotel-name";
    static final String H_STARS = "zcbe-stars";
    static final String H_PLANS = "zcbe-plan-names";

    private static final boolean TRACE = Boolean.getBoolean("zcbe.feed.trace");
    private final CatalogFeed feed;
    private final KafkaConsumer<byte[], byte[]> consumer;
    private volatile boolean running = true;
    private Thread thread;

    KafkaFeed(String bootstrapServers, CatalogFeed feed) {
        this.feed = feed;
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
        parts.addAll(partitions(SNAPSHOTS, topicWait));
        parts.addAll(partitions(INVENTORY, topicWait));
        consumer.assign(parts);
        consumer.seekToBeginning(parts);
        Map<TopicPartition, Long> end = consumer.endOffsets(parts);
        long records = 0;
        while (!caughtUp(end)) {
            records += apply(consumer.poll(Duration.ofMillis(200)));
            feed.flush(false);
        }
        System.out.printf("feed: bootstrapped %d hotels from %d records in %d ms (%d inventories parked, %d stale, %d rejected)%n",
                feed.ref.get().size(), records, (System.nanoTime() - t0) / 1_000_000, feed.parkedCount(), feed.stale, feed.rejected);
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
            if (r.value() == null) {
                continue;                               // tombstone: hotels are never removed (yet)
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

    private List<TopicPartition> partitions(String topic, Duration wait) {
        long deadline = System.nanoTime() + wait.toNanos();
        while (true) {
            List<PartitionInfo> info = consumer.partitionsFor(topic, Duration.ofSeconds(5));
            if (info != null && !info.isEmpty()) {
                List<TopicPartition> parts = new ArrayList<>();
                for (PartitionInfo pi : info) {
                    parts.add(new TopicPartition(topic, pi.partition()));
                }
                return parts;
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
