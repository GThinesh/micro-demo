package com.microdemo.circulation.saga;

import com.microdemo.circulation.domain.BorrowSagaState;

import java.time.Instant;

public record SagaTransitionRecord(
        BorrowSagaState fromState,
        BorrowSagaState toState,
        String reason,
        Instant occurredAt) {
}
