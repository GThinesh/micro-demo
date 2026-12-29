package com.microdemo.circulation.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * Loan rules configured per environment. A loan is due a fixed number of
 * calendar days after it was borrowed (14 days by default).
 */
public final class LoanPolicy {

    private final int loanDays;

    public LoanPolicy(int loanDays) {
        if (loanDays <= 0) {
            throw new IllegalArgumentException("Loan period must be at least one day");
        }
        this.loanDays = loanDays;
    }

    public int loanDays() {
        return loanDays;
    }

    public Instant dueAt(Instant borrowedAt) {
        if (borrowedAt == null) {
            throw new IllegalArgumentException("borrowedAt is required");
        }
        return borrowedAt.plus(loanDays, ChronoUnit.DAYS);
    }
}
