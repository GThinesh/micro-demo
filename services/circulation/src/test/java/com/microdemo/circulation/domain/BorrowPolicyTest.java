package com.microdemo.circulation.domain;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BorrowPolicyTest {

    @Test
    void allowsFewerThanMaxActiveLoans() {
        BorrowPolicy policy = new BorrowPolicy(5);

        assertThat(policy.maxActiveLoans()).isEqualTo(5);
        assertThat(policy.allows(0)).isTrue();
        assertThat(policy.allows(4)).isTrue();
        assertThat(policy.allows(5)).isFalse();
        assertThat(policy.allows(6)).isFalse();
    }

    @Test
    void maxActiveLoansIsConfigurable() {
        assertThat(new BorrowPolicy(1).allows(0)).isTrue();
        assertThat(new BorrowPolicy(1).allows(1)).isFalse();
        assertThat(new BorrowPolicy(10).allows(9)).isTrue();
        assertThat(new BorrowPolicy(10).allows(10)).isFalse();
    }

    @Test
    void rejectsNonPositiveLimit() {
        assertThatThrownBy(() -> new BorrowPolicy(0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("greater than zero");
        assertThatThrownBy(() -> new BorrowPolicy(-1))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
