package io.mateu.zcbe.backoffice.events;

import io.mateu.zcbe.core.EventPartitions;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.errors.TopicExistsException;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

/**
 * Relays the outbox to Kafka. Enabled only when {@code zcbe.kafka=host:port} is set (without it the
 * outbox just accumulates, which is what the tests and a Kafka-less backoffice do).
 *
 * <p>One thread: woken right after a commit that wrote events ({@link OutboxSignal}) or every
 * {@code zcbe.outbox.poll-ms}; drains the outbox in id order, waits for the broker's acks (acks=all,
 * idempotent producer), then marks the rows sent. Key = hotel id (compaction keeps the latest
 * state per hotel); partition = the hotel's destination mod the topic's partition count
 * ({@link EventPartitions}), so a hotel's events keep their order inside its partition and a node
 * serving some destinations reads only their partitions. The count is read from the topic's
 * metadata (an existing topic keeps its own); {@code zcbe.kafka.partitions} (default
 * {@value EventPartitions#DEFAULT_PARTITIONS}) is used only to create missing topics. Both topics
 * are compacted (the value is the hotel's full state, a snapshot or a whole inventory), so a node
 * bootstraps from them; a row without payload is sent as a tombstone (the hotel left that
 * destination, see {@link ContractEvents}).
 */
@Component
@ConditionalOnProperty("zcbe.kafka")
public class OutboxRelay implements SmartLifecycle, Outbox.Sender {

    private static final Logger LOG = LoggerFactory.getLogger(OutboxRelay.class);
    private static final int BATCH = 200;
    private static final int MAX_MESSAGE = 16 * 1024 * 1024;

    private final Outbox outbox;
    private final OutboxSignal signal;
    private final String bootstrap;
    private final long pollMs;
    private final int partitions;
    private final Duration retention;
    private final String compression;
    private volatile boolean running;
    private Thread thread;
    private KafkaProducer<byte[], byte[]> producer;
    /** Partition count of each topic, from its metadata. */
    private final Map<String, Integer> topicPartitions = new java.util.concurrent.ConcurrentHashMap<>();

    public OutboxRelay(Outbox outbox, OutboxSignal signal, @Value("${zcbe.kafka}") String bootstrap,
                       @Value("${zcbe.outbox.poll-ms:1000}") long pollMs,
                       @Value("${zcbe.kafka.partitions:" + EventPartitions.DEFAULT_PARTITIONS + "}") int partitions,
                       @Value("${zcbe.outbox.retention:PT1H}") Duration retention,
                       @Value("${zcbe.kafka.compression:lz4}") String compression) {
        this.compression = compression;
        this.outbox = outbox;
        this.signal = signal;
        this.bootstrap = bootstrap;
        this.pollMs = pollMs;
        this.partitions = partitions;
        this.retention = retention;
    }

    @Override
    public void start() {
        ensureTopics();
        Properties p = new Properties();
        p.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        p.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        p.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        p.put(ProducerConfig.ACKS_CONFIG, "all");
        p.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true");
        p.put(ProducerConfig.LINGER_MS_CONFIG, "0");
        p.put(ProducerConfig.COMPRESSION_TYPE_CONFIG, compression);
        p.put(ProducerConfig.MAX_REQUEST_SIZE_CONFIG, String.valueOf(MAX_MESSAGE));
        p.put(ProducerConfig.CLIENT_ID_CONFIG, "zcbe-backoffice-relay");
        producer = new KafkaProducer<>(p);
        for (String topic : List.of(ContractEvents.SNAPSHOTS, ContractEvents.INVENTORY)) {
            int n = producer.partitionsFor(topic).size();
            topicPartitions.put(topic, n);
            if (n != partitions) {
                LOG.warn("topic {} has {} partitions, zcbe.kafka.partitions is {}: using the topic's", topic, n, partitions);
            }
        }
        running = true;
        thread = new Thread(this::loop, "outbox-relay");
        thread.setDaemon(true);
        thread.start();
        LOG.info("outbox relay to {} started ({} pending, partitions {})", bootstrap, outbox.pending(), topicPartitions);
    }

