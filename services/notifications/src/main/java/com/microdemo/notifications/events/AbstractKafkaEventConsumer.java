package com.microdemo.notifications.events;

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
import org.springframework.context.SmartLifecycle;

import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Dedicated Kafka consumer thread for one domain topic. Decodes schema-registry
 * framed Avro events, hands each normalized event to Notifications, and commits
 * the offset only after the event (including its inbox dedup guard) has been
 * applied. Undecodable records are skipped; transient failures rewind and retry.
 */
public abstract class AbstractKafkaEventConsumer<T> implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(AbstractKafkaEventConsumer.class);

    private final String bootstrapServers;
    private final String topic;
    private final String groupId;
    private final String clientId;
    private final boolean enabled;
    private final long pollIntervalMs;
    private final String threadName;
    private final AtomicBoolean started = new AtomicBoolean();
    private volatile boolean running;
    private volatile KafkaConsumer<String, byte[]> consumer;
    private Thread thread;

    protected AbstractKafkaEventConsumer(String bootstrapServers, String topic, String groupId,
                                         String clientId, boolean enabled, long pollIntervalMs,
                                         String threadName) {
        this.bootstrapServers = bootstrapServers;
        this.topic = topic;
        this.groupId = groupId;
        this.clientId = clientId;
        this.enabled = enabled;
        this.pollIntervalMs = pollIntervalMs;
        this.threadName = threadName;
    }

    protected abstract T decode(byte[] value);

    protected abstract void handle(T event);

    @Override
    public void start() {
        if (!enabled || !started.compareAndSet(false, true)) {
            return;
        }
        running = true;
        thread = new Thread(this::loop, threadName);
        thread.setDaemon(true);
        thread.start();
        log.info("Notifications consumer started for topic {} as group {}", topic, groupId);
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
                        handle(decode(record.value()));
                        commit(kafkaConsumer, record);
                    } catch (IllegalArgumentException | UncheckedIOException poison) {
                        log.error("Skipping undecodable event on {} at partition {} offset {}: {}",
                                record.topic(), record.partition(), record.offset(), poison.getMessage());
                        commit(kafkaConsumer, record);
                    } catch (RuntimeException failure) {
                        log.warn("Failed to apply event on {} at partition {} offset {}; will retry: {}",
                                record.topic(), record.partition(), record.offset(), failure.getMessage());
                        kafkaConsumer.seek(new TopicPartition(record.topic(), record.partition()), record.offset());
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
                log.warn("Notifications consumer for {} stopped unexpectedly: {}", topic, error.getMessage());
            }
        } finally {
            close(kafkaConsumer);
            if (consumer == kafkaConsumer) {
                consumer = null;
            }
        }
    }

    private KafkaConsumer<String, byte[]> createConsumer() {
        Map<String, Object> properties = new HashMap<>();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, groupId);
        properties.put(ConsumerConfig.CLIENT_ID_CONFIG, clientId);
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
            log.debug("Ignoring error while closing Kafka consumer: {}", error.getMessage());
        }
    }
}
