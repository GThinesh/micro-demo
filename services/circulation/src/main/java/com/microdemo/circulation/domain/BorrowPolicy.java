package com.microdemo.circulation.domain;

/**
 * Borrow eligibility limits configured per environment. A member may hold
 * fewer than {@code maxActiveLoans} active loans (5 by default).
 */
public final class BorrowPolicy {

    private final int maxActiveLoans;

    public BorrowPolicy(int maxActiveLoans) {
        if (maxActiveLoans <= 0) {
            throw new IllegalArgumentException("Max active loans must be greater than zero");
        }
        this.maxActiveLoans = maxActiveLoans;
    }

    public int maxActiveLoans() {
        return maxActiveLoans;
    }

    public boolean allows(int activeLoans) {
        return activeLoans < maxActiveLoans;
    }
}
