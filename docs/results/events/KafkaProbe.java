import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.clients.producer.*;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.*;

import java.time.Duration;
import java.util.*;

/** Produce/consume latency by record size against a broker: where do large records lose time? */
public class KafkaProbe {
    public static void main(String[] a) throws Exception {
        String bs = a[0];
        String topic = a[1];
        Properties pp = new Properties();
        pp.put("bootstrap.servers", bs);
        pp.put("key.serializer", ByteArraySerializer.class.getName());
        pp.put("value.serializer", ByteArraySerializer.class.getName());
        pp.put("acks", a.length > 2 ? a[2] : "all");
        pp.put("linger.ms", "0");
        pp.put("batch.size", System.getProperty("batch", "16384"));
        pp.put("send.buffer.bytes", System.getProperty("sndbuf", "131072"));
        pp.put("max.request.size", "16777216");
        Properties cp = new Properties();
        cp.put("bootstrap.servers", bs);
        cp.put("key.deserializer", ByteArrayDeserializer.class.getName());
        cp.put("value.deserializer", ByteArrayDeserializer.class.getName());
        cp.put("fetch.max.wait.ms", "50");
        try (KafkaProducer<byte[], byte[]> p = new KafkaProducer<>(pp); KafkaConsumer<byte[], byte[]> c = new KafkaConsumer<>(cp)) {
            TopicPartition tp = new TopicPartition(topic, 0);
            c.assign(List.of(tp));
            c.seekToEnd(List.of(tp));
            c.position(tp);
            for (int size : new int[]{1_000, 7_000, 16_000, 32_000, 60_000, 130_000}) {
                long ack = 0, e2e = 0;
                int n = 30;
                for (int i = 0; i < n + 5; i++) {
                    byte[] v = new byte[size];
                    new Random(i).nextBytes(v);
                    long t0 = System.nanoTime();
                    p.send(new ProducerRecord<>(topic, "k".getBytes(), v)).get();
                    long t1 = System.nanoTime();
                    while (c.poll(Duration.ofMillis(100)).isEmpty()) { }
                    long t2 = System.nanoTime();
                    if (i >= 5) { ack += t1 - t0; e2e += t2 - t0; }
                }
                System.out.printf("%7d B  ack %6.2f ms  produce->consumed %6.2f ms%n", size, ack / 1e6 / n, e2e / 1e6 / n);
            }
        }
    }
}
