package com.microdemo.fines.domain;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FinePolicyTest {

    private static final Instant DUE = Instant.parse("2026-01-10T00:00:00Z");

    @Test
    void noFineAtOrBeforeDueDate() {
        FinePolicy policy = new FinePolicy(5, 0, 200);

        assertThat(policy.overdueDays(DUE, DUE.minus(Duration.ofDays(2)))).isZero();
        assertThat(policy.overdueDays(DUE, DUE)).isZero();
        assertThat(policy.amountForDays(0)).isZero();
        assertThat(policy.amountForDays(-3)).isZero();
    }

    @Test
    void partialOverdueDaysCountAsStartedDays() {
        FinePolicy policy = new FinePolicy(5, 0, 200);

        assertThat(policy.overdueDays(DUE, DUE.plusSeconds(1))).isEqualTo(1);
        assertThat(policy.overdueDays(DUE, DUE.plus(Duration.ofHours(1)))).isEqualTo(1);
        assertThat(policy.overdueDays(DUE, DUE.plus(Duration.ofHours(24)))).isEqualTo(1);
        assertThat(policy.overdueDays(DUE, DUE.plus(Duration.ofHours(24)).plusSeconds(1))).isEqualTo(2);
        assertThat(policy.overdueDays(DUE, DUE.plus(Duration.ofDays(3)))).isEqualTo(3);
        assertThat(policy.overdueDays(DUE, DUE.plus(Duration.ofDays(41)).plusSeconds(5))).isEqualTo(42);
    }

    @Test
    void graceDaysExtendTheDueDateBeforeCounting() {
        FinePolicy policy = new FinePolicy(5, 3, 200);
        Instant effectiveDue = DUE.plus(Duration.ofDays(3));

        assertThat(policy.graceDays()).isEqualTo(3);
        assertThat(policy.overdueDays(DUE, DUE.plus(Duration.ofDays(2)))).isZero();
        assertThat(policy.overdueDays(DUE, effectiveDue)).isZero();
        assertThat(policy.overdueDays(DUE, effectiveDue.plusSeconds(1))).isEqualTo(1);
        assertThat(policy.overdueDays(DUE, effectiveDue.plus(Duration.ofDays(2)).plusSeconds(1))).isEqualTo(3);
    }

    @Test
    void amountUsesConfiguredDailyRate() {
        assertThat(new FinePolicy(5, 0, 200).amountForDays(3)).isEqualTo(15);
        assertThat(new FinePolicy(7, 0, 200).amountForDays(3)).isEqualTo(21);
        assertThat(new FinePolicy(1, 0, 0).amountForDays(41)).isEqualTo(41);
    }

    @Test
    void delinquencyIsStrictlyAboveThreshold() {
        FinePolicy policy = new FinePolicy(5, 0, 200);

        assertThat(policy.delinquencyThreshold()).isEqualTo(200);
        assertThat(policy.isDelinquent(0)).isFalse();
        assertThat(policy.isDelinquent(199)).isFalse();
        assertThat(policy.isDelinquent(200)).isFalse();
        assertThat(policy.isDelinquent(201)).isTrue();
        assertThat(policy.isDelinquent(205)).isTrue();
    }

    @Test
    void currencyIsInr() {
        assertThat(new FinePolicy(5, 0, 200).currency()).isEqualTo("INR");
    }

    @Test
    void rejectsInvalidConfigurationAndInputs() {
        assertThatThrownBy(() -> new FinePolicy(0, 0, 200))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Daily fine rate");
        assertThatThrownBy(() -> new FinePolicy(-5, 0, 200))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Daily fine rate");
        assertThatThrownBy(() -> new FinePolicy(5, -1, 200))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Grace days");
        assertThatThrownBy(() -> new FinePolicy(5, 0, -1))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("threshold");
        FinePolicy policy = new FinePolicy(5, 0, 200);
        assertThatThrownBy(() -> policy.overdueDays(null, DUE))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("dueAt");
        assertThatThrownBy(() -> policy.overdueDays(DUE, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("asOf");
    }

    @Test
    void fineRecordAccruesIdempotentlyAndPaysInFull() {
        Instant t0 = Instant.parse("2026-01-10T00:00:00Z");
        FineRecord fine = FineRecord.open(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), 5, t0);

        assertThat(fine.accruedDays()).isZero();
        assertThat(fine.status()).isEqualTo(FineStatus.UNPAID);

        FineRecord twoDays = fine.accrueTo(2, t0.plusSeconds(60));
        assertThat(twoDays.accruedDays()).isEqualTo(2);
        assertThat(twoDays.accruedAmount()).isEqualTo(10);
        assertThat(twoDays.outstanding()).isEqualTo(10);
        assertThat(twoDays.updatedAt()).isEqualTo(t0.plusSeconds(60));

        assertThat(twoDays.accrueTo(2, t0.plusSeconds(120))).isSameAs(twoDays);
        assertThat(twoDays.accrueTo(1, t0.plusSeconds(120))).isSameAs(twoDays);

        FineRecord threeDays = twoDays.accrueTo(3, t0.plusSeconds(180));
        assertThat(threeDays.accruedAmount()).isEqualTo(15);
        assertThat(threeDays.outstanding()).isEqualTo(15);

        FineRecord paid = threeDays.pay(t0.plusSeconds(240));
        assertThat(paid.status()).isEqualTo(FineStatus.PAID);
        assertThat(paid.paidAmount()).isEqualTo(15);
        assertThat(paid.outstanding()).isZero();
        assertThat(paid.accruedDays()).isEqualTo(3);

        assertThatThrownBy(() -> paid.pay(t0.plusSeconds(300)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("no outstanding balance");

        FineRecord reopened = paid.accrueTo(4, t0.plusSeconds(360));
        assertThat(reopened.status()).isEqualTo(FineStatus.UNPAID);
        assertThat(reopened.outstanding()).isEqualTo(5);
        assertThat(reopened.paidAmount()).isEqualTo(15);
    }
}
