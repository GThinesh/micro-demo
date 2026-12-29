package com.microdemo.circulation.domain;

/**
 * Persisted states of the borrow saga. The happy path walks
 * STARTED -> MEMBER_VERIFIED -> COPIES_RESERVED -> LOAN_CREATED -> COMPLETED.
 * Failure before reservation ends in FAILED; failure after a copy was reserved
 * passes through COMPENSATING to COMPENSATED (or FAILED if compensation fails).
 */
public enum BorrowSagaState {
    STARTED,
    MEMBER_VERIFIED,
    COPIES_RESERVED,
    LOAN_CREATED,
    COMPLETED,
    FAILED,
    COMPENSATING,
    COMPENSATED;

    public boolean isTerminal() {
        return this == COMPLETED || this == FAILED || this == COMPENSATED;
    }
}
