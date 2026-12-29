package com.microdemo.fines.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * Immutable snapshot of a fine row. Amounts are whole INR rupees; the rate is
 * snapshotted when the fine is first created.
 */
public record FineRecord(
        UUID id,
        UUID loanId,
        UUID memberId,
        UUID bookId,
        UUID copyId,
        long dailyRate,
        int accruedDays,
        long accruedAmount,
        long paidAmount,
        long outstanding,
        FineStatus status,
        Instant createdAt,
        Instant updatedAt) {

    public static FineRecord open(UUID loanId, UUID memberId, UUID bookId, UUID copyId,
                                  long dailyRate, Instant now) {
        return new FineRecord(
                UUID.randomUUID(),
                loanId,
                memberId,
                bookId,
                copyId,
                dailyRate,
                0,
                0,
                0,
                0,
                FineStatus.UNPAID,
                now,
                now);
    }

    /**
     * Accrues up to {@code targetDays}. Returns the same instance when no new
     * day has elapsed so repeated accrual runs are idempotent.
     */
    public FineRecord accrueTo(int targetDays, Instant now) {
        if (targetDays <= accruedDays) {
            return this;
        }
        long amount = Math.multiplyExact((long) targetDays, dailyRate);
        long newOutstanding = amount - paidAmount;
        return new FineRecord(
                id,
                loanId,
                memberId,
                bookId,
                copyId,
                dailyRate,
                targetDays,
                amount,
                paidAmount,
                newOutstanding,
                newOutstanding > 0 ? FineStatus.UNPAID : FineStatus.PAID,
                createdAt,
                now);
    }

    /**
     * Pays the full remaining balance. Callers must reject already-paid fines
     * before calling this method.
     */
    public FineRecord pay(Instant now) {
        if (status == FineStatus.PAID || outstanding <= 0) {
            throw new IllegalStateException("Fine " + id + " has no outstanding balance");
        }
        return new FineRecord(
                id,
                loanId,
                memberId,
                bookId,
                copyId,
                dailyRate,
                accruedDays,
                accruedAmount,
                paidAmount + outstanding,
                0,
                FineStatus.PAID,
                createdAt,
                now);
    }
}
