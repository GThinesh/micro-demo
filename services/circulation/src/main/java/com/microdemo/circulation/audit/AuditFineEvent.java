package com.microdemo.circulation.audit;

import java.time.Instant;
import java.util.UUID;

/** Normalized fine event decoded by the audit consumer; only fine.paid is audited. */
public record AuditFineEvent(
        String eventId,
        String eventType,
        Instant occurredAt,
        String actor,
        UUID fineId,
        UUID memberId,
        UUID loanId,
        UUID bookId,
        UUID copyId,
        Long amount,
        Long outstanding,
        String currency,
        Integer days,
        String status) {
}
