package com.microdemo.fines.events;

import com.microdemo.fines.service.FinesService;
import jakarta.annotation.PreDestroy;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.WakeupException;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Consumes circulation.events with inbox deduplication (processed_event).
 * Handler failures are forwarded to a retry topic and retried up to
 * max-retries times; exhausted or undecodable poison messages land in a DLQ
 * so a bad record never blocks healthy records on the main topic.
 */
@Component
public class CirculationEventConsumer implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(CirculationEventConsumer.class);
    private static final int MAX_ERROR_LENGTH = 500;

    private final String bootstrapServers;
    private final String topic;
    private final String retryTopic;
    private final String dlqTopic;
    private final String groupId;
    private final boolean enabled;
    private final long pollIntervalMs;
    private final int maxRetries;
    private final CirculationEventSchema schema;
    private final SchemaRegistryClient registry;
    private final FinesService finesService;
    private final AtomicBoolean started = new AtomicBoolean();
    private volatile boolean running;
    private volatile KafkaConsumer<String, byte[]> consumer;
    private volatile KafkaConsumer<String, byte[]> retryConsumer;
    private volatile KafkaProducer<String, byte[]> producer;
    private Thread mainThread;
    private Thread retryThread;

    public CirculationEventConsumer(
            @Value("${fines.events.kafka-bootstrap-servers}") String bootstrapServers,
            @Value("${fines.events.circulation-topic}") String topic,
            @Value("${fines.events.retry-topic:circulation.events.retry}") String retryTopic,
            @Value("${fines.events.dlq-topic:circulation.events.dlq}") String dlqTopic,
            @Value("${fines.events.group-id}") String groupId,
            @Value("${fines.events.consumer-enabled:true}") boolean enabled,
            @Value("${fines.events.poll-interval-ms:500}") long pollIntervalMs,
            @Value("${fines.events.max-retries:2}") int maxRetries,
            CirculationEventSchema schema,
            SchemaRegistryClient registry,
            FinesService finesService) {
        this.bootstrapServers = bootstrapServers;
        this.topic = topic;
        this.retryTopic = retryTopic;
        this.dlqTopic = dlqTopic;
        this.groupId = groupId;
        this.enabled = enabled;
        this.pollIntervalMs = pollIntervalMs;
        this.maxRetries = Math.max(0, maxRetries);
        this.schema = schema;
        this.registry = registry;
        this.finesService = finesService;
    }

    @Override
    public void start() {
        if (!enabled || !started.compareAndSet(false, true)) {
            return;
        }
        running = true;
        producer = createProducer();
        mainThread = new Thread(this::loopMain, "fines-circulation-consumer");
        mainThread.setDaemon(true);
        mainThread.start();
        retryThread = new Thread(this::loopRetry, "fines-circulation-retry-consumer");
        retryThread.setDaemon(true);
        retryThread.start();
        log.info("Fines circulation consumer started for topic {} (retry {}, dlq {}, max-retries {})",
                topic, retryTopic, dlqTopic, maxRetries);
    }

    @Override
    public void stop() {
        started.set(false);
        running = false;
        KafkaConsumer<String, byte[]> current = consumer;
        if (current != null) {
            current.wakeup();
        }
        KafkaConsumer<String, byte[]> retry = retryConsumer;
        if (retry != null) {
            retry.wakeup();
        }
        join(mainThread);
        join(retryThread);
        KafkaProducer<String, byte[]> currentProducer = producer;
        if (currentProducer != null) {
            try {
                currentProducer.close(Duration.ofSeconds(2));
            } catch (RuntimeException error) {
                log.debug("Ignoring error while closing fines producer: {}", error.getMessage());
            }
            producer = null;
        }
        mainThread = null;
        retryThread = null;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @PreDestroy
    void shutdown() {
        stop();
    }

    private void loopMain() {
        KafkaConsumer<String, byte[]> kafkaConsumer = createConsumer(groupId, "fines-accrual-consumer");
        consumer = kafkaConsumer;
        try {
            kafkaConsumer.subscribe(List.of(topic));
            while (running) {
                ConsumerRecords<String, byte[]> records;
                try {
                    records = kafkaConsumer.poll(Duration.ofMillis(pollIntervalMs));
                } catch (WakeupException error) {
                    if (!running) {
                        break;
                    }
                    throw error;
                }
                boolean retry = false;
                for (ConsumerRecord<String, byte[]> record : records) {
                    if (!running) {
                        break;
                    }
                    CirculationEvent event;
                    try {
                        event = schema.decode(record.value(), registry::fetchSchema);
                    } catch (IllegalArgumentException | UncheckedIOException poison) {
                        log.error("Routing undecodable circulation event at offset {} to DLQ: {}",
                                record.offset(), poison.getMessage());
                        if (!publishOrRewind(kafkaConsumer, record, () ->
                                routeToDlq(record, 0, poison.getMessage(), true))) {
                            retry = true;
                            break;
                        }
                        continue;
                    } catch (RuntimeException transientFailure) {
                        log.warn("Could not decode circulation event at offset {}; will retry: {}",
                                record.offset(), transientFailure.getMessage());
                        rewind(kafkaConsumer, record);
                        retry = true;
                        break;
                    }
                    try {
                        finesService.handleCirculationEvent(event);
                        commit(kafkaConsumer, record);
                    } catch (RuntimeException failure) {
                        log.warn("Failed to apply circulation event at offset {}; routing to retry: {}",
                                record.offset(), failure.getMessage());
                        if (!publishOrRewind(kafkaConsumer, record, () ->
                                routeToRetry(record, 1, failure.getMessage()))) {
                            retry = true;
                            break;
                        }
                    }
                }
                if (retry) {
                    sleepBeforeRetry();
                }
            }
        } catch (WakeupException ignored) {
            // Shutdown requested.
        } catch (RuntimeException error) {
            if (running) {
                log.warn("Fines circulation consumer stopped unexpectedly: {}", error.getMessage());
            }
        } finally {
            close(kafkaConsumer);
            if (consumer == kafkaConsumer) {
                consumer = null;
            }
        }
    }

    private void loopRetry() {
        KafkaConsumer<String, byte[]> kafkaConsumer = createConsumer(groupId + "-retry",
                "fines-accrual-retry-consumer");
        retryConsumer = kafkaConsumer;
        try {
            kafkaConsumer.subscribe(List.of(retryTopic));
            while (running) {
                ConsumerRecords<String, byte[]> records;
                try {
                    records = kafkaConsumer.poll(Duration.ofMillis(pollIntervalMs));
                } catch (WakeupException error) {
                    if (!running) {
                        break;
                    }
                    throw error;
                }
                boolean retry = false;
                for (ConsumerRecord<String, byte[]> record : records) {
                    if (!running) {
                        break;
                    }
                    int attempt = headerInt(record, "retry-attempt", 1);
                    CirculationEvent event;
                    try {
                        event = schema.decode(record.value(), registry::fetchSchema);
                    } catch (IllegalArgumentException | UncheckedIOException poison) {
                        log.error("Poison message on retry topic (attempt {}); routing to DLQ: {}",
                                attempt, poison.getMessage());
                        if (!publishOrRewind(kafkaConsumer, record, () ->
                                routeToDlq(record, attempt, poison.getMessage(), true))) {
                            retry = true;
                            break;
                        }
                        continue;
                    } catch (RuntimeException transientFailure) {
                        log.warn("Could not decode retry record at offset {}; will retry: {}",
                                record.offset(), transientFailure.getMessage());
                        rewind(kafkaConsumer, record);
                        retry = true;
                        break;
                    }
                    try {
                        finesService.handleCirculationEvent(event);
                        commit(kafkaConsumer, record);
                    } catch (RuntimeException failure) {
                        if (attempt < maxRetries) {
                            log.warn("Retry attempt {} failed at offset {}; republishing: {}",
                                    attempt, record.offset(), failure.getMessage());
                            if (!publishOrRewind(kafkaConsumer, record, () ->
                                    routeToRetry(record, attempt + 1, failure.getMessage()))) {
                                retry = true;
                                break;
                            }
                        } else {
                            log.error("Retries exhausted ({}) at offset {}; routing to DLQ: {}",
                                    attempt, record.offset(), failure.getMessage());
                            if (!publishOrRewind(kafkaConsumer, record, () ->
                                    routeToDlq(record, attempt, failure.getMessage(), false))) {
                                retry = true;
                                break;
                            }
                        }
                    }
                }
                if (retry) {
                    sleepBeforeRetry();
                }
            }
        } catch (WakeupException ignored) {
            // Shutdown requested.
        } catch (RuntimeException error) {
            if (running) {
                log.warn("Fines retry consumer stopped unexpectedly: {}", error.getMessage());
            }
        } finally {
            close(kafkaConsumer);
            if (retryConsumer == kafkaConsumer) {
                retryConsumer = null;
            }
        }
    }

    private boolean publishOrRewind(KafkaConsumer<String, byte[]> kafkaConsumer,
                                    ConsumerRecord<String, byte[]> record, Runnable publisher) {
        try {
            publisher.run();
            commit(kafkaConsumer, record);
            return true;
        } catch (RuntimeException publishError) {
            log.warn("Could not publish failed record at offset {}; will retry: {}",
                    record.offset(), publishError.getMessage());
            rewind(kafkaConsumer, record);
            return false;
        }
    }

    private void routeToRetry(ConsumerRecord<String, byte[]> record, int attempt, String error) {
        Map<String, String> headers = baseHeaders(record);
        headers.put("retry-attempt", String.valueOf(attempt));
        headers.put("max-retries", String.valueOf(maxRetries));
        headers.put("error", truncate(error));
        publish(retryTopic, record.key(), record.value(), headers);
    }

    private void routeToDlq(ConsumerRecord<String, byte[]> record, int attempts, String error, boolean poison) {
        Map<String, String> headers = baseHeaders(record);
        headers.put("attempts", String.valueOf(attempts));
        headers.put("max-retries", String.valueOf(maxRetries));
        headers.put("poison", String.valueOf(poison));
        headers.put("error", truncate(error));
        publish(dlqTopic, record.key(), record.value(), headers);
    }

    private static Map<String, String> baseHeaders(ConsumerRecord<String, byte[]> record) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("original-topic", headerString(record, "original-topic", record.topic()));
        headers.put("original-partition", headerString(record, "original-partition",
                String.valueOf(record.partition())));
        headers.put("original-offset", headerString(record, "original-offset",
                String.valueOf(record.offset())));
        return headers;
    }

    private void publish(String targetTopic, String key, byte[] value, Map<String, String> headers) {
        RecordHeaders recordHeaders = new RecordHeaders();
        headers.forEach((name, headerValue) -> recordHeaders.add(name,
                headerValue.getBytes(StandardCharsets.UTF_8)));
        ProducerRecord<String, byte[]> record = new ProducerRecord<>(targetTopic, null, key, value, recordHeaders);
        try {
            producer.send(record).get(10, TimeUnit.SECONDS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted publishing to " + targetTopic, error);
        } catch (Exception error) {
            throw new IllegalStateException("Could not publish to " + targetTopic + ": " + error.getMessage(), error);
        }
    }

    private KafkaConsumer<String, byte[]> createConsumer(String consumerGroupId, String clientId) {
        Map<String, Object> properties = new HashMap<>();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, consumerGroupId);
        properties.put(ConsumerConfig.CLIENT_ID_CONFIG, clientId);
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        return new KafkaConsumer<>(properties);
    }

    private KafkaProducer<String, byte[]> createProducer() {
        Map<String, Object> properties = new HashMap<>();
        properties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        properties.put(ProducerConfig.ACKS_CONFIG, "all");
        return new KafkaProducer<>(properties);
    }

    private static void commit(KafkaConsumer<String, byte[]> kafkaConsumer, ConsumerRecord<String, byte[]> record) {
        kafkaConsumer.commitSync(Map.of(
                new TopicPartition(record.topic(), record.partition()),
                new OffsetAndMetadata(record.offset() + 1)));
    }

    private static void rewind(KafkaConsumer<String, byte[]> kafkaConsumer, ConsumerRecord<String, byte[]> record) {
        kafkaConsumer.seek(new TopicPartition(record.topic(), record.partition()), record.offset());
    }

    private static void sleepBeforeRetry() {
        try {
            Thread.sleep(500);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
    }

    private static void join(Thread thread) {
        if (thread != null && thread != Thread.currentThread()) {
            try {
                thread.join(10_000);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void close(KafkaConsumer<String, byte[]> kafkaConsumer) {
        try {
            kafkaConsumer.close(Duration.ofSeconds(2));
        } catch (RuntimeException error) {
            log.debug("Ignoring error while closing Kafka consumer: {}", error.getMessage());
        }
    }

    private static int headerInt(ConsumerRecord<String, byte[]> record, String name, int fallback) {
        String value = headerString(record, name, null);
        if (value == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException error) {
            return fallback;
        }
    }

    private static String headerString(ConsumerRecord<String, byte[]> record, String name, String fallback) {
        Header header = record.headers().lastHeader(name);
        if (header == null || header.value() == null) {
            return fallback;
        }
        return new String(header.value(), StandardCharsets.UTF_8);
    }

    private static String truncate(String message) {
        if (message == null) {
            return "unknown error";
        }
        return message.length() <= MAX_ERROR_LENGTH ? message : message.substring(0, MAX_ERROR_LENGTH);
    }
}
