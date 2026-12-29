package com.microdemo.circulation.domain;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Pure transition rules for the borrow saga. Illegal transitions are rejected
 * so a corrupted or concurrent saga can never skip steps or resurrect a
 * terminal state.
 */
public final class BorrowSagaStateMachine {

    private static final Map<BorrowSagaState, Set<BorrowSagaState>> ALLOWED = allowedTransitions();

    private BorrowSagaStateMachine() {
    }

    public static boolean canTransition(BorrowSagaState from, BorrowSagaState to) {
        if (from == null || to == null) {
            return false;
        }
        return ALLOWED.getOrDefault(from, Set.of()).contains(to);
    }

    public static BorrowSagaState transition(BorrowSagaState from, BorrowSagaState to) {
        if (!canTransition(from, to)) {
            throw new IllegalSagaTransitionException(from, to);
        }
        return to;
    }

    private static Map<BorrowSagaState, Set<BorrowSagaState>> allowedTransitions() {
        Map<BorrowSagaState, Set<BorrowSagaState>> allowed = new EnumMap<>(BorrowSagaState.class);
        allowed.put(BorrowSagaState.STARTED, EnumSet.of(BorrowSagaState.MEMBER_VERIFIED, BorrowSagaState.FAILED));
        allowed.put(BorrowSagaState.MEMBER_VERIFIED,
                EnumSet.of(BorrowSagaState.COPIES_RESERVED, BorrowSagaState.FAILED));
        allowed.put(BorrowSagaState.COPIES_RESERVED,
                EnumSet.of(BorrowSagaState.LOAN_CREATED, BorrowSagaState.COMPENSATING));
        allowed.put(BorrowSagaState.LOAN_CREATED,
                EnumSet.of(BorrowSagaState.COMPLETED, BorrowSagaState.COMPENSATING));
        allowed.put(BorrowSagaState.COMPENSATING,
                EnumSet.of(BorrowSagaState.COMPENSATED, BorrowSagaState.FAILED));
        return allowed;
    }
}
