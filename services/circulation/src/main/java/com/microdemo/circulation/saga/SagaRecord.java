package com.microdemo.circulation.saga;

import com.microdemo.circulation.domain.BorrowSagaState;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record SagaRecord(
        UUID id,
        UUID loanId,
        UUID memberId,
        UUID bookId,
        UUID copyId,
        BorrowSagaState state,
        String failureReason,
        Instant createdAt,
        Instant updatedAt,
        List<SagaTransitionRecord> transitions) {
}
