package com.microdemo.fines.api;

import com.microdemo.fines.domain.FinePolicy;
import com.microdemo.fines.domain.FineRecord;
import com.microdemo.fines.domain.FineStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.UUID;

@Schema(description = "A fine accrued on an overdue loan; amounts are whole INR rupees")
public record FineResponse(
        UUID id,
        UUID loanId,
        UUID memberId,
        UUID bookId,
        UUID copyId,
        @Schema(description = "Snapshot of the daily rate in INR at fine creation") long dailyRate,
        int accruedDays,
        long accruedAmount,
        long paidAmount,
        long outstanding,
        String currency,
        @Schema(allowableValues = {"UNPAID", "PAID"}) FineStatus status,
        Instant createdAt,
        Instant updatedAt) {

    public static FineResponse from(FineRecord fine) {
        return new FineResponse(
                fine.id(),
                fine.loanId(),
                fine.memberId(),
                fine.bookId(),
                fine.copyId(),
                fine.dailyRate(),
                fine.accruedDays(),
                fine.accruedAmount(),
                fine.paidAmount(),
                fine.outstanding(),
                FinePolicy.CURRENCY,
                fine.status(),
                fine.createdAt(),
                fine.updatedAt());
    }
}
