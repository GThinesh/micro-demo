package com.microdemo.circulation.audit;

import com.microdemo.circulation.events.SchemaRegistryClient;
import jakarta.annotation.PreDestroy;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.WakeupException;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Consumes fines.events and appends fine.paid payment events to the audit
 * chain. Duplicate deliveries are ignored via audit_record.source_event_id.
 * Undecodable records are skipped; transient failures rewind and retry.
 */
@Component
public class FinePaymentAuditConsumer implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(FinePaymentAuditConsumer.class);

    private final String bootstrapServers;
    private final String topic;
    private final String groupId;
    private final boolean enabled;
    private final long pollIntervalMs;
    private final FineEventAuditDecoder decoder;
    private final SchemaRegistryClient registry;
    private final AuditService auditService;
    private final AtomicBoolean started = new AtomicBoolean();
    private volatile boolean running;
    private volatile KafkaConsumer<String, byte[]> consumer;
    private Thread thread;

    public FinePaymentAuditConsumer(
            @Value("${circulation.events.kafka-bootstrap-servers}") String bootstrapServers,
            @Value("${circulation.audit.fine-events-topic:fines.events}") String topic,
            @Value("${circulation.audit.fine-events-group-id:circulation-audit-fines}") String groupId,
            @Value("${circulation.audit.consumer-enabled:true}") boolean enabled,
            @Value("${circulation.audit.poll-interval-ms:500}") long pollIntervalMs,
            FineEventAuditDecoder decoder, SchemaRegistryClient registry, AuditService auditService) {
        this.bootstrapServers = bootstrapServers;
        this.topic = topic;
        this.groupId = groupId;
        this.enabled = enabled;
        this.pollIntervalMs = pollIntervalMs;
        this.decoder = decoder;
        this.registry = registry;
        this.auditService = auditService;
    }

    @Override
    public void start() {
        if (!enabled || !started.compareAndSet(false, true)) {
            return;
        }
        running = true;
        thread = new Thread(this::loop, "circulation-audit-fines-consumer");
        thread.setDaemon(true);
        thread.start();
        log.info("Audit fine consumer started for topic {} as group {}", topic, groupId);
    }

    @Override
    public void stop() {
        started.set(false);
        running = false;
        KafkaConsumer<String, byte[]> current = consumer;
        if (current != null) {
            current.wakeup();
        }
        Thread currentThread = thread;
        if (currentThread != null && currentThread != Thread.currentThread()) {
            try {
                currentThread.join(10_000);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
        }
        thread = null;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @PreDestroy
    void shutdown() {
        stop();
    }

    private void loop() {
        KafkaConsumer<String, byte[]> kafkaConsumer = createConsumer();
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
                    try {
                        handle(record.value());
                        commit(kafkaConsumer, record);
                    } catch (IllegalArgumentException | UncheckedIOException poison) {
                        log.error("Skipping undecodable fine event at offset {}: {}",
                                record.offset(), poison.getMessage());
                        commit(kafkaConsumer, record);
                    } catch (RuntimeException failure) {
                        log.warn("Failed to audit fine event at offset {}; will retry: {}",
                                record.offset(), failure.getMessage());
                        kafkaConsumer.seek(new TopicPartition(record.topic(), record.partition()),
                                record.offset());
                        retry = true;
                        break;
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
                log.warn("Audit fine consumer for {} stopped unexpectedly: {}", topic, error.getMessage());
            }
        } finally {
            close(kafkaConsumer);
            if (consumer == kafkaConsumer) {
                consumer = null;
            }
        }
    }

    private void handle(byte[] value) {
        AuditFineEvent event = decoder.decode(value, registry);
        if ("fine.paid".equals(event.eventType()) && event.fineId() != null) {
            auditService.recordFinePaid(event);
        }
    }

    private KafkaConsumer<String, byte[]> createConsumer() {
        Map<String, Object> properties = new HashMap<>();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, groupId);
        properties.put(ConsumerConfig.CLIENT_ID_CONFIG, groupId);
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        return new KafkaConsumer<>(properties);
    }

    private static void commit(KafkaConsumer<String, byte[]> kafkaConsumer, ConsumerRecord<String, byte[]> record) {
        kafkaConsumer.commitSync(Map.of(
                new TopicPartition(record.topic(), record.partition()),
                new OffsetAndMetadata(record.offset() + 1)));
    }

    private static void sleepBeforeRetry() {
        try {
            Thread.sleep(500);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
    }

    private static void close(KafkaConsumer<String, byte[]> kafkaConsumer) {
        try {
            kafkaConsumer.close(Duration.ofSeconds(2));
        } catch (RuntimeException error) {
            log.debug("Ignoring error while closing audit Kafka consumer: {}", error.getMessage());
        }
    }
}
