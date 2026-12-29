package com.microdemo.circulation.events;

import org.apache.avro.generic.GenericRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.List;

@Component
public class OutboxPoller {

    private static final Logger log = LoggerFactory.getLogger(OutboxPoller.class);
    private static final int MAX_ERROR_LENGTH = 500;

    private final OutboxRepository repository;
    private final CirculationEventSchema schema;
    private final SchemaRegistryClient registry;
    private final KafkaEventPublisher publisher;
    private final ObjectMapper json;
    private final Clock clock;
    private final String subject;
    private final boolean enabled;
    private final int batchSize;

    public OutboxPoller(OutboxRepository repository, CirculationEventSchema schema,
                        SchemaRegistryClient registry, KafkaEventPublisher publisher,
                        ObjectMapper json, Clock clock,
                        @Value("${circulation.events.schema-subject}") String subject,
                        @Value("${circulation.outbox.enabled:true}") boolean enabled,
                        @Value("${circulation.outbox.batch-size:20}") int batchSize) {
        this.repository = repository;
        this.schema = schema;
        this.registry = registry;
        this.publisher = publisher;
        this.json = json;
        this.clock = clock;
        this.subject = subject;
        this.enabled = enabled;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${circulation.outbox.poll-interval-ms:1000}")
    public void scheduledPoll() {
        if (!enabled) {
            return;
        }
        try {
            pollOnce();
        } catch (RuntimeException error) {
            log.warn("Outbox poll failed; rows will be retried on the next tick: {}", error.getMessage());
        }
    }

    public int pollOnce() {
        List<OutboxEvent> batch = repository.findUnpublished(batchSize);
        int published = 0;
        for (OutboxEvent event : batch) {
            try {
                publish(event);
                published++;
            } catch (RuntimeException error) {
                log.warn("Outbox event {} failed to publish (attempt {}): {}",
                        event.id(), event.attempts() + 1, error.getMessage());
                repository.markFailed(event.id(), truncate(error.getMessage()));
            }
        }
        return published;
    }

    private void publish(OutboxEvent event) {
        int schemaId = registry.register(subject, schema.schemaJson());
        GenericRecord record = schema.toRecord(event, json);
        byte[] value = schema.encode(record, schemaId);
        publisher.publish(event.topic(), event.aggregateId().toString(), value);
        repository.markPublished(event.id(), clock.instant());
    }

    private static String truncate(String message) {
        if (message == null) {
            return "unknown error";
        }
        return message.length() <= MAX_ERROR_LENGTH ? message : message.substring(0, MAX_ERROR_LENGTH);
    }
}
