package com.microdemo.circulation.api;

import com.microdemo.circulation.audit.AuditAnchorService;
import com.microdemo.circulation.audit.AuditService;
import com.microdemo.circulation.audit.AuditVerification;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;

@RestController
@Tag(name = "Audit", description = "Tamper-evident hash-chained audit log, verifier and MinIO anchors")
@SecurityRequirement(name = "bearerAuth")
public class AuditController {

    private final AuditService auditService;
    private final AuditAnchorService anchorService;
    private final Clock clock;

    public AuditController(AuditService auditService, AuditAnchorService anchorService, Clock clock) {
        this.auditService = auditService;
        this.anchorService = anchorService;
        this.clock = clock;
    }

    @GetMapping("/audit")
    @Operation(summary = "List audit records newest first",
            description = "Librarian or admin only. Returns the most recent audit records with sequence, "
                    + "canonical payload, previous hash and hash.")
    public List<AuditRecordResponse> listAudit(@RequestParam(required = false) Integer limit) {
        int effectiveLimit = limit == null ? 200 : Math.max(1, Math.min(limit, 1000));
        return auditService.listRecent(effectiveLimit).stream()
                .map(AuditRecordResponse::from)
                .toList();
    }

    @GetMapping("/audit/verify")
    @Operation(summary = "Recompute and verify the audit hash chain",
            description = "Librarian or admin only. Reports valid with the number of records checked, or "
                    + "identifies the tampered record id, 1-based position, expected and actual hash.")
    public AuditVerification verifyAudit() {
        return auditService.verify();
    }

    @PostMapping("/audit/anchors")
    @Operation(summary = "Write the current audit chain head anchor to MinIO",
            description = "Librarian or admin only. The daily job runs the same write automatically; the "
                    + "optional asOf query parameter selects the UTC anchor date (defaults to now).")
    public AnchorResponse writeAnchor(@RequestParam(required = false) String asOf) {
        return anchorService.writeAnchor(parseAsOf(asOf));
    }

    private Instant parseAsOf(String raw) {
        if (raw == null || raw.isBlank()) {
            return clock.instant();
        }
        try {
            return Instant.parse(raw.trim());
        } catch (DateTimeParseException error) {
            throw new ApiException(HttpStatus.BAD_REQUEST,
                    "Invalid asOf timestamp; expected an ISO-8601 instant such as 2026-01-01T00:00:00Z");
        }
    }
}
