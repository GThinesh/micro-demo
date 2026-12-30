package com.microdemo.circulation.api;

import com.microdemo.circulation.audit.AuditAnchor;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.time.LocalDate;

@Schema(description = "Audit chain anchor written to object storage")
public record AnchorResponse(
        LocalDate date,
        String chainHead,
        long recordCount,
        Instant anchoredAt,
        String bucket,
        String key) {

    public static AnchorResponse from(AuditAnchor anchor) {
        return new AnchorResponse(anchor.date(), anchor.chainHead(), anchor.recordCount(),
                anchor.anchoredAt(), anchor.bucket(), anchor.key());
    }
}
