package com.microdemo.circulation.api;

import com.microdemo.circulation.domain.BorrowSagaState;
import com.microdemo.circulation.saga.SagaRecord;
import com.microdemo.circulation.saga.SagaTransitionRecord;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Schema(description = "Persisted state and full transition history of a borrow saga")
public record SagaResponse(
        UUID sagaId,
        UUID loanId,
        UUID memberId,
        UUID bookId,
        UUID copyId,
        BorrowSagaState state,
        String failureReason,
        Instant createdAt,
        Instant updatedAt,
        List<Transition> transitions) {

    public static SagaResponse from(SagaRecord record) {
        return new SagaResponse(
                record.id(),
                record.loanId(),
                record.memberId(),
                record.bookId(),
                record.copyId(),
                record.state(),
                record.failureReason(),
                record.createdAt(),
                record.updatedAt(),
                record.transitions().stream().map(Transition::from).toList());
    }

    @Schema(description = "One persisted saga state transition")
    public record Transition(
            BorrowSagaState fromState,
            BorrowSagaState toState,
            String reason,
            Instant occurredAt) {

        public static Transition from(SagaTransitionRecord record) {
            return new Transition(
                    record.fromState(),
                    record.toState(),
                    record.reason(),
                    record.occurredAt());
        }
    }
}
