package com.microdemo.circulation.audit;

import java.time.LocalDate;
import java.time.Instant;

/** Parsed audit anchor stored in object storage for a UTC day. */
public record AuditAnchor(
        LocalDate date,
        String chainHead,
        long recordCount,
        Instant anchoredAt,
        String bucket,
        String key) {
}
