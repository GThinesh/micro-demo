package com.microdemo.circulation.audit;

import java.time.Instant;
import java.util.UUID;

/**
 * One tamper-evident audit log row. {@code hash} is SHA-256 over the previous
 * record's hash and this record's canonical content; {@code seq} is contiguous
 * starting at 1.
 */
public record AuditRecord(
        UUID id,
        long seq,
        String eventType,
        String aggregateType,
        UUID aggregateId,
        String actor,
        Instant occurredAt,
        String payload,
        String prevHash,
        String hash,
        String sourceEventId,
        Instant createdAt) {
}
