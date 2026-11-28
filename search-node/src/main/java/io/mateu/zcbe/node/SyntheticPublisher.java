package io.mateu.zcbe.node;

import io.mateu.zcbe.core.EventPartitions;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.SnapshotCodec;
import io.mateu.zcbe.datagen.DatasetSpec;
import io.mateu.zcbe.datagen.SyntheticCatalog;
import io.mateu.zcbe.datagen.SyntheticNames;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.TopicExistsException;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.serialization.ByteArraySerializer;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ExecutionException;

/**
 * Bench tool: publishes the synthetic catalog of {@code zcbe.hotels} to the compacted topics the
 * search nodes follow, in the backoffice's format (key = hotel id, partition = destination mod the
 * topic's partition count ({@link EventPartitions}), ZCBS value, label headers, version 1), so a {@code -Dzcbe.kafka} node can bootstrap a large catalog without a backoffice
 * and a Postgres. Not part of the serving path.
 * <pre>
 *   java -Dzcbe.kafka=kafka:9092 -Dzcbe.hotels=25,100,400*24 -Dzcbe.kafka.partitions=16 \
 *        -cp search-node.jar io.mateu.zcbe.node.SyntheticPublisher
 * </pre>
 */
public final class SyntheticPublisher {

    private SyntheticPublisher() {
    }

    public static void main(String[] args) throws Exception {
        String bootstrap = System.getProperty("zcbe.kafka", "localhost:9092");
        String sizes = System.getProperty("zcbe.hotels");
        DatasetSpec spec = sizes == null ? DatasetSpec.benchmark() : DatasetSpec.benchmark(SearchNode.parseSizes(sizes));
        int partitions = Integer.getInteger("zcbe.kafka.partitions", EventPartitions.DEFAULT_PARTITIONS);
        ensureTopics(bootstrap, partitions);

        Properties p = new Properties();
        p.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        p.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        p.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        p.put(ProducerConfig.MAX_REQUEST_SIZE_CONFIG, String.valueOf(8 * 1024 * 1024));
        p.put(ProducerConfig.LINGER_MS_CONFIG, "20");
        p.put(ProducerConfig.BATCH_SIZE_CONFIG, String.valueOf(1024 * 1024));
        p.put(ProducerConfig.COMPRESSION_TYPE_CONFIG, System.getProperty("zcbe.kafka.compression", "lz4"));
        long t0 = System.nanoTime();
        long bytes = 0;
        try (KafkaProducer<byte[], byte[]> producer = new KafkaProducer<>(p)) {
            int parts = producer.partitionsFor(KafkaFeed.SNAPSHOTS).size();   // the topic's, if it existed already
            for (int d = 0, id = 0; d < spec.destinations(); d++) {
                for (int k = 0; k < spec.hotelsIn(d); k++, id++) {
                    HotelSnapshot h = SyntheticCatalog.hotel(spec, id, d);
                    byte[] value = SnapshotCodec.encode(h, 1);
                    bytes += value.length;
                    RecordHeaders hs = new RecordHeaders();
                    hs.add(KafkaFeed.H_NAME, SyntheticNames.hotelName(spec, id).getBytes(StandardCharsets.UTF_8));
                    hs.add(KafkaFeed.H_STARS, ascii(SyntheticCatalog.stars(spec, id, d)));
                    int[] kinds = SyntheticCatalog.planKinds(spec, id, d);
                    StringBuilder plans = new StringBuilder();
                    for (int i = 0; i < kinds.length; i++) {
                        plans.append(i == 0 ? "" : "\n").append(SyntheticNames.planName(kinds[i]));
                    }
                    hs.add(KafkaFeed.H_PLANS, plans.toString().getBytes(StandardCharsets.UTF_8));
                    hs.add(KafkaFeed.H_VERSION, ascii(1));
                    producer.send(new ProducerRecord<>(KafkaFeed.SNAPSHOTS, EventPartitions.of(d, parts), ascii(id), value, hs));
                }
            }
            producer.flush();
        }
        System.out.printf("published %d hotels (%d destinations), %.1f MB of snapshots, in %d ms%n",
                spec.totalHotels(), spec.destinations(), bytes / 1e6, (System.nanoTime() - t0) / 1_000_000);
    }

    private static void ensureTopics(String bootstrap, int partitions) throws InterruptedException {
        Properties p = new Properties();
        p.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        try (Admin admin = Admin.create(p)) {
            Map<String, String> config = Map.of("cleanup.policy", "compact", "max.message.bytes", String.valueOf(8 * 1024 * 1024),
                    "segment.ms", "3600000", "segment.bytes", "67108864",
                    "min.cleanable.dirty.ratio", "0.1", "max.compaction.lag.ms", "3600000");
            for (String topic : List.of(KafkaFeed.SNAPSHOTS, KafkaFeed.INVENTORY)) {
                try {
                    admin.createTopics(List.of(new NewTopic(topic, partitions, (short) 1).configs(config))).all().get();
                } catch (ExecutionException e) {
                    if (!(e.getCause() instanceof TopicExistsException)) {
                        throw new IllegalStateException("cannot create topic " + topic, e.getCause());
                    }
                }
            }
        }
    }

    private static byte[] ascii(long v) {
        return Long.toString(v).getBytes(StandardCharsets.US_ASCII);
    }
}
