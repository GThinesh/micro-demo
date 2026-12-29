package com.microdemo.circulation.service;

import com.microdemo.circulation.api.ApiException;
import com.microdemo.circulation.domain.Loan;
import com.microdemo.circulation.domain.LoanPolicy;
import com.microdemo.circulation.domain.LoanStatus;
import com.microdemo.circulation.events.OutboxWriter;
import com.microdemo.circulation.repository.LoanRepository;
import com.microdemo.circulation.saga.SagaStateStore;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

/**
 * Transactional owner of Loan rows. Loan creation writes the loan, its
 * loan.borrowed outbox row and the saga's LOAN_CREATED -> COMPLETED transitions
 * in one database transaction; returns close the loan and write loan.returned
 * in one transaction.
 */
@Service
public class LoanService {

    private final LoanRepository loans;
    private final OutboxWriter outbox;
    private final SagaStateStore sagaStore;
    private final LoanPolicy loanPolicy;
    private final Clock clock;

    public LoanService(LoanRepository loans, OutboxWriter outbox, SagaStateStore sagaStore,
                       LoanPolicy loanPolicy, Clock clock) {
        this.loans = loans;
        this.outbox = outbox;
        this.sagaStore = sagaStore;
        this.loanPolicy = loanPolicy;
        this.clock = clock;
    }

    @Transactional
    public Loan createLoan(UUID memberId, String memberUsername, UUID bookId, UUID copyId,
                           UUID sagaId, String bookTitle, String bookAuthor) {
        // PostgreSQL timestamptz keeps microsecond precision; truncate before
        // storing so API responses, re-read rows and events all agree.
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Instant dueAt = loanPolicy.dueAt(now);
        Loan loan = Loan.create(memberId, memberUsername, bookId, copyId, sagaId,
                bookTitle, bookAuthor, now, dueAt);
        Loan saved = loans.saveAndFlush(loan);
        outbox.recordLoanEvent("loan.borrowed", saved);
        sagaStore.markLoanCreatedAndCompleted(sagaId, saved.getId());
        return saved;
    }

    @Transactional(readOnly = true)
    public Loan getLoan(UUID loanId) {
        return loans.findById(loanId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Loan " + loanId + " not found"));
    }

    @Transactional(readOnly = true)
    public List<Loan> loansFor(String username) {
        return loans.findByMemberUsernameOrderByBorrowedAtDesc(username);
    }

    @Transactional(readOnly = true)
    public List<Loan> listAll() {
        return loans.findAllByOrderByBorrowedAtDesc();
    }

    @Transactional(readOnly = true)
    public long countActiveLoans(UUID memberId) {
        return loans.countByMemberIdAndStatus(memberId, LoanStatus.ACTIVE);
    }

    @Transactional
    public Loan markReturned(UUID loanId, Instant returnedAt) {
        Loan loan = loans.findById(loanId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Loan " + loanId + " not found"));
        if (loan.getStatus() == LoanStatus.RETURNED) {
            throw new ApiException(HttpStatus.CONFLICT, "Loan " + loanId + " is already returned");
        }
        loan.markReturned(returnedAt.truncatedTo(ChronoUnit.MICROS));
        outbox.recordLoanEvent("loan.returned", loan);
        return loan;
    }
}
