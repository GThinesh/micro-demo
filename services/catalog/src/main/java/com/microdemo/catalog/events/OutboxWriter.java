package com.microdemo.catalog.events;

import com.microdemo.catalog.domain.Book;
import com.microdemo.catalog.domain.Copy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

@Component
public class OutboxWriter {

    private final OutboxRepository repository;
    private final RequestMetadata metadata;
    private final ObjectMapper json;
    private final Clock clock;
    private final String topic;

    public OutboxWriter(OutboxRepository repository, RequestMetadata metadata, ObjectMapper json,
                        Clock clock, @Value("${catalog.events.topic}") String topic) {
        this.repository = repository;
        this.metadata = metadata;
        this.json = json;
        this.clock = clock;
        this.topic = topic;
    }

    public void recordBookEvent(String eventType, Book book) {
        ObjectNode payload = json.createObjectNode();
        payload.put("eventType", eventType);
        put(payload, "bookId", book.getId().toString());
        put(payload, "title", book.getTitle());
        put(payload, "author", book.getAuthor());
        put(payload, "isbn", book.getIsbn());
        put(payload, "subject", book.getSubject());
        insert(eventType, "book", book.getId(), payload);
    }

    public void recordCopyEvent(String eventType, Book book, Copy copy) {
        ObjectNode payload = json.createObjectNode();
        payload.put("eventType", eventType);
        put(payload, "bookId", book.getId().toString());
        put(payload, "copyId", copy.getId().toString());
        put(payload, "title", book.getTitle());
        put(payload, "author", book.getAuthor());
        put(payload, "isbn", book.getIsbn());
        put(payload, "subject", book.getSubject());
        put(payload, "barcode", copy.getBarcode());
        payload.put("available", copy.isAvailable());
        insert(eventType, "copy", copy.getId(), payload);
    }

    private void insert(String eventType, String aggregateType, UUID aggregateId, ObjectNode payload) {
        Instant now = clock.instant();
        repository.insert(new OutboxEvent(
                UUID.randomUUID(),
                topic,
                eventType,
                aggregateType,
                aggregateId,
                json.writeValueAsString(payload),
                now,
                metadata.actor(),
                metadata.correlationId(),
                metadata.traceparent(),
                CatalogEventSchema.SCHEMA_VERSION,
                0,
                null,
                null));
    }

    private static void put(ObjectNode payload, String field, String value) {
        if (value != null) {
            payload.put(field, value);
        }
    }
}
