package io.mateu.zcbe.node;

import io.mateu.zcbe.core.EventPartitions;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.SnapshotCodec;
import io.mateu.zcbe.datagen.DatasetSpec;
import io.mateu.zcbe.datagen.SyntheticCatalog;
import io.mateu.zcbe.datagen.SyntheticNames;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.serialization.ByteArraySerializer;

import java.nio.charset.StandardCharsets;
import java.util.Properties;

/**
 * Test tool: publishes ONE live change of a hotel of the synthetic catalog that
 * {@link SyntheticPublisher} published (version 1), in the backoffice's format, so a test can watch
 * the search nodes follow it without a backoffice and a Postgres. Not part of the serving path.
 * <ul>
 *   <li>{@code zcbe.change=price}: a new snapshot of the hotel (version {@code zcbe.change.version},
 *       default 2) generated with another seed, i.e. new prices and terms, same id and destination;</li>
 *   <li>{@code zcbe.change=stop}: an inventory event (version {@code zcbe.change.version}) on the
 *       hotel's version-1 snapshot with a hotel-wide stop sale from {@code zcbe.change.from} to
 *       {@code zcbe.change.to} (ISO dates, end exclusive): the hotel disappears from those dates;</li>
 *   <li>{@code zcbe.change=v2}: a snapshot record in the model v2 wire format (format 1) that every
 *       node must reject.</li>
 * </ul>
 * <pre>
 *   java -Dzcbe.kafka=localhost:9094 -Dzcbe.hotels=10,50,100 -Dzcbe.change=stop -Dzcbe.change.hotel=12 \
 *        -Dzcbe.change.from=2027-03-01 -Dzcbe.change.to=2027-03-15 -cp search-node.jar io.mateu.zcbe.node.SyntheticChange
 * </pre>
 */
public final class SyntheticChange {

    private SyntheticChange() {
    }

    public static void main(String[] args) throws Exception {
        String bootstrap = System.getProperty("zcbe.kafka", "localhost:9092");
        String sizes = System.getProperty("zcbe.hotels");
        DatasetSpec spec = sizes == null ? DatasetSpec.benchmark() : DatasetSpec.benchmark(SearchNode.parseSizes(sizes));
        String change = System.getProperty("zcbe.change", "price");
        int id = Integer.getInteger("zcbe.change.hotel", 0);
        long version = Long.getLong("zcbe.change.version", 2);
        int d = destinationOf(spec, id);
        HotelSnapshot v1 = SyntheticCatalog.hotel(spec, id, d);

        Properties p = new Properties();
        p.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        p.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        p.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        p.put(ProducerConfig.MAX_REQUEST_SIZE_CONFIG, String.valueOf(8 * 1024 * 1024));
        p.put(ProducerConfig.COMPRESSION_TYPE_CONFIG, System.getProperty("zcbe.kafka.compression", "lz4"));
        p.put(ProducerConfig.ACKS_CONFIG, "all");
        p.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true");
        try (KafkaProducer<byte[], byte[]> producer = new KafkaProducer<>(p)) {
            RecordHeaders hs = new RecordHeaders();
            hs.add(KafkaFeed.H_VERSION, ascii(version));
            String topic;
            byte[] value;
            if (change.equals("stop")) {
                int from = (int) java.time.LocalDate.parse(System.getProperty("zcbe.change.from")).toEpochDay();
                int to = (int) java.time.LocalDate.parse(System.getProperty("zcbe.change.to")).toEpochDay();
                topic = KafkaFeed.INVENTORY;
                value = SnapshotCodec.encodeInventory(v1.withStopSales(-1, from, to, true), version);
                hs.add(KafkaFeed.H_BASE, ascii(1));
            } else {
                HotelSnapshot h = change.equals("price")
                        ? SyntheticCatalog.hotel(new DatasetSpec(spec.seed() + 1, spec.firstDay(), spec.days(),
                                spec.hotelsPerDestination(), spec.rooms(), spec.boards()), id, d)
                        : v1;
                topic = KafkaFeed.SNAPSHOTS;
                value = SnapshotCodec.encode(h, version);
                if (change.equals("v2")) {
                    value[4] = 1;                       // format 1: the model v2 wire format
                }
                hs.add(KafkaFeed.H_NAME, (SyntheticNames.hotelName(spec, id) + " (changed)").getBytes(StandardCharsets.UTF_8));
                hs.add(KafkaFeed.H_STARS, ascii(SyntheticCatalog.stars(spec, id, d)));
                hs.add(KafkaFeed.H_BASE, ascii(version));
            }
            int parts = producer.partitionsFor(topic).size();
            hs.add(KafkaFeed.H_CREATED, ascii(Visibility.nowMicros()));   // stamped just before the send
            producer.send(new ProducerRecord<>(topic, EventPartitions.of(d, parts), ascii(id), value, hs)).get();
            System.out.printf("published %s of hotel %d (destination %d) v%d to %s%n", change, id, d, version, topic);
        }
    }

    private static int destinationOf(DatasetSpec spec, int hotelId) {
        for (int d = 0; d < spec.destinations(); d++) {
            if (hotelId >= spec.firstHotelId(d) && hotelId < spec.firstHotelId(d) + spec.hotelsIn(d)) {
                return d;
            }
        }
        throw new IllegalArgumentException("hotel " + hotelId + " is not in the synthetic catalog " + spec);
    }

    private static byte[] ascii(long v) {
        return Long.toString(v).getBytes(StandardCharsets.US_ASCII);
    }
}
