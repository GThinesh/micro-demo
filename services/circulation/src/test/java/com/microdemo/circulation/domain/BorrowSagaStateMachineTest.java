package com.microdemo.circulation.domain;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BorrowSagaStateMachineTest {

    @Test
    void happyPathTransitionsAreAllowedInOrder() {
        assertThat(BorrowSagaStateMachine.canTransition(BorrowSagaState.STARTED, BorrowSagaState.MEMBER_VERIFIED))
                .isTrue();
        assertThat(BorrowSagaStateMachine.canTransition(
                BorrowSagaState.MEMBER_VERIFIED, BorrowSagaState.COPIES_RESERVED)).isTrue();
        assertThat(BorrowSagaStateMachine.canTransition(
                BorrowSagaState.COPIES_RESERVED, BorrowSagaState.LOAN_CREATED)).isTrue();
        assertThat(BorrowSagaStateMachine.canTransition(BorrowSagaState.LOAN_CREATED, BorrowSagaState.COMPLETED))
                .isTrue();

        assertThat(BorrowSagaStateMachine.transition(BorrowSagaState.STARTED, BorrowSagaState.MEMBER_VERIFIED))
                .isEqualTo(BorrowSagaState.MEMBER_VERIFIED);
    }

    @Test
    void failureAndCompensationBranchesAreAllowed() {
        assertThat(BorrowSagaStateMachine.canTransition(BorrowSagaState.STARTED, BorrowSagaState.FAILED)).isTrue();
        assertThat(BorrowSagaStateMachine.canTransition(BorrowSagaState.MEMBER_VERIFIED, BorrowSagaState.FAILED))
                .isTrue();
        assertThat(BorrowSagaStateMachine.canTransition(
                BorrowSagaState.COPIES_RESERVED, BorrowSagaState.COMPENSATING)).isTrue();
        assertThat(BorrowSagaStateMachine.canTransition(
                BorrowSagaState.COMPENSATING, BorrowSagaState.COMPENSATED)).isTrue();
        assertThat(BorrowSagaStateMachine.canTransition(BorrowSagaState.COMPENSATING, BorrowSagaState.FAILED))
                .isTrue();
        assertThat(BorrowSagaStateMachine.canTransition(
                BorrowSagaState.LOAN_CREATED, BorrowSagaState.COMPENSATING)).isTrue();
        // Fines refusal after reservation walks COPIES_RESERVED -> COMPENSATING -> COMPENSATED.
        BorrowSagaState afterFinesRefusal = BorrowSagaStateMachine.transition(
                BorrowSagaState.COPIES_RESERVED, BorrowSagaState.COMPENSATING);
        assertThat(BorrowSagaStateMachine.transition(afterFinesRefusal, BorrowSagaState.COMPENSATED))
                .isEqualTo(BorrowSagaState.COMPENSATED);
        // A compensation failure still records FAILED.
        assertThat(BorrowSagaStateMachine.transition(BorrowSagaState.COMPENSATING, BorrowSagaState.FAILED))
                .isEqualTo(BorrowSagaState.FAILED);
        assertThat(BorrowSagaStateMachine.canTransition(BorrowSagaState.COMPENSATING, BorrowSagaState.COMPLETED))
                .isFalse();
        assertThat(BorrowSagaStateMachine.canTransition(BorrowSagaState.COMPENSATED, BorrowSagaState.FAILED))
                .isFalse();
    }

    @Test
    void illegalAndOutOfOrderTransitionsAreRejected() {
        assertThat(BorrowSagaStateMachine.canTransition(BorrowSagaState.STARTED, BorrowSagaState.COMPLETED))
                .isFalse();
        assertThat(BorrowSagaStateMachine.canTransition(BorrowSagaState.STARTED, BorrowSagaState.FAILED)).isTrue();
        assertThat(BorrowSagaStateMachine.canTransition(BorrowSagaState.MEMBER_VERIFIED, BorrowSagaState.STARTED))
                .isFalse();
        assertThat(BorrowSagaStateMachine.canTransition(
                BorrowSagaState.MEMBER_VERIFIED, BorrowSagaState.COPIES_RESERVED)).isTrue();
        assertThat(BorrowSagaStateMachine.canTransition(
                BorrowSagaState.COPIES_RESERVED, BorrowSagaState.FAILED)).isFalse();
        assertThat(BorrowSagaStateMachine.canTransition(BorrowSagaState.COMPLETED, BorrowSagaState.FAILED))
                .isFalse();
        assertThat(BorrowSagaStateMachine.canTransition(BorrowSagaState.FAILED, BorrowSagaState.STARTED))
                .isFalse();
        assertThat(BorrowSagaStateMachine.canTransition(BorrowSagaState.COMPENSATED, BorrowSagaState.COMPLETED))
                .isFalse();

        assertThatThrownBy(() -> BorrowSagaStateMachine.transition(
                BorrowSagaState.STARTED, BorrowSagaState.COMPLETED))
                .isInstanceOf(IllegalSagaTransitionException.class)
                .hasMessageContaining("STARTED -> COMPLETED");
    }

    @Test
    void nullStatesCannotTransition() {
        assertThat(BorrowSagaStateMachine.canTransition(null, BorrowSagaState.STARTED)).isFalse();
        assertThat(BorrowSagaStateMachine.canTransition(BorrowSagaState.STARTED, null)).isFalse();
        assertThatThrownBy(() -> BorrowSagaStateMachine.transition(null, BorrowSagaState.STARTED))
                .isInstanceOf(IllegalSagaTransitionException.class);
    }

    @Test
    void terminalStatesAreIdentified() {
        assertThat(BorrowSagaState.COMPLETED.isTerminal()).isTrue();
        assertThat(BorrowSagaState.FAILED.isTerminal()).isTrue();
        assertThat(BorrowSagaState.COMPENSATED.isTerminal()).isTrue();
        assertThat(BorrowSagaState.STARTED.isTerminal()).isFalse();
        assertThat(BorrowSagaState.MEMBER_VERIFIED.isTerminal()).isFalse();
        assertThat(BorrowSagaState.COPIES_RESERVED.isTerminal()).isFalse();
        assertThat(BorrowSagaState.LOAN_CREATED.isTerminal()).isFalse();
        assertThat(BorrowSagaState.COMPENSATING.isTerminal()).isFalse();
    }
}
