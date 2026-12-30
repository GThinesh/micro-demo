package com.microdemo.circulation.api;

import com.microdemo.circulation.audit.AuditRecord;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.UUID;

@Schema(description = "One record in the hash-chained circulation audit log")
public record AuditRecordResponse(
        UUID id,
        long seq,
        String eventType,
        String aggregateType,
        UUID aggregateId,
        String actor,
        Instant occurredAt,
        String payload,
        String prevHash,
        String hash) {

    public static AuditRecordResponse from(AuditRecord record) {
        return new AuditRecordResponse(
                record.id(),
                record.seq(),
                record.eventType(),
                record.aggregateType(),
                record.aggregateId(),
                record.actor(),
                record.occurredAt(),
                record.payload(),
                record.prevHash(),
                record.hash());
    }
}
