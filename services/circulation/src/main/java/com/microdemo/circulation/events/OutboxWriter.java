package com.microdemo.circulation.events;

import com.microdemo.circulation.audit.AuditService;
import com.microdemo.circulation.domain.Hold;
import com.microdemo.circulation.domain.Loan;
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
    private final AuditService audit;
    private final RequestMetadata metadata;
    private final ObjectMapper json;
    private final Clock clock;
    private final String topic;

    public OutboxWriter(OutboxRepository repository, AuditService audit, RequestMetadata metadata,
                        ObjectMapper json, Clock clock,
                        @Value("${circulation.events.topic}") String topic) {
        this.repository = repository;
        this.audit = audit;
        this.metadata = metadata;
        this.json = json;
        this.clock = clock;
        this.topic = topic;
    }

    /**
     * Records a loan lifecycle event. The payload carries identifiers and loan
     * dates only; member username and contact details are excluded.
     */
    public void recordLoanEvent(String eventType, Loan loan) {
        ObjectNode payload = json.createObjectNode();
        payload.put("eventType", eventType);
        payload.put("loanId", loan.getId().toString());
        payload.put("memberId", loan.getMemberId().toString());
        payload.put("bookId", loan.getBookId().toString());
        payload.put("copyId", loan.getCopyId().toString());
        payload.put("sagaId", loan.getSagaId().toString());
        payload.put("status", loan.getStatus().name());
        if (loan.getDueAt() != null) {
            payload.put("dueAt", loan.getDueAt().toString());
        }
        if (loan.getReturnedAt() != null) {
            payload.put("returnedAt", loan.getReturnedAt().toString());
        }
        Instant now = clock.instant();
        OutboxEvent event = new OutboxEvent(
                UUID.randomUUID(),
                topic,
                eventType,
                "loan",
                loan.getId(),
                json.writeValueAsString(payload),
                now,
                metadata.actor(),
                metadata.correlationId(),
                metadata.traceparent(),
                CirculationEventSchema.SCHEMA_VERSION,
                0,
                null,
                null);
        repository.insert(event);
        audit.recordOutboxEvent(event);
    }

    /**
     * Records a hold lifecycle event (hold.ready / hold.expired) with the hold
     * and book identifiers plus the pickup deadline; no member PII.
     */
    public void recordHoldEvent(String eventType, Hold hold) {
        ObjectNode payload = json.createObjectNode();
        payload.put("eventType", eventType);
        payload.put("holdId", hold.id().toString());
        payload.put("memberId", hold.memberId().toString());
        payload.put("bookId", hold.bookId().toString());
        if (hold.copyId() != null) {
            payload.put("copyId", hold.copyId().toString());
        }
        payload.put("status", hold.status().name());
        if (hold.expiresAt() != null) {
            payload.put("expiresAt", hold.expiresAt().toString());
        }
        Instant now = clock.instant();
        OutboxEvent event = new OutboxEvent(
                UUID.randomUUID(),
                topic,
                eventType,
                "hold",
                hold.id(),
                json.writeValueAsString(payload),
                now,
                metadata.actor(),
                metadata.correlationId(),
                metadata.traceparent(),
                CirculationEventSchema.SCHEMA_VERSION,
                0,
                null,
                null);
        repository.insert(event);
        audit.recordOutboxEvent(event);
    }
}