    private void loop() {
        long lastPurge = System.nanoTime();
        while (running) {
            try {
                signal.await(pollMs);
                while (running && outbox.drain(this, BATCH) == BATCH) {
                    // keep draining a backlog
                }
                if (System.nanoTime() - lastPurge > 60_000_000_000L) {
                    outbox.purge(retention);
                    lastPurge = System.nanoTime();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException e) {
                LOG.warn("outbox relay: {} (retrying)", e.toString());
                try {
                    Thread.sleep(Math.min(5_000, pollMs));
                } catch (InterruptedException ie) {
                    return;
                }
            }
        }
    }

    @Override
    public void send(List<Outbox.Row> rows) throws ExecutionException, InterruptedException {
        List<Future<RecordMetadata>> acks = new ArrayList<>(rows.size());
        long sentUs = ContractEvents.nowMicros();
        for (Outbox.Row r : rows) {
            RecordHeaders h = new RecordHeaders();
            h.add("zcbe-version", ascii(r.eventVersion()));
            h.add("zcbe-base-version", ascii(r.baseVersion()));
            h.add("zcbe-contract-version", ascii(r.contractVersion()));
            h.add("zcbe-created-us", ascii(r.createdUs()));
            h.add("zcbe-sent-us", ascii(sentUs));
            if (r.labelName() != null) {
                h.add("zcbe-hotel-name", r.labelName().getBytes(StandardCharsets.UTF_8));
                h.add("zcbe-stars", ascii(r.labelStars() == null ? 0 : r.labelStars()));
                h.add("zcbe-plan-names", (r.labelPlans() == null ? "" : r.labelPlans()).getBytes(StandardCharsets.UTF_8));
            }
            acks.add(producer.send(new ProducerRecord<>(r.topic(), partition(r), ascii(r.hotelId()), r.payload(), h)));
        }
        producer.flush();
        for (Future<RecordMetadata> f : acks) {
            f.get();
        }
    }

    /** The row's partition: its destination mod the topic's partition count. */
    int partition(Outbox.Row r) {
        Integer n = topicPartitions.get(r.topic());
        if (n == null) {
            n = producer.partitionsFor(r.topic()).size();
            topicPartitions.put(r.topic(), n);
        }
        return EventPartitions.of(r.destinationId(), n);
    }

    private void ensureTopics() {
        Properties p = new Properties();
        p.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        try (Admin admin = Admin.create(p)) {
            // compacted, and compacted soon: the active segment is never compacted, so segments roll hourly (or at
            // 64 MB) and the cleaner runs at 10 % duplicates. A node's bootstrap then reads about one record per
            // hotel plus at most an hour of changes, however long the system has been running.
            Map<String, String> config = Map.of("cleanup.policy", "compact", "max.message.bytes", String.valueOf(MAX_MESSAGE),
                    "segment.ms", "3600000", "segment.bytes", "67108864",
                    "min.cleanable.dirty.ratio", "0.1", "max.compaction.lag.ms", "3600000");
            for (String topic : List.of(ContractEvents.SNAPSHOTS, ContractEvents.INVENTORY)) {
                try {
                    admin.createTopics(List.of(new NewTopic(topic, partitions, (short) 1).configs(config))).all().get();
                    LOG.info("created topic {}", topic);
                } catch (ExecutionException e) {
                    if (!(e.getCause() instanceof TopicExistsException)) {
                        throw new IllegalStateException("cannot create topic " + topic, e.getCause());
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static byte[] ascii(long v) {
        return Long.toString(v).getBytes(StandardCharsets.US_ASCII);
    }

    @Override
    public void stop() {
        running = false;
        if (thread != null) {
            thread.interrupt();
        }
        if (producer != null) {
            producer.close(Duration.ofSeconds(5));
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
