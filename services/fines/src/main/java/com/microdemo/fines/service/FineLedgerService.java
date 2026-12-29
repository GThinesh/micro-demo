package com.microdemo.fines.service;

import com.microdemo.fines.api.ApiException;
import com.microdemo.fines.domain.FinePolicy;
import com.microdemo.fines.domain.FineRecord;
import com.microdemo.fines.domain.TrackedLoan;
import com.microdemo.fines.events.CirculationEvent;
import com.microdemo.fines.events.OutboxWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

/**
 * Transactional owner of fine accrual, payments, inbox deduplication and fine
 * outbox events. Every write that changes a fine also records its fine event
 * in the same database transaction.
 */
@Service
public class FineLedgerService {

    private static final Logger log = LoggerFactory.getLogger(FineLedgerService.class);

    private final FineRepository repository;
    private final FinePolicy policy;
    private final OutboxWriter outbox;
    private final Clock clock;

    public FineLedgerService(FineRepository repository, FinePolicy policy,
                             OutboxWriter outbox, Clock clock) {
        this.repository = repository;
        this.policy = policy;
        this.outbox = outbox;
        this.clock = clock;
    }

    @Transactional
    public boolean recordBorrowed(CirculationEvent event) {
        UUID eventId = UUID.fromString(event.eventId());
        Instant now = now();
        if (repository.markProcessed(eventId, event.eventType(), now) == 0) {
            return false;
        }
        TrackedLoan loan = new TrackedLoan(
                UUID.fromString(required(event.loanId(), "loanId")),
                UUID.fromString(required(event.memberId(), "memberId")),
                UUID.fromString(required(event.bookId(), "bookId")),
                parseNullableUuid(event.copyId()),
                Instant.parse(required(event.dueAt(), "dueAt")),
                null,
                "ACTIVE");
        repository.insertActiveLoan(loan, now);
        log.debug("Tracking loan {} for member {} due {}", loan.loanId(), loan.memberId(), loan.dueAt());
        return true;
    }

    @Transactional
    public AccrualOutcome recordReturned(CirculationEvent event) {
        UUID eventId = UUID.fromString(event.eventId());
        Instant now = now();
        if (repository.markProcessed(eventId, event.eventType(), now) == 0) {
            return null;
        }
        UUID loanId = UUID.fromString(required(event.loanId(), "loanId"));
        Optional<TrackedLoan> tracked = repository.lockTrackedLoan(loanId);
        if (tracked.isEmpty() || !tracked.get().isActive()) {
            return null;
        }
        TrackedLoan loan = tracked.get();
        Instant returnedAt = event.returnedAt() == null
                ? now
                : Instant.parse(event.returnedAt()).truncatedTo(ChronoUnit.MICROS);
        repository.markTrackedLoanReturned(loanId, returnedAt, now);
        return accrueLocked(loan, returnedAt, now, event.correlationId(), event.traceparent());
    }

    @Transactional
    public AccrualOutcome accrueLoan(UUID loanId, Instant asOf) {
        Optional<TrackedLoan> tracked = repository.lockTrackedLoan(loanId);
        if (tracked.isEmpty() || !tracked.get().isActive()) {
            return null;
        }
        TrackedLoan loan = tracked.get();
        Instant now = now();
        Instant normalizedAsOf = asOf.truncatedTo(ChronoUnit.MICROS);
        return accrueLocked(loan, normalizedAsOf, now, null, null);
    }

    private AccrualOutcome accrueLocked(TrackedLoan loan, Instant asOf, Instant now,
                                        String correlationId, String traceparent) {
        int targetDays = policy.overdueDays(loan.dueAt(), asOf);
        if (targetDays <= 0) {
            return AccrualOutcome.unchanged(loan.memberId(), null);
        }
        Optional<FineRecord> existing = repository.lockFineByLoan(loan.loanId());
        if (existing.isEmpty()) {
            FineRecord fine = FineRecord.open(loan.loanId(), loan.memberId(), loan.bookId(),
                            loan.copyId(), policy.dailyRate(), now)
                    .accrueTo(targetDays, now);
            repository.insertFine(fine);
            outbox.recordFineEvent("fine.accrued", fine, fine.accruedAmount(), fine.outstanding(),
                    fine.accruedDays(), fine.status().name(), correlationId, traceparent);
            return new AccrualOutcome(loan.memberId(), fine, true, fine.accruedAmount());
        }
        FineRecord current = existing.get();
        FineRecord updated = current.accrueTo(targetDays, now);
        if (updated == current) {
            return AccrualOutcome.unchanged(loan.memberId(), current);
        }
        long deltaAmount = updated.accruedAmount() - current.accruedAmount();
        repository.updateFine(updated);
        outbox.recordFineEvent("fine.accrued", updated, deltaAmount, updated.outstanding(),
                updated.accruedDays(), updated.status().name(), correlationId, traceparent);
        return new AccrualOutcome(loan.memberId(), updated, true, deltaAmount);
    }

    @Transactional
    public FineRecord payFine(UUID fineId, String actor) {
        FineRecord current = repository.lockFineById(fineId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Fine " + fineId + " not found"));
        if (current.status() == com.microdemo.fines.domain.FineStatus.PAID || current.outstanding() <= 0) {
            throw new ApiException(HttpStatus.CONFLICT, "Fine " + fineId + " is already paid");
        }
        Instant now = now();
        long amount = current.outstanding();
        FineRecord paid = current.pay(now);
        repository.insertPayment(UUID.randomUUID(), paid.id(), paid.memberId(), amount, actor, now);
        repository.updateFine(paid);
        outbox.recordFineEvent("fine.paid", paid, amount, paid.outstanding(),
                paid.accruedDays(), paid.status().name());
        return paid;
    }

    @Transactional
    public void recordDelinquencyNotice(UUID memberId, FineRecord triggerFine,
                                        long totalOutstanding, Instant now) {
        repository.upsertDelinquencyMarker(memberId, now);
        outbox.recordFineEvent("fine.delinquent", triggerFine, totalOutstanding, totalOutstanding,
                triggerFine.accruedDays(), "UNPAID");
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Circulation event missing " + field);
        }
        return value;
    }

    private static UUID parseNullableUuid(String value) {
        return value == null || value.isBlank() ? null : UUID.fromString(value);
    }
}
