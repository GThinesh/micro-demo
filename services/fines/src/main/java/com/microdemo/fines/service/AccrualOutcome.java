package com.microdemo.fines.service;

import com.microdemo.fines.domain.FineRecord;

import java.util.UUID;

/** Result of accruing (or attempting to accrue) one loan. */
public record AccrualOutcome(
        UUID memberId,
        FineRecord fine,
        boolean changed,
        long amountAdded) {

    public static AccrualOutcome unchanged(UUID memberId, FineRecord fine) {
        return new AccrualOutcome(memberId, fine, false, 0);
    }
}
