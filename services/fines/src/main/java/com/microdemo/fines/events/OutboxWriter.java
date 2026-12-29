package com.microdemo.fines.events;

import com.microdemo.fines.domain.FineRecord;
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
                        Clock clock, @Value("${fines.events.topic}") String topic) {
        this.repository = repository;
        this.metadata = metadata;
        this.json = json;
        this.clock = clock;
        this.topic = topic;
    }

    /**
     * Records a fine lifecycle event. The payload contains identifiers and
     * amounts only; no member username or contact details are included.
     */
    public void recordFineEvent(String eventType, FineRecord fine, long amount,
                                long outstanding, Integer days, String status) {
        recordFineEvent(eventType, fine, amount, outstanding, days, status, null, null);
    }

    public void recordFineEvent(String eventType, FineRecord fine, long amount,
                                long outstanding, Integer days, String status,
                                String correlationIdOverride, String traceparentOverride) {
        ObjectNode payload = json.createObjectNode();
        payload.put("eventType", eventType);
        payload.put("fineId", fine.id().toString());
        payload.put("memberId", fine.memberId().toString());
        payload.put("loanId", fine.loanId().toString());
        payload.put("bookId", fine.bookId().toString());
        if (fine.copyId() != null) {
            payload.put("copyId", fine.copyId().toString());
        }
        payload.put("amount", amount);
        payload.put("outstanding", outstanding);
        payload.put("currency", "INR");
        if (days != null) {
            payload.put("days", days);
        }
        if (status != null) {
            payload.put("status", status);
        }
        Instant now = clock.instant();
        String correlationId = correlationIdOverride == null || correlationIdOverride.isBlank()
                ? metadata.correlationId()
                : correlationIdOverride;
        String traceparent = traceparentOverride == null || traceparentOverride.isBlank()
                ? metadata.traceparent()
                : traceparentOverride;
        repository.insert(new OutboxEvent(
                UUID.randomUUID(),
                topic,
                eventType,
                "fine",
                fine.id(),
                json.writeValueAsString(payload),
                now,
                metadata.actor(),
                correlationId,
                traceparent,
                FineEventSchema.SCHEMA_VERSION,
                0,
                null,
                null));
    }
}
