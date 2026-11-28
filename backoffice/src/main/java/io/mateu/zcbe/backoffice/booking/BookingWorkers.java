package io.mateu.zcbe.backoffice.booking;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.WakeupException;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * The EventConductor workers of the booking saga, inside the backoffice: they consume the tasks the
 * orchestrator dispatches to {@value #TOPIC} ({@code task-execution-requested}, one per ACTION step of
 * {@code zcbe-booking}, {@code zcbe-booking-on-request} and {@code zcbe-hold-expiry}), run the step
 * ({@link BookingService#runStep}) and report a {@code task-status-changed} to {@value #UPSTREAM},
 * keyed by process id — EventConductor's worker protocol over plain kafka-clients (no Spring Cloud Stream).
 *
 * <p>At least once: the offset is committed after the reply is acknowledged, so a crash redelivers the
 * task and the (idempotent) step runs again. {@code zcbe.booking.workers} consumer threads (default 3,
 * the topic's partitions). Enabled when both {@code zcbe.kafka} and {@code zcbe.eventconductor.url} are set.
 */
@Component
@ConditionalOnExpression("!'${zcbe.kafka:}'.isBlank() && !'${zcbe.eventconductor.url:}'.isBlank()")
public class BookingWorkers implements SmartLifecycle {

    public static final String TOPIC = "zcbe.booking-tasks";
    public static final String UPSTREAM = "upstream";
    private static final Logger LOG = LoggerFactory.getLogger(BookingWorkers.class);

    private final BookingService bookings;
    private final String bootstrap;
    private final int threads;
    private final JsonMapper json = JsonMapper.builder().build();
    private final List<KafkaConsumer<String, byte[]>> consumers = new ArrayList<>();
    private final List<Thread> loops = new ArrayList<>();
    private KafkaProducer<String, String> producer;
    private volatile boolean running;

    public BookingWorkers(BookingService bookings, @Value("${zcbe.kafka}") String bootstrap,
                          @Value("${zcbe.booking.workers:3}") int threads) {
        this.bookings = bookings;
        this.bootstrap = bootstrap;
        this.threads = threads;
    }

    @Override
    public void start() {
        Properties p = new Properties();
        p.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        p.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        p.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        p.put(ProducerConfig.ACKS_CONFIG, "all");
        p.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true");
        p.put(ProducerConfig.LINGER_MS_CONFIG, "0");
        p.put(ProducerConfig.CLIENT_ID_CONFIG, "zcbe-booking-workers");
        producer = new KafkaProducer<>(p);
        running = true;
        for (int i = 0; i < threads; i++) {
            Properties c = new Properties();
            c.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
            c.put(ConsumerConfig.GROUP_ID_CONFIG, "zcbe-booking-workers");
            c.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
            c.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
            c.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
            c.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
            c.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, "50");
            c.put(ConsumerConfig.CLIENT_ID_CONFIG, "zcbe-booking-worker-" + i);
            KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(c);
            consumers.add(consumer);
            Thread t = new Thread(() -> loop(consumer), "booking-worker-" + i);
            t.setDaemon(true);
            loops.add(t);
            t.start();
        }
        LOG.info("booking workers: {} consumer(s) on {} at {}", threads, TOPIC, bootstrap);
    }

    private void loop(KafkaConsumer<String, byte[]> consumer) {
        try {
            consumer.subscribe(List.of(TOPIC));
            while (running) {
                ConsumerRecords<String, byte[]> records = consumer.poll(Duration.ofMillis(500));
                for (ConsumerRecord<String, byte[]> r : records) {
                    handle(r.value());
                }
                if (!records.isEmpty()) {
                    consumer.commitSync();
                }
            }
        } catch (WakeupException e) {
            // stopping
        } catch (RuntimeException e) {
            LOG.error("booking worker stopped: {}", e.toString(), e);
        } finally {
            consumer.close(Duration.ofSeconds(2));
        }
    }

    /** One task: run the step, reply (synchronously: a lost reply would leave the step pending forever). */
    void handle(byte[] value) {
        JsonNode task = json.readTree(value);
        if (!"task-execution-requested".equals(task.path("type").asString())) {
            return;   // cancellations and other notices: the steps are short and idempotent, nothing to interrupt
        }
        String stepId = task.path("stepId").asString();
        Map<String, String> vars = new HashMap<>();
        for (JsonNode v : task.path("variables")) {
            vars.put(v.path("name").asString(), v.path("value").asString());
        }
        BookingService.StepResult result;
        try {
            result = bookings.runStep(stepId, vars);
        } catch (RuntimeException e) {
            LOG.warn("step {} failed: {}", stepId, e.toString());
            result = new BookingService.StepResult(false, false, e.toString(), Map.of());
        }
        String processId = task.path("processId").asString();
        Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("type", "task-status-changed");
        reply.put("taskExecutionId", task.path("taskExecutionId").asString());
        reply.put("status", result.ok() ? "COMPLETED" : "ERROR");
        List<Map<String, String>> out = new ArrayList<>();
        result.variables().forEach((k, v) -> out.add(Map.of("name", k, "value", v)));
        out.add(Map.of("name", stepId + "Result", "value", result.message()));
        reply.put("variables", out);
        reply.put("processId", processId);
        reply.put("nonRetryable", !result.ok() && result.nonRetryable());
        if (task.hasNonNull("attempt")) {
            reply.put("attempt", task.path("attempt").asInt());
        }
        try {
            producer.send(new ProducerRecord<>(UPSTREAM, processId, json.writeValueAsString(reply))).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (Exception e) {
            throw new IllegalStateException("reply to the orchestrator failed", e);   // not committed: redelivered
        }
    }

    @Override
    public void stop() {
        running = false;
        consumers.forEach(KafkaConsumer::wakeup);
        for (Thread t : loops) {
            try {
                t.join(3_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (producer != null) {
            producer.close(Duration.ofSeconds(2));
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
