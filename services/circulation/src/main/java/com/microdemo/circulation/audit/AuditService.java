package com.microdemo.circulation.audit;

import com.microdemo.circulation.domain.Hold;
import com.microdemo.circulation.events.OutboxEvent;
import com.microdemo.circulation.events.RequestMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Appends tamper-evident audit records for circulation activity. Appends are
 * serialized by a PostgreSQL transaction-scoped advisory lock so the hash
 * chain has a single total order; when called inside a loan/hold transaction
 * the audit row commits or rolls back with the domain change.
 */
@Service
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);

    private final AuditRecordRepository repository;
    private final RequestMetadata metadata;
    private final TransactionTemplate transactions;
    private final ObjectMapper json;
    private final Clock clock;

    public AuditService(AuditRecordRepository repository, RequestMetadata metadata,
                        TransactionTemplate transactions, ObjectMapper json, Clock clock) {
        this.repository = repository;
        this.metadata = metadata;
        this.transactions = transactions;
        this.json = json;
        this.clock = clock;
    }

    public Optional<AuditRecord> append(String eventType, String aggregateType, UUID aggregateId,
                                        String actor, Instant occurredAt, String payload,
                                        String sourceEventId) {
        return transactions.execute(status -> {
            repository.lockChain();
            if (sourceEventId != null && repository.findBySourceEventId(sourceEventId).isPresent()) {
                log.debug("Duplicate fine event {} ignored by audit chain", sourceEventId);
                return Optional.empty();
            }
            Optional<AuditRecord> latest = repository.latest();
            long seq = latest.map(record -> record.seq() + 1).orElse(1L);
            String prevHash = latest.map(AuditRecord::hash).orElse(AuditChain.GENESIS_HASH);
            Instant effectiveOccurredAt = (occurredAt == null ? clock.instant() : occurredAt)
                    .truncatedTo(ChronoUnit.MICROS);
            String effectiveActor = actor == null || actor.isBlank() ? "system" : actor;
            String hash = AuditChain.computeHash(seq, prevHash, eventType, aggregateType, aggregateId,
                    effectiveActor, effectiveOccurredAt, payload);
            AuditRecord record = new AuditRecord(
                    UUID.randomUUID(),
                    seq,
                    eventType,
                    aggregateType,
                    aggregateId,
                    effectiveActor,
                    effectiveOccurredAt,
                    payload,
                    prevHash,
                    hash,
                    sourceEventId,
                    clock.instant().truncatedTo(ChronoUnit.MICROS));
            repository.insert(record);
            return Optional.of(record);
        });
    }

    public void recordOutboxEvent(OutboxEvent event) {
        append(event.eventType(), event.aggregateType(), event.aggregateId(), event.actor(),
                event.occurredAt(), event.payloadJson(), null);
    }

    public void recordHoldChange(String eventType, Hold hold) {
        Map<String, Object> payload = new LinkedHashMap<>();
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
        append(eventType, "hold", hold.id(), metadata.actor(), clock.instant(),
                json.writeValueAsString(payload), null);
    }

    public void recordFinePaid(AuditFineEvent event) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventType", event.eventType());
        payload.put("fineId", event.fineId().toString());
        if (event.memberId() != null) {
            payload.put("memberId", event.memberId().toString());
        }
        if (event.loanId() != null) {
            payload.put("loanId", event.loanId().toString());
        }
        if (event.bookId() != null) {
            payload.put("bookId", event.bookId().toString());
        }
        if (event.copyId() != null) {
            payload.put("copyId", event.copyId().toString());
        }
        if (event.amount() != null) {
            payload.put("amount", event.amount());
        }
        if (event.outstanding() != null) {
            payload.put("outstanding", event.outstanding());
        }
        if (event.currency() != null) {
            payload.put("currency", event.currency());
        }
        if (event.days() != null) {
            payload.put("days", event.days());
        }
        if (event.status() != null) {
            payload.put("status", event.status());
        }
        append("fine.paid", "fine", event.fineId(), event.actor(), event.occurredAt(),
                json.writeValueAsString(payload), event.eventId());
    }

    public List<AuditRecord> listRecent(int limit) {
        return repository.findNewestFirst(limit);
    }

    public AuditVerification verify() {
        return AuditChain.verify(repository.findAllAscending());
    }

    public Optional<AuditRecord> latest() {
        return repository.latest();
    }
}
