package com.microdemo.circulation.domain;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LoanDomainTest {

    @Test
    void loanPolicyCalculatesDueDateAsBorrowedAtPlusLoanDays() {
        Instant borrowedAt = Instant.parse("2026-12-29T10:15:30Z");
        LoanPolicy fourteenDays = new LoanPolicy(14);

        assertThat(fourteenDays.loanDays()).isEqualTo(14);
        assertThat(fourteenDays.dueAt(borrowedAt)).isEqualTo(borrowedAt.plus(14, ChronoUnit.DAYS));
        assertThat(fourteenDays.dueAt(borrowedAt)).isEqualTo(Instant.parse("2027-01-12T10:15:30Z"));

        LoanPolicy sevenDays = new LoanPolicy(7);
        assertThat(sevenDays.dueAt(borrowedAt)).isEqualTo(Instant.parse("2027-01-05T10:15:30Z"));
    }

    @Test
    void loanPolicyRejectsInvalidConfigurationAndInput() {
        assertThatThrownBy(() -> new LoanPolicy(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LoanPolicy(-3)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LoanPolicy(14).dueAt(null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void newLoanIsActiveWithFourteenDayDueDate() {
        Instant borrowedAt = Instant.parse("2026-12-29T12:00:00Z");
        Instant dueAt = new LoanPolicy(14).dueAt(borrowedAt);
        UUID memberId = UUID.randomUUID();
        UUID bookId = UUID.randomUUID();
        UUID copyId = UUID.randomUUID();
        UUID sagaId = UUID.randomUUID();

        Loan loan = Loan.create(memberId, "member1", bookId, copyId, sagaId,
                "Clean Code", "Robert C. Martin", borrowedAt, dueAt);

        assertThat(loan.getId()).isNotNull();
        assertThat(loan.getMemberId()).isEqualTo(memberId);
        assertThat(loan.getMemberUsername()).isEqualTo("member1");
        assertThat(loan.getBookId()).isEqualTo(bookId);
        assertThat(loan.getCopyId()).isEqualTo(copyId);
        assertThat(loan.getSagaId()).isEqualTo(sagaId);
        assertThat(loan.getBookTitle()).isEqualTo("Clean Code");
        assertThat(loan.getBookAuthor()).isEqualTo("Robert C. Martin");
        assertThat(loan.getBorrowedAt()).isEqualTo(borrowedAt);
        assertThat(loan.getDueAt()).isEqualTo(borrowedAt.plus(14, ChronoUnit.DAYS));
        assertThat(loan.getReturnedAt()).isNull();
        assertThat(loan.getStatus()).isEqualTo(LoanStatus.ACTIVE);
    }

    @Test
    void returningALoanClosesItAndRejectsDoubleReturn() {
        Instant borrowedAt = Instant.parse("2026-12-29T12:00:00Z");
        Instant returnedAt = Instant.parse("2027-01-02T09:00:00Z");
        Loan loan = Loan.create(UUID.randomUUID(), "member1", UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), null, null, borrowedAt, borrowedAt.plus(14, ChronoUnit.DAYS));

        loan.markReturned(returnedAt);

        assertThat(loan.getStatus()).isEqualTo(LoanStatus.RETURNED);
        assertThat(loan.getReturnedAt()).isEqualTo(returnedAt);
        assertThatThrownBy(() -> loan.markReturned(returnedAt.plusSeconds(60)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already returned");
        assertThat(loan.getReturnedAt()).isEqualTo(returnedAt);
    }
}
