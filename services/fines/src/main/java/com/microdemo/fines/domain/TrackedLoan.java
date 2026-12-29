package com.microdemo.fines.domain;

import java.time.Instant;
import java.util.UUID;

/** Projection of a Circulation loan tracked for fines accrual. */
public record TrackedLoan(
        UUID loanId,
        UUID memberId,
        UUID bookId,
        UUID copyId,
        Instant dueAt,
        Instant returnedAt,
        String status) {

    public boolean isActive() {
        return "ACTIVE".equals(status);
    }
}
