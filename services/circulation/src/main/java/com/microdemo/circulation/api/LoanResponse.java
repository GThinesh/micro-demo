package com.microdemo.circulation.api;

import com.microdemo.circulation.domain.BorrowSagaState;
import com.microdemo.circulation.domain.Loan;
import com.microdemo.circulation.domain.LoanStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.UUID;

@Schema(description = "A loan of one physical copy, with its due date and borrow-saga state")
public record LoanResponse(
        UUID id,
        UUID memberId,
        String memberUsername,
        UUID bookId,
        String bookTitle,
        String bookAuthor,
        UUID copyId,
        Instant borrowedAt,
        Instant dueAt,
        Instant returnedAt,
        @Schema(description = "Loan status", allowableValues = {"ACTIVE", "RETURNED"}) LoanStatus status,
        UUID sagaId,
        @Schema(description = "Current persisted state of the borrow saga",
                allowableValues = {"STARTED", "MEMBER_VERIFIED", "COPIES_RESERVED", "LOAN_CREATED",
                        "COMPLETED", "FAILED", "COMPENSATING", "COMPENSATED"})
        BorrowSagaState sagaState) {

    public static LoanResponse from(Loan loan, BorrowSagaState sagaState) {
        return new LoanResponse(
                loan.getId(),
                loan.getMemberId(),
                loan.getMemberUsername(),
                loan.getBookId(),
                loan.getBookTitle(),
                loan.getBookAuthor(),
                loan.getCopyId(),
                loan.getBorrowedAt(),
                loan.getDueAt(),
                loan.getReturnedAt(),
                loan.getStatus(),
                loan.getSagaId(),
                sagaState);
    }
}
