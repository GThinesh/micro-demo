package com.microdemo.circulation.events;

import java.time.Instant;
import java.util.UUID;

public record OutboxEvent(
        UUID id,
        String topic,
        String eventType,
        String aggregateType,
        UUID aggregateId,
        String payloadJson,
        Instant occurredAt,
        String actor,
        String correlationId,
        String traceparent,
        int schemaVersion,
        int attempts,
        String lastError,
        Instant publishedAt) {
}
