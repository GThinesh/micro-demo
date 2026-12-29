package com.microdemo.circulation.domain;

public class IllegalSagaTransitionException extends RuntimeException {

    public IllegalSagaTransitionException(BorrowSagaState from, BorrowSagaState to) {
        super("Illegal borrow saga transition " + from + " -> " + to);
    }
}
